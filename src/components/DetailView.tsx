import React, { useMemo, useState } from 'react';
import { Clock, Edit3, History, RotateCcw, Trash2 } from 'lucide-react';
import { Button, Card, NoticeBox, PageHeader } from './Ui';
import { getKindLabel, humanise, variationLines } from '../lib/catalogue';
import { gunaStore, newDiaryActionId, summarizeEntrySnippet } from '../lib/store';
import { describeOccurred, formatLoggedRelative } from '../lib/time';
import { useGuna } from '../lib/useGuna';
import type { WakeBout } from '../types/guna';

export function DetailView({ entryId }: { entryId: string }) {
  const { back, open, revision, bumpRevision } = useGuna();
  const [confirmRetract, setConfirmRetract] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [showHistory, setShowHistory] = useState(false);

  // Bind dbInstanceId when Detail opens so post-restore stale actions fail safely (Review C §1)
  const boundInstance = useMemo(() => gunaStore.getDbInstanceId(), [entryId]);
  const entry = useMemo(() => gunaStore.getLatestEntry(entryId), [entryId, revision]);
  const history = useMemo(() => gunaStore.getHistory(entryId), [entryId, revision]);
  const linked = useMemo(() => gunaStore.getLinkedObservations(entryId), [entryId, revision]);

  if (!entry) {
    return (
      <div className="space-y-4">
        <PageHeader title="Entry not found" onBack={back} />
        <NoticeBox tone="neutral">This entry may have been removed or belongs to a restored snapshot.</NoticeBox>
      </div>
    );
  }

  const varLines = entry.kind === 'food' ? variationLines(entry.payload) : [];
  const firstDish =
    entry.kind === 'food' && Array.isArray(entry.payload.items) && typeof entry.payload.items[0] === 'string'
      ? (entry.payload.items[0] as string)
      : undefined;

  const handleRetract = () => {
    setError(null);
    const res = gunaStore.retractEntry({
      entryId: entry.entry_id,
      expectedVersion: entry.version,
      instance: boundInstance,
      actionId: newDiaryActionId(),
    });
    if (!res.ok) {
      setError(res.message);
      setConfirmRetract(false);
      return;
    }
    setConfirmRetract(false);
    bumpRevision();
  };

  const handleRestore = (targetVersion: number) => {
    setError(null);
    const res = gunaStore.restoreVersion({
      entryId: entry.entry_id,
      targetVersion,
      expectedCurrentVersion: entry.version,
      instance: boundInstance,
    });
    if (!res.ok) {
      setError(res.message);
      return;
    }
    bumpRevision();
  };

  return (
    <div className="space-y-6">
      <PageHeader
        title={getKindLabel(entry.kind)}
        subtitle={`${describeOccurred(entry.occurred, entry.kind)} · Version v${entry.version}${!entry.confirmed ? ' · Draft' : ''}${entry.retracted ? ' · Retracted' : ''}`}
        onBack={back}
      />

      {error && <NoticeBox tone="error">{error}</NoticeBox>}

      {entry.retracted && (
        <NoticeBox tone="warn" title="Retracted entry">
          This entry no longer counts in baselines or active summaries. Earlier versions remain available in local history below.
        </NoticeBox>
      )}

      <Card className="space-y-4">
        <div className="space-y-2.5">
          {Object.entries(entry.payload).map(([key, val]) => {
            if (key === 'item_keys' || key === 'variations') return null;
            if (key === 'wake_bouts' && Array.isArray(val)) {
              const bouts = val as WakeBout[];
              return (
                <div key={key} className="flex flex-col sm:flex-row sm:items-baseline gap-1 sm:gap-4 text-sm">
                  <span className="w-36 shrink-0 text-[var(--muted)]">Wake bouts</span>
                  <span className="text-[var(--fg)] tabular-nums">
                    {bouts.length === 0 ? 'None reported' : `${bouts.length} period${bouts.length === 1 ? '' : 's'}`}
                  </span>
                </div>
              );
            }
            const formatted = Array.isArray(val)
              ? val.map((x) => (typeof x === 'string' ? x : String(x))).join(', ')
              : typeof val === 'boolean'
                ? val
                  ? 'Yes'
                  : 'No'
                : String(val);
            return (
              <div key={key} className="flex flex-col sm:flex-row sm:items-baseline gap-1 sm:gap-4 text-sm">
                <span className="w-36 shrink-0 text-[var(--muted)]">{humanise(key)}</span>
                <span className="text-[var(--fg)] break-words">{formatted}</span>
              </div>
            );
          })}
          {varLines.length > 0 && (
            <div className="flex flex-col sm:flex-row sm:items-baseline gap-1 sm:gap-4 text-sm">
              <span className="w-36 shrink-0 text-[var(--muted)]">Spice notes</span>
              <span className="text-[var(--fg)]">{varLines.join(' · ')}</span>
            </div>
          )}
          {entry.kind === 'food' && Object.keys(entry.payload).length === 0 && (
            <p className="text-sm text-[var(--muted)]">Meal recorded without dish or portion details.</p>
          )}
        </div>

        <div className="pt-3 border-t border-[var(--outline-variant)] text-xs text-[var(--muted)] flex flex-wrap gap-x-4 gap-y-1">
          <span>Source: {humanise(entry.source)}</span>
          <span>Logged: {formatLoggedRelative(entry.logged_at)}</span>
          <span>Precision: {humanise(entry.occurred.precision)}</span>
        </div>
      </Card>

      {!entry.retracted && (
        <div className="flex flex-wrap gap-2.5">
          <Button onClick={() => open({ name: 'form', kind: entry.kind, entryId: entry.entry_id })}>
            <Edit3 className="h-4 w-4" aria-hidden="true" />
            <span>Edit</span>
          </Button>
          {entry.kind === 'food' && (
            <>
              <Button
                variant="secondary"
                onClick={() => open({ name: 'form', kind: 'food_after', mealRef: entry.entry_id })}
              >
                How did it sit?
              </Button>
              {firstDish && (
                <Button
                  variant="secondary"
                  onClick={() => open({ name: 'food_variations', dish: firstDish })}
                >
                  Compare spice
                </Button>
              )}
            </>
          )}
          {['substance', 'measure_log', 'food', 'exercise', 'medicine_dose'].includes(entry.kind) && (
            <Button
              variant="secondary"
              onClick={() => open({ name: 'form', kind: 'effect_check', exposureRef: entry.entry_id })}
            >
              Effect check
            </Button>
          )}
          <Button
            variant="secondary"
            onClick={() => open({ name: 'similar', entryId: entry.entry_id })}
          >
            <Clock className="h-4 w-4" aria-hidden="true" />
            <span>Earlier times</span>
          </Button>
          {!confirmRetract ? (
            <Button variant="danger" onClick={() => setConfirmRetract(true)}>
              <Trash2 className="h-4 w-4" aria-hidden="true" />
              <span>Retract</span>
            </Button>
          ) : (
            <div className="flex items-center gap-2">
              <Button variant="danger" onClick={handleRetract}>
                Confirm retract
              </Button>
              <Button variant="ghost" onClick={() => setConfirmRetract(false)}>
                Cancel
              </Button>
            </div>
          )}
        </div>
      )}

      {linked.length > 0 && (
        <Card>
          <h2 className="text-base font-semibold text-[var(--fg)] mb-3">Linked observations</h2>
          <ul className="divide-y divide-[var(--outline-variant)]">
            {linked.map((obs) => (
              <li key={obs.entry_id}>
                <button
                  type="button"
                  onClick={() => open({ name: 'detail', entryId: obs.entry_id })}
                  className="w-full min-h-[48px] py-2.5 text-left hover:bg-[var(--surface-variant)]/50 px-2 -mx-2 rounded-lg cursor-pointer"
                >
                  <div className="text-sm font-medium text-[var(--fg)]">{getKindLabel(obs.kind)}</div>
                  <div className="text-xs text-[var(--muted)] mt-0.5">
                    {describeOccurred(obs.occurred, obs.kind)} · {summarizeEntrySnippet(obs)}
                  </div>
                </button>
              </li>
            ))}
          </ul>
        </Card>
      )}

      <Card>
        <div className="flex items-center justify-between gap-2">
          <h2 className="text-base font-semibold text-[var(--fg)] flex items-center gap-2">
            <History className="h-4 w-4 text-[var(--muted)]" aria-hidden="true" />
            <span>Version history ({history.length})</span>
          </h2>
          <button
            type="button"
            onClick={() => setShowHistory((v) => !v)}
            className="text-sm font-medium text-[var(--primary)] hover:underline cursor-pointer"
          >
            {showHistory ? 'Hide' : 'Show'}
          </button>
        </div>

        {showHistory && (
          <ul className="mt-4 divide-y divide-[var(--outline-variant)]">
            {history.map((h) => (
              <li key={h.version} className="py-3 flex flex-wrap items-center justify-between gap-3 text-sm">
                <div>
                  <div className="font-medium text-[var(--fg)] tabular-nums">
                    v{h.version}
                    {h.retracted ? ' · Retracted' : !h.confirmed ? ' · Draft' : ''}
                    {h.version === entry.version ? ' (current)' : ''}
                  </div>
                  <div className="text-xs text-[var(--muted)] mt-0.5">
                    Logged {formatLoggedRelative(h.logged_at)} · {summarizeEntrySnippet(h)}
                  </div>
                </div>
                {h.version !== entry.version && !h.retracted && (
                  <Button variant="secondary" onClick={() => handleRestore(h.version)}>
                    <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                    <span>Restore</span>
                  </Button>
                )}
              </li>
            ))}
          </ul>
        )}
      </Card>
    </div>
  );
}
