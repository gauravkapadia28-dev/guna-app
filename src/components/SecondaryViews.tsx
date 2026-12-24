import React, { useMemo, useState } from 'react';
import {
  INCOMPATIBILITY_DATA,
  getKindLabel,
  humanise,
} from '../lib/catalogue';
import { gunaStore, summarizeEntrySnippet } from '../lib/store';
import { describeOccurred, formatShortDate } from '../lib/time';
import { useGuna } from '../lib/useGuna';
import { Button, Card, EmptyState, FilterButton, NoticeBox, PageHeader } from './Ui';

export function FoodVariationsView({ dish }: { dish?: string }) {
  const { back, open, revision } = useGuna();
  const [selectedDish, setSelectedDish] = useState<string>(dish ?? '');

  const summaries = useMemo(() => {
    void revision;
    return gunaStore.computeFoodVariationsSummary(selectedDish || undefined);
  }, [selectedDish, revision]);

  const allDishes = useMemo(() => {
    void revision;
    return gunaStore.computeFoodVariationsSummary().map((s) => s.dish);
  }, [revision]);

  return (
    <div className="space-y-6">
      <PageHeader
        title="Food variations"
        subtitle="Dish-level pungency comparisons linked to the exact serving recorded, plus any after-meal effects."
        onBack={back}
      />

      {allDishes.length > 0 && (
        <div className="flex flex-wrap gap-2">
          <FilterButton active={!selectedDish} onClick={() => setSelectedDish('')}>
            All dishes
          </FilterButton>
          {allDishes.map((d) => (
            <FilterButton
              key={d}
              active={selectedDish.toLowerCase() === d.toLowerCase()}
              onClick={() => setSelectedDish(d)}
            >
              {d}
            </FilterButton>
          ))}
        </div>
      )}

      {summaries.length === 0 ? (
        <EmptyState
          title="No dish records yet"
          body="Log meals with named dishes to compare pungency notes across repeated sittings."
          action={
            <Button onClick={() => open({ name: 'form', kind: 'food' })}>
              Add meal
            </Button>
          }
        />
      ) : (
        <div className="space-y-4">
          {summaries.map((group) => (
            <Card key={group.dish} className="space-y-3">
              <div className="flex items-baseline justify-between gap-3 flex-wrap">
                <h2 className="text-lg font-semibold text-[var(--fg)]">{group.dish}</h2>
                <span className="text-xs text-[var(--muted)] tabular-nums">
                  {group.totalMeals} serving{group.totalMeals === 1 ? '' : 's'}
                </span>
              </div>
              <div className="text-xs text-[var(--muted)] flex flex-wrap gap-x-2 gap-y-1">
                {Object.entries(group.counts).map(([k, count]) => (
                  <span key={k} className="tabular-nums">
                    {humanise(k)}: {count}
                  </span>
                ))}
              </div>
              <div className="divide-y divide-[var(--outline-variant)]/60">
                {group.rows.map((r, idx) => (
                  <button
                    key={`${r.entryId}-${idx}`}
                    type="button"
                    onClick={() => open({ name: 'detail', entryId: r.entryId })}
                    className="w-full min-h-[48px] py-2.5 text-left flex items-center justify-between gap-3 hover:opacity-80 cursor-pointer"
                  >
                    <div className="min-w-0">
                      <div className="text-sm text-[var(--fg)]">{r.phrase}</div>
                      {r.effects.length > 0 && (
                        <div className="text-xs text-[var(--muted)] mt-0.5">
                          After: {r.effects.map(humanise).join(', ')}
                        </div>
                      )}
                    </div>
                    <span className="text-xs text-[var(--muted)] shrink-0 tabular-nums">
                      {formatShortDate(r.date)}
                    </span>
                  </button>
                ))}
              </div>
            </Card>
          ))}
        </div>
      )}
    </div>
  );
}

