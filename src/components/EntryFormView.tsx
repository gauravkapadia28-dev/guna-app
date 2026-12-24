import React, { useMemo, useState } from 'react';
import { ArrowDown, ArrowUp, Copy, Plus, RotateCcw, Trash2 } from 'lucide-react';
import { Button, Card, FilterButton, NoticeBox, PageHeader } from './Ui';
import {
  ENTRY_KINDS,
  FOOD_LEVEL_FIELDS,
  PUNGENCY_ABSOLUTE_OPTIONS,
  PUNGENCY_COMPARISON_OPTIONS,
  ensureItemKeys,
  getFoodVariations,
  getKindSpec,
  hasAmbiguousFoodSeparator,
  humanise,
  nextItemKey,
  parseFoodItems,
} from '../lib/catalogue';
import { gunaStore, newDiaryActionId } from '../lib/store';
import {
  DAY_PARTS,
  DAY_PART_BOUNDS,
  addDaysIso,
  buildOccurredAround,
  buildOccurredDaySpan,
  buildOccurredExact,
  buildOccurredForPart,
  buildOccurredFromNow,
  buildOccurredInterval,
  describeOccurred,
  formatDuration,
  isOccurredBackfilled,
  localTimeZone,
  toLocalDateIso,
  toLocalTimeHHMM,
  todayLogicalDate,
} from '../lib/time';
import { useGuna } from '../lib/useGuna';
import type {
  DayPart,
  EntryPayload,
  FieldSpec,
  FoodLevel,
  FoodVariationObservation,
  Occurred,
  WakeBout,
} from '../types/guna';

type WhenMode = 'unchanged' | 'now' | 'exact' | 'around' | 'part' | 'interval' | 'day_span';

