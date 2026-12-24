import {
  FOOD_PORTIONS,
  getKindLabel,
  getFoodVariations,
  humanise,
  isValidLegacyFoodPayload,
  normalizeFoodItemList,
  validatePayloadForKind,
  variationPhrase,
} from './catalogue';
import {
  DEFAULT_ROLLOVER_HOUR,
  addDaysIso,
  describeOccurred,
  hasPreciseSleepInterval,
  localTimeZone,
  logicalDateFromInstant,
  logicalDayBoundsMs,
  parseLocalDateIso,
  toLocalDateIso,
  todayLogicalDate,
} from './time';
import type {
  CalendarContinuation,
  CalendarDayData,
  DiaryActionReceipt,
  DiarySearchQuery,
  DiarySearchResponse,
  DiarySearchResult,
  EntryPayload,
  EntrySource,
  EntryVersion,
  HabitItem,
  Occurred,
  OtherSleepReport,
  PendingDiaryAction,
  PulseDay,
  SaveMealResponse,
  StoreResult,
  TimeShape,
  UserSettings,
  WakeBout,
} from '../types/guna';

export const STORE_STORAGE_KEY = 'guna.diary.v14';
export const PENDING_ACTIONS_KEY = 'guna.pending_diary_actions.v1';

interface PersistedDiaryState {
  schemaVersion: 14;
  dbInstanceId: string;
  entries: EntryVersion[];
  receipts: Record<string, DiaryActionReceipt>; // keyed by actionId (mirrors local_state diary_action:<id>)
  habits: HabitItem[];
  settings: UserSettings;
  nextSeq: number;
}

export const DEFAULT_SETTINGS: UserSettings = {
  themeMode: 'system',
  rolloverHour: DEFAULT_ROLLOVER_HOUR,
  privateModeDefault: false,
  excludedKindsDefault: [],
  foodLevel: 'minimal',
  homeLand: null,
  intakeEnabled: false,
};

