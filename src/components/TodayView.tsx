import React, { useEffect, useMemo, useState } from 'react';
import { Calendar, ChevronRight, Clock, Plus, Search, Utensils } from 'lucide-react';
import { Button, Card, FilterButton, NoticeBox, PageHeader } from './Ui';
import {
  getKindLabel,
  getCurrentSeasonInfo,
} from '../lib/catalogue';
import {
  gunaStore,
  newDiaryActionId,
  pendingDiaryActionStore,
  summarizeEntrySnippet,
} from '../lib/store';
import {
  buildOccurredForPart,
  buildOccurredFromNow,
  currentDayPart,
  describeOccurred,
  formatShortDate,
  todayLogicalDate,
} from '../lib/time';
import { useGuna } from '../lib/useGuna';
import type { EntryVersion, PendingDiaryAction } from '../types/guna';

export function TodayView() {
  const { open, revision, bumpRevision, settings } = useGuna();
  const today = todayLogicalDate(settings.rolloverHour);
  const season = getCurrentSeasonInfo();

  // Check-in scale states: strictly null when untouched (unknown != zero!)
  const [mood, setMood] = useState<number | null>(null);
  const [energy, setEnergy] = useState<number | null>(null);
  const [phase, setPhase] = useState<number | null>(null);
  const [sleepQuality, setSleepQuality] = useState<number | null>(null);
  const [checkinSaved, setCheckinSaved] = useState<string | null>(null);
  const [checkinError, setCheckinError] = useState<string | null>(null);

  // Quick meal save & safe Undo state (Review C §1)
  const [quickMealBanner, setQuickMealBanner] = useState<{
    entryId: string;
    version: number;
    currentVersion: number;
    retracted: boolean;
    message: string;
    actionId: string;
    canUndo: boolean;
  } | null>(null);
  const [quickMealError, setQuickMealError] = useState<string | null>(null);
  const [pendingQuickMeal, setPendingQuickMeal] = useState<PendingDiaryAction | null>(() =>
    pendingDiaryActionStore.load('today:quick_meal'),
  );

  // Check if there are pending Recap recoveries so user never loses an interrupted save
  const recapPendingCount = useMemo(
    () => pendingDiaryActionStore.loadRecapPending().length,
    [revision],
  );

  const drafts = useMemo(() => gunaStore.getDrafts(), [revision]);
  const recentEntries = useMemo(
    () => gunaStore.getCurrentEntries({ includeDrafts: false, includePassive: false }).slice(0, 8),
    [revision],
  );
  const warnings = useMemo(() => gunaStore.computeIncompatibilityNotes().slice(0, 3), [revision]);
  const habits = useMemo(() => gunaStore.getHabits(false), [revision]);
  const weekly = useMemo(() => gunaStore.computeWeeklyReview(), [revision]);

  useEffect(() => {
    setPendingQuickMeal(pendingDiaryActionStore.load('today:quick_meal'));
  }, [revision]);

  const handleQuickMeal = (resumeAction?: PendingDiaryAction) => {
    setQuickMealError(null);
    const dbId = gunaStore.getDbInstanceId();
    if (resumeAction && resumeAction.instance !== dbId) {
      setQuickMealError(
        'Database changed since that meal tap. Start a new meal or discard the old pending action.',
      );
      return;
    }

    const occ = resumeAction?.occurredStart && resumeAction?.occurredEnd && resumeAction?.precision && resumeAction?.tz
      ? {
          start: resumeAction.occurredStart,
          end: resumeAction.occurredEnd,
          precision: resumeAction.precision,
          tz: resumeAction.tz,
        }
      : buildOccurredFromNow();

    const action: PendingDiaryAction = resumeAction ?? {
      actionKey: 'today:quick_meal',
      instance: dbId,
      actionId: newDiaryActionId(),
      intent: 'ate',
      occurredStart: occ.start,
      occurredEnd: occ.end,
      precision: occ.precision,
      tz: occ.tz,
      payloadJson: JSON.stringify({}),
      backfilled: false,
      createdAt: new Date().toISOString(),
    };

    if (!pendingDiaryActionStore.save(action)) {
      setQuickMealError('Could not store pending meal locally. Nothing was saved.');
      return;
    }

    const res = gunaStore.saveMeal({
      instance: action.instance,
      actionId: action.actionId,
      payload: JSON.parse(action.payloadJson || '{}'),
      occurred: occ,
      backfilled: Boolean(action.backfilled),
    });

    if (!res.ok) {
      setQuickMealError(res.message);
      setPendingQuickMeal(action);
      return;
    }

    pendingDiaryActionStore.clear('today:quick_meal', action.actionId);
    setPendingQuickMeal(null);

    const { entryId, version, currentVersion, retracted, replayed } = res.value;
    if (retracted) {
      setQuickMealBanner({
        entryId,
        version,
        currentVersion,
        retracted: true,
        actionId: action.actionId,
        canUndo: false,
        message: 'That earlier meal was already removed.',
      });
    } else if (currentVersion !== version) {
      setQuickMealBanner({
        entryId,
        version,
        currentVersion,
        retracted: false,
        actionId: action.actionId,
        canUndo: false,
        message: replayed
          ? 'Already saved and later edited. Review the current entry before changing it.'
          : 'Meal saved and updated.',
      });
    } else {
      setQuickMealBanner({
        entryId,
        version,
        currentVersion,
        retracted: false,
        actionId: action.actionId,
        canUndo: true,
        message: 'Meal saved.',
      });
    }
    bumpRevision();
  };

  const handleUndoQuickMeal = () => {
    if (!quickMealBanner || !quickMealBanner.canUndo) return;
    const res = gunaStore.retractEntry({
      entryId: quickMealBanner.entryId,
      expectedVersion: quickMealBanner.version,
      instance: gunaStore.getDbInstanceId(),
      actionId: newDiaryActionId(),
    });
    if (!res.ok) {
      setQuickMealError(res.message);
      setQuickMealBanner(null);
      return;
    }
    setQuickMealBanner(null);
    bumpRevision();
  };

  const handleSaveCheckin = () => {
    setCheckinError(null);
    setCheckinSaved(null);
    if (mood === null && energy === null && phase === null && sleepQuality === null) {
      setCheckinError('Pick at least one value. Untouched scales stay unknown, never zero.');
      return;
    }
    if ((mood === null) !== (energy === null)) {
      setCheckinError('Set both Mood and Energy together, or clear both.');
      return;
    }
    const occ = buildOccurredFromNow();
    let count = 0;

    if (mood !== null && energy !== null) {
      const r = gunaStore.recordEntry({
        kind: 'mood_moment',
        payload: { mood, energy },
        occurred: occ,
      });
      if (!r.ok) {
        setCheckinError(r.message);
        return;
      }
      count += 1;
    }

    if (phase !== null) {
      const r = gunaStore.recordEntry({
        kind: 'phase_rating',
        payload: { phase },
        occurred: occ,
      });
      if (!r.ok) {
        setCheckinError(r.message);
        return;
      }
      count += 1;
    }

    if (sleepQuality !== null) {
      // D1a: Morning saves a standalone sleep impression by default; never silently confirms/edits watch drafts!
      const nightOcc = buildOccurredForPart(today, 'night');
      // Associate night report with last night if before noon
      const nowH = new Date().getHours();
      const nightDate = nowH < 14
        ? new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString().slice(0, 10)
        : today;
      const r = gunaStore.recordEntry({
        kind: 'sleep',
        payload: { quality: sleepQuality, nap: false },
        occurred: nowH < 14 ? buildOccurredForPart(nightDate, 'night') : nightOcc,
      });
      if (!r.ok) {
        setCheckinError(r.message);
        return;
      }
      count += 1;
    }

    setMood(null);
    setEnergy(null);
    setPhase(null);
    setSleepQuality(null);
    setCheckinSaved(`Saved ${count} check-in ${count === 1 ? 'entry' : 'entries'}.`);
    bumpRevision();
  };

  const quickKinds = [
    { kind: 'food', label: 'Meal' },
    { kind: 'mood_moment', label: 'Mood' },
    { kind: 'sleep', label: 'Sleep' },
    { kind: 'body_signs', label: 'Body signs' },
    { kind: 'exercise', label: 'Exercise' },
    { kind: 'medicine_dose', label: 'Medicine' },
    { kind: 'note', label: 'Note' },
    { kind: 'bowel', label: 'Bowel' },
  ];

  const todayPart = currentDayPart();

  return (
    <div className="space-y-6">
      <PageHeader
        title="Today"
        subtitle={`${formatShortDate(today)} · ${todayPart.charAt(0).toUpperCase() + todayPart.slice(1)} · ${season.iast}`}
        action={
          <div className="flex items-center gap-2">
            <Button variant="secondary" onClick={() => open({ name: 'search' })}>
              <Search className="h-4 w-4" aria-hidden="true" />
              <span>Search</span>
            </Button>
          </div>
        }
      />

      {/* Interrupted Recap recovery notice if unresolved pending rows exist */}
      {recapPendingCount > 0 && (
        <NoticeBox
          tone="warn"
          title="Unfinished meal recap saved locally"
          action={
            <Button variant="secondary" onClick={() => open({ name: 'recap' })}>
              Review and resume
            </Button>
          }
        >
          {recapPendingCount} meal {recapPendingCount === 1 ? 'save needs' : 'saves need'} confirmation or retry. Your original time and action identity were preserved.
        </NoticeBox>
      )}

      {/* Pending quick meal retry */}
      {pendingQuickMeal && (
        <NoticeBox
          tone="warn"
          title="Pending quick meal tap"
          action={
            <>
              <Button onClick={() => handleQuickMeal(pendingQuickMeal)}>Resume saved tap</Button>
              <Button
                variant="secondary"
                onClick={() => {
                  pendingDiaryActionStore.clear('today:quick_meal', pendingQuickMeal.actionId);
                  setPendingQuickMeal(null);
                }}
              >
                Discard
              </Button>
            </>
          }
        >
          A previous “I ate now” tap did not finish confirming. Resuming uses the same action ID so it will not create a duplicate.
        </NoticeBox>
      )}

      {/* Top 2-column balanced workspace grid */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-stretch">
        {/* Primary anchor: One-tap meal + quiet check-in */}
        <div className="lg:col-span-7 flex flex-col gap-5">
          <Card>
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-lg font-semibold text-[var(--fg)]">One-tap meal</h2>
                <p className="mt-1 text-sm text-[var(--muted)]">
                  Save “I ate now” without picking a portion or dish name first.
                </p>
              </div>
              <Button onClick={() => handleQuickMeal()}>
                <Utensils className="h-4 w-4" aria-hidden="true" />
                <span>I ate now</span>
              </Button>
            </div>

            {quickMealBanner && (
              <div className="mt-4 pt-4 border-t border-[var(--outline-variant)] flex flex-wrap items-center justify-between gap-3 text-sm">
                <span className="text-[var(--fg)] font-medium">{quickMealBanner.message}</span>
                <div className="flex flex-wrap gap-2">
                  <Button
                    variant="secondary"
                    onClick={() => open({ name: 'detail', entryId: quickMealBanner.entryId })}
                  >
                    Add details
                  </Button>
                  {quickMealBanner.canUndo && (
                    <Button variant="ghost" onClick={handleUndoQuickMeal}>
                      Undo
                    </Button>
                  )}
                </div>
              </div>
            )}
            {quickMealError && (
              <p className="mt-3 text-sm text-[var(--error)]">{quickMealError}</p>
            )}
          </Card>

          <Card className="flex-1">
            <div className="flex items-center justify-between gap-2 mb-4">
              <h2 className="text-lg font-semibold text-[var(--fg)]">Quick check-in</h2>
              <span className="text-xs text-[var(--muted)]">Tap again to leave unset</span>
            </div>

            <div className="space-y-5">
              <ScaleRow
                label="Mood"
                min={-3}
                max={3}
                value={mood}
                onChange={setMood}
                hint="−3 low · 0 steady · +3 bright"
              />
              <ScaleRow
                label="Energy"
                min={-3}
                max={3}
                value={energy}
                onChange={setEnergy}
                hint="−3 depleted · 0 level · +3 charged"
              />
              <ScaleRow
                label="Phase"
                min={-4}
                max={4}
                value={phase}
                onChange={setPhase}
                hint="Optional overall state"
              />
              <ScaleRow
                label="Restedness"
                min={1}
                max={5}
                value={sleepQuality}
                onChange={setSleepQuality}
                hint="Saves as a standalone report"
              />
            </div>

            {checkinError && (
              <p className="mt-4 text-sm text-[var(--error)]">{checkinError}</p>
            )}
            {checkinSaved && (
              <p className="mt-4 text-sm text-[var(--primary)] font-medium">{checkinSaved}</p>
            )}

            <div className="mt-5 pt-4 border-t border-[var(--outline-variant)] flex flex-wrap items-center justify-between gap-3">
              <button
                type="button"
                onClick={() => open({ name: 'form', kind: 'note' })}
                className="inline-flex min-h-[40px] items-center gap-1.5 text-sm font-medium text-[var(--primary)] hover:underline cursor-pointer"
              >
                <Plus className="h-4 w-4" aria-hidden="true" />
                <span>Add a note instead</span>
              </button>
              <Button onClick={handleSaveCheckin}>Save check-in</Button>
            </div>
          </Card>
        </div>

        {/* Right column: Shortcuts, Watch Drafts, Weekly snapshot */}
        <div className="lg:col-span-5 flex flex-col gap-5">
          <Card>
            <h2 className="text-lg font-semibold text-[var(--fg)] mb-3">Quick record</h2>
            <div className="grid grid-cols-2 gap-2">
              {quickKinds.map((item) => (
                <button
                  key={item.kind}
                  type="button"
                  onClick={() => open({ name: 'form', kind: item.kind })}
                  className="flex min-h-[44px] items-center justify-between rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 text-sm font-medium text-[var(--fg)] hover:bg-[var(--surface-variant)] transition-colors cursor-pointer"
                >
                  <span className="truncate">{item.label}</span>
                  <Plus className="h-3.5 w-3.5 text-[var(--muted)] shrink-0" aria-hidden="true" />
                </button>
              ))}
            </div>
            <div className="mt-4 pt-3 border-t border-[var(--outline-variant)] flex flex-wrap gap-2">
              <Button variant="secondary" className="flex-1" onClick={() => open({ name: 'recap' })}>
                <Clock className="h-4 w-4" aria-hidden="true" />
                <span>Recap meals</span>
              </Button>
              <Button variant="secondary" className="flex-1" onClick={() => open({ name: 'calendar' })}>
                <Calendar className="h-4 w-4" aria-hidden="true" />
                <span>Calendar</span>
              </Button>
            </div>
          </Card>

          {drafts.length > 0 && (
            <Card>
              <div className="flex items-center justify-between gap-2 mb-2">
                <h2 className="text-base font-semibold text-[var(--fg)]">Sleep drafts to review</h2>
                <span className="text-xs text-[var(--muted)] tabular-nums">{drafts.length}</span>
              </div>
              <p className="text-sm text-[var(--muted)] mb-3">
                Morning impressions save separately and never auto-confirm a detected sleep draft.
              </p>
              <div className="space-y-2">
                {drafts.slice(0, 2).map((d) => (
                  <button
                    key={d.entry_id}
                    type="button"
                    onClick={() => open({ name: 'drafts' })}
                    className="w-full min-h-[44px] rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 py-2.5 text-left hover:bg-[var(--surface-variant)] transition-colors cursor-pointer"
                  >
                    <div className="text-sm font-medium text-[var(--fg)]">{getKindLabel(d.kind)} draft</div>
                    <div className="text-xs text-[var(--muted)] mt-0.5">{describeOccurred(d.occurred, d.kind)}</div>
                  </button>
                ))}
              </div>
              <button
                type="button"
                onClick={() => open({ name: 'drafts' })}
                className="mt-3 text-sm font-medium text-[var(--primary)] hover:underline cursor-pointer"
              >
                Open drafts
              </button>
            </Card>
          )}

          <Card className="flex-1">
            <h2 className="text-base font-semibold text-[var(--fg)] mb-3">Past 7 days</h2>
            <div className="grid grid-cols-2 gap-y-4 gap-x-4">
              <Stat label="Days logged" value={`${weekly.daysLogged} / 7`} />
              <Stat label="Avg mood" value={weekly.avgMood !== null ? (weekly.avgMood > 0 ? `+${weekly.avgMood}` : `${weekly.avgMood}`) : '—'} />
              <Stat label="Avg sleep" value={weekly.avgSleepHours !== null ? `${weekly.avgSleepHours} h` : '—'} />
              <Stat label="Meals logged" value={`${weekly.mealsLogged}`} />
            </div>
            <div className="mt-4 pt-3 border-t border-[var(--outline-variant)] flex items-center justify-between text-sm">
              <span className="text-[var(--muted)]">{habits.length} active habits</span>
              <button
                type="button"
                onClick={() => open({ name: 'habits' })}
                className="font-medium text-[var(--primary)] hover:underline cursor-pointer"
              >
                Open habits
              </button>
            </div>
          </Card>
        </div>
      </div>

      {warnings.length > 0 && (
        <NoticeBox tone="neutral" title="Food pairing notes (classical priors)">
          <ul className="space-y-1.5 mt-1">
            {warnings.map((w) => (
              <li key={`${w.entryId}-${w.title}`} className="flex flex-wrap items-baseline justify-between gap-2">
                <span>
                  <strong className="font-medium">{w.title}</strong> · {w.date}
                </span>
                <button
                  type="button"
                  onClick={() => open({ name: 'detail', entryId: w.entryId })}
                  className="text-xs font-medium text-[var(--primary)] hover:underline cursor-pointer"
                >
                  Inspect meal
                </button>
              </li>
            ))}
          </ul>
        </NoticeBox>
      )}

      {/* Recent entries list */}
      <Card>
        <div className="flex items-center justify-between gap-3 mb-3">
          <h2 className="text-lg font-semibold text-[var(--fg)]">Recent entries</h2>
          <button
            type="button"
            onClick={() => open({ name: 'search' })}
            className="text-sm font-medium text-[var(--primary)] hover:underline cursor-pointer"
          >
            Search all
          </button>
        </div>
        {recentEntries.length === 0 ? (
          <p className="text-sm text-[var(--muted)] py-4">
            No entries recorded yet. Tap “I ate now” or pick a check-in value above to start.
          </p>
        ) : (
          <ul className="divide-y divide-[var(--outline-variant)]">
            {recentEntries.map((entry: EntryVersion) => (
              <li key={entry.entry_id}>
                <button
                  type="button"
                  onClick={() => open({ name: 'detail', entryId: entry.entry_id })}
                  className="w-full min-h-[56px] py-3 flex items-center justify-between gap-3 text-left hover:bg-[var(--surface-variant)]/50 -mx-2 px-2 rounded-xl transition-colors cursor-pointer"
                >
                  <div className="min-w-0">
                    <div className="text-sm font-medium text-[var(--fg)] flex items-center gap-2">
                      <span>{getKindLabel(entry.kind)}</span>
                      {entry.version > 1 && (
                        <span className="text-xs font-normal text-[var(--muted)] tabular-nums">
                          · v{entry.version}
                        </span>
                      )}
                    </div>
                    <div className="text-xs text-[var(--muted)] mt-0.5 truncate">
                      {describeOccurred(entry.occurred, entry.kind)} · {summarizeEntrySnippet(entry)}
                    </div>
                  </div>
                  <ChevronRight className="h-4 w-4 text-[var(--muted)] shrink-0" aria-hidden="true" />
                </button>
              </li>
            ))}
          </ul>
        )}
      </Card>
    </div>
  );
}

function ScaleRow({
  label,
  min,
  max,
  value,
  onChange,
  hint,
}: {
  label: string;
  min: number;
  max: number;
  value: number | null;
  onChange: (next: number | null) => void;
  hint?: string;
}) {
  const nums: number[] = [];
  for (let i = min; i <= max; i++) nums.push(i);
  return (
    <div>
      <div className="flex items-baseline justify-between gap-2 mb-2">
        <span className="text-sm font-medium text-[var(--fg)]">{label}</span>
        <span className="text-xs text-[var(--muted)] tabular-nums">
          {value === null ? 'Unset' : value > 0 && min < 0 ? `+${value}` : String(value)}
        </span>
      </div>
      <div className="flex flex-wrap gap-1.5">
        {nums.map((n) => (
          <FilterButton
            key={n}
            active={value === n}
            onClick={() => onChange(value === n ? null : n)}
          >
            <span className="tabular-nums">{n > 0 && min < 0 ? `+${n}` : n}</span>
          </FilterButton>
        ))}
      </div>
      {hint && <p className="mt-1.5 text-xs text-[var(--muted)]">{hint}</p>}
    </div>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <div>
      <div className="text-xs text-[var(--muted)]">{label}</div>
      <div className="mt-0.5 text-2xl font-semibold tracking-tight text-[var(--fg)] tabular-nums">
        {value}
      </div>
    </div>
  );
}
