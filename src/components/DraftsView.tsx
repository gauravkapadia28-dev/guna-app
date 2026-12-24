import React, { useMemo, useState } from 'react';
import { Check, Edit3, X } from 'lucide-react';
import { Button, Card, EmptyState, NoticeBox, PageHeader } from './Ui';
import { getKindLabel } from '../lib/catalogue';
import { gunaStore, summarizeEntrySnippet } from '../lib/store';
import { describeOccurred } from '../lib/time';
import { useGuna } from '../lib/useGuna';
import type { EntryVersion } from '../types/guna';

/**
 * Draft review queue (D2a):
 * - Separate "Save draft changes" (via Edit) and "Confirm" buttons; editing never implicitly confirms.
 * - Version-guarded confirm & dismiss using expected_version + bound dbInstanceId.
 */
export function DraftsView() {
  const { back, open, revision, bumpRevision } = useGuna();
  const [error, setError] = useState<string | null>(null);
  const boundInstance = useMemo(() => gunaStore.getDbInstanceId(), []);
  const drafts = useMemo(() => gunaStore.getDrafts(), [revision]);

  const handleConfirm = (draft: EntryVersion) => {
    setError(null);
    const res = gunaStore.confirmSleepDraft({
      entryId: draft.entry_id,
      expectedVersion: draft.version,
      instance: boundInstance,
      payload: draft.payload,
      occurred: draft.occurred,
    });
    if (!res.ok) {
      setError(res.message);
      return;
    }
    bumpRevision();
  };

  const handleDismiss = (draft: EntryVersion) => {
    setError(null);
    const res = gunaStore.retractEntry({
      entryId: draft.entry_id,
      expectedVersion: draft.version,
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
        title="Drafts"
        subtitle="Unconfirmed records stay separate from your baselines until you explicitly confirm them."
        onBack={back}
      />

      {error && <NoticeBox tone="error">{error}</NoticeBox>}

      {drafts.length === 0 ? (
        <EmptyState
          title="No drafts waiting"
          body="Detected sleep windows or unconfirmed entries appear here for review before they enter your history."
        />
      ) : (
        <div className="space-y-4">
          {drafts.map((d) => (
            <Card key={d.entry_id} className="space-y-3">
              <div>
                <h2 className="text-base font-semibold text-[var(--fg)]">
                  {getKindLabel(d.kind)} draft · v{d.version}
                </h2>
                <p className="text-xs text-[var(--muted)] mt-0.5">
                  {describeOccurred(d.occurred, d.kind)} · {summarizeEntrySnippet(d)}
                </p>
              </div>
              <div className="flex flex-wrap gap-2">
                <Button onClick={() => handleConfirm(d)}>
                  <Check className="h-4 w-4" aria-hidden="true" />
                  <span>Confirm {d.kind === 'sleep' ? 'sleep' : 'entry'}</span>
                </Button>
                <Button
                  variant="secondary"
                  onClick={() => open({ name: 'form', kind: d.kind, entryId: d.entry_id })}
                >
                  <Edit3 className="h-4 w-4" aria-hidden="true" />
                  <span>Save draft changes</span>
                </Button>
                <Button variant="ghost" onClick={() => handleDismiss(d)}>
                  <X className="h-4 w-4" aria-hidden="true" />
                  <span>Dismiss</span>
                </Button>
              </div>
            </Card>
          ))}
        </div>
      )}
    </div>
  );
}