export function SimilarView({ entryId }: { entryId: string }) {
  const { back, open, revision } = useGuna();
  const target = useMemo(() => {
    void revision;
    return gunaStore.getLatestEntry(entryId);
  }, [entryId, revision]);

  const similar = useMemo(() => {
    void revision;
    return gunaStore.computeSimilarEntries(entryId);
  }, [entryId, revision]);

  return (
    <div className="space-y-6">
      <PageHeader
        title="Earlier times"
        subtitle={
          target
            ? `Entries similar to ${summarizeEntrySnippet(target)}.`
            : 'Entry not found.'
        }
        onBack={back}
      />

      {similar.length === 0 ? (
        <EmptyState
          title="No matching earlier entries"
          body="When you record more entries of this type with shared dishes or context, they will appear here."
        />
      ) : (
        <Card className="p-0 overflow-hidden divide-y divide-[var(--outline-variant)]/70">
          {similar.map((entry) => (
            <button
              key={entry.entry_id}
              type="button"
              onClick={() => open({ name: 'detail', entryId: entry.entry_id })}
              className="w-full min-h-[56px] px-4 py-3 text-left flex items-start justify-between gap-3 hover:bg-[var(--surface-variant)]/60 transition-colors cursor-pointer"
            >
              <div className="min-w-0">
                <div className="text-sm font-medium text-[var(--fg)]">
                  {summarizeEntrySnippet(entry)}
                </div>
                <div className="text-xs text-[var(--muted)] mt-0.5">
                  {getKindLabel(entry.kind)} · {describeOccurred(entry.occurred, entry.kind)}
                </div>
              </div>
            </button>
          ))}
        </Card>
      )}
    </div>
  );
}

export function WeeklyReviewView() {
  const { back, open, revision } = useGuna();
  const review = useMemo(() => {
    void revision;
    return gunaStore.computeWeeklyReview();
  }, [revision]);

  const stats: { label: string; value: string; note?: string }[] = [
    { label: 'Days with entries', value: `${review.daysLogged} / 7` },
    { label: 'Confirmed entries', value: String(review.entriesCount) },
    {
      label: 'Average mood',
      value: review.avgMood !== null ? (review.avgMood > 0 ? `+${review.avgMood}` : String(review.avgMood)) : '—',
      note: review.avgMood === null ? 'Not logged' : undefined,
    },
    {
      label: 'Average main sleep',
      value: review.avgSleepHours !== null ? `${review.avgSleepHours} h` : '—',
      note: review.avgSleepHours === null ? 'No exact main nights' : undefined,
    },
    {
      label: 'Meals logged',
      value: String(review.mealsLogged),
      note: review.sparseMeals > 0 ? `${review.sparseMeals} quick/sparse` : undefined,
    },
    {
      label: 'Drafts waiting',
      value: String(review.draftsWaiting),
    },
  ];

  return (
    <div className="space-y-6">
      <PageHeader
        title="Weekly review"
        subtitle="Past 7 logical days. Missing days stay blank rather than being filled with zero."
        onBack={back}
      />

      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
        {stats.map((s) => (
          <Card key={s.label}>
            <div className="text-xs text-[var(--muted)]">{s.label}</div>
            <div className="mt-1 text-2xl font-semibold text-[var(--fg)] tabular-nums">
              {s.value}
            </div>
            {s.note && <div className="mt-0.5 text-xs text-[var(--muted)]">{s.note}</div>}
          </Card>
        ))}
      </div>

      <Card className="space-y-3">
        <h2 className="text-base font-semibold text-[var(--fg)]">Repair & fill gaps</h2>
        <div className="flex flex-wrap gap-2">
          <Button variant="secondary" onClick={() => open({ name: 'recap' })}>
            Open Day Recap
          </Button>
          {review.draftsWaiting > 0 && (
            <Button variant="secondary" onClick={() => open({ name: 'drafts' })}>
              Review drafts
            </Button>
          )}
          <Button variant="ghost" onClick={() => open({ name: 'search' })}>
            Search diary
          </Button>
        </div>
      </Card>
    </div>
  );
}

