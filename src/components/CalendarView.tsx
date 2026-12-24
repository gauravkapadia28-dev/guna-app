import React, { useMemo, useState } from 'react';
import { ChevronLeft, ChevronRight, Plus } from 'lucide-react';
import { Button, Card, PageHeader } from './Ui';
import { getKindLabel } from '../lib/catalogue';
import { gunaStore, summarizeEntrySnippet } from '../lib/store';
import {
  describeOccurred,
  formatMonthYear,
  formatShortDate,
  getMonthCalendarDays,
  parseLocalDateIso,
  todayLogicalDate,
} from '../lib/time';
import { useGuna } from '../lib/useGuna';

const WEEKDAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

/**
 * C1 Calendar view:
 * - Applies configured rollover hour consistently.
 * - Shows exact positive-interval continuations (`↳ <Kind>`).
 * - Continuation-only days stay `state = 'unknown'` rather than inflating coverage.
 */
export function CalendarView({ initialDate }: { initialDate?: string }) {
  const { back, open, settings, revision } = useGuna();
  const today = todayLogicalDate(settings.rolloverHour);
  const startDate = initialDate ?? today;
  const startDt = parseLocalDateIso(startDate);

  const [year, setYear] = useState(startDt.getFullYear());
  const [month, setMonth] = useState(startDt.getMonth());
  const [selectedDate, setSelectedDate] = useState(startDate);

  const cells = useMemo(() => getMonthCalendarDays(year, month), [year, month]);
  const monthData = useMemo(
    () => gunaStore.computeCalendarMonth(year, month),
    [year, month, revision, settings.rolloverHour],
  );

  const selected = monthData.get(selectedDate);

  const shiftMonth = (delta: number) => {
    const dt = new Date(year, month + delta, 1);
    setYear(dt.getFullYear());
    setMonth(dt.getMonth());
  };

  return (
    <div className="space-y-6">
      <PageHeader
        title="Calendar"
        subtitle={`Logical day rolls over at ${String(settings.rolloverHour).padStart(2, '0')}:00. Overnight exact intervals show as continuations.`}
        onBack={back}
      />

      <Card className="space-y-4">
        <div className="flex items-center justify-between gap-2">
          <button
            type="button"
            onClick={() => shiftMonth(-1)}
            aria-label="Previous month"
            className="h-11 w-11 flex items-center justify-center rounded-xl border border-[var(--outline-variant)] hover:bg-[var(--surface-variant)] cursor-pointer"
          >
            <ChevronLeft className="h-5 w-5" aria-hidden="true" />
          </button>
          <h2 className="text-lg font-semibold text-[var(--fg)]">{formatMonthYear(year, month)}</h2>
          <button
            type="button"
            onClick={() => shiftMonth(1)}
            aria-label="Next month"
            className="h-11 w-11 flex items-center justify-center rounded-xl border border-[var(--outline-variant)] hover:bg-[var(--surface-variant)] cursor-pointer"
          >
            <ChevronRight className="h-5 w-5" aria-hidden="true" />
          </button>
        </div>

        <div className="grid grid-cols-7 gap-1 text-center text-xs font-medium text-[var(--muted)]">
          {WEEKDAYS.map((w) => (
            <div key={w} className="py-1.5">
              {w}
            </div>
          ))}
        </div>

        <div className="grid grid-cols-7 gap-1.5">
          {cells.map((iso, i) => {
            if (!iso) return <div key={`pad-${i}`} />;
            const data = monthData.get(iso);
            const isSelected = iso === selectedDate;
            const isToday = iso === today;
            const dayNum = parseInt(iso.slice(8, 10), 10);
            const entryCount = data?.entries.length ?? 0;
            const contCount = data?.continuations.length ?? 0;

            return (
              <button
                key={iso}
                type="button"
                onClick={() => setSelectedDate(iso)}
                className={`min-h-[54px] rounded-xl border p-1.5 flex flex-col items-start justify-between text-left transition-colors cursor-pointer ${
                  isSelected
                    ? 'border-[var(--primary)] bg-[var(--primary-container)] text-[var(--on-primary-container)]'
                    : isToday
                      ? 'border-[var(--secondary)] bg-[var(--surface-elevated)] text-[var(--fg)]'
                      : 'border-[var(--outline-variant)]/60 bg-[var(--surface)] text-[var(--fg)] hover:bg-[var(--surface-variant)]'
                }`}
              >
                <span className="text-xs font-semibold tabular-nums">{dayNum}</span>
                <span className="text-[10px] leading-tight opacity-85 truncate w-full tabular-nums">
                  {entryCount > 0 ? `${entryCount} logged` : contCount > 0 ? `↳ ${contCount}` : ''}
                </span>
              </button>
            );
          })}
        </div>
      </Card>

      {/* Day detail panel */}
      <Card className="space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-lg font-semibold text-[var(--fg)]">{formatShortDate(selectedDate)}</h2>
            <p className="text-xs text-[var(--muted)] mt-0.5">
              {selected?.state === 'has_entries'
                ? `${selected.entries.length} entr${selected.entries.length === 1 ? 'y' : 'ies'}`
                : selected?.state === 'unknown'
                  ? 'Continuation only — no new entries logged on this day'
                  : 'No entries recorded'}
            </p>
          </div>
          <Button
            variant="secondary"
            onClick={() => open({ name: 'form', kind: 'food', date: selectedDate })}
          >
            <Plus className="h-4 w-4" aria-hidden="true" />
            <span>Add for day</span>
          </Button>
        </div>

        {selected && selected.continuations.length > 0 && (
          <div className="space-y-2">
            <div className="text-xs font-medium text-[var(--muted)]">Continued from earlier</div>
            {selected.continuations.map((c) => (
              <button
                key={`${c.entryId}-${c.continuedFrom}`}
                type="button"
                onClick={() => open({ name: 'detail', entryId: c.entryId })}
                className="w-full min-h-[48px] rounded-xl border border-dashed border-[var(--outline-variant)] bg-[var(--surface)] px-3.5 py-2.5 text-left hover:bg-[var(--surface-variant)] cursor-pointer"
              >
                <div className="text-sm font-medium text-[var(--fg)]">↳ {c.label}</div>
                <div className="text-xs text-[var(--muted)] mt-0.5">
                  Started {formatShortDate(c.continuedFrom)} · {describeOccurred(c.occurred, c.kind)}
                </div>
              </button>
            ))}
          </div>
        )}

        {selected && selected.entries.length > 0 && (
          <ul className="divide-y divide-[var(--outline-variant)]">
            {selected.entries.map((entry) => (
              <li key={entry.entry_id}>
                <button
                  type="button"
                  onClick={() => open({ name: 'detail', entryId: entry.entry_id })}
                  className="w-full min-h-[54px] py-2.5 flex items-center justify-between gap-3 text-left hover:bg-[var(--surface-variant)]/50 px-2 -mx-2 rounded-lg cursor-pointer"
                >
                  <div className="min-w-0">
                    <div className="text-sm font-medium text-[var(--fg)]">
                      {getKindLabel(entry.kind)}
                      {!entry.confirmed && <span className="ml-1.5 text-xs text-[var(--secondary)]">· Draft</span>}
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
