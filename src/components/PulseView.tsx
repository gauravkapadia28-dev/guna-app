import React, { useMemo } from 'react';
import { ChevronRight } from 'lucide-react';
import { Card, PageHeader } from './Ui';
import { gunaStore } from '../lib/store';
import { describeOccurred, formatShortDate } from '../lib/time';
import { useGuna } from '../lib/useGuna';
import type { PulseDay } from '../types/guna';

/**
 * Pulse rolling baselines (H02b / H05a):
 * - Main-night sleep hours, quality, and awakenings derive strictly from the same winning exact positive interval.
 * - Missing days render as hollow gaps (never interpolated or treated as zero).
 * - Separate sleep impressions, naps, and approximate sleeps appear below as clickable `otherSleepReports`.
 */
export function PulseView() {
  const { open, revision } = useGuna();
  const days = useMemo(() => gunaStore.computePulse(14), [revision]);

  const sleepVals = days.map((d) => d.sleepHours).filter((v): v is number => v !== null);
  const moodVals = days.map((d) => d.mood).filter((v): v is number => v !== null);
  const avgSleep = sleepVals.length
    ? (sleepVals.reduce((a, b) => a + b, 0) / sleepVals.length).toFixed(1)
    : '—';
  const avgMood = moodVals.length
    ? (moodVals.reduce((a, b) => a + b, 0) / moodVals.length).toFixed(1)
    : '—';

  const recentFirst = useMemo(() => [...days].reverse(), [days]);

  return (
    <div className="space-y-6">
      <PageHeader
        title="Pulse"
        subtitle="Past 14 days. Missing days stay hollow gaps — never filled as zero. Separate sleep reports stay independently visible."
      />

      <div className="grid grid-cols-1 md:grid-cols-2 gap-5">
        <Card>
          <div className="flex items-baseline justify-between gap-2 mb-3">
            <div>
              <h2 className="text-base font-semibold text-[var(--fg)]">Sleep hours</h2>
              <p className="text-xs text-[var(--muted)]">Exact main nights only ({sleepVals.length} of 14)</p>
            </div>
            <span className="text-2xl font-semibold tabular-nums text-[var(--fg)]">
              {avgSleep}
              {avgSleep !== '—' && <span className="text-sm font-normal text-[var(--muted)] ml-1">h avg</span>}
            </span>
          </div>
          <SparkSeries
            values={days.map((d) => d.sleepHours)}
            labels={days.map((d) => d.date.slice(5))}
            min={0}
            max={10}
            color="var(--primary)"
          />
        </Card>

        <Card>
          <div className="flex items-baseline justify-between gap-2 mb-3">
            <div>
              <h2 className="text-base font-semibold text-[var(--fg)]">Mood</h2>
              <p className="text-xs text-[var(--muted)]">Scale −3 to +3 ({moodVals.length} of 14)</p>
            </div>
            <span className="text-2xl font-semibold tabular-nums text-[var(--fg)]">
              {avgMood !== '—' && Number(avgMood) > 0 ? `+${avgMood}` : avgMood}
            </span>
          </div>
          <SparkSeries
            values={days.map((d) => d.mood)}
            labels={days.map((d) => d.date.slice(5))}
            min={-3}
            max={3}
            color="var(--secondary)"
            showZeroLine
          />
        </Card>
      </div>

      <Card>
        <h2 className="text-base font-semibold text-[var(--fg)] mb-3">Daily sleep & check-in rows</h2>
        <ul className="divide-y divide-[var(--outline-variant)]">
          {recentFirst.map((day: PulseDay) => (
            <li key={day.date} className="py-3.5 space-y-2">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <div className="text-sm font-medium text-[var(--fg)]">{formatShortDate(day.date)}</div>
                  <div className="text-xs text-[var(--muted)] mt-0.5 tabular-nums flex flex-wrap gap-x-2">
                    {day.sleepHours !== null ? (
                      <>
                        <span>{day.sleepHours} h</span>
                        <span>·</span>
                        <span>
                          {day.sleepQuality !== null ? `Rested ${day.sleepQuality}/5` : 'Restedness unreported'}
                        </span>
                        {day.sleepAwakenings !== null && (
                          <>
                            <span>·</span>
                            <span>{day.sleepAwakenings} wake{day.sleepAwakenings === 1 ? '' : 's'}</span>
                          </>
                        )}
                      </>
                    ) : day.missingReason === 'nap_only' ? (
                      <span>Nap only · no main night interval</span>
                    ) : day.missingReason === 'interval_unknown' ? (
                      <span>Sleep times unknown</span>
                    ) : (
                      <span>No sleep logged</span>
                    )}
                  </div>
                </div>

                <div className="flex items-center gap-3 text-xs tabular-nums">
                  <span className="text-[var(--muted)]">
                    Mood {day.mood !== null ? (day.mood > 0 ? `+${day.mood.toFixed(1)}` : day.mood.toFixed(1)) : '—'}
                  </span>
                  {day.sleepEntryId && (
                    <button
                      type="button"
                      onClick={() => open({ name: 'detail', entryId: day.sleepEntryId! })}
                      className="text-[var(--primary)] font-medium hover:underline cursor-pointer"
                    >
                      Open night
                    </button>
                  )}
                </div>
              </div>

              {day.otherSleepReports.length > 0 && (
                <div className="space-y-1.5 pl-3">
                  {day.otherSleepReports.map((rep) => (
                    <button
                      key={rep.entryId}
                      type="button"
                      onClick={() => open({ name: 'detail', entryId: rep.entryId })}
                      className="w-full min-h-[40px] rounded-lg border border-[var(--outline-variant)] bg-[var(--surface)] px-3 py-1.5 flex items-center justify-between gap-2 text-left text-xs hover:bg-[var(--surface-variant)] cursor-pointer"
                    >
                      <span className="text-[var(--fg)]">
                        {rep.nap ? 'Nap' : 'Separate report'}
                        {rep.quality !== null ? ` · Rested ${rep.quality}/5` : ''}
                        {rep.awakenings !== null ? ` · ${rep.awakenings} wake${rep.awakenings === 1 ? '' : 's'}` : ''}
                        <span className="text-[var(--muted)] ml-1.5">
                          ({describeOccurred(rep.occurred, 'sleep')})
                        </span>
                      </span>
                      <ChevronRight className="h-3.5 w-3.5 text-[var(--muted)] shrink-0" aria-hidden="true" />
                    </button>
                  ))}
                </div>
              )}
            </li>
          ))}
        </ul>
      </Card>
    </div>
  );
}