export function EntryFormView({
  kind: initialKind,
  entryId,
  datePreset,
  mealRef,
  exposureRef,
  presetItems,
  presetPortion,
}: {
  kind: string;
  entryId?: string;
  datePreset?: string;
  mealRef?: string;
  exposureRef?: string;
  presetItems?: string[];
  presetPortion?: string;
}) {
  const { back, replace, settings, updateSettings, bumpRevision } = useGuna();

  const existing = useMemo(
    () => (entryId ? gunaStore.getLatestEntry(entryId) : null),
    [entryId],
  );
  const boundInstance = useMemo(() => gunaStore.getDbInstanceId(), []);
  const expectedVersion = existing?.version ?? null;
  const isEditing = Boolean(existing);

  const [kindId, setKindId] = useState(existing?.kind ?? initialKind);
  const spec = getKindSpec(kindId);

  const [payload, setPayload] = useState<EntryPayload>(() => {
    if (existing) return structuredClone(existing.payload);
    const p: EntryPayload = {};
    if (mealRef) p.meal = mealRef;
    if (exposureRef) p.exposure = exposureRef;
    if (presetItems?.length) {
      p.items = [...presetItems];
      p.item_keys = presetItems.map((_, i) => `K${i + 1}`);
    }
    if (presetPortion) p.portion = presetPortion;
    return p;
  });

  // Food editor helpers
  const [foodText, setFoodText] = useState('');
  const [keepAsOne, setKeepAsOne] = useState(false);
  const [removedBackup, setRemovedBackup] = useState<{
    index: number;
    name: string;
    key?: string;
    obs?: FoodVariationObservation;
  } | null>(null);

  // When control
  const today = datePreset ?? todayLogicalDate(settings.rolloverHour);
  const [whenMode, setWhenMode] = useState<WhenMode>(() => {
    if (isEditing) return 'unchanged';
    if (spec?.interval) return 'interval';
    if (datePreset) return 'part';
    return 'now';
  });
  const [whenDate, setWhenDate] = useState(today);
  const [whenTime, setWhenTime] = useState(() => toLocalTimeHHMM(new Date()));
  const [whenPart, setWhenPart] = useState<DayPart>('midday');
  const [intervalFrom, setIntervalFrom] = useState('23:00');
  const [intervalTo, setIntervalTo] = useState('07:00');
  const [intervalApprox, setIntervalApprox] = useState(false);
  const [spanEndDate, setSpanEndDate] = useState(today);

  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const recentItems = useMemo(
    () => (kindId === 'food' ? gunaStore.getRecentFoodItems(8) : []),
    [kindId],
  );
  const recentMeals = useMemo(
    () => (kindId === 'food' && !isEditing ? gunaStore.getRecentCompleteMeals(4) : []),
    [kindId, isEditing],
  );
  const refChoices = useMemo(() => {
    const entries = gunaStore.getCurrentEntries({ includeDrafts: false, includePassive: false });
    return (allowedKinds: string[]) => entries.filter((e) => allowedKinds.includes(e.kind));
  }, []);

  if (!spec) {
    return (
      <div className="space-y-4">
        <PageHeader title="Unknown entry type" onBack={back} />
        <NoticeBox tone="error">Could not find form metadata for “{kindId}”.</NoticeBox>
      </div>
    );
  }

  const updateField = (name: string, value: unknown) => {
    setError(null);
    setPayload((prev) => {
      const next = { ...prev };
      if (value === undefined || value === null || value === '' || (Array.isArray(value) && value.length === 0)) {
        delete next[name];
      } else {
        next[name] = value;
      }
      return next;
    });
  };

  // -- Food serving helpers (key-bound for duplicate servings!) --

  const addParsedFoodText = () => {
    const parsed = parseFoodItems(foodText, keepAsOne);
    if (!parsed.length) return;
    setPayload((prev) => {
      const { items, keys } = ensureItemKeys(prev);
      const nextItems = [...items];
      const nextKeys = [...keys];
      for (const name of parsed) {
        nextItems.push(name);
        nextKeys.push(nextItemKey(nextKeys));
      }
      return { ...prev, items: nextItems, item_keys: nextKeys };
    });
    setFoodText('');
    setKeepAsOne(false);
    setRemovedBackup(null);
  };

  const moveFoodServing = (from: number, to: number) => {
    setPayload((prev) => {
      const { items, keys } = ensureItemKeys(prev);
      if (to < 0 || to >= items.length) return prev;
      const nextItems = [...items];
      const nextKeys = [...keys];
      const [mi] = nextItems.splice(from, 1);
      const [mk] = nextKeys.splice(from, 1);
      nextItems.splice(to, 0, mi);
      nextKeys.splice(to, 0, mk);
      return { ...prev, items: nextItems, item_keys: nextKeys };
    });
  };

  const duplicateFoodServing = (index: number) => {
    setPayload((prev) => {
      const { items, keys } = ensureItemKeys(prev);
      const nextItems = [...items];
      const nextKeys = [...keys];
      nextItems.splice(index + 1, 0, items[index]);
      nextKeys.splice(index + 1, 0, nextItemKey(nextKeys));
      return { ...prev, items: nextItems, item_keys: nextKeys };
    });
  };

  const removeFoodServing = (index: number) => {
    setPayload((prev) => {
      const { items, keys } = ensureItemKeys(prev);
      const removedName = items[index];
      const removedKey = keys[index];
      const obsList = getFoodVariations(prev);
      const removedObs = obsList.find((o) => o.scope === 'item' && o.item_key === removedKey);
      setRemovedBackup({ index, name: removedName, key: removedKey, obs: removedObs });

      const nextItems = items.filter((_, i) => i !== index);
      const nextKeys = keys.filter((_, i) => i !== index);
      const nextObs = obsList.filter((o) => o.scope !== 'item' || o.item_key !== removedKey);
      const next: EntryPayload = { ...prev };
      if (nextItems.length === 0) {
        delete next.items;
        delete next.item_keys;
        delete next.variations;
      } else {
        next.items = nextItems;
        next.item_keys = nextKeys;
        if (nextObs.length > 0) next.variations = { version: 1, observations: nextObs };
        else delete next.variations;
      }
      return next;
    });
  };

  const undoRemoveFoodServing = () => {
    if (!removedBackup) return;
    setPayload((prev) => {
      const { items, keys } = ensureItemKeys(prev);
      const at = Math.min(Math.max(0, removedBackup.index), items.length);
      const nextItems = [...items];
      const nextKeys = [...keys];
      const restoredKey =
        removedBackup.key && !nextKeys.includes(removedBackup.key)
          ? removedBackup.key
          : nextItemKey(nextKeys);
      nextItems.splice(at, 0, removedBackup.name);
      nextKeys.splice(at, 0, restoredKey);
      const obsList = getFoodVariations(prev);
      const nextObs = removedBackup.obs
        ? [...obsList, { ...removedBackup.obs, item_key: restoredKey }]
        : obsList;
      const next: EntryPayload = { ...prev, items: nextItems, item_keys: nextKeys };
      if (nextObs.length > 0) next.variations = { version: 1, observations: nextObs };
      return next;
    });
    setRemovedBackup(null);
  };

  const setServingVariation = (
    itemKey: string | null,
    choice: { comparison?: 'less' | 'usual' | 'more'; absolute?: 'spicy' } | null,
  ) => {
    setPayload((prev) => {
      const { items, keys } = ensureItemKeys(prev);
      const existingObs = getFoodVariations(prev).filter((o) =>
        itemKey === null ? o.scope !== 'meal' : !(o.scope === 'item' && o.item_key === itemKey),
      );
      const nextObs = choice
        ? [
            ...existingObs,
            {
              ...(itemKey ? { item_key: itemKey } : {}),
              dimension: 'pungency' as const,
              ...(choice.comparison ? { comparison: choice.comparison } : {}),
              ...(choice.absolute ? { absolute: choice.absolute } : {}),
              scope: itemKey ? ('item' as const) : ('meal' as const),
            },
          ]
        : existingObs;

      const next: EntryPayload = { ...prev, items, item_keys: keys };
      if (nextObs.length > 0) next.variations = { version: 1, observations: nextObs };
      else delete next.variations;
      return next;
    });
  };

  const buildOccurred = (): Occurred | null => {
    if (whenMode === 'unchanged' && existing) return existing.occurred;
    if (whenMode === 'now') return buildOccurredFromNow();
    if (whenMode === 'exact') return buildOccurredExact(whenDate, whenTime);
    if (whenMode === 'around') return buildOccurredAround(whenDate, whenTime);
    if (whenMode === 'part') return buildOccurredForPart(whenDate, whenPart);
    if (whenMode === 'interval') return buildOccurredInterval(whenDate, intervalFrom, intervalTo, intervalApprox);
    if (whenMode === 'day_span') return buildOccurredDaySpan(whenDate, spanEndDate);
    return buildOccurredFromNow();
  };

  const handleSave = (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);

    // Commit pending typed food text once on Save (M4!)
    let finalPayload: EntryPayload = { ...payload };
    if (kindId === 'food' && foodText.trim()) {
      const parsed = parseFoodItems(foodText, keepAsOne);
      const { items, keys } = ensureItemKeys(finalPayload);
      const nextItems = [...items];
      const nextKeys = [...keys];
      for (const name of parsed) {
        nextItems.push(name);
        nextKeys.push(nextItemKey(nextKeys));
      }
      finalPayload = { ...finalPayload, items: nextItems, item_keys: nextKeys };
    }

    const occ = buildOccurred();
    if (!occ) {
      setError('Enter valid start and end times. Approximate intervals must exceed 30 minutes.');
      return;
    }

    setSaving(true);
    if (isEditing && existing && expectedVersion !== null) {
      const res = gunaStore.editEntry({
        entryId: existing.entry_id,
        expectedVersion,
        instance: boundInstance,
        payload: finalPayload,
        occurred: whenMode === 'unchanged' ? undefined : occ,
        actionId: newDiaryActionId(),
      });
      setSaving(false);
      if (!res.ok) {
        setError(res.message);
        return;
      }
      bumpRevision();
      back();
      return;
    }

    if (kindId === 'food') {
      const res = gunaStore.saveMeal({
        instance: boundInstance,
        actionId: newDiaryActionId(),
        payload: finalPayload,
        occurred: occ,
        backfilled: isOccurredBackfilled(occ, settings.rolloverHour),
      });
      setSaving(false);
      if (!res.ok) {
        setError(res.message);
        return;
      }
      bumpRevision();
      replace({ name: 'detail', entryId: res.value.entryId });
      return;
    }

    const res = gunaStore.recordEntry({
      kind: kindId,
      instance: boundInstance,
      payload: finalPayload,
      occurred: occ,
      backfilled: isOccurredBackfilled(occ, settings.rolloverHour),
    });
    setSaving(false);
    if (!res.ok) {
      setError(res.message);
      return;
    }
    bumpRevision();
    replace({ name: 'detail', entryId: res.value.entry_id });
  };

  // Visible fields for food based on selected FoodLevel (never hides answered fields!)
  const visibleFields: FieldSpec[] = useMemo(() => {
    if (kindId !== 'food') return spec.fields;
    const levels: FoodLevel[] = ['minimal', 'standard', 'full'];
    const idx = levels.indexOf(settings.foodLevel);
    const allowed = new Set(levels.slice(0, idx + 1).flatMap((l) => FOOD_LEVEL_FIELDS[l]));
    return spec.fields.filter(
      (f) =>
        f.name !== 'items' &&
        f.name !== 'item_keys' &&
        f.name !== 'variations' &&
        (allowed.has(f.name) || payload[f.name] !== undefined),
    );
  }, [kindId, spec.fields, settings.foodLevel, payload]);

  // Sleep elapsed/awake preview
  const sleepPreview = useMemo(() => {
    if (kindId !== 'sleep') return null;
    const occ = whenMode === 'unchanged' && existing ? existing.occurred : buildOccurredInterval(whenDate, intervalFrom, intervalTo, intervalApprox);
    if (!occ || occ.precision !== 'exact') return null;
    const totalMs = Date.parse(occ.end) - Date.parse(occ.start);
    if (totalMs <= 0) return null;
    const bouts = Array.isArray(payload.wake_bouts) ? (payload.wake_bouts as WakeBout[]) : [];
    const awakeMs = bouts.reduce((sum, b) => sum + Math.max(0, Date.parse(b.end) - Date.parse(b.start)), 0);
    return {
      elapsed: formatDuration(totalMs),
      awake: awakeMs > 0 ? formatDuration(awakeMs) : '0m',
      estimatedSleep: formatDuration(Math.max(0, totalMs - awakeMs)),
    };
  }, [kindId, whenMode, existing, whenDate, intervalFrom, intervalTo, intervalApprox, payload.wake_bouts]);

  return (
    <form onSubmit={handleSave} className="space-y-6">
      <PageHeader
        title={isEditing ? `Edit ${spec.label}` : `Record ${spec.label}`}
        subtitle={
          isEditing && existing
            ? `Editing appends version v${existing.version + 1}. Previous versions stay in history.`
            : 'Leave optional fields blank to keep them unknown.'
        }
        onBack={back}
      />

      {!isEditing && (
        <Card>
          <label className="block text-xs font-medium text-[var(--muted)] mb-1.5">
            Entry type
          </label>
          <select
            value={kindId}
            onChange={(e) => {
              setKindId(e.target.value);
              setPayload({});
              setError(null);
            }}
            className="w-full min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm text-[var(--fg)]"
          >
            {ENTRY_KINDS.map((k) => (
              <option key={k.id} value={k.id}>
                {k.label}
              </option>
            ))}
          </select>
        </Card>
      )}

      {/* When section */}
      <Card className="space-y-4">
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <h2 className="text-base font-semibold text-[var(--fg)]">When</h2>
          {isEditing && existing && whenMode === 'unchanged' && (
            <span className="text-xs text-[var(--muted)]">
              {describeOccurred(existing.occurred, existing.kind)}
            </span>
          )}
        </div>
        <div className="flex flex-wrap gap-2">
          {isEditing && (
            <FilterButton active={whenMode === 'unchanged'} onClick={() => setWhenMode('unchanged')}>
              Keep time
            </FilterButton>
          )}
          <FilterButton active={whenMode === 'now'} onClick={() => setWhenMode('now')}>
            Now
          </FilterButton>
          <FilterButton active={whenMode === 'exact'} onClick={() => setWhenMode('exact')}>
            Exact time
          </FilterButton>
          <FilterButton active={whenMode === 'around'} onClick={() => setWhenMode('around')}>
            Around (±15m)
          </FilterButton>
          <FilterButton active={whenMode === 'part'} onClick={() => setWhenMode('part')}>
            Part of day
          </FilterButton>
          {(spec.interval || kindId === 'sleep') && (
            <FilterButton active={whenMode === 'interval'} onClick={() => setWhenMode('interval')}>
              From–to
            </FilterButton>
          )}
          {spec.span_modes && spec.span_modes.length > 0 && (
            <FilterButton active={whenMode === 'day_span'} onClick={() => setWhenMode('day_span')}>
              Day span
            </FilterButton>
          )}
        </div>

        {(whenMode === 'exact' || whenMode === 'around') && (
          <div className="flex flex-wrap gap-3">
            <input
              type="date"
              value={whenDate}
              onChange={(e) => setWhenDate(e.target.value)}
              className="min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm tabular-nums"
            />
            <input
              type="time"
              value={whenTime}
              onChange={(e) => setWhenTime(e.target.value)}
              className="min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm tabular-nums"
            />
          </div>
        )}

        {whenMode === 'part' && (
          <div className="space-y-3">
            <input
              type="date"
              value={whenDate}
              onChange={(e) => setWhenDate(e.target.value)}
              className="min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm tabular-nums"
            />
            <div className="flex flex-wrap gap-2">
              {DAY_PARTS.map((p) => (
                <FilterButton key={p} active={whenPart === p} onClick={() => setWhenPart(p)}>
                  {DAY_PART_BOUNDS[p].label}
                </FilterButton>
              ))}
            </div>
          </div>
        )}

        {whenMode === 'interval' && (
          <div className="space-y-3">
            <div className="flex flex-wrap items-center gap-3">
              <label className="text-xs text-[var(--muted)]">
                End day
                <input
                  type="date"
                  value={whenDate}
                  onChange={(e) => setWhenDate(e.target.value)}
                  className="ml-2 min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm text-[var(--fg)] tabular-nums"
                />
              </label>
              <label className="text-xs text-[var(--muted)]">
                From
                <input
                  type="time"
                  value={intervalFrom}
                  onChange={(e) => setIntervalFrom(e.target.value)}
                  className="ml-2 min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm text-[var(--fg)] tabular-nums"
                />
              </label>
              <label className="text-xs text-[var(--muted)]">
                To
                <input
                  type="time"
                  value={intervalTo}
                  onChange={(e) => setIntervalTo(e.target.value)}
                  className="ml-2 min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm text-[var(--fg)] tabular-nums"
                />
              </label>
            </div>
            <label className="inline-flex items-center gap-2 text-sm text-[var(--muted)] cursor-pointer">
              <input
                type="checkbox"
                checked={intervalApprox}
                onChange={(e) => setIntervalApprox(e.target.checked)}
                className="h-4 w-4 accent-[var(--primary)]"
              />
              <span>Approximate times (excluded from exact duration stats)</span>
            </label>
          </div>
        )}

        {whenMode === 'day_span' && (
          <div className="flex flex-wrap gap-3">
            <label className="text-xs text-[var(--muted)]">
              From
              <input
                type="date"
                value={whenDate}
                onChange={(e) => setWhenDate(e.target.value)}
                className="ml-2 min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm text-[var(--fg)] tabular-nums"
              />
            </label>
            <label className="text-xs text-[var(--muted)]">
              To
              <input
                type="date"
                value={spanEndDate}
                onChange={(e) => setSpanEndDate(e.target.value)}
                className="ml-2 min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm text-[var(--fg)] tabular-nums"
              />
            </label>
          </div>
        )}

        {sleepPreview && (
          <div className="pt-2 border-t border-[var(--outline-variant)] text-xs text-[var(--muted)] flex flex-wrap gap-x-4 gap-y-1 tabular-nums">
            <span>Elapsed: {sleepPreview.elapsed}</span>
            <span>Awake bouts: {sleepPreview.awake}</span>
            <span className="text-[var(--fg)] font-medium">Estimated sleep: {sleepPreview.estimatedSleep}</span>
          </div>
        )}
      </Card>

      {/* Rich sparse food editor */}
      {kindId === 'food' && (
        <Card className="space-y-5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 className="text-base font-semibold text-[var(--fg)]">Servings & spice</h2>
              <p className="text-xs text-[var(--muted)] mt-0.5">
                Portion is optional for manual meals. Duplicate dish names keep independent keys.
              </p>
            </div>
            <div className="flex gap-1 bg-[var(--surface-variant)] p-1 rounded-lg">
              {(['minimal', 'standard', 'full'] as FoodLevel[]).map((lvl) => (
                <button
                  key={lvl}
                  type="button"
                  onClick={() => updateSettings({ foodLevel: lvl })}
                  className={`px-2.5 py-1 text-xs font-medium rounded-md transition-colors cursor-pointer ${
                    settings.foodLevel === lvl
                      ? 'bg-[var(--surface-elevated)] text-[var(--fg)] shadow-xs'
                      : 'text-[var(--muted)] hover:text-[var(--fg)]'
                  }`}
                >
                  {humanise(lvl)}
                </button>
              ))}
            </div>
          </div>

          {recentMeals.length > 0 && (
            <div className="space-y-1.5">
              <div className="text-xs font-medium text-[var(--muted)]">Repeat recent meal (items + portion only)</div>
              <div className="flex flex-wrap gap-2">
                {recentMeals.map((m, idx) => (
                  <button
                    key={idx}
                    type="button"
                    onClick={() => {
                      setPayload({
                        items: [...m.items],
                        item_keys: m.items.map((_, i) => `K${i + 1}`),
                        portion: m.portion,
                      });
                    }}
                    className="min-h-[38px] rounded-lg border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-xs font-medium text-[var(--fg)] hover:bg-[var(--surface-variant)] cursor-pointer"
                  >
                    {m.items.join(', ')} · {humanise(m.portion)}
                  </button>
                ))}
              </div>
            </div>
          )}

          <div>
            <label className="block text-xs font-medium text-[var(--muted)] mb-1.5">
              Add dish or serving
            </label>
            <div className="flex gap-2">
              <input
                type="text"
                value={foodText}
                onChange={(e) => setFoodText(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') {
                    e.preventDefault();
                    addParsedFoodText();
                  }
                }}
                placeholder="e.g. Dal, rice, pickle"
                className="flex-1 min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 text-sm text-[var(--fg)]"
              />
              <Button variant="secondary" onClick={addParsedFoodText}>
                <Plus className="h-4 w-4" aria-hidden="true" />
                <span>Add</span>
              </Button>
            </div>

            {hasAmbiguousFoodSeparator(foodText) && (
              <div className="mt-2 flex flex-wrap items-center justify-between gap-2 rounded-lg bg-[var(--surface-variant)] px-3 py-2 text-xs text-[var(--muted)]">
                <span>
                  Preview: {parseFoodItems(foodText, keepAsOne).join(' · ')}
                </span>
                <button
                  type="button"
                  onClick={() => setKeepAsOne((v) => !v)}
                  className="font-medium text-[var(--primary)] hover:underline cursor-pointer"
                >
                  {keepAsOne ? 'Split items' : 'Keep as one'}
                </button>
              </div>
            )}

            {recentItems.length > 0 && (
              <div className="mt-2 flex flex-wrap gap-1.5">
                {recentItems.map((item) => (
                  <button
                    key={item}
                    type="button"
                    onClick={() => {
                      setPayload((prev) => {
                        const { items, keys } = ensureItemKeys(prev);
                        return {
                          ...prev,
                          items: [...items, item],
                          item_keys: [...keys, nextItemKey(keys)],
                        };
                      });
                    }}
                    className="rounded-lg bg-[var(--surface-variant)] px-2.5 py-1 text-xs text-[var(--fg)] hover:bg-[var(--primary-container)] transition-colors cursor-pointer"
                  >
                    + {item}
                  </button>
                ))}
              </div>
            )}
          </div>

          {removedBackup && (
            <div className="flex items-center justify-between gap-2 rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 py-2.5 text-xs">
              <span>Removed “{removedBackup.name}”{removedBackup.obs ? ' and its spice note' : ''}.</span>
              <button
                type="button"
                onClick={undoRemoveFoodServing}
                className="inline-flex items-center gap-1 font-medium text-[var(--primary)] hover:underline cursor-pointer"
              >
                <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                <span>Undo</span>
              </button>
            </div>
          )}

          {(() => {
            const { items, keys } = ensureItemKeys(payload);
            const obsList = getFoodVariations(payload);
            if (items.length === 0) return null;
            return (
              <div className="space-y-2.5">
                {items.map((item, idx) => {
                  const key = keys[idx];
                  const obs = obsList.find((o) => o.scope === 'item' && o.item_key === key);
                  return (
                    <div
                      key={key}
                      className="rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] p-3 space-y-2.5"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <div className="min-w-0">
                          <span className="text-sm font-medium text-[var(--fg)]">{item}</span>
                          <span className="ml-2 text-xs text-[var(--muted)] tabular-nums">
                            Serving {idx + 1}
                          </span>
                        </div>
                        <div className="flex items-center gap-1 shrink-0">
                          <button
                            type="button"
                            onClick={() => moveFoodServing(idx, idx - 1)}
                            disabled={idx === 0}
                            aria-label="Move serving up"
                            className="h-9 w-9 flex items-center justify-center rounded-lg text-[var(--muted)] hover:bg-[var(--surface-variant)] disabled:opacity-30 cursor-pointer"
                          >
                            <ArrowUp className="h-4 w-4" aria-hidden="true" />
                          </button>
                          <button
                            type="button"
                            onClick={() => moveFoodServing(idx, idx + 1)}
                            disabled={idx === items.length - 1}
                            aria-label="Move serving down"
                            className="h-9 w-9 flex items-center justify-center rounded-lg text-[var(--muted)] hover:bg-[var(--surface-variant)] disabled:opacity-30 cursor-pointer"
                          >
                            <ArrowDown className="h-4 w-4" aria-hidden="true" />
                          </button>
                          <button
                            type="button"
                            onClick={() => duplicateFoodServing(idx)}
                            aria-label="Duplicate serving"
                            className="h-9 w-9 flex items-center justify-center rounded-lg text-[var(--muted)] hover:bg-[var(--surface-variant)] cursor-pointer"
                          >
                            <Copy className="h-4 w-4" aria-hidden="true" />
                          </button>
                          <button
                            type="button"
                            onClick={() => removeFoodServing(idx)}
                            aria-label="Remove serving"
                            className="h-9 w-9 flex items-center justify-center rounded-lg text-[var(--muted)] hover:text-[var(--error)] hover:bg-[var(--surface-variant)] cursor-pointer"
                          >
                            <Trash2 className="h-4 w-4" aria-hidden="true" />
                          </button>
                        </div>
                      </div>

                      <div className="flex flex-wrap gap-1.5">
                        {PUNGENCY_COMPARISON_OPTIONS.map((opt) => (
                          <FilterButton
                            key={opt.value}
                            active={obs?.comparison === opt.value}
                            onClick={() =>
                              setServingVariation(
                                key,
                                obs?.comparison === opt.value ? null : { comparison: opt.value },
                              )
                            }
                          >
                            {opt.label}
                          </FilterButton>
                        ))}
                        {PUNGENCY_ABSOLUTE_OPTIONS.map((opt) => (
                          <FilterButton
                            key={opt.value}
                            active={obs?.absolute === opt.value}
                            onClick={() =>
                              setServingVariation(
                                key,
                                obs?.absolute === opt.value ? null : { absolute: opt.value },
                              )
                            }
                          >
                            {opt.label}
                          </FilterButton>
                        ))}
                      </div>
                    </div>
                  );
                })}
              </div>
            );
          })()}
        </Card>
      )}

      {/* Dynamic fields from entry_kinds.json */}
      {visibleFields.length > 0 && (
        <Card className="space-y-5">
          {visibleFields.map((field) => (
            <DynamicField
              key={field.name}
              field={field}
              value={payload[field.name]}
              onChange={(v) => updateField(field.name, v)}
              refChoices={refChoices}
              whenDate={whenDate}
            />
          ))}
        </Card>
      )}

      {error && <NoticeBox tone="error">{error}</NoticeBox>}

      <div className="flex items-center justify-end gap-3 pt-2 border-t border-[var(--outline-variant)]">
        <Button variant="secondary" onClick={back}>
          Cancel
        </Button>
        <Button type="submit" disabled={saving}>
          {saving ? 'Saving…' : isEditing ? 'Save new version' : 'Save entry'}
        </Button>
      </div>
    </form>
  );
}

