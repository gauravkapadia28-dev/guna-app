import React, { useMemo, useState } from 'react';
import { Archive, Plus, RotateCcw } from 'lucide-react';
import { Button, Card, EmptyState, FilterButton, PageHeader } from './Ui';
import { gunaStore } from '../lib/store';
import { buildOccurredFromNow, logicalDateFromInstant, todayLogicalDate } from '../lib/time';
import { useGuna } from '../lib/useGuna';

export function HabitsView() {
  const { back, revision, bumpRevision, settings } = useGuna();
  const [name, setName] = useState('');
  const [showArchived, setShowArchived] = useState(false);

  const today = todayLogicalDate(settings.rolloverHour);
  const habits = useMemo(() => gunaStore.getHabits(showArchived), [showArchived, revision]);

  const statusToday = useMemo(() => {
    const map = new Map<string, string>();
    const logs = gunaStore.getCurrentEntries({ kind: 'measure_log', includePassive: false });
    for (const l of logs) {
      if (logicalDateFromInstant(l.occurred.start, settings.rolloverHour) !== today) continue;
      if (typeof l.payload.measure_id === 'string' && typeof l.payload.status === 'string') {
        if (!map.has(l.payload.measure_id)) map.set(l.payload.measure_id, l.payload.status);
      }
    }
    return map;
  }, [today, settings.rolloverHour, revision]);

  const handleAdd = (e: React.FormEvent) => {
    e.preventDefault();
    if (!name.trim()) return;
    gunaStore.saveHabit({ name });
    setName('');
    bumpRevision();
  };

  const logStatus = (habitId: string, status: 'done' | 'not_done' | 'skipped') => {
    gunaStore.recordEntry({
      kind: 'measure_log',
      payload: { measure_id: habitId, status },
      occurred: buildOccurredFromNow(),
    });
    bumpRevision();
  };

  return (
    <div className="space-y-6">
      <PageHeader
        title="Habits"
        subtitle="Skipped, not done, and unreported stay distinct. No streaks or guilt counters."
        onBack={back}
      />

      <Card>
        <form onSubmit={handleAdd} className="flex gap-2">
          <input
            type="text"
            value={name}
            onChange={(e) => setName(e.target.value)}
            placeholder="Add a practice or habit…"
            className="flex-1 min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 text-sm"
          />
          <Button type="submit" disabled={!name.trim()}>
            <Plus className="h-4 w-4" aria-hidden="true" />
            <span>Add</span>
          </Button>
        </form>
      </Card>

      <div className="flex items-center justify-between">
        <span className="text-xs font-medium text-[var(--muted)]">Today ({today})</span>
        <button
          type="button"
          onClick={() => setShowArchived((v) => !v)}
          className="text-xs font-medium text-[var(--primary)] hover:underline cursor-pointer"
        >
          {showArchived ? 'Hide archived' : 'Show archived'}
        </button>
      </div>

      {habits.length === 0 ? (
        <EmptyState
          title="No habits yet"
          body="Add a simple daily practice above to track it gently without reminders or completion debt."
        />
      ) : (
        <div className="space-y-3">
          {habits.map((h) => {
            const st = statusToday.get(h.id);
            return (
              <Card key={h.id} className="space-y-3">
                <div className="flex items-center justify-between gap-2">
                  <div>
                    <div className="text-sm font-semibold text-[var(--fg)]">
                      {h.name}
                      {h.archived && <span className="ml-2 text-xs text-[var(--muted)]">· Archived</span>}
                    </div>
                    <div className="text-xs text-[var(--muted)] mt-0.5">
                      {st ? `Today: ${st.replace('_', ' ')}` : 'Not reported today'}
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={() => {
                      gunaStore.setHabitArchived(h.id, !h.archived);
                      bumpRevision();
                    }}
                    aria-label={h.archived ? 'Restore habit' : 'Archive habit'}
                    className="h-10 w-10 flex items-center justify-center rounded-lg text-[var(--muted)] hover:bg-[var(--surface-variant)] cursor-pointer"
                  >
                    {h.archived ? (
                      <RotateCcw className="h-4 w-4" aria-hidden="true" />
                    ) : (
                      <Archive className="h-4 w-4" aria-hidden="true" />
                    )}
                  </button>
                </div>
                {!h.archived && (
                  <div className="flex flex-wrap gap-2">
                    <FilterButton active={st === 'done'} onClick={() => logStatus(h.id, 'done')}>
                      Done
                    </FilterButton>
                    <FilterButton active={st === 'not_done'} onClick={() => logStatus(h.id, 'not_done')}>
                      Not done
                    </FilterButton>
                    <FilterButton active={st === 'skipped'} onClick={() => logStatus(h.id, 'skipped')}>
                      Skipped
                    </FilterButton>
                  </div>
                )}
              </Card>
            );
          })}
        </div>
      )}
    </div>
  );
}
