import React, { useMemo, useState } from 'react';
import { Plus, Trash2 } from 'lucide-react';
import { Button, Card, FilterButton, NoticeBox, PageHeader } from './Ui';
import {
  FOOD_PORTIONS,
  hasAmbiguousFoodSeparator,
  humanise,
  normalizeFoodItemList,
  parseFoodItems,
} from '../lib/catalogue';
import {
  gunaStore,
  newDiaryActionId,
  newRecapRowKey,
  pendingDiaryActionStore,
} from '../lib/store';
import {
  DAY_PARTS,
  DAY_PART_BOUNDS,
  addDaysIso,
  buildOccurredAround,
  buildOccurredForPart,
  isOccurredBackfilled,
  isOccurredInFuture,
  logicalDateFromInstant,
  todayLogicalDate,
} from '../lib/time';
import { useGuna } from '../lib/useGuna';
import type { DayPart, Occurred, PendingDiaryAction, RecapRow } from '../types/guna';

function makeEmptyRow(): RecapRow {
  return {
    rowKey: newRecapRowKey(),
    actionId: newDiaryActionId(),
    items: '',
    part: null,
    time: null,
    portion: null,
    keepAsOne: false,
  };
}

function rowOccurred(row: RecapRow, date: string): Occurred | null {
  if (row.time) return buildOccurredAround(date, row.time);
  if (row.part) return buildOccurredForPart(date, row.part);
  return null;
}

function isRowBlank(row: RecapRow): boolean {
  return (
    parseFoodItems(row.items, row.keepAsOne).length === 0 &&
    row.part === null &&
    row.time === null &&
    row.portion === null
  );
}

function isRowComplete(row: RecapRow): boolean {
  return (
    parseFoodItems(row.items, row.keepAsOne).length > 0 &&
    (row.part !== null || row.time !== null) &&
    row.portion !== null
  );
}

/**
 * Multi-meal Recap screen with Review C Finding #2 fix:
 * - Keys every row and pending command by stable `rowKey` / `actionId` (NEVER array index!).
 * - On mount, automatically recovers unresolved pending Recap commands from
 *   `pendingDiaryActionStore.loadRecapPending()` without requiring the user to retype them.
 * - Preserves original occurred time and action identity across rollover or view recreation.
 * - Handles restored/changed database instances safely (refuses blind replay onto wrong DB).
 * - Supports explicit Resume, Discard pending, and deliberate Save as new repeat.
 */