function DynamicField({
  field,
  value,
  onChange,
  refChoices,
  whenDate,
}: {
  field: FieldSpec;
  value: unknown;
  onChange: (v: unknown) => void;
  refChoices: (kinds: string[]) => ReturnType<typeof gunaStore.getCurrentEntries>;
  whenDate: string;
}) {
  const label = humanise(field.name);

  if (field.type === 'int' && field.min !== undefined && field.max !== undefined && field.max - field.min <= 10) {
    const nums: number[] = [];
    for (let i = field.min; i <= field.max; i++) nums.push(i);
    return (
      <div>
        <div className="flex items-baseline justify-between gap-2 mb-2">
          <span className="text-sm font-medium text-[var(--fg)]">
            {label}
            {field.required ? '' : ' (optional)'}
          </span>
          <span className="text-xs text-[var(--muted)] tabular-nums">
            {typeof value === 'number' ? String(value) : 'Unset'}
          </span>
        </div>
        <div className="flex flex-wrap gap-1.5">
          {nums.map((n) => (
            <FilterButton key={n} active={value === n} onClick={() => onChange(value === n ? null : n)}>
              <span className="tabular-nums">{n > 0 && (field.min ?? 0) < 0 ? `+${n}` : n}</span>
            </FilterButton>
          ))}
        </div>
        {field.help && <p className="mt-1.5 text-xs text-[var(--muted)]">{field.help}</p>}
      </div>
    );
  }

  if (field.type === 'int' || field.type === 'number') {
    return (
      <div>
        <label className="block text-sm font-medium text-[var(--fg)] mb-1.5">
          {label}
          {field.required ? '' : ' (optional)'}
        </label>
        <input
          type="number"
          step={field.type === 'int' ? 1 : 'any'}
          min={field.min}
          max={field.max}
          value={typeof value === 'number' ? value : ''}
          onChange={(e) => {
            const raw = e.target.value;
            onChange(raw === '' ? null : Number(raw));
          }}
          className="w-full sm:w-48 min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 text-sm tabular-nums"
        />
        {field.help && <p className="mt-1 text-xs text-[var(--muted)]">{field.help}</p>}
      </div>
    );
  }

  if (field.type === 'bool') {
    return (
      <div>
        <div className="text-sm font-medium text-[var(--fg)] mb-2">{label}</div>
        <div className="flex gap-2">
          <FilterButton active={value === true} onClick={() => onChange(value === true ? null : true)}>
            Yes
          </FilterButton>
          <FilterButton active={value === false} onClick={() => onChange(value === false ? null : false)}>
            No
          </FilterButton>
        </div>
        {field.help && <p className="mt-1 text-xs text-[var(--muted)]">{field.help}</p>}
      </div>
    );
  }

  if (field.type === 'enum' && field.values) {
    return (
      <div>
        <div className="text-sm font-medium text-[var(--fg)] mb-2">{label}</div>
        <div className="flex flex-wrap gap-1.5">
          {field.values.map((v) => (
            <FilterButton key={v} active={value === v} onClick={() => onChange(value === v ? null : v)}>
              {humanise(v)}
            </FilterButton>
          ))}
        </div>
        {field.help && <p className="mt-1 text-xs text-[var(--muted)]">{field.help}</p>}
      </div>
    );
  }

  if (field.type === 'enum_list' && field.values) {
    const selected = Array.isArray(value) ? (value as string[]) : [];
    return (
      <div>
        <div className="text-sm font-medium text-[var(--fg)] mb-2">{label}</div>
        <div className="flex flex-wrap gap-1.5">
          {field.values.map((v) => {
            const active = selected.includes(v);
            return (
              <FilterButton
                key={v}
                active={active}
                onClick={() => onChange(active ? selected.filter((x) => x !== v) : [...selected, v])}
              >
                {humanise(v)}
              </FilterButton>
            );
          })}
        </div>
        {field.help && <p className="mt-1 text-xs text-[var(--muted)]">{field.help}</p>}
      </div>
    );
  }

  if (field.type === 'string_list') {
    const raw = Array.isArray(value) ? (value as string[]).join(', ') : '';
    return (
      <div>
        <label className="block text-sm font-medium text-[var(--fg)] mb-1.5">{label}</label>
        <input
          type="text"
          value={raw}
          onChange={(e) => {
            const list = e.target.value
              .split(',')
              .map((s) => s.trim())
              .filter(Boolean);
            onChange(list.length ? list : null);
          }}
          placeholder="Comma-separated"
          className="w-full min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 text-sm"
        />
        {field.help && <p className="mt-1 text-xs text-[var(--muted)]">{field.help}</p>}
      </div>
    );
  }

  if (field.type === 'date') {
    return (
      <div>
        <label className="block text-sm font-medium text-[var(--fg)] mb-1.5">{label}</label>
        <input
          type="date"
          value={typeof value === 'string' ? value : ''}
          onChange={(e) => onChange(e.target.value || null)}
          className="min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 text-sm tabular-nums"
        />
      </div>
    );
  }

  if (field.type === 'entry_ref' && field.ref_kinds) {
    const options = refChoices(field.ref_kinds);
    return (
      <div>
        <label className="block text-sm font-medium text-[var(--fg)] mb-1.5">{label}</label>
        <select
          value={typeof value === 'string' ? value : ''}
          onChange={(e) => onChange(e.target.value || null)}
          className="w-full min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3 text-sm"
        >
          <option value="">Choose an entry…</option>
          {options.map((opt) => (
            <option key={opt.entry_id} value={opt.entry_id}>
              {describeOccurred(opt.occurred, opt.kind)} · {Array.isArray(opt.payload.items) ? (opt.payload.items as string[]).join(', ') : humanise(opt.kind)}
            </option>
          ))}
        </select>
      </div>
    );
  }

  if (field.type === 'interval_list') {
    const bouts = Array.isArray(value) ? (value as WakeBout[]) : [];
    const addBout = () => {
      const s = new Date(`${whenDate}T03:00:00`);
      const e = new Date(`${whenDate}T03:15:00`);
      onChange([...bouts, { start: s.toISOString(), end: e.toISOString() }]);
    };
    return (
      <div className="space-y-2.5">
        <div className="flex items-center justify-between">
          <span className="text-sm font-medium text-[var(--fg)]">{label}</span>
          <Button variant="secondary" onClick={addBout}>
            <Plus className="h-4 w-4" aria-hidden="true" />
            <span>Add wake bout</span>
          </Button>
        </div>
        {bouts.map((b, idx) => (
          <div key={idx} className="flex flex-wrap items-center gap-2 rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] p-2.5">
            <input
              type="time"
              value={toLocalTimeHHMM(new Date(b.start))}
              onChange={(e) => {
                const d = toLocalDateIso(new Date(b.start));
                const next = [...bouts];
                next[idx] = { ...b, start: new Date(`${d}T${e.target.value}:00`).toISOString() };
                onChange(next);
              }}
              className="min-h-[40px] rounded-lg border border-[var(--outline-variant)] bg-[var(--surface-elevated)] px-2.5 text-sm tabular-nums"
            />
            <span className="text-xs text-[var(--muted)]">to</span>
            <input
              type="time"
              value={toLocalTimeHHMM(new Date(b.end))}
              onChange={(e) => {
                const d = toLocalDateIso(new Date(b.end));
                const next = [...bouts];
                next[idx] = { ...b, end: new Date(`${d}T${e.target.value}:00`).toISOString() };
                onChange(next);
              }}
              className="min-h-[40px] rounded-lg border border-[var(--outline-variant)] bg-[var(--surface-elevated)] px-2.5 text-sm tabular-nums"
            />
            <button
              type="button"
              onClick={() => onChange(bouts.filter((_, i) => i !== idx))}
              className="ml-auto text-xs font-medium text-[var(--error)] hover:underline px-2 min-h-[40px] cursor-pointer"
            >
              Remove
            </button>
          </div>
        ))}
        {field.help && <p className="text-xs text-[var(--muted)]">{field.help}</p>}
      </div>
    );
  }

  return (
    <div>
      <label className="block text-sm font-medium text-[var(--fg)] mb-1.5">{label}</label>
      <textarea
        rows={field.name === 'text' ? 4 : 2}
        value={typeof value === 'string' ? value : ''}
        onChange={(e) => onChange(e.target.value || null)}
        className="w-full rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 py-2.5 text-sm text-[var(--fg)]"
      />
      {field.help && <p className="mt-1 text-xs text-[var(--muted)]">{field.help}</p>}
    </div>
  );
}
