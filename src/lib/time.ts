import type { DayPart, EntryVersion, Occurred } from '../types/guna';

export const DEFAULT_ROLLOVER_HOUR = 3;

export const DAY_PART_BOUNDS: Record<DayPart, { startHour: number; endHour: number; label: string }> = {
  morning: { startHour: 5, endHour: 12, label: 'Morning' },
  midday: { startHour: 12, endHour: 16, label: 'Midday' },
  evening: { startHour: 16, endHour: 21, label: 'Evening' },
  night: { startHour: 21, endHour: 5, label: 'Night' },
};

export const DAY_PARTS: DayPart[] = ['morning', 'midday', 'evening', 'night'];

export function localTimeZone(): string {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
  } catch {
    return 'UTC';
  }
}

export function pad2(n: number): string {
  return String(Math.floor(Math.abs(n))).padStart(2, '0');
}

export function toLocalDateIso(date: Date): string {
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`;
}

export function toLocalTimeHHMM(date: Date): string {
  return `${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}

export function parseLocalDateIso(iso: string): Date {
  const [y, m, d] = iso.split('-').map((n) => parseInt(n, 10));
  return new Date(y, (m || 1) - 1, d || 1, 0, 0, 0, 0);
}

export function addDaysIso(dateIso: string, delta: number): string {
  const dt = parseLocalDateIso(dateIso);
  dt.setDate(dt.getDate() + delta);
  return toLocalDateIso(dt);
}

export function logicalDateFromInstant(
  instantIso: string,
  rolloverHour: number = DEFAULT_ROLLOVER_HOUR,
): string {
  const d = new Date(instantIso);
  if (Number.isNaN(d.getTime())) return toLocalDateIso(new Date());
  const shifted = new Date(d.getTime() - rolloverHour * 60 * 60 * 1000);
  return toLocalDateIso(shifted);
}

export function todayLogicalDate(rolloverHour: number = DEFAULT_ROLLOVER_HOUR): string {
  return logicalDateFromInstant(new Date().toISOString(), rolloverHour);
}

/** Half-open logical day window [startMs, endMs) aligned with rolloverHour. */
export function logicalDayBoundsMs(
  dateIso: string,
  rolloverHour: number = DEFAULT_ROLLOVER_HOUR,
): { startMs: number; endMs: number; startIso: string; endIso: string } {
  const base = parseLocalDateIso(dateIso);
  base.setHours(rolloverHour, 0, 0, 0);
  const next = new Date(base.getTime());
  next.setDate(next.getDate() + 1);
  return {
    startMs: base.getTime(),
    endMs: next.getTime(),
    startIso: base.toISOString(),
    endIso: next.toISOString(),
  };
}

export function currentDayPart(date: Date = new Date()): DayPart {
  const h = date.getHours();
  if (h >= 5 && h < 12) return 'morning';
  if (h >= 12 && h < 16) return 'midday';
  if (h >= 16 && h < 21) return 'evening';
  return 'night';
}

export function buildOccurredFromNow(): Occurred {
  const now = new Date();
  now.setMilliseconds(0);
  const iso = now.toISOString();
  return { start: iso, end: iso, precision: 'exact', tz: localTimeZone() };
}

export function buildOccurredExact(dateIso: string, timeHHMM: string): Occurred {
  const [h, m] = timeHHMM.split(':').map((x) => parseInt(x, 10));
  const dt = parseLocalDateIso(dateIso);
  dt.setHours(h || 0, m || 0, 0, 0);
  const iso = dt.toISOString();
  return { start: iso, end: iso, precision: 'exact', tz: localTimeZone() };
}

export function buildOccurredAround(dateIso: string, timeHHMM: string): Occurred {
  const [h, m] = timeHHMM.split(':').map((x) => parseInt(x, 10));
  const dt = parseLocalDateIso(dateIso);
  dt.setHours(h || 0, m || 0, 0, 0);
  const start = new Date(dt.getTime() - 15 * 60 * 1000);
  const end = new Date(dt.getTime() + 15 * 60 * 1000);
  return {
    start: start.toISOString(),
    end: end.toISOString(),
    precision: 'within_30min',
    tz: localTimeZone(),
  };
}

export function buildOccurredForPart(dateIso: string, part: DayPart): Occurred {
  const spec = DAY_PART_BOUNDS[part];
  const start = parseLocalDateIso(dateIso);
  start.setHours(spec.startHour, 0, 0, 0);
  const end = parseLocalDateIso(dateIso);
  if (spec.endHour < spec.startHour) {
    end.setDate(end.getDate() + 1);
  }
  end.setHours(spec.endHour, 0, 0, 0);
  return {
    start: start.toISOString(),
    end: end.toISOString(),
    precision: 'part_of_day',
    tz: localTimeZone(),
  };
}

export function buildOccurredInterval(
  endDateIso: string,
  fromHHMM: string,
  toHHMM: string,
  approximate: boolean,
): Occurred | null {
  if (!fromHHMM || !toHHMM) return null;
  const [fh, fm] = fromHHMM.split(':').map((x) => parseInt(x, 10));
  const [th, tm] = toHHMM.split(':').map((x) => parseInt(x, 10));
  const fromMin = (fh || 0) * 60 + (fm || 0);
  const toMin = (th || 0) * 60 + (tm || 0);
  const startDateIso = fromMin > toMin ? addDaysIso(endDateIso, -1) : endDateIso;
  const start = parseLocalDateIso(startDateIso);
  start.setHours(fh || 0, fm || 0, 0, 0);
  const end = parseLocalDateIso(endDateIso);
  end.setHours(th || 0, tm || 0, 0, 0);
  if (end.getTime() <= start.getTime()) return null;
  const durationMin = (end.getTime() - start.getTime()) / 60000;
  if (approximate && durationMin <= 30) return null;
  return {
    start: start.toISOString(),
    end: end.toISOString(),
    precision: approximate ? 'within_30min' : 'exact',
    tz: localTimeZone(),
  };
}

export function buildOccurredDaySpan(fromDateIso: string, toDateIso: string): Occurred | null {
  if (toDateIso < fromDateIso) return null;
  const start = parseLocalDateIso(fromDateIso);
  const end = parseLocalDateIso(addDaysIso(toDateIso, 1));
  return {
    start: start.toISOString(),
    end: end.toISOString(),
    precision: 'day_span',
    tz: localTimeZone(),
  };
}

export function partOfDayForOccurred(occ: Occurred): DayPart | null {
  if (occ.precision !== 'part_of_day') return null;
  const s = new Date(occ.start);
  const e = new Date(occ.end);
  if (Number.isNaN(s.getTime()) || Number.isNaN(e.getTime())) return null;
  const sh = s.getHours();
  const eh = e.getHours();
  const sm = s.getMinutes();
  const em = e.getMinutes();
  if (sm !== 0 || em !== 0) return null;
  return DAY_PARTS.find((p) => DAY_PART_BOUNDS[p].startHour === sh && DAY_PART_BOUNDS[p].endHour === eh) || null;
}

export function formatShortDate(dateIso: string): string {
  const dt = parseLocalDateIso(dateIso);
  return dt.toLocaleDateString(undefined, { weekday: 'short', month: 'short', day: 'numeric' });
}

export function formatMonthYear(year: number, monthIndex: number): string {
  const dt = new Date(year, monthIndex, 1);
  return dt.toLocaleDateString(undefined, { month: 'long', year: 'numeric' });
}

export function formatDuration(ms: number): string {
  const totalMin = Math.max(0, Math.round(ms / 60000));
  const h = Math.floor(totalMin / 60);
  const m = totalMin % 60;
  if (h === 0) return `${m}m`;
  if (m === 0) return `${h}h`;
  return `${h}h ${m}m`;
}

export function hasPreciseSleepInterval(entry: EntryVersion): boolean {
  if (entry.kind !== 'sleep') return false;
  if (entry.occurred.precision !== 'exact') return false;
  const startMs = Date.parse(entry.occurred.start);
  const endMs = Date.parse(entry.occurred.end);
  return Number.isFinite(startMs) && Number.isFinite(endMs) && endMs > startMs;
}

/**
 * Human description of occurred time following revised Review A2:
 * - Never invents elapsed duration for `within_30min` intervals; displays approximate bounds only.
 * - Keeps `part_of_day` qualified as a part label (e.g. "Night") rather than continuous duration.
 */
export function describeOccurred(occ: Occurred, kind?: string): string {
  const s = new Date(occ.start);
  const e = new Date(occ.end);
  if (Number.isNaN(s.getTime()) || Number.isNaN(e.getTime())) return 'Time unknown';
  const sDate = toLocalDateIso(s);
  const eDate = toLocalDateIso(e);
  const sTime = toLocalTimeHHMM(s);
  const eTime = toLocalTimeHHMM(e);
  const durMs = e.getTime() - s.getTime();
  const durMin = durMs / 60000;

  if (occ.precision === 'day_span') {
    const inclusiveEnd = addDaysIso(eDate, -1);
    return sDate === inclusiveEnd
      ? `All day · ${formatShortDate(sDate)}`
      : `${formatShortDate(sDate)} – ${formatShortDate(inclusiveEnd)}`;
  }

  if (occ.precision === 'part_of_day') {
    const part = partOfDayForOccurred(occ);
    if (part) {
      return `${formatShortDate(sDate)} · ${DAY_PART_BOUNDS[part].label}`;
    }
    const endMinus1 = new Date(e.getTime() - 1000);
    return `${formatShortDate(sDate)} ${sTime} – ${formatShortDate(toLocalDateIso(endMinus1))} ${eTime}`;
  }

  if (occ.precision === 'within_30min') {
    if (durMin <= 30.5) {
      const mid = new Date((s.getTime() + e.getTime()) / 2);
      return `${formatShortDate(toLocalDateIso(mid))} · around ${toLocalTimeHHMM(mid)}`;
    }
    if (kind === 'sleep') {
      // Revised A2: approximate bounds only, no invented elapsed sleep duration.
      return sDate === eDate
        ? `${formatShortDate(sDate)} · approx. ${sTime}–${eTime}`
        : `Approx. ${formatShortDate(sDate)} ${sTime} – ${formatShortDate(eDate)} ${eTime}`;
    }
    return sDate === eDate
      ? `${formatShortDate(sDate)} · approx. ${sTime}–${eTime}`
      : `Approx. ${formatShortDate(sDate)} ${sTime} – ${formatShortDate(eDate)} ${eTime}`;
  }

  // exact
  if (durMs <= 0) {
    return `${formatShortDate(sDate)} · ${sTime}`;
  }
  const durLabel = formatDuration(durMs);
  return sDate === eDate
    ? `${formatShortDate(sDate)} · ${sTime}–${eTime} (${durLabel})`
    : `${formatShortDate(sDate)} ${sTime} – ${formatShortDate(eDate)} ${eTime} (${durLabel})`;
}

export function isOccurredInFuture(occ: Occurred, nowMs: number = Date.now()): boolean {
  const startMs = Date.parse(occ.start);
  const endMs = Date.parse(occ.end);
  if (occ.precision === 'exact' && endMs > startMs) {
    return endMs > nowMs;
  }
  if (occ.precision === 'within_30min') {
    const mid = (startMs + endMs) / 2;
    return endMs - startMs <= 31 * 60000 ? mid > nowMs : endMs > nowMs;
  }
  return startMs > nowMs;
}

export function isOccurredBackfilled(
  occ: Occurred,
  rolloverHour: number = DEFAULT_ROLLOVER_HOUR,
  nowIso: string = new Date().toISOString(),
): boolean {
  const occLogical = logicalDateFromInstant(occ.start, rolloverHour);
  const nowLogical = logicalDateFromInstant(nowIso, rolloverHour);
  return occLogical < nowLogical;
}

export function formatLoggedRelative(loggedAtIso: string): string {
  const ms = Date.parse(loggedAtIso);
  if (!Number.isFinite(ms)) return '';
  const dt = new Date(ms);
  return `${formatShortDate(toLocalDateIso(dt))} · ${toLocalTimeHHMM(dt)}`;
}

export function getMonthCalendarDays(year: number, monthIndex: number): (string | null)[] {
  const first = new Date(year, monthIndex, 1);
  // Start week on Monday (0 = Mon, 6 = Sun)
  const startPad = (first.getDay() + 6) % 7;
  const daysInMonth = new Date(year, monthIndex + 1, 0).getDate();
  const cells: (string | null)[] = [];
  for (let i = 0; i < startPad; i++) cells.push(null);
  for (let d = 1; d <= daysInMonth; d++) {
    cells.push(`${year}-${pad2(monthIndex + 1)}-${pad2(d)}`);
  }
  while (cells.length % 7 !== 0) cells.push(null);
  return cells;
}