export function RecapView({ initialDate }: { initialDate?: string }) {
  const { back, settings, bumpRevision, open } = useGuna();
  const defaultDate = initialDate ?? addDaysIso(todayLogicalDate(settings.rolloverHour), -1);

  const [date, setDate] = useState(defaultDate);
  const [rows, setRows] = useState<RecapRow[]>(() => [makeEmptyRow()]);
  const [pendingRecoveries, setPendingRecoveries] = useState<PendingDiaryAction[]>(() =>
    pendingDiaryActionStore.loadRecapPending(),
  );
  const [savedCount, setSavedCount] = useState(0);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);

  const currentDbId = gunaStore.getDbInstanceId();

  // Existing meals on `date` for duplicate detection
  const existingItemLists = useMemo(() => {
    const entries = gunaStore.getCurrentEntries({ kind: 'food', includePassive: false });
    const set = new Set<string>();
    for (const e of entries) {
      if (logicalDateFromInstant(e.occurred.start, settings.rolloverHour) !== date) continue;
      if (!Array.isArray(e.payload.items)) continue;
      const norm = normalizeFoodItemList(e.payload.items as string[]);
      if (norm.length > 0) set.add(norm.join('\u0000'));
    }
    return set;
  }, [date, settings.rolloverHour, savedCount]);

  const rowDuplicates = useMemo(() => {
    const counts = new Map<string, number>();
    for (const r of rows) {
      const norm = normalizeFoodItemList(parseFoodItems(r.items, r.keepAsOne));
      if (!norm.length) continue;
      const k = norm.join('\u0000');
      counts.set(k, (counts.get(k) ?? 0) + 1);
    }
    const dups = new Set<string>();
    for (const r of rows) {
      const norm = normalizeFoodItemList(parseFoodItems(r.items, r.keepAsOne));
      if (!norm.length) continue;
      const k = norm.join('\u0000');
      if (existingItemLists.has(k) || (counts.get(k) ?? 0) > 1) {
        dups.add(r.rowKey);
      }
    }
    return dups;
  }, [rows, existingItemLists]);

  const futureRows = useMemo(() => {
    const f = new Set<string>();
    const nowMs = Date.now();
    for (const r of rows) {
      const occ = rowOccurred(r, date);
      if (occ && isOccurredInFuture(occ, nowMs)) f.add(r.rowKey);
    }
    return f;
  }, [rows, date]);

  const filledRows = rows.filter((r) => !isRowBlank(r));
  const canSave =
    filledRows.length > 0 && filledRows.every(isRowComplete) && futureRows.size === 0 && !saving;

  const updateRow = (rowKey: string, patch: Partial<RecapRow>) => {
    setError(null);
    setRows((prev) => prev.map((r) => (r.rowKey === rowKey ? { ...r, ...patch } : r)));
  };

  const removeRow = (rowKey: string) => {
    const target = rows.find((r) => r.rowKey === rowKey);
    if (target) {
      const key = `recap:${target.actionId}`;
      pendingDiaryActionStore.clear(key, target.actionId);
      setPendingRecoveries(pendingDiaryActionStore.loadRecapPending());
    }
    setRows((prev) => (prev.length <= 1 ? [makeEmptyRow()] : prev.filter((r) => r.rowKey !== rowKey)));
  };

  const handleResumePending = (pending: PendingDiaryAction, forceNewRepeat = false) => {
    setError(null);
    setStatusMessage(null);
    const dbId = gunaStore.getDbInstanceId();

    if (!forceNewRepeat && pending.instance !== dbId) {
      setError(
        'Database changed since this meal save began. Dismiss the old pending command or save it deliberately as a new meal.',
      );
      return;
    }

    if (
      !pending.occurredStart ||
      !pending.occurredEnd ||
      !pending.precision ||
      !pending.tz ||
      !pending.payloadJson
    ) {
      setError('Pending command is missing required fields. You can dismiss it and add the meal again.');
      return;
    }

    const occ: Occurred = {
      start: pending.occurredStart,
      end: pending.occurredEnd,
      precision: pending.precision,
      tz: pending.tz,
    };

    const payload = JSON.parse(pending.payloadJson) as Record<string, unknown>;
    const actionId = forceNewRepeat ? newDiaryActionId() : pending.actionId;

    const res = gunaStore.saveMeal({
      instance: dbId,
      actionId,
      payload,
      occurred: occ,
      backfilled: Boolean(pending.backfilled),
    });

    if (!res.ok) {
      setError(`Not saved: ${res.message}`);
      return;
    }

    pendingDiaryActionStore.clear(pending.actionKey, pending.actionId);
    setPendingRecoveries(pendingDiaryActionStore.loadRecapPending());
    setSavedCount((c) => c + 1);
    bumpRevision();

    if (res.value.retracted) {
      setStatusMessage('That earlier meal was already removed. Review before recording it again.');
    } else if (res.value.replayed) {
      setStatusMessage('Recovered earlier meal — no duplicate was created.');
    } else {
      setStatusMessage(forceNewRepeat ? 'Saved as a new meal repeat.' : 'Recovered meal saved.');
    }
  };

  const handleDismissPending = (pending: PendingDiaryAction) => {
    pendingDiaryActionStore.clear(pending.actionKey, pending.actionId);
    setPendingRecoveries(pendingDiaryActionStore.loadRecapPending());
  };

  const handleSaveAll = () => {
    if (!canSave) return;
    setSaving(true);
    setError(null);
    setStatusMessage(null);
    const dbId = gunaStore.getDbInstanceId();
    const nowIso = new Date().toISOString();
    let localSaved = 0;

    for (const row of filledRows) {
      const occ = rowOccurred(row, date);
      if (!occ || !row.portion) continue;
      const items = parseFoodItems(row.items, row.keepAsOne);
      const backfilled = isOccurredBackfilled(occ, settings.rolloverHour, nowIso);
      const payload = { items, portion: row.portion };
      const payloadJson = JSON.stringify(payload);
      const actionKey = `recap:${row.actionId}`;

      const existing = pendingDiaryActionStore.load(actionKey);
      if (existing && existing.instance !== dbId) {
        setSaving(false);
        setError(
          `${localSaved > 0 ? `Saved ${localSaved} earlier meal(s). ` : ''}Database changed since you started saving. Review remaining meals before retrying.`,
        );
        return;
      }

      const pending: PendingDiaryAction =
        existing &&
        existing.instance === dbId &&
        existing.payloadJson === payloadJson &&
        existing.occurredStart === occ.start &&
        existing.occurredEnd === occ.end &&
        existing.precision === occ.precision &&
        existing.tz === occ.tz
          ? existing
          : {
              actionKey,
              instance: dbId,
              actionId: row.actionId,
              intent: 'ate',
              occurredStart: occ.start,
              occurredEnd: occ.end,
              precision: occ.precision,
              tz: occ.tz,
              payloadJson,
              backfilled,
              createdAt: nowIso,
              recapMeta: {
                date,
                itemsText: row.items,
                keepAsOne: row.keepAsOne,
                part: row.part,
                time: row.time,
                portion: row.portion,
              },
            };

      if (!pendingDiaryActionStore.save(pending)) {
        setSaving(false);
        setError(
          `${localSaved > 0 ? `Saved ${localSaved} earlier meal(s). ` : ''}Could not persist pending meal safely. Nothing more was sent.`,
        );
        return;
      }

      const res = gunaStore.saveMeal({
        instance: pending.instance,
        actionId: pending.actionId,
        payload,
        occurred: occ,
        backfilled,
      });

      if (!res.ok) {
        setSaving(false);
        setPendingRecoveries(pendingDiaryActionStore.loadRecapPending());
        setError(
          `${localSaved > 0 ? `Saved ${localSaved} earlier meal(s). ` : ''}Not saved: ${res.message}`,
        );
        return;
      }

      pendingDiaryActionStore.clear(actionKey, pending.actionId);
      localSaved += 1;
      setSavedCount((c) => c + 1);
      setRows((prev) => prev.filter((r) => r.rowKey !== row.rowKey));

      if (res.value.retracted) {
        setSaving(false);
        setPendingRecoveries(pendingDiaryActionStore.loadRecapPending());
        bumpRevision();
        setError(
          `${localSaved > 0 ? `Saved ${localSaved} earlier meal(s). ` : ''}One earlier meal was already removed. Review before saving again.`,
        );
        return;
      }
    }

    setPendingRecoveries(pendingDiaryActionStore.loadRecapPending());
    setSaving(false);
    bumpRevision();
    back();
  };

  return (
    <div className="space-y-6">
      <PageHeader
        title="Recap meals"
        subtitle="Record multiple past meals for one day. Each row keeps its own recovery ID independent of display position."
        onBack={back}
      />

      {/* Automatic recovery banner for interrupted Recap actions (no retyping required!) */}
      {pendingRecoveries.length > 0 && (
        <NoticeBox tone="warn" title="Unfinished meal saves recovered">
          <p className="mb-3">
            These meals were saved locally before completion. Resuming uses the original time and action ID so an already-committed meal will not be duplicated.
          </p>
          <div className="space-y-3">
            {pendingRecoveries.map((p) => {
              const stale = p.instance !== currentDbId;
              const meta = p.recapMeta;
              const timingLabel = meta?.time
                ? `around ${meta.time}`
                : meta?.part
                  ? DAY_PART_BOUNDS[meta.part].label
                  : 'saved time';
              return (
                <div
                  key={p.actionId}
                  className="rounded-xl border border-[var(--outline-variant)] bg-[var(--surface-elevated)] p-3.5 text-[var(--fg)]"
                >
                  <div className="text-sm font-semibold">
                    {meta?.itemsText || 'Meal'} · {meta?.portion ? humanise(meta.portion) : 'Portion unset'}
                  </div>
                  <div className="text-xs text-[var(--muted)] mt-0.5 tabular-nums">
                    {meta?.date} · {timingLabel}
                    {stale ? ' · Database changed since this save began' : ''}
                  </div>
                  <div className="mt-3 flex flex-wrap gap-2">
                    {!stale ? (
                      <Button onClick={() => handleResumePending(p, false)}>
                        Resume saved attempt
                      </Button>
                    ) : (
                      <Button onClick={() => handleResumePending(p, true)}>
                        Save as new meal
                      </Button>
                    )}
                    {!stale && (
                      <Button
                        variant="secondary"
                        onClick={() => handleResumePending(p, true)}
                      >
                        Save as new repeat
                      </Button>
                    )}
                    <Button variant="ghost" onClick={() => handleDismissPending(p)}>
                      Dismiss
                    </Button>
                  </div>
                </div>
              );
            })}
          </div>
        </NoticeBox>
      )}

      {statusMessage && (
        <NoticeBox tone="neutral">{statusMessage}</NoticeBox>
      )}

      <div className="flex flex-wrap items-center justify-between gap-3">
        <label className="inline-flex items-center gap-2 rounded-xl border border-[var(--outline-variant)] bg-[var(--surface-card)] px-3.5 py-2 min-h-[44px] text-sm">
          <span className="text-[var(--muted)]">Day</span>
          <input
            type="date"
            value={date}
            onChange={(e) => setDate(e.target.value)}
            className="bg-transparent text-[var(--fg)] font-medium tabular-nums focus:outline-none"
          />
        </label>
        <button
          type="button"
          onClick={() => open({ name: 'calendar', initialDate: date })}
          className="text-sm font-medium text-[var(--primary)] hover:underline cursor-pointer"
        >
          View day on Calendar
        </button>
      </div>

      <div className="space-y-4">
        {rows.map((row, idx) => {
          const ambiguous = hasAmbiguousFoodSeparator(row.items);
          const parsed = parseFoodItems(row.items, row.keepAsOne);
          const isDup = rowDuplicates.has(row.rowKey);
          const isFuture = futureRows.has(row.rowKey);

          return (
            <Card key={row.rowKey} className="space-y-4">
              <div className="flex items-center justify-between gap-2">
                <h2 className="text-sm font-semibold text-[var(--fg)]">Meal {idx + 1}</h2>
                <button
                  type="button"
                  onClick={() => removeRow(row.rowKey)}
                  className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg px-2.5 text-xs font-medium text-[var(--muted)] hover:bg-[var(--surface-variant)] hover:text-[var(--error)] transition-colors cursor-pointer"
                >
                  <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Remove</span>
                </button>
              </div>

              <div>
                <label className="block text-xs font-medium text-[var(--muted)] mb-1.5">
                  Items, separated by commas or new lines
                </label>
                <textarea
                  rows={2}
                  value={row.items}
                  onChange={(e) => updateRow(row.rowKey, { items: e.target.value })}
                  placeholder="Dal, rice, pickle"
                  className="w-full rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 py-2.5 text-sm text-[var(--fg)] placeholder:text-[var(--muted)]"
                />
                {ambiguous && parsed.length > 0 && (
                  <div className="mt-2 flex flex-wrap items-center justify-between gap-2 rounded-lg bg-[var(--surface-variant)] px-3 py-2 text-xs text-[var(--muted)]">
                    <span>
                      {parsed.length > 1
                        ? `Will save ${parsed.length} items: ${parsed.join(' · ')}`
                        : `Will save 1 item: ${parsed[0]}`}
                    </span>
                    <button
                      type="button"
                      onClick={() => updateRow(row.rowKey, { keepAsOne: !row.keepAsOne })}
                      className="font-medium text-[var(--primary)] hover:underline cursor-pointer"
                    >
                      {row.keepAsOne ? 'Split items' : 'Keep as one'}
                    </button>
                  </div>
                )}
              </div>

              <div className="space-y-2">
                <div className="text-xs font-medium text-[var(--muted)]">When (part of day or rough time)</div>
                <div className="flex flex-wrap items-center gap-2">
                  {DAY_PARTS.map((part: DayPart) => (
                    <FilterButton
                      key={part}
                      active={row.part === part && row.time === null}
                      onClick={() => updateRow(row.rowKey, { part, time: null })}
                    >
                      {DAY_PART_BOUNDS[part].label}
                    </FilterButton>
                  ))}
                  <label className="inline-flex items-center gap-1.5 min-h-[40px] rounded-lg border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm text-[var(--fg)]">
                    <span className="text-xs text-[var(--muted)]">Around</span>
                    <input
                      type="time"
                      value={row.time ?? ''}
                      onChange={(e) =>
                        updateRow(row.rowKey, {
                          time: e.target.value || null,
                          part: e.target.value ? null : row.part,
                        })
                      }
                      className="bg-transparent text-sm tabular-nums focus:outline-none"
                    />
                  </label>
                </div>
              </div>

              <div className="space-y-2">
                <div className="text-xs font-medium text-[var(--muted)]">Portion</div>
                <div className="flex flex-wrap gap-2">
                  {FOOD_PORTIONS.map((portion) => (
                    <FilterButton
                      key={portion}
                      active={row.portion === portion}
                      onClick={() => updateRow(row.rowKey, { portion })}
                    >
                      {humanise(portion)}
                    </FilterButton>
                  ))}
                </div>
              </div>

              {isDup && (
                <p className="text-xs text-[var(--secondary)] font-medium">
                  Possible duplicate: a meal with these items is already recorded on this day.
                </p>
              )}
              {isFuture && (
                <p className="text-xs text-[var(--error)] font-medium">
                  That time is in the future.
                </p>
              )}
            </Card>
          );
        })}
      </div>

      {error && <NoticeBox tone="error">{error}</NoticeBox>}

      <div className="flex flex-wrap items-center justify-between gap-3 pt-2 border-t border-[var(--outline-variant)]">
        <Button
          variant="secondary"
          onClick={() => setRows((prev) => [...prev, makeEmptyRow()])}
        >
          <Plus className="h-4 w-4" aria-hidden="true" />
          <span>Add another</span>
        </Button>
        <Button onClick={handleSaveAll} disabled={!canSave}>
          {saving ? 'Saving…' : 'Save all'}
        </Button>
      </div>
    </div>
  );
}