export function ClaimsView() {
  const { back, revision } = useGuna();
  const warnings = useMemo(() => {
    void revision;
    return gunaStore.computeIncompatibilityNotes();
  }, [revision]);

  const rules = Array.isArray(INCOMPATIBILITY_DATA.rules) ? INCOMPATIBILITY_DATA.rules : [];

  return (
    <div className="space-y-6">
      <PageHeader
        title="Classical claims & priors"
        subtitle="Classical food-pairing notes treated strictly as testable hypotheses, never verdicts."
        onBack={back}
      />

      {warnings.length > 0 && (
        <NoticeBox tone="warn" title="Observed in exact confirmed meals">
          <ul className="list-disc pl-5 space-y-1">
            {warnings.map((w, i) => (
              <li key={`${w.entryId}-${i}`}>
                {w.title} ({formatShortDate(w.date)})
              </li>
            ))}
          </ul>
        </NoticeBox>
      )}

      <div className="space-y-3">
        {rules.length === 0 ? (
          <Card>
            <p className="text-sm text-[var(--muted)]">
              No bundled rule cards found. Active exact-meal checks still run for honey with heat, milk with sour fruit, and milk with fish.
            </p>
          </Card>
        ) : (
          rules.map((r, idx) => {
            const rule = r as {
              id?: string;
              sanskrit?: string;
              compares?: string;
              note?: string;
              examples?: string[];
              source?: { text?: string; verse?: string };
            };
            const sourceText = [rule.source?.text, rule.source?.verse].filter(Boolean).join(' · ');
            return (
              <Card key={rule.id ?? idx} className="space-y-1.5">
                <div className="flex items-baseline justify-between gap-2 flex-wrap">
                  <div className="text-sm font-semibold text-[var(--fg)]">
                    {humanise(rule.id ?? `rule_${idx + 1}`)}
                  </div>
                  {rule.sanskrit && (
                    <span className="text-xs text-[var(--muted)]">{rule.sanskrit}</span>
                  )}
                </div>
                {rule.compares && (
                  <p className="text-sm text-[var(--fg)]/90 leading-relaxed">{rule.compares}</p>
                )}
                {rule.note && (
                  <p className="text-sm text-[var(--muted)] leading-relaxed">{rule.note}</p>
                )}
                {Array.isArray(rule.examples) && rule.examples.length > 0 && (
                  <div className="text-xs text-[var(--muted)]">
                    Examples: {rule.examples.join(' · ')}
                  </div>
                )}
                {sourceText && <div className="text-xs text-[var(--muted)]">{sourceText}</div>}
              </Card>
            );
          })
        )}
      </div>
    </div>
  );
}

export function ComparisonsView() {
  const { back, open, revision } = useGuna();
  const foodComparisons = useMemo(() => {
    void revision;
    return gunaStore.computeFoodVariationsSummary().filter((g) => g.totalMeals >= 2);
  }, [revision]);

  return (
    <div className="space-y-6">
      <PageHeader
        title="Comparisons"
        subtitle="Local side-by-side summaries built strictly from confirmed, exact records."
        onBack={back}
        action={
          <Button variant="secondary" onClick={() => open({ name: 'claims' })}>
            View classical claims
          </Button>
        }
      />

      {foodComparisons.length === 0 ? (
        <EmptyState
          title="Not enough repeated entries yet"
          body="Record the same dish or habit a few times to compare how each sitting felt without guessing missing values."
          action={
            <Button onClick={() => open({ name: 'form', kind: 'food' })}>
              Add meal
            </Button>
          }
        />
      ) : (
        <div className="space-y-3">
          {foodComparisons.map((g) => (
            <Card key={g.dish} className="flex items-center justify-between gap-4">
              <div>
                <div className="text-base font-semibold text-[var(--fg)]">{g.dish}</div>
                <div className="text-xs text-[var(--muted)] mt-0.5 tabular-nums">
                  {g.totalMeals} logged servings ·{' '}
                  {Object.entries(g.counts)
                    .map(([k, v]) => `${humanise(k)}: ${v}`)
                    .join(' · ')}
                </div>
              </div>
              <Button
                variant="secondary"
                onClick={() => open({ name: 'food_variations', dish: g.dish })}
              >
                Inspect
              </Button>
            </Card>
          ))}
        </div>
      )}
    </div>
  );
}