function randomId(prefix: string): string {
  try {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
      return `${prefix}-${crypto.randomUUID()}`;
    }
  } catch {
    // Fallback below
  }
  return `${prefix}-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

export function newDiaryActionId(): string {
  return randomId('act');
}

export function newRecapRowKey(): string {
  return randomId('row');
}

function stableHash(input: string): string {
  let h = 2166136261;
  for (let i = 0; i < input.length; i++) {
    h ^= input.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return (h >>> 0).toString(16).padStart(8, '0');
}

export function deriveTimeShape(occ: Occurred): TimeShape {
  if (occ.precision === 'day_span') return 'day_span';
  if (occ.precision === 'part_of_day') return 'part_of_day';
  const s = Date.parse(occ.start);
  const e = Date.parse(occ.end);
  if (Number.isFinite(s) && Number.isFinite(e) && e > s) return 'interval';
  return 'instant';
}

function buildSampleSeed(): { entries: EntryVersion[]; habits: HabitItem[] } {
  const tz = localTimeZone();
  const today = todayLogicalDate(DEFAULT_ROLLOVER_HOUR);
  const isoAt = (dayOffset: number, h: number, m: number) => {
    const dt = parseLocalDateIso(addDaysIso(today, dayOffset));
    dt.setHours(h, m, 0, 0);
    return dt.toISOString();
  };

  let seq = 1;
  const make = (
    entry_id: string,
    kind: string,
    occurred: Occurred,
    payload: EntryPayload,
    opts?: {
      source?: EntrySource;
      confirmed?: boolean;
      retracted?: boolean;
      version?: number;
      supersedes?: number | null;
      loggedOffsetMin?: number;
    },
  ): EntryVersion => {
    const loggedBase = new Date(Date.parse(occurred.end) + (opts?.loggedOffsetMin ?? 2) * 60000);
    seq += 1;
    return {
      entry_id,
      version: opts?.version ?? 1,
      kind,
      source: opts?.source ?? 'manual',
      confirmed: opts?.confirmed ?? true,
      retracted: opts?.retracted ?? false,
      occurred,
      logged_at: new Date(loggedBase.getTime() + seq).toISOString(),
      time_shape: deriveTimeShape(occurred),
      payload,
      supersedes: opts?.supersedes ?? null,
    };
  };

  const entries: EntryVersion[] = [
    // Overnight exact sleep ending today (creates Calendar continuation from -1 to 0!)
    make(
      'sleep-today',
      'sleep',
      { start: isoAt(-1, 23, 20), end: isoAt(0, 6, 55), precision: 'exact', tz },
      { quality: 4, awakenings: 1, nap: false },
    ),
    // Separate midday nap draft from Health Connect (demonstrates D1/D2 watch draft!)
    make(
      'sleep-draft-1',
      'sleep',
      { start: isoAt(-1, 14, 10), end: isoAt(-1, 15, 0), precision: 'exact', tz },
      { nap: false, wake_bouts: [{ start: isoAt(-1, 14, 35), end: isoAt(-1, 14, 42) }] },
      { source: 'draft', confirmed: false },
    ),
    // Mood check-ins over the past week
    make(
      'mood-0',
      'mood_moment',
      { start: isoAt(0, 9, 15), end: isoAt(0, 9, 15), precision: 'exact', tz },
      { mood: 2, energy: 1, anxiety: 0 },
    ),
    make(
      'mood-1',
      'mood_moment',
      { start: isoAt(-1, 10, 0), end: isoAt(-1, 10, 0), precision: 'exact', tz },
      { mood: 1, energy: 0, anxiety: 1 },
    ),
    make(
      'mood-2',
      'mood_moment',
      { start: isoAt(-2, 11, 0), end: isoAt(-2, 11, 0), precision: 'exact', tz },
      { mood: 2, energy: 2 },
    ),
    make(
      'mood-4',
      'mood_moment',
      { start: isoAt(-4, 9, 30), end: isoAt(-4, 9, 30), precision: 'exact', tz },
      { mood: 0, energy: -1, anxiety: 2 },
    ),
    make(
      'mood-5',
      'mood_moment',
      { start: isoAt(-5, 10, 15), end: isoAt(-5, 10, 15), precision: 'exact', tz },
      { mood: 1, energy: 1 },
    ),
    // Earlier exact nights (leaving day -3 as missing gap so Pulse shows hollow gap!)
    make(
      'sleep-1',
      'sleep',
      { start: isoAt(-2, 23, 45), end: isoAt(-1, 6, 30), precision: 'exact', tz },
      { quality: 3, awakenings: 2, nap: false },
    ),
    // Separate nap on day -1 with lower rating — MUST NOT overwrite main night 3/5 (H01/H02b!)
    make(
      'sleep-1-nap',
      'sleep',
      { start: isoAt(-1, 15, 20), end: isoAt(-1, 16, 5), precision: 'exact', tz },
      { quality: 2, nap: true },
    ),
    make(
      'sleep-2',
      'sleep',
      { start: isoAt(-3, 22, 50), end: isoAt(-2, 6, 40), precision: 'exact', tz },
      { quality: 4, awakenings: 0, nap: false },
    ),
    make(
      'sleep-4',
      'sleep',
      { start: isoAt(-5, 23, 30), end: isoAt(-4, 5, 50), precision: 'exact', tz },
      { quality: 2, awakenings: 3, nap: false },
    ),
    make(
      'sleep-5',
      'sleep',
      { start: isoAt(-6, 23, 10), end: isoAt(-5, 6, 35), precision: 'exact', tz },
      { quality: 4, awakenings: 1, nap: false },
    ),
    // Meals including repeated dish + pungency variation on second serving (M3–M5!)
    make(
      'food-today-lunch',
      'food',
      { start: isoAt(0, 13, 0), end: isoAt(0, 13, 0), precision: 'exact', tz },
      {
        items: ['Dal', 'Rice', 'Rice'],
        portion: 'usual',
        temperature: 'warm',
        hunger_before: 2,
        previous_digested: 'yes',
        item_keys: ['K1', 'K2', 'K3'],
        variations: {
          version: 1,
          observations: [
            { item_key: 'K1', dimension: 'pungency', comparison: 'more', scope: 'item' },
          ],
        },
      },
    ),
    make(
      'food-after-today',
      'food_after',
      { start: isoAt(0, 15, 0), end: isoAt(0, 15, 0), precision: 'exact', tz },
      { meal: 'food-today-lunch', effects: ['light', 'fine'] },
    ),
    make(
      'food-yday-dinner',
      'food',
      { start: isoAt(-1, 20, 10), end: isoAt(-1, 20, 10), precision: 'exact', tz },
      {
        items: ['Khichdi', 'Ghee'],
        portion: 'usual',
        temperature: 'hot',
        ingredient_tags: ['ghee'],
      },
    ),
    // Sparse manual meal (no portion invented!)
    make(
      'food-yday-snack',
      'food',
      { start: isoAt(-1, 16, 40), end: isoAt(-1, 16, 40), precision: 'within_30min', tz },
      { items: ['Roasted makhana'] },
    ),
    make(
      'food-2-lunch',
      'food',
      { start: isoAt(-2, 12, 45), end: isoAt(-2, 12, 45), precision: 'exact', tz },
      {
        items: ['Dal', 'Rice'],
        portion: 'usual',
        temperature: 'warm',
        hunger_before: 2,
        item_keys: ['K1', 'K2'],
        variations: {
          version: 1,
          observations: [
            { item_key: 'K1', dimension: 'pungency', comparison: 'usual', scope: 'item' },
          ],
        },
      },
    ),
    make(
      'exercise-0',
      'exercise',
      { start: isoAt(0, 7, 30), end: isoAt(0, 8, 5), precision: 'exact', tz },
      { type: 'walk', intensity: 'moderate', minutes: 35 },
    ),
    make(
      'daylight-0',
      'daylight',
      { start: isoAt(0, 7, 35), end: isoAt(0, 7, 35), precision: 'exact', tz },
      { minutes_outdoors: 30, morning_light: true, room_daylight: 'bright' },
    ),
    make(
      'measure-walk-0',
      'measure_log',
      { start: isoAt(0, 8, 10), end: isoAt(0, 8, 10), precision: 'exact', tz },
      { measure_id: 'habit-walk', status: 'done', amount: 35, unit: 'min' },
    ),
    make(
      'measure-warm-water-1',
      'measure_log',
      { start: isoAt(-1, 7, 20), end: isoAt(-1, 7, 20), precision: 'exact', tz },
      { measure_id: 'habit-water', status: 'done' },
    ),
    make(
      'body-0',
      'body_signs',
      { start: isoAt(0, 10, 0), end: isoAt(0, 10, 0), precision: 'exact', tz },
      { appetite: 2, heaviness: 0, thermal: 0 },
    ),
    make(
      'note-0',
      'note',
      { start: isoAt(-1, 21, 0), end: isoAt(-1, 21, 0), precision: 'exact', tz },
      { text: 'Earlier dinner felt noticeably lighter before sleep.' },
    ),
    // An edited entry demonstrating append-only history (v1 + v2)
    make(
      'note-edited',
      'note',
      { start: isoAt(-2, 18, 0), end: isoAt(-2, 18, 0), precision: 'exact', tz },
      { text: 'Afternoon walk cleared sluggishness' },
      { version: 1 },
    ),
    make(
      'note-edited',
      'note',
      { start: isoAt(-2, 18, 0), end: isoAt(-2, 18, 0), precision: 'exact', tz },
      { text: 'Afternoon walk cleared sluggishness after a heavy lunch.' },
      { version: 2, supersedes: 1, loggedOffsetMin: 18 },
    ),
  ];

  const habits: HabitItem[] = [
    { id: 'habit-walk', name: 'Morning walk', unit: 'min', target: 30, archived: false, createdAt: isoAt(-14, 8, 0) },
    { id: 'habit-water', name: 'Warm water on waking', archived: false, createdAt: isoAt(-14, 8, 0) },
    { id: 'habit-early', name: 'Dinner before 20:30', archived: false, createdAt: isoAt(-10, 8, 0) },
  ];

  return { entries, habits };
}

function createInitialState(): PersistedDiaryState {
  const seed = buildSampleSeed();
  return {
    schemaVersion: 14,
    dbInstanceId: randomId('db'),
    entries: seed.entries,
    receipts: {},
    habits: seed.habits,
    settings: { ...DEFAULT_SETTINGS },
    nextSeq: seed.entries.length + 1,
  };
}

// -- Pending Diary Action Store (separate from backups/exports!) ----------------------------

export class LocalPendingDiaryActionStore {
  private memory = new Map<string, PendingDiaryAction>();
  private failSaves = false;

  setFailSavesForTest(fail: boolean) {
    this.failSaves = fail;
  }

  private readAllRaw(): Record<string, PendingDiaryAction> {
    try {
      const raw = localStorage.getItem(PENDING_ACTIONS_KEY);
      if (!raw) return {};
      const parsed = JSON.parse(raw);
      return parsed && typeof parsed === 'object' ? (parsed as Record<string, PendingDiaryAction>) : {};
    } catch {
      return Object.fromEntries(this.memory.entries());
    }
  }

  private writeAllRaw(map: Record<string, PendingDiaryAction>): boolean {
    if (this.failSaves) return false;
    try {
      localStorage.setItem(PENDING_ACTIONS_KEY, JSON.stringify(map));
      this.memory = new Map(Object.entries(map));
      return true;
    } catch {
      return false;
    }
  }

  load(actionKey: string): PendingDiaryAction | null {
    return this.readAllRaw()[actionKey] ?? null;
  }

  loadAll(): PendingDiaryAction[] {
    return Object.values(this.readAllRaw()).sort((a, b) => a.createdAt.localeCompare(b.createdAt));
  }

  loadRecapPending(): PendingDiaryAction[] {
    return this.loadAll().filter((a) => a.actionKey.startsWith('recap:') && Boolean(a.recapMeta));
  }

  save(action: PendingDiaryAction): boolean {
    const map = this.readAllRaw();
    map[action.actionKey] = action;
    return this.writeAllRaw(map);
  }

  clear(actionKey: string, actionId?: string): void {
    const map = this.readAllRaw();
    const current = map[actionKey];
    if (!current) return;
    if (actionId && current.actionId !== actionId) return;
    delete map[actionKey];
    this.writeAllRaw(map);
  }

  clearAll(): void {
    try {
      localStorage.removeItem(PENDING_ACTIONS_KEY);
    } catch {
      // ignore
    }
    this.memory.clear();
  }
}

export const pendingDiaryActionStore = new LocalPendingDiaryActionStore();

// -- Safe per-kind search projections (diary_search.py parity) ------------------------------

const SAFE_FIELDS: Record<string, string[]> = {
  mood_moment: ['mood', 'energy', 'anxiety'],
  phase_rating: ['phase'],
  sleep: ['quality', 'awakenings', 'nap'],
  food_after: ['effects'],
  effect_check: ['mind', 'body'],
  mind: [
    'immersed_hours',
    'overthinking_no_output',
    'crying_release',
    'racing',
    'racing_object',
    'wanting',
    'irritation',
    'inertia',
  ],
  low_signs: ['fear', 'weakness', 'brooding', 'dejection', 'tired_but_wired', 'fog', 'slow_start'],
  body_signs: ['dryness', 'stiffness', 'heaviness', 'thermal', 'appetite', 'thirst', 'bloating'],
  exercise: ['type', 'intensity', 'minutes'],
  substance: ['substance', 'stomach', 'amount', 'unit', 'volume_ml', 'abv_percent', 'form', 'share'],
  measure_log: ['measure_id', 'status', 'amount', 'unit'],
  medicine_dose: ['medicine_id', 'amount', 'unit', 'taken', 'skip_reason'],
  stay: ['land', 'company'],
  hunch: ['target', 'confidence', 'check_by', 'text'],
  hunch_outcome: ['happened'],
  season_mark: ['season'],
  bowel: ['bristol', 'strain', 'gas', 'urge_held'],
  cravings: ['warm_cool', 'heavy_light', 'oily_dry', 'still_moving', 'company_solitude'],
  libido: ['level'],
  laughing: ['context'],
  fresh_air: ['source', 'minutes'],
  ac_fan: ['device', 'setting_c'],
  daylight: ['minutes_outdoors', 'morning_light', 'room_daylight'],
  company: ['with', 'minutes'],
  note: ['text'],
};

const FOOD_SAFE_FIELDS = [
  'portion',
  'hunger_before',
  'previous_digested',
  'temperature',
  'processing',
  'ingredient_tags',
  'eaten_with',
  'place',
  'company',
  'liking',
  'since_last_meal',
  'amount',
];

function pungencyAliases(obs: { comparison?: string; absolute?: string }): string[] {
  if (obs.comparison === 'more') return ['more spicy', 'spicier', 'pungency'];
  if (obs.comparison === 'less') return ['less spicy', 'pungency'];
  if (obs.comparison === 'usual') return ['usual spice', 'pungency'];
  if (obs.absolute === 'spicy') return ['spicy', 'pungency'];
  return [];
}

function formatSafeValue(v: unknown): string | null {
  if (v === null || v === undefined || v === '') return null;
  if (Array.isArray(v)) {
    const strs = v
      .map((x) => (typeof x === 'string' ? humanise(x) : typeof x === 'number' ? String(x) : null))
      .filter((x): x is string => Boolean(x));
    return strs.length ? strs.join(', ') : null;
  }
  if (typeof v === 'boolean') return v ? 'yes' : 'no';
  if (typeof v === 'number') return String(v);
  if (typeof v === 'string') return v;
  return null;
}

function projectEntryForSearch(
  entry: EntryVersion,
  entryMap: Map<string, EntryVersion>,
  excludedKinds: Set<string>,
): { snippet: string | null; searchText: string } {
  const payload = entry.payload ?? {};
  if (entry.kind === 'food') {
    const rawItems = Array.isArray(payload.items) ? payload.items : [];
    const keys = Array.isArray(payload.item_keys) ? payload.item_keys : [];
    const aligned = keys.length === rawItems.length;
    const obsList = getFoodVariations(payload);
    const byKey = new Map<string, string[]>();
    const mealPhrases: string[] = [];
    const aliases: string[] = [];

    for (const obs of obsList) {
      const phrase = variationPhrase(obs);
      if (!phrase) continue;
      aliases.push(...pungencyAliases(obs));
      if (obs.scope === 'item' && obs.item_key) {
        const list = byKey.get(obs.item_key) ?? [];
        list.push(phrase);
        byKey.set(obs.item_key, list);
      } else if (obs.scope === 'meal') {
        mealPhrases.push(phrase);
      }
    }

    const annotatedItems: string[] = [];
    rawItems.forEach((raw, idx) => {
      if (typeof raw !== 'string' || !raw.trim()) return;
      const clean = raw.trim();
      const k = aligned && typeof keys[idx] === 'string' ? (keys[idx] as string) : undefined;
      const labels = k ? byKey.get(k) : undefined;
      annotatedItems.push(labels?.length ? `${clean} (${labels.join(', ')})` : clean);
    });

    const parts: string[] = [];
    if (annotatedItems.length > 0) {
      parts.push(
        mealPhrases.length > 0
          ? `${annotatedItems.join(', ')} (${mealPhrases.join(', ')})`
          : annotatedItems.join(', '),
      );
    } else {
      parts.push('Meal · details not recorded');
    }

    const searchParts = [...parts, ...aliases];
    for (const field of FOOD_SAFE_FIELDS) {
      const formatted = formatSafeValue(payload[field]);
      if (formatted) {
        const label =
          field === 'portion'
            ? humanise(formatted)
            : `${humanise(field)} ${formatted}`;
        if (field === 'portion') parts.push(humanise(formatted));
        searchParts.push(label, formatted);
      }
    }
    const snippet = truncateSnippet(parts.join(' · '));
    return { snippet, searchText: searchParts.join(' ').toLowerCase() };
  }

  // Linked observation privacy rule: NEVER leak raw entry_ref IDs (`meal`, `exposure`, `hunch`).
  if (entry.kind === 'food_after') {
    const effects = formatSafeValue(payload.effects);
    const snippet = effects ? `Effects: ${effects}` : 'After a meal';
    const searchParts = [snippet];
    const mealId = typeof payload.meal === 'string' ? payload.meal : null;
    if (mealId && !excludedKinds.has('food')) {
      const parent = entryMap.get(mealId);
      if (parent && !parent.retracted && parent.confirmed) {
        const pItems = Array.isArray(parent.payload.items)
          ? parent.payload.items.filter((x): x is string => typeof x === 'string')
          : [];
        if (pItems.length > 0) {
          searchParts.push(...pItems);
        }
      }
    }
    return { snippet: truncateSnippet(snippet), searchText: searchParts.join(' ').toLowerCase() };
  }

  if (entry.kind === 'note') {
    const txt = typeof payload.text === 'string' ? payload.text.trim() : '';
    return { snippet: txt ? truncateSnippet(txt) : null, searchText: txt.toLowerCase() };
  }

  const allow = SAFE_FIELDS[entry.kind] ?? [];
  const parts: string[] = [];
  for (const field of allow) {
    const formatted = formatSafeValue(payload[field]);
    if (formatted !== null) {
      parts.push(
        field === 'text' ? formatted : `${humanise(field)}: ${formatted}`,
      );
    }
  }
  const snippet = parts.length > 0 ? truncateSnippet(parts.join(' · ')) : null;
  return { snippet, searchText: parts.join(' ').toLowerCase() };
}

function truncateSnippet(text: string, maxLen = 120): string {
  const collapsed = text.replace(/\s+/g, ' ').trim();
  if (collapsed.length <= maxLen) return collapsed;
  return `${collapsed.slice(0, maxLen - 1).trimEnd()}…`;
}

// -- Main Local v14 Diary Store -------------------------------------------------------------

export class GunaStore {
  private state: PersistedDiaryState;

  constructor() {
    this.state = this.loadFromStorage();
  }

  private loadFromStorage(): PersistedDiaryState {
    try {
      const raw = localStorage.getItem(STORE_STORAGE_KEY);
      if (raw) {
        const parsed = JSON.parse(raw) as Partial<PersistedDiaryState>;
        if (
          parsed.schemaVersion === 14 &&
          typeof parsed.dbInstanceId === 'string' &&
          Array.isArray(parsed.entries)
        ) {
          return {
            schemaVersion: 14,
            dbInstanceId: parsed.dbInstanceId,
            entries: parsed.entries,
            receipts: parsed.receipts ?? {},
            habits: Array.isArray(parsed.habits) ? parsed.habits : [],
            settings: { ...DEFAULT_SETTINGS, ...(parsed.settings ?? {}) },
            nextSeq: typeof parsed.nextSeq === 'number' ? parsed.nextSeq : parsed.entries.length + 1,
          };
        }
      }
    } catch {
      // Fall through to seed
    }
    const fresh = createInitialState();
    this.persist(fresh);
    return fresh;
  }

  private persist(next: PersistedDiaryState): boolean {
    try {
      localStorage.setItem(STORE_STORAGE_KEY, JSON.stringify(next));
      this.state = next;
      return true;
    } catch {
      return false;
    }
  }

  getDbInstanceId(): string {
    return this.state.dbInstanceId;
  }

  getSettings(): UserSettings {
    return { ...this.state.settings };
  }

  updateSettings(patch: Partial<UserSettings>): UserSettings {
    const nextSettings: UserSettings = { ...this.state.settings, ...patch };
    this.persist({ ...this.state, settings: nextSettings });
    return nextSettings;
  }

  getHabits(includeArchived = false): HabitItem[] {
    return this.state.habits.filter((h) => includeArchived || !h.archived);
  }

  saveHabit(habit: { id?: string; name: string; unit?: string; target?: number }): HabitItem {
    const name = habit.name.trim();
    const existing = habit.id ? this.state.habits.find((h) => h.id === habit.id) : undefined;
    let updated: HabitItem;
    let nextHabits: HabitItem[];
    if (existing) {
      updated = { ...existing, name, unit: habit.unit?.trim() || undefined, target: habit.target };
      nextHabits = this.state.habits.map((h) => (h.id === existing.id ? updated : h));
    } else {
      updated = {
        id: randomId('habit'),
        name,
        unit: habit.unit?.trim() || undefined,
        target: habit.target,
        archived: false,
        createdAt: new Date().toISOString(),
      };
      nextHabits = [...this.state.habits, updated];
    }
    this.persist({ ...this.state, habits: nextHabits });
    return updated;
  }

  setHabitArchived(habitId: string, archived: boolean): void {
    const nextHabits = this.state.habits.map((h) => (h.id === habitId ? { ...h, archived } : h));
    this.persist({ ...this.state, habits: nextHabits });
  }

  /** Returns the latest version for each entry_id. */
  getCurrentEntries(options?: {
    includeDrafts?: boolean;
    includePassive?: boolean;
    includeRetracted?: boolean;
    kind?: string;
  }): EntryVersion[] {
    const latest = new Map<string, EntryVersion>();
    for (const e of this.state.entries) {
      const prev = latest.get(e.entry_id);
      if (!prev || e.version > prev.version) latest.set(e.entry_id, e);
    }
    return Array.from(latest.values())
      .filter((e) => (options?.includeDrafts ? true : e.confirmed))
      .filter((e) => (options?.includePassive ? true : e.source !== 'passive'))
      .filter((e) => (options?.includeRetracted ? true : !e.retracted))
      .filter((e) => (options?.kind ? e.kind === options.kind : true))
      .sort((a, b) => Date.parse(b.occurred.start) - Date.parse(a.occurred.start));
  }

  getLatestEntry(entryId: string): EntryVersion | null {
    let best: EntryVersion | null = null;
    for (const e of this.state.entries) {
      if (e.entry_id === entryId && (!best || e.version > best.version)) {
        best = e;
      }
    }
    return best;
  }

  getHistory(entryId: string): EntryVersion[] {
    return this.state.entries
      .filter((e) => e.entry_id === entryId)
      .sort((a, b) => b.version - a.version);
  }

  getDrafts(): EntryVersion[] {
    return this.getCurrentEntries({ includeDrafts: true, includeRetracted: false }).filter(
      (e) => !e.confirmed,
    );
  }

  getLinkedObservations(entryId: string): EntryVersion[] {
    return this.getCurrentEntries({ includeDrafts: false, includeRetracted: false }).filter((e) => {
      if (e.kind === 'food_after' && e.payload.meal === entryId) return true;
      if (e.kind === 'effect_check' && e.payload.exposure === entryId) return true;
      if (e.kind === 'hunch_outcome' && e.payload.hunch === entryId) return true;
      return false;
    });
  }

  private assertInstance(instance?: string): StoreResult<true> {
    if (instance && instance !== this.state.dbInstanceId) {
      return {
        ok: false,
        code: 'stale_instance',
        message: 'Database changed or was restored since you opened this view.',
      };
    }
    return { ok: true, value: true };
  }

  private validateRefs(kind: string, payload: EntryPayload, previous?: EntryPayload): string | null {
    const checkRef = (fieldName: string, allowedKinds: string[]) => {
      const refId = payload[fieldName];
      if (typeof refId !== 'string' || !refId) return null;
      // Preserve unchanged legacy ref on non-link edits (Review B Decision 4!)
      if (previous && previous[fieldName] === refId) return null;
      const target = this.getLatestEntry(refId);
      if (!target || target.retracted || !target.confirmed) {
        return `Referenced ${fieldName} entry is missing, unconfirmed, or retracted.`;
      }
      if (!allowedKinds.includes(target.kind)) {
        return `Referenced ${fieldName} must be ${allowedKinds.join(' or ')}.`;
      }
      if (kind === 'food_after' && fieldName === 'meal' && target.occurred.precision === 'day_span') {
        return 'Cannot link After a meal to a whole-day span.';
      }
      return null;
    };

    if (kind === 'food_after') return checkRef('meal', ['food']);
    if (kind === 'effect_check') return checkRef('exposure', ['substance', 'measure_log', 'food', 'exercise', 'medicine_dose']);
    if (kind === 'hunch_outcome') return checkRef('hunch', ['hunch']);
    return null;
  }

  /**
   * Idempotent manual meal write (ADR-014 `diary.save_meal`).
   * - Requires matching `instance` when supplied.
   * - Replays exact same `actionId` + payload hash without creating duplicate entries.
   * - Returns `retracted` status if the originally created entry was later retracted!
   */
  saveMeal(args: {
    instance: string;
    actionId: string;
    payload: EntryPayload;
    occurred: Occurred;
    backfilled?: boolean;
    source?: EntrySource;
  }): StoreResult<SaveMealResponse> {
    const inst = this.assertInstance(args.instance);
    if (!inst.ok) return inst;

    const source = args.source ?? 'manual';
    if (source === 'passive') {
      return { ok: false, code: 'invalid_payload', message: 'food cannot be recorded with source passive.' };
    }

    const err = validatePayloadForKind('food', args.payload, { allowSparseManual: true });
    if (err) return { ok: false, code: 'invalid_payload', message: err };

    const canonical = JSON.stringify({
      payload: args.payload,
      occurred: args.occurred,
      backfilled: Boolean(args.backfilled),
    });
    const hash = stableHash(canonical);

    const existingReceipt = this.state.receipts[args.actionId];
    if (existingReceipt) {
      if (existingReceipt.instance !== this.state.dbInstanceId) {
        return { ok: false, code: 'stale_instance', message: 'Database instance changed.' };
      }
      if (existingReceipt.payloadHash !== hash) {
        return {
          ok: false,
          code: 'action_mismatch',
          message: 'This action ID was already used for a different meal.',
        };
      }
      const current = this.getLatestEntry(existingReceipt.entryId);
      if (!current) {
        return { ok: false, code: 'not_found', message: 'Original entry is no longer available.' };
      }
      return {
        ok: true,
        value: {
          entryId: current.entry_id,
          version: existingReceipt.version,
          currentVersion: current.version,
          retracted: current.retracted,
          replayed: true,
          entry: current,
        },
      };
    }

    const entryId = randomId('entry');
    const loggedAt = new Date().toISOString();
    const entry: EntryVersion = {
      entry_id: entryId,
      version: 1,
      kind: 'food',
      source,
      confirmed: true,
      retracted: false,
      occurred: args.occurred,
      logged_at: loggedAt,
      time_shape: deriveTimeShape(args.occurred),
      payload: args.payload,
      supersedes: null,
      backfilled: Boolean(args.backfilled),
      action_id: args.actionId,
    };

    const receipt: DiaryActionReceipt = {
      actionId: args.actionId,
      instance: this.state.dbInstanceId,
      entryId,
      version: 1,
      intent: 'ate',
      payloadHash: hash,
      createdAt: loggedAt,
    };

    const saved = this.persist({
      ...this.state,
      entries: [...this.state.entries, entry],
      receipts: { ...this.state.receipts, [args.actionId]: receipt },
      nextSeq: this.state.nextSeq + 1,
    });
    if (!saved) {
      return { ok: false, code: 'persistence_failed', message: 'Could not save to local storage.' };
    }
    return {
      ok: true,
      value: {
        entryId,
        version: 1,
        currentVersion: 1,
        retracted: false,
        replayed: false,
        entry,
      },
    };
  }

  recordEntry(args: {
    kind: string;
    payload: EntryPayload;
    occurred: Occurred;
    source?: EntrySource;
    confirmed?: boolean;
    backfilled?: boolean;
    instance?: string;
    allowSparseManual?: boolean;
  }): StoreResult<EntryVersion> {
    const inst = this.assertInstance(args.instance);
    if (!inst.ok) return inst;

    const source = args.source ?? 'manual';
    if ((args.kind === 'food' || args.kind === 'food_after') && source === 'passive') {
      return { ok: false, code: 'invalid_payload', message: `${args.kind} cannot be recorded with source passive.` };
    }

    const validErr = validatePayloadForKind(args.kind, args.payload, {
      allowSparseManual: args.allowSparseManual ?? args.kind === 'food',
    });
    if (validErr) return { ok: false, code: 'invalid_payload', message: validErr };

    const refErr = this.validateRefs(args.kind, args.payload);
    if (refErr) return { ok: false, code: 'invalid_payload', message: refErr };

    const entry: EntryVersion = {
      entry_id: randomId('entry'),
      version: 1,
      kind: args.kind,
      source,
      confirmed: args.confirmed ?? true,
      retracted: false,
      occurred: args.occurred,
      logged_at: new Date().toISOString(),
      time_shape: deriveTimeShape(args.occurred),
      payload: args.payload,
      supersedes: null,
      backfilled: Boolean(args.backfilled),
    };

    const ok = this.persist({
      ...this.state,
      entries: [...this.state.entries, entry],
      nextSeq: this.state.nextSeq + 1,
    });
    if (!ok) {
      return { ok: false, code: 'persistence_failed', message: 'Could not save entry to local storage.' };
    }
    return { ok: true, value: entry };
  }

  editEntry(args: {
    entryId: string;
    expectedVersion: number;
    instance?: string;
    payload: EntryPayload;
    occurred?: Occurred;
    confirmed?: boolean;
    actionId?: string;
  }): StoreResult<EntryVersion> {
    const inst = this.assertInstance(args.instance);
    if (!inst.ok) return inst;

    const current = this.getLatestEntry(args.entryId);
    if (!current) return { ok: false, code: 'not_found', message: 'Entry not found.' };
    if (current.retracted) return { ok: false, code: 'retracted', message: 'Cannot edit a retracted entry.' };

    if ((current.kind === 'food' || current.kind === 'food_after') && current.source === 'passive') {
      return { ok: false, code: 'invalid_payload', message: `${current.kind} cannot be edited with source passive.` };
    }

    if (current.version !== args.expectedVersion) {
      return {
        ok: false,
        code: 'version_conflict',
        message: 'This entry changed since you opened it. Review the latest version first.',
        currentVersion: current.version,
      };
    }

    const validErr = validatePayloadForKind(current.kind, args.payload, {
      allowSparseManual: current.kind === 'food',
    });
    if (validErr) return { ok: false, code: 'invalid_payload', message: validErr };

    const refErr = this.validateRefs(current.kind, args.payload, current.payload);
    if (refErr) return { ok: false, code: 'invalid_payload', message: refErr };

    const occ = args.occurred ?? current.occurred;
    const next: EntryVersion = {
      ...current,
      version: current.version + 1,
      supersedes: current.version,
      payload: args.payload,
      occurred: occ,
      time_shape: deriveTimeShape(occ),
      confirmed: args.confirmed ?? current.confirmed,
      logged_at: new Date().toISOString(),
      action_id: args.actionId,
    };

    const ok = this.persist({
      ...this.state,
      entries: [...this.state.entries, next],
      nextSeq: this.state.nextSeq + 1,
    });
    if (!ok) {
      return { ok: false, code: 'persistence_failed', message: 'Could not save edit locally.' };
    }
    return { ok: true, value: next };
  }

  confirmSleepDraft(args: {
    entryId: string;
    expectedVersion: number;
    instance?: string;
    payload?: EntryPayload;
    occurred?: Occurred;
  }): StoreResult<EntryVersion> {
    return this.editEntry({
      entryId: args.entryId,
      expectedVersion: args.expectedVersion,
      instance: args.instance,
      payload: args.payload ?? this.getLatestEntry(args.entryId)?.payload ?? {},
      occurred: args.occurred,
      confirmed: true,
    });
  }

  retractEntry(args: {
    entryId: string;
    expectedVersion: number;
    instance?: string;
    actionId?: string;
  }): StoreResult<EntryVersion> {
    const inst = this.assertInstance(args.instance);
    if (!inst.ok) return inst;

    const current = this.getLatestEntry(args.entryId);
    if (!current) return { ok: false, code: 'not_found', message: 'Entry not found.' };

    if (args.actionId && this.state.receipts[args.actionId]) {
      const rec = this.state.receipts[args.actionId];
      const latest = this.getLatestEntry(rec.entryId);
      if (latest) return { ok: true, value: latest };
    }

    if (current.retracted) return { ok: true, value: current };
    if (current.version !== args.expectedVersion) {
      return {
        ok: false,
        code: 'version_conflict',
        message: 'This entry was updated before your action completed. Refresh and review first.',
        currentVersion: current.version,
      };
    }

    const next: EntryVersion = {
      ...current,
      version: current.version + 1,
      supersedes: current.version,
      retracted: true,
      logged_at: new Date().toISOString(),
      action_id: args.actionId,
    };

    const nextReceipts = { ...this.state.receipts };
    if (args.actionId) {
      nextReceipts[args.actionId] = {
        actionId: args.actionId,
        instance: this.state.dbInstanceId,
        entryId: current.entry_id,
        version: next.version,
        intent: 'retract_meal',
        payloadHash: stableHash(`retract:${current.entry_id}:${args.expectedVersion}`),
        createdAt: next.logged_at,
      };
    }

    const ok = this.persist({
      ...this.state,
      entries: [...this.state.entries, next],
      receipts: nextReceipts,
      nextSeq: this.state.nextSeq + 1,
    });
    if (!ok) {
      return { ok: false, code: 'persistence_failed', message: 'Could not retract entry locally.' };
    }
    return { ok: true, value: next };
  }

  restoreVersion(args: {
    entryId: string;
    targetVersion: number;
    expectedCurrentVersion: number;
    instance?: string;
  }): StoreResult<EntryVersion> {
    const inst = this.assertInstance(args.instance);
    if (!inst.ok) return inst;

    const current = this.getLatestEntry(args.entryId);
    if (!current) return { ok: false, code: 'not_found', message: 'Entry not found.' };
    if (current.version !== args.expectedCurrentVersion) {
      return {
        ok: false,
        code: 'version_conflict',
        message: 'Entry changed before restoring. Review latest version.',
        currentVersion: current.version,
      };
    }
    const target = this.state.entries.find(
      (e) => e.entry_id === args.entryId && e.version === args.targetVersion,
    );
    if (!target) return { ok: false, code: 'not_found', message: 'Requested version not found.' };

    const refErr = this.validateRefs(target.kind, target.payload, current.payload);
    if (refErr) return { ok: false, code: 'invalid_payload', message: refErr };

    const restored: EntryVersion = {
      ...target,
      version: current.version + 1,
      supersedes: current.version,
      retracted: false,
      logged_at: new Date().toISOString(),
    };

    const ok = this.persist({
      ...this.state,
      entries: [...this.state.entries, restored],
      nextSeq: this.state.nextSeq + 1,
    });
    if (!ok) {
      return { ok: false, code: 'persistence_failed', message: 'Could not restore version.' };
    }
    return { ok: true, value: restored };
  }

  /**
   * Private local diary search (C2, Review C §2):
   * - Enforces `boundInstance` match (never silently rebinds).
   * - Filters excluded kinds & private mode before matching, counting, or building snippets.
   * - Uses half-open rollover day windows `[startMs, endMs)`.
   */
  diarySearch(
    query: DiarySearchQuery,
    boundInstance?: string | null,
  ): StoreResult<DiarySearchResponse> {
    if (boundInstance && boundInstance !== this.state.dbInstanceId) {
      return {
        ok: false,
        code: 'stale_instance',
        message: 'Database changed or was restored.',
      };
    }

    const excluded = new Set(query.excludeKinds);
    const allCurrent = this.getCurrentEntries({
      includeDrafts: query.includeDrafts,
      includePassive: query.includePassive,
      includeRetracted: query.includeRetracted,
    });
    const entryMap = new Map<string, EntryVersion>();
    for (const e of allCurrent) entryMap.set(e.entry_id, e);

    const dayWindow = query.dayFilter
      ? logicalDayBoundsMs(query.dayFilter, query.rolloverHour)
      : null;

    const q = query.query.trim().toLowerCase();
    const matched: DiarySearchResult[] = [];

    for (const entry of allCurrent) {
      if (excluded.has(entry.kind)) continue;

      if (dayWindow) {
        const sMs = Date.parse(entry.occurred.start);
        const eMs = Date.parse(entry.occurred.end);
        const isInterval = eMs > sMs;
        const overlaps = isInterval
          ? sMs < dayWindow.endMs && eMs > dayWindow.startMs
          : sMs >= dayWindow.startMs && sMs < dayWindow.endMs;
        if (!overlaps) continue;
      }

      const proj = projectEntryForSearch(entry, entryMap, excluded);
      if (q) {
        const occDate = logicalDateFromInstant(entry.occurred.start, query.rolloverHour);
        const kindMatch = getKindLabel(entry.kind).toLowerCase().includes(q) || entry.kind.toLowerCase().includes(q);
        const dateMatch = occDate.includes(q);
        if (query.privateMode) {
          // Content search paused in private mode — allow only date/type metadata match without leaking snippets
          if (!kindMatch && !dateMatch) continue;
        } else {
          if (!kindMatch && !dateMatch && !proj.searchText.includes(q)) continue;
        }
      }

      matched.push({
        entryId: entry.entry_id,
        version: entry.version,
        kind: entry.kind,
        source: entry.source,
        confirmed: entry.confirmed,
        retracted: entry.retracted,
        occurred: entry.occurred,
        loggedAt: entry.logged_at,
        timeShape: entry.time_shape,
        snippet: query.privateMode ? null : proj.snippet,
      });
    }

    matched.sort((a, b) => {
      if (query.sort === 'logged_at') {
        return Date.parse(b.loggedAt) - Date.parse(a.loggedAt);
      }
      return Date.parse(b.occurred.start) - Date.parse(a.occurred.start);
    });

    return {
      ok: true,
      value: {
        results: matched.slice(0, query.limit),
        total: matched.length,
        boundInstance: this.state.dbInstanceId,
      },
    };
  }

  /** Recent confirmed manual food items for autocomplete suggestions. */
  getRecentFoodItems(limit = 16): string[] {
    const counts = new Map<string, { label: string; count: number; lastMs: number }>();
    for (const e of this.getCurrentEntries({ kind: 'food' })) {
      const items = Array.isArray(e.payload.items) ? e.payload.items : [];
      const ms = Date.parse(e.occurred.start);
      for (const raw of items) {
        if (typeof raw !== 'string') continue;
        const clean = raw.trim();
        if (!clean) continue;
        const key = clean.toLowerCase();
        const prev = counts.get(key);
        if (prev) {
          prev.count += 1;
          if (ms > prev.lastMs) prev.lastMs = ms;
        } else {
          counts.set(key, { label: clean, count: 1, lastMs: ms });
        }
      }
    }
    return Array.from(counts.values())
      .sort((a, b) => b.count - a.count || b.lastMs - a.lastMs)
      .slice(0, limit)
      .map((x) => x.label);
  }

  /**
   * Filters malformed legacy rows before building repeat templates (Review C §3).
   */
  getRecentCompleteMeals(limit = 6): { items: string[]; portion: string; count: number }[] {
    const map = new Map<string, { items: string[]; portion: string; count: number }>();
    for (const e of this.getCurrentEntries({ kind: 'food' })) {
      if (e.source === 'passive') continue;
      if (!isValidLegacyFoodPayload(e.payload)) continue;
      const items = (e.payload.items as string[]).map((s) => s.trim());
      const portion = e.payload.portion as string;
      const key = `${normalizeFoodItemList(items).join('\u0000')}|${portion}`;
      const existing = map.get(key);
      if (existing) existing.count += 1;
      else map.set(key, { items, portion, count: 1 });
    }
    return Array.from(map.values())
      .sort((a, b) => b.count - a.count)
      .slice(0, limit);
  }

  // -- Analytics implementing Review A, B, C rules -------------------------------------------

  computePulse(daysCount = 14): PulseDay[] {
    const rollover = this.state.settings.rolloverHour;
    const today = todayLogicalDate(rollover);
    const current = this.getCurrentEntries({ includeDrafts: false, includePassive: false, includeRetracted: false });

    const dates: string[] = [];
    for (let i = daysCount - 1; i >= 0; i--) {
      dates.push(addDaysIso(today, -i));
    }

    const sleepByEndDay = new Map<string, EntryVersion[]>();
    const moodsByDay = new Map<string, EntryVersion[]>();

    for (const e of current) {
      if (e.kind === 'sleep') {
        const endDay = logicalDateFromInstant(e.occurred.end, rollover);
        const list = sleepByEndDay.get(endDay) ?? [];
        list.push(e);
        sleepByEndDay.set(endDay, list);
      } else if (e.kind === 'mood_moment') {
        const d = logicalDateFromInstant(e.occurred.start, rollover);
        const list = moodsByDay.get(d) ?? [];
        list.push(e);
        moodsByDay.set(d, list);
      }
    }

    return dates.map((date): PulseDay => {
      const sleeps = (sleepByEndDay.get(date) ?? []).sort(
        (a, b) => Date.parse(a.occurred.start) - Date.parse(b.occurred.start) || a.entry_id.localeCompare(b.entry_id),
      );

      // H02b: Only exact positive non-nap intervals compete for main night summary.
      const eligibleMains = sleeps.filter((e) => hasPreciseSleepInterval(e) && e.payload.nap !== true);
      let winner: EntryVersion | null = null;
      let winnerDurMs = -1;
      for (const e of eligibleMains) {
        const dur = Date.parse(e.occurred.end) - Date.parse(e.occurred.start);
        if (dur > winnerDurMs) {
          winnerDurMs = dur;
          winner = e;
        }
      }

      const sleepAwakeningsFrom = (e: EntryVersion): number | null => {
        if (typeof e.payload.awakenings === 'number') return e.payload.awakenings;
        if (Array.isArray(e.payload.wake_bouts)) return (e.payload.wake_bouts as WakeBout[]).length;
        return null;
      };

      const otherSleepReports: OtherSleepReport[] = sleeps
        .filter((e) => !winner || e.entry_id !== winner.entry_id)
        .filter(
          (e) =>
            typeof e.payload.quality === 'number' ||
            typeof e.payload.awakenings === 'number' ||
            e.payload.nap === true ||
            e.occurred.precision !== 'exact',
        )
        .map((e) => ({
          entryId: e.entry_id,
          version: e.version,
          occurred: e.occurred,
          quality: typeof e.payload.quality === 'number' ? e.payload.quality : null,
          awakenings: sleepAwakeningsFrom(e),
          nap: e.payload.nap === true,
        }));

      const moods = moodsByDay.get(date) ?? [];
      const moodVals = moods
        .map((m) => m.payload.mood)
        .filter((v): v is number => typeof v === 'number');
      const energyVals = moods
        .map((m) => m.payload.energy)
        .filter((v): v is number => typeof v === 'number');

      let missingReason: PulseDay['missingReason'] = null;
      if (!winner) {
        if (sleeps.some((s) => s.payload.nap === true) && sleeps.every((s) => s.payload.nap === true)) {
          missingReason = 'nap_only';
        } else if (sleeps.length > 0) {
          missingReason = 'interval_unknown';
        } else {
          missingReason = 'not_logged';
        }
      }

      return {
        date,
        mood: moodVals.length ? moodVals.reduce((a, b) => a + b, 0) / moodVals.length : null,
        energy: energyVals.length ? energyVals.reduce((a, b) => a + b, 0) / energyVals.length : null,
        sleepHours: winner ? Number((winnerDurMs / 3600000).toFixed(2)) : null,
        sleepQuality: winner && typeof winner.payload.quality === 'number' ? winner.payload.quality : null,
        sleepAwakenings: winner ? sleepAwakeningsFrom(winner) : null,
        sleepEntryId: winner ? winner.entry_id : null,
        otherSleepReports,
        missingReason,
      };
    });
  }

  /**
   * C1 Calendar month projection:
   * - Applies configured `rolloverHour` consistently.
   * - Exact positive intervals create `continuations` on subsequent logical days.
   * - Continuation-only days have `state = 'unknown'` so coverage is never inflated.
   */
  computeCalendarMonth(year: number, monthIndex: number): Map<string, CalendarDayData> {
    const rollover = this.state.settings.rolloverHour;
    const daysInMonth = new Date(year, monthIndex + 1, 0).getDate();
    const map = new Map<string, CalendarDayData>();

    const ensure = (dateIso: string): CalendarDayData => {
      let row = map.get(dateIso);
      if (!row) {
        row = {
          date: dateIso,
          state: 'empty',
          entries: [],
          continuations: [],
          hasDraft: false,
          hasPassiveOnly: false,
        };
        map.set(dateIso, row);
      }
      return row;
    };

    for (let d = 1; d <= daysInMonth; d++) {
      const dt = new Date(year, monthIndex, d);
      ensure(toLocalDateIso(dt));
    }

    const entries = this.getCurrentEntries({
      includeDrafts: true,
      includePassive: true,
      includeRetracted: false,
    });

    for (const e of entries) {
      const startDay = logicalDateFromInstant(e.occurred.start, rollover);
      const startRow = map.get(startDay);
      if (startRow) {
        startRow.entries.push(e);
        if (!e.confirmed) startRow.hasDraft = true;
      }

      // Exact positive intervals crossing midnight/rollover boundary add continuations
      const sMs = Date.parse(e.occurred.start);
      const eMs = Date.parse(e.occurred.end);
      if (e.occurred.precision === 'exact' && eMs > sMs) {
        // Subtract 1ms so an interval ending right at the rollover boundary does NOT spill over
        const endDay = logicalDateFromInstant(new Date(eMs - 1).toISOString(), rollover);
        if (endDay > startDay) {
          let cursor = addDaysIso(startDay, 1);
          let guard = 0;
          while (cursor <= endDay && guard < 31) {
            const cRow = map.get(cursor);
            if (cRow) {
              cRow.continuations.push({
                entryId: e.entry_id,
                kind: e.kind,
                continuedFrom: startDay,
                occurred: e.occurred,
                label: getKindLabel(e.kind),
              } as CalendarContinuation);
            }
            cursor = addDaysIso(cursor, 1);
            guard += 1;
          }
        }
      }
    }

    for (const row of map.values()) {
      row.entries.sort((a, b) => Date.parse(a.occurred.start) - Date.parse(b.occurred.start));
      if (row.entries.length > 0) {
        row.state = 'has_entries';
        row.hasPassiveOnly = row.entries.every((e) => e.source === 'passive');
      } else if (row.continuations.length > 0) {
        // C1: Continuation-only days stay unknown rather than claiming new logs
        row.state = 'unknown';
      } else {
        row.state = 'empty';
      }
    }

    return map;
  }

  computeFoodVariationsSummary(filterDish?: string): {
    dish: string;
    totalMeals: number;
    counts: Record<string, number>;
    rows: { entryId: string; date: string; dish: string; phrase: string; effects: string[] }[];
  }[] {
    const foods = this.getCurrentEntries({ kind: 'food' }).filter((e) => e.source !== 'passive');
    const afters = this.getCurrentEntries({ kind: 'food_after' });
    const effectsByMeal = new Map<string, string[]>();
    for (const a of afters) {
      if (typeof a.payload.meal === 'string' && Array.isArray(a.payload.effects)) {
        const list = effectsByMeal.get(a.payload.meal) ?? [];
        for (const eff of a.payload.effects) {
          if (typeof eff === 'string') list.push(eff);
        }
        effectsByMeal.set(a.payload.meal, list);
      }
    }

    const byDish = new Map<
      string,
      {
        dish: string;
        totalMeals: number;
        counts: Record<string, number>;
        rows: { entryId: string; date: string; dish: string; phrase: string; effects: string[] }[];
      }
    >();

    for (const f of foods) {
      const items = Array.isArray(f.payload.items) ? (f.payload.items as string[]) : [];
      const keys = Array.isArray(f.payload.item_keys) ? (f.payload.item_keys as string[]) : [];
      const obsList = getFoodVariations(f.payload);
      const effects = effectsByMeal.get(f.entry_id) ?? [];

      items.forEach((rawDish, idx) => {
        const dish = rawDish.trim();
        if (!dish) return;
        if (filterDish && dish.toLowerCase() !== filterDish.toLowerCase()) return;
        const k = keys.length === items.length ? keys[idx] : undefined;
        const obs = obsList.find((o) => (o.scope === 'item' && o.item_key === k) || o.scope === 'meal');
        const category = obs?.comparison ?? obs?.absolute ?? 'unanswered';
        const phrase = obs ? variationPhrase(obs) : 'Not noted';

        const bucket = byDish.get(dish.toLowerCase()) ?? {
          dish,
          totalMeals: 0,
          counts: {},
          rows: [],
        };
        bucket.totalMeals += 1;
        bucket.counts[category] = (bucket.counts[category] ?? 0) + 1;
        bucket.rows.push({
          entryId: f.entry_id,
          date: logicalDateFromInstant(f.occurred.start, this.state.settings.rolloverHour),
          dish,
          phrase,
          effects,
        });
        byDish.set(dish.toLowerCase(), bucket);
      });
    }

    return Array.from(byDish.values()).sort((a, b) => b.totalMeals - a.totalMeals);
  }

  computeSimilarEntries(entryId: string): EntryVersion[] {
    const target = this.getLatestEntry(entryId);
    if (!target) return [];
    const others = this.getCurrentEntries({ kind: target.kind }).filter((e) => e.entry_id !== entryId);
    if (target.kind === 'food') {
      const targetItems = new Set(
        Array.isArray(target.payload.items) ? normalizeFoodItemList(target.payload.items as string[]) : [],
      );
      if (targetItems.size === 0) return others.slice(0, 6);
      return others.filter((e) => {
        const items = Array.isArray(e.payload.items) ? normalizeFoodItemList(e.payload.items as string[]) : [];
        return items.some((x) => targetItems.has(x));
      });
    }
    return others.slice(0, 8);
  }

  computeIncompatibilityNotes(): { title: string; detail: string; entryId: string; date: string }[] {
    // Only evaluate exact confirmed meals (Review C §3 precision guard!)
    const meals = this.getCurrentEntries({ kind: 'food' }).filter(
      (e) => e.source !== 'passive' && e.occurred.precision === 'exact',
    );
    const notes: { title: string; detail: string; entryId: string; date: string }[] = [];
    for (const m of meals) {
      const tags = new Set(
        Array.isArray(m.payload.ingredient_tags)
          ? (m.payload.ingredient_tags as string[])
          : [],
      );
      const temp = typeof m.payload.temperature === 'string' ? m.payload.temperature : null;
      const proc = Array.isArray(m.payload.processing) ? (m.payload.processing as string[]) : [];
      const heated = temp === 'hot' || temp === 'warm' || proc.some((p) => ['boiled', 'fried', 'roasted', 'reheated'].includes(p));
      const d = logicalDateFromInstant(m.occurred.start, this.state.settings.rolloverHour);

      if (tags.has('honey') && heated) {
        notes.push({
          title: 'Honey with heated food',
          detail: 'Classical viruddha prior (Ca. Sū. 26). Treat as a hypothesis to test against your own responses.',
          entryId: m.entry_id,
          date: d,
        });
      }
      if (tags.has('milk') && tags.has('sour_fruit')) {
        notes.push({
          title: 'Milk paired with sour fruit',
          detail: 'Classical pairing prior (Ca. Sū. 26). Check linked after-meal notes.',
          entryId: m.entry_id,
          date: d,
        });
      }
      if (tags.has('milk') && tags.has('fish')) {
        notes.push({
          title: 'Milk paired with fish',
          detail: 'Classical pairing prior (Ca. Sū. 26).',
          entryId: m.entry_id,
          date: d,
        });
      }
    }
    return notes;
  }

  computeWeeklyReview(): {
    daysLogged: number;
    entriesCount: number;
    avgMood: number | null;
    avgSleepHours: number | null;
    mealsLogged: number;
    sparseMeals: number;
    draftsWaiting: number;
  } {
    const pulse = this.computePulse(7);
    const rollover = this.state.settings.rolloverHour;
    const today = todayLogicalDate(rollover);
    const cutoff = addDaysIso(today, -6);
    const recent = this.getCurrentEntries().filter(
      (e) => logicalDateFromInstant(e.occurred.start, rollover) >= cutoff,
    );
    const daySet = new Set(recent.map((e) => logicalDateFromInstant(e.occurred.start, rollover)));
    const moods = pulse.map((p) => p.mood).filter((v): v is number => v !== null);
    const sleeps = pulse.map((p) => p.sleepHours).filter((v): v is number => v !== null);
    const meals = recent.filter((e) => e.kind === 'food');
    const sparseMeals = meals.filter((e) => !isValidLegacyFoodPayload(e.payload)).length;

    return {
      daysLogged: daySet.size,
      entriesCount: recent.length,
      avgMood: moods.length ? Number((moods.reduce((a, b) => a + b, 0) / moods.length).toFixed(1)) : null,
      avgSleepHours: sleeps.length ? Number((sleeps.reduce((a, b) => a + b, 0) / sleeps.length).toFixed(1)) : null,
      mealsLogged: meals.length,
      sparseMeals,
      draftsWaiting: this.getDrafts().length,
    };
  }

  // -- Backup / Restore (excludes pending actions & rotates dbInstanceId) --------------------

  exportBackupJson(): string {
    // Pending diary actions and local receipts are intentionally excluded from backups (ADR-014).
    return JSON.stringify(
      {
        format: 'guna_backup_v14',
        exportedAt: new Date().toISOString(),
        schemaVersion: 14,
        entries: this.state.entries,
        habits: this.state.habits,
        settings: this.state.settings,
      },
      null,
      2,
    );
  }

  importBackupJson(raw: string): StoreResult<{ entryCount: number; newInstanceId: string }> {
    try {
      const parsed = JSON.parse(raw);
      if (parsed?.schemaVersion && parsed.schemaVersion > 14) {
        return {
          ok: false,
          code: 'invalid_payload',
          message: `Backup schema v${parsed.schemaVersion} is newer than this app supports (v14).`,
        };
      }
      if (!Array.isArray(parsed?.entries)) {
        return { ok: false, code: 'invalid_payload', message: 'Invalid backup format: missing entries array.' };
      }
      // Rotate dbInstanceId so stale open screens refuse old commands safely!
      const newInstanceId = randomId('db');
      const next: PersistedDiaryState = {
        schemaVersion: 14,
        dbInstanceId: newInstanceId,
        entries: parsed.entries,
        receipts: {},
        habits: Array.isArray(parsed.habits) ? parsed.habits : [],
        settings: { ...DEFAULT_SETTINGS, ...(parsed.settings ?? {}) },
        nextSeq: parsed.entries.length + 1,
      };
      if (!this.persist(next)) {
        return { ok: false, code: 'persistence_failed', message: 'Could not write restored backup locally.' };
      }
      return { ok: true, value: { entryCount: next.entries.length, newInstanceId } };
    } catch {
      return { ok: false, code: 'invalid_payload', message: 'Backup file could not be parsed as JSON.' };
    }
  }

  /** Rotates dbInstanceId cleanly without erasing entries (useful to verify stale-instance recovery). */
  simulateInstanceRotation(): string {
    const newId = randomId('db');
    this.persist({ ...this.state, dbInstanceId: newId, receipts: {} });
    return newId;
  }

  loadSampleData(): void {
    const seed = buildSampleSeed();
    this.persist({
      schemaVersion: 14,
      dbInstanceId: randomId('db'),
      entries: seed.entries,
      receipts: {},
      habits: seed.habits,
      settings: this.state.settings,
      nextSeq: seed.entries.length + 1,
    });
  }

  clearAllData(): void {
    pendingDiaryActionStore.clearAll();
    this.persist({
      schemaVersion: 14,
      dbInstanceId: randomId('db'),
      entries: [],
      receipts: {},
      habits: [],
      settings: this.state.settings,
      nextSeq: 1,
    });
  }
}

export const gunaStore = new GunaStore();

export function summarizeEntrySnippet(entry: EntryVersion): string {
  const p = entry.payload ?? {};
  if (entry.kind === 'food') {
    const items = Array.isArray(p.items) ? (p.items as string[]).filter(Boolean) : [];
    const portion = typeof p.portion === 'string' && FOOD_PORTIONS.includes(p.portion as typeof FOOD_PORTIONS[number])
      ? humanise(p.portion)
      : null;
    if (items.length === 0) return 'Meal · details not recorded';
    return portion ? `${items.join(', ')} · ${portion}` : items.join(', ');
  }
  if (entry.kind === 'mood_moment') {
    const bits: string[] = [];
    if (typeof p.mood === 'number') bits.push(`Mood ${p.mood > 0 ? `+${p.mood}` : p.mood}`);
    if (typeof p.energy === 'number') bits.push(`Energy ${p.energy > 0 ? `+${p.energy}` : p.energy}`);
    if (typeof p.anxiety === 'number') bits.push(`Anxiety ${p.anxiety}`);
    return bits.join(' · ') || 'Mood check-in';
  }
  if (entry.kind === 'sleep') {
    const bits: string[] = [];
    if (p.nap === true) bits.push('Nap');
    if (typeof p.quality === 'number') bits.push(`Rested ${p.quality}/5`);
    if (typeof p.awakenings === 'number') bits.push(`${p.awakenings} wake${p.awakenings === 1 ? '' : 's'}`);
    return bits.join(' · ') || describeOccurred(entry.occurred, 'sleep');
  }
  if (entry.kind === 'note' && typeof p.text === 'string') return truncateSnippet(p.text);
  if (entry.kind === 'food_after' && Array.isArray(p.effects)) {
    return `Effects: ${(p.effects as string[]).map(humanise).join(', ')}`;
  }
  if (entry.kind === 'exercise') {
    const t = typeof p.type === 'string' ? humanise(p.type) : 'Exercise';
    const min = typeof p.minutes === 'number' ? `${p.minutes} min` : null;
    return [t, min].filter(Boolean).join(' · ');
  }
  if (entry.kind === 'measure_log') {
    const status = typeof p.status === 'string' ? humanise(p.status) : '';
    return status || 'Measure log';
  }
  if (entry.kind === 'phase_rating' && typeof p.phase === 'number') {
    return `Phase ${p.phase > 0 ? `+${p.phase}` : p.phase}`;
  }
  return Object.entries(p)
    .filter(([, v]) => typeof v === 'string' || typeof v === 'number' || typeof v === 'boolean')
    .slice(0, 3)
    .map(([k, v]) => `${humanise(k)}: ${typeof v === 'boolean' ? (v ? 'yes' : 'no') : v}`)
    .join(' · ') || getKindLabel(entry.kind);
}
