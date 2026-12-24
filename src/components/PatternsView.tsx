import React, { useMemo, useState } from 'react';
import { ChevronRight } from 'lucide-react';
import { Card, FilterButton, PageHeader } from './Ui';
import {
  AGNI_DATA,
  DOSHA_CLOCK,
  KSHAYA_DATA,
  MAHAGUNAS_DATA,
  SEASONS_DATA,
  getCurrentSeasonInfo,
} from '../lib/catalogue';
import { gunaStore } from '../lib/store';
import { useGuna } from '../lib/useGuna';

type PatternTab = 'notes' | 'agni' | 'gunas' | 'seasons';

export function PatternsView() {
  const { open, revision } = useGuna();
  const [tab, setTab] = useState<PatternTab>('notes');

  const warnings = useMemo(() => gunaStore.computeIncompatibilityNotes(), [revision]);
  const variations = useMemo(() => gunaStore.computeFoodVariationsSummary().slice(0, 6), [revision]);
  const season = getCurrentSeasonInfo();

  return (
    <div className="space-y-6">
      <PageHeader
        title="Patterns"
        subtitle="Classical priors stay clearly separated from your own recorded observations."
      />

      <div className="flex flex-wrap gap-2">
        <FilterButton active={tab === 'notes'} onClick={() => setTab('notes')}>
          Observations
        </FilterButton>
        <FilterButton active={tab === 'agni'} onClick={() => setTab('agni')}>
          Agni & kṣaya
        </FilterButton>
        <FilterButton active={tab === 'gunas'} onClick={() => setTab('gunas')}>
          Guṇas of mind
        </FilterButton>
        <FilterButton active={tab === 'seasons'} onClick={() => setTab('seasons')}>
          Clock & seasons
        </FilterButton>
      </div>

      {tab === 'notes' && (
        <div className="space-y-5">
          <Card className="space-y-3">
            <div className="flex items-center justify-between gap-2">
              <h2 className="text-base font-semibold text-[var(--fg)]">Dish spice variations</h2>
              <button
                type="button"
                onClick={() => open({ name: 'food_variations' })}
                className="text-sm font-medium text-[var(--primary)] hover:underline cursor-pointer"
              >
                View all
              </button>
            </div>
            {variations.length === 0 ? (
              <p className="text-sm text-[var(--muted)]">
                Log meals with dish names or spice observations to compare occurrences here.
              </p>
            ) : (
              <ul className="divide-y divide-[var(--outline-variant)]">
                {variations.map((v) => (
                  <li key={v.dish}>
                    <button
                      type="button"
                      onClick={() => open({ name: 'food_variations', dish: v.dish })}
                      className="w-full min-h-[48px] py-2.5 flex items-center justify-between gap-3 text-left hover:bg-[var(--surface-variant)]/50 px-2 -mx-2 rounded-lg cursor-pointer"
                    >
                      <div>
                        <div className="text-sm font-medium text-[var(--fg)]">{v.dish}</div>
                        <div className="text-xs text-[var(--muted)] tabular-nums mt-0.5">
                          {v.totalMeals} meal{v.totalMeals === 1 ? '' : 's'}
                          {v.counts.more ? ` · ${v.counts.more} spicier` : ''}
                          {v.counts.usual ? ` · ${v.counts.usual} usual` : ''}
                          {v.counts.less ? ` · ${v.counts.less} milder` : ''}
                        </div>
                      </div>
                      <ChevronRight className="h-4 w-4 text-[var(--muted)] shrink-0" aria-hidden="true" />
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </Card>

          <Card className="space-y-3">
            <h2 className="text-base font-semibold text-[var(--fg)]">
              Food pairing priors (exact meals only)
            </h2>
            {warnings.length === 0 ? (
              <p className="text-sm text-[var(--muted)]">
                No exact-timed meals currently match classical viruddha pairing priors.
              </p>
            ) : (
              <ul className="divide-y divide-[var(--outline-variant)]">
                {warnings.map((w) => (
                  <li key={`${w.entryId}-${w.title}`} className="py-3 flex flex-wrap items-start justify-between gap-2">
                    <div className="max-w-[60ch]">
                      <div className="text-sm font-medium text-[var(--fg)]">{w.title}</div>
                      <div className="text-xs text-[var(--muted)] mt-0.5">
                        {w.date} · {w.detail}
                      </div>
                    </div>
                    <button
                      type="button"
                      onClick={() => open({ name: 'detail', entryId: w.entryId })}
                      className="text-xs font-medium text-[var(--primary)] hover:underline cursor-pointer"
                    >
                      Open meal
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </Card>

          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <Card>
              <h3 className="text-sm font-semibold text-[var(--fg)]">Weekly review</h3>
              <p className="text-xs text-[var(--muted)] mt-1">
                Seven-day summary of coverage, sleep, mood, and sparse meals.
              </p>
              <button
                type="button"
                onClick={() => open({ name: 'weekly_review' })}
                className="mt-3 text-sm font-medium text-[var(--primary)] hover:underline cursor-pointer"
              >
                Open weekly review
              </button>
            </Card>
            <Card>
              <h3 className="text-sm font-semibold text-[var(--fg)]">What the data says</h3>
              <p className="text-xs text-[var(--muted)] mt-1">
                Explore claims, comparisons, and hunches with full provenance.
              </p>
              <button
                type="button"
                onClick={() => open({ name: 'claims' })}
                className="mt-3 text-sm font-medium text-[var(--primary)] hover:underline cursor-pointer"
              >
                Open claims
              </button>
            </Card>
          </div>
        </div>
      )}

      {tab === 'agni' && (
        <div className="space-y-5">
          <Card className="space-y-3">
            <h2 className="text-base font-semibold text-[var(--fg)]">Four states of agni</h2>
            <p className="text-xs text-[var(--muted)]">Source: {AGNI_DATA.source}</p>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 pt-1">
              {AGNI_DATA.states.map((s) => (
                <div
                  key={s.id}
                  className="rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] p-3.5"
                >
                  <div className="text-sm font-semibold text-[var(--fg)]">
                    {s.sanskrit} · {s.english}
                  </div>
                  <div className="text-xs text-[var(--muted)] mt-1">
                    {s.dosha ? `Associated with ${s.dosha}` : 'Balanced baseline'} · {s.source}
                  </div>
                </div>
              ))}
            </div>
          </Card>

          <Card className="space-y-3">
            <h2 className="text-base font-semibold text-[var(--fg)]">Doṣa kṣaya (running low)</h2>
            <p className="text-sm text-[var(--muted)] leading-relaxed">{KSHAYA_DATA.rule.english}</p>
            <div className="grid grid-cols-1 md:grid-cols-3 gap-3 pt-1">
              {(['vata', 'pitta', 'kapha'] as const).map((d) => (
                <div
                  key={d}
                  className="rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] p-3.5"
                >
                  <div className="text-sm font-semibold text-[var(--fg)] capitalize mb-2">{d}</div>
                  <ul className="space-y-1 text-xs text-[var(--muted)]">
                    {KSHAYA_DATA.functions[d].slice(0, 6).map((fn) => (
                      <li key={fn.id}>
                        <span className="text-[var(--fg)]">{fn.sanskrit}</span> — {fn.english}
                      </li>
                    ))}
                  </ul>
                </div>
              ))}
            </div>
          </Card>
        </div>
      )}

      {tab === 'gunas' && (
        <Card className="space-y-4">
          <h2 className="text-base font-semibold text-[var(--fg)]">Three guṇas of mind</h2>
          <p className="text-xs text-[var(--muted)] leading-relaxed">
            Reference only — Guna never assigns a fixed constitution type. Source: {MAHAGUNAS_DATA.source}
          </p>
          <div className="space-y-3">
            {MAHAGUNAS_DATA.gunas.map((g) => (
              <div
                key={g.id}
                className="rounded-xl border border-[var(--outline-variant)] bg-[var(--surface)] p-4"
              >
                <div className="text-sm font-semibold text-[var(--fg)]">
                  {g.sanskrit} · {g.english}
                </div>
                <div className="text-xs text-[var(--muted)] mt-1">
                  {g.signs.map((s) => s.english).join(' · ')}
                </div>
              </div>
            ))}
          </div>
        </Card>
      )}

      {tab === 'seasons' && (
        <div className="space-y-5">
          <Card className="space-y-3">
            <h2 className="text-base font-semibold text-[var(--fg)]">
              Current season: {season.iast} ({season.english})
            </h2>
            <p className="text-xs text-[var(--muted)]">{SEASONS_DATA.source}</p>
            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-3 pt-1">
              {SEASONS_DATA.seasons.map((s) => (
                <div
                  key={s.id}
                  className={`rounded-xl border p-3.5 ${
                    s.id === season.id
                      ? 'border-[var(--primary)] bg-[var(--primary-container)] text-[var(--on-primary-container)]'
                      : 'border-[var(--outline-variant)] bg-[var(--surface)] text-[var(--fg)]'
                  }`}
                >
                  <div className="text-sm font-semibold">
                    {s.iast} · {s.english}
                  </div>
                  <div className="text-xs opacity-85 mt-1 tabular-nums">
                    Starts {s.default_start} · {s.months.join(', ')}
                  </div>
                </div>
              ))}
            </div>
          </Card>

          <Card className="space-y-2.5">
            <h2 className="text-base font-semibold text-[var(--fg)]">Doṣa clock</h2>
            <p className="text-xs text-[var(--muted)]">
              Order: {DOSHA_CLOCK.order.join(' → ')} ({DOSHA_CLOCK.source})
            </p>
            <ul className="divide-y divide-[var(--outline-variant)] text-sm">
              {DOSHA_CLOCK.cycles.map((c) => (
                <li key={c.id} className="py-2 flex justify-between gap-4">
                  <span className="font-medium capitalize text-[var(--fg)]">{c.id}</span>
                  <span className="text-[var(--muted)] text-xs text-right">{c.english}</span>
                </li>
              ))}
            </ul>
          </Card>
        </div>
      )}
    </div>
  );
}