export function HunchesView() {
  const { back, open, revision } = useGuna();
  const hunches = useMemo(() => {
    void revision;
    return gunaStore.getCurrentEntries({ kind: 'hunch' });
  }, [revision]);

  return (
    <div className="space-y-6">
      <PageHeader
        title="Hunches"
        subtitle="Write down a prediction before you know the outcome, then check it honestly later."
        onBack={back}
        action={
          <Button onClick={() => open({ name: 'form', kind: 'hunch' })}>
            New hunch
          </Button>
        }
      />

      {hunches.length === 0 ? (
        <EmptyState
          title="No hunches recorded"
          body="Keep private hypotheses here with a check-by date so hindsight never rewrites them."
          action={
            <Button onClick={() => open({ name: 'form', kind: 'hunch' })}>
              Record a hunch
            </Button>
          }
        />
      ) : (
        <Card className="p-0 overflow-hidden divide-y divide-[var(--outline-variant)]/70">
          {hunches.map((h) => (
            <button
              key={h.entry_id}
              type="button"
              onClick={() => open({ name: 'detail', entryId: h.entry_id })}
              className="w-full min-h-[56px] px-4 py-3 text-left hover:bg-[var(--surface-variant)]/60 cursor-pointer"
            >
              <div className="text-sm font-medium text-[var(--fg)]">
                {summarizeEntrySnippet(h)}
              </div>
              <div className="text-xs text-[var(--muted)] mt-0.5">
                {describeOccurred(h.occurred, 'hunch')}
              </div>
            </button>
          ))}
        </Card>
      )}
    </div>
  );
}

export function SuggestionsView() {
  const { back, open, revision } = useGuna();
  const habits = useMemo(() => {
    void revision;
    return gunaStore.getHabits(false);
  }, [revision]);
  const review = useMemo(() => {
    void revision;
    return gunaStore.computeWeeklyReview();
  }, [revision]);
  const warnings = useMemo(() => {
    void revision;
    return gunaStore.computeIncompatibilityNotes();
  }, [revision]);

  return (
    <div className="space-y-6">
      <PageHeader
        title="Suggestions"
        subtitle="Small, reversible checks based on your local diary. Never medical advice."
        onBack={back}
      />

      {warnings.length > 0 && (
        <NoticeBox tone="warn" title="Pairing priors noticed">
          {warnings.map((w, i) => (
            <div key={`${w.entryId}-${i}`}>
              {w.title} ({formatShortDate(w.date)})
            </div>
          ))}
        </NoticeBox>
      )}

      <Card className="space-y-3">
        <h2 className="text-base font-semibold text-[var(--fg)]">Quick next steps</h2>
        <div className="space-y-2 text-sm text-[var(--muted)] leading-relaxed">
          {review.draftsWaiting > 0 && (
            <p>
              You have {review.draftsWaiting} unconfirmed draft{review.draftsWaiting === 1 ? '' : 's'} waiting for review before they enter Pulse or Patterns.
            </p>
          )}
          {review.sparseMeals > 0 && (
            <p>
              {review.sparseMeals} recent meal{review.sparseMeals === 1 ? ' was' : 's were'} saved quickly without dishes or portion. Add details anytime from Detail view.
            </p>
          )}
          <p>
            Active habits tracked: {habits.length}. Missing days stay unreported rather than counting as not done.
          </p>
        </div>
        <div className="flex flex-wrap gap-2 pt-1">
          <Button variant="secondary" onClick={() => open({ name: 'habits' })}>
            Open habits
          </Button>
          <Button variant="ghost" onClick={() => open({ name: 'guide' })}>
            Read recording guide
          </Button>
        </div>
      </Card>
    </div>
  );
}

export function IntakeView() {
  const { back } = useGuna();

  return (
    <div className="space-y-6">
      <PageHeader
        title="Passive intake preview"
        subtitle="Read-only preview of the optional Android notification/message intake design. Strictly disabled in this browser app."
        onBack={back}
      />

      <NoticeBox tone="neutral" title="Disabled by default · Zero network use">
        This web version cannot read notifications, SMS, WhatsApp, email, Health Connect, or watch sensors. No background collectors run here.
      </NoticeBox>

      <Card className="space-y-3">
        <h2 className="text-base font-semibold text-[var(--fg)]">Synthetic example (how review works)</h2>
        <p className="text-xs text-[var(--muted)]">
          Illustrative placeholder text only — nothing is stored or matched against your diary.
        </p>
        <div className="rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] p-3.5 text-sm space-y-1.5">
          <div className="font-medium text-[var(--fg)]">Draft candidate: Meal · source draft</div>
          <div className="text-xs text-[var(--muted)]">
            “Order confirmed: vegetable khichdi” · Exact timestamp unknown — stays unconfirmed until you review and assign a time.
          </div>
          <div className="text-xs text-[var(--muted)]">
            Excluded from Pulse, Patterns, stomach-state estimates, and meal counts until confirmed.
          </div>
        </div>
      </Card>
    </div>
  );
}