function SparkSeries({
  values,
  labels,
  min,
  max,
  color,
  showZeroLine,
}: {
  values: (number | null)[];
  labels: string[];
  min: number;
  max: number;
  color: string;
  showZeroLine?: boolean;
}) {
  const w = 420;
  const h = 112;
  const padX = 16;
  const padY = 14;
  const innerW = w - padX * 2;
  const innerH = h - padY * 2;
  const stepX = values.length > 1 ? innerW / (values.length - 1) : 0;

  const yFor = (val: number) => padY + innerH - ((val - min) / (max - min)) * innerH;

  // Build disconnected line segments so missing days stay true gaps!
  const segments: string[] = [];
  let activeSeg: string[] = [];
  values.forEach((v, i) => {
    if (v === null) {
      if (activeSeg.length > 1) segments.push(activeSeg.join(' '));
      activeSeg = [];
      return;
    }
    activeSeg.push(`${padX + i * stepX},${yFor(v)}`);
  });
  if (activeSeg.length > 1) segments.push(activeSeg.join(' '));

  return (
    <div>
      <svg viewBox={`0 0 ${w} ${h}`} className="w-full h-28 overflow-visible" role="img" aria-label="14-day baseline chart">
        {showZeroLine && (
          <line
            x1={padX}
            y1={yFor(0)}
            x2={w - padX}
            y2={yFor(0)}
            stroke="var(--outline-variant)"
            strokeDasharray="4 4"
            strokeWidth="1"
          />
        )}
        {segments.map((pts, i) => (
          <polyline
            key={i}
            points={pts}
            fill="none"
            stroke={color}
            strokeWidth="2.2"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        ))}
        {values.map((v, i) => {
          const x = padX + i * stepX;
          if (v === null) {
            return (
              <circle
                key={i}
                cx={x}
                cy={h - 6}
                r="2.8"
                fill="none"
                stroke="var(--outline)"
                strokeWidth="1.2"
                opacity="0.6"
              />
            );
          }
          return (
            <circle key={i} cx={x} cy={yFor(v)} r="3.8" fill={color} stroke="var(--surface-card)" strokeWidth="1.5" />
          );
        })}
      </svg>
      <div className="flex justify-between text-[11px] text-[var(--muted)] tabular-nums mt-1">
        <span>{labels[0]}</span>
        <span>{labels[Math.floor(labels.length / 2)]}</span>
        <span>{labels[labels.length - 1]}</span>
      </div>
    </div>
  );
}
