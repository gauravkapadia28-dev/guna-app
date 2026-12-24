export type EntrySource = 'manual' | 'draft' | 'import' | 'passive';
export type TimePrecision = 'exact' | 'within_30min' | 'part_of_day' | 'day_span';
export type TimeShape = 'instant' | 'interval' | 'part_of_day' | 'day_span';
export type DayPart = 'morning' | 'midday' | 'evening' | 'night';
export type ThemeMode = 'system' | 'light' | 'dark' | 'black';
export type FoodLevel = 'minimal' | 'standard' | 'full';
export type FoodPortion = 'small' | 'usual' | 'large' | 'overfull';
export type PungencyComparison = 'less' | 'usual' | 'more';
export type PungencyAbsolute = 'spicy';
export type DiarySearchSort = 'occurred' | 'logged_at';

export interface Occurred {
  start: string; // UTC ISO
  end: string; // UTC ISO
  precision: TimePrecision;
  tz: string;
}

export interface WakeBout {
  start: string; // UTC ISO
  end: string; // UTC ISO
}

export interface FoodVariationObservation {
  item_key?: string;
  dimension: 'pungency';
  comparison?: PungencyComparison;
  absolute?: PungencyAbsolute;
  scope: 'item' | 'meal';
}

export interface FoodVariations {
  version: number;
  observations: FoodVariationObservation[];
}

export type EntryPayload = Record<string, unknown>;

export interface EntryVersion {
  entry_id: string;
  version: number;
  kind: string;
  source: EntrySource;
  confirmed: boolean;
  retracted: boolean;
  occurred: Occurred;
  logged_at: string; // UTC ISO
  time_shape: TimeShape;
  payload: EntryPayload;
  supersedes: number | null;
  backfilled?: boolean;
  external_ref?: string;
  action_id?: string;
}

export interface FieldSpec {
  name: string;
  type:
    | 'int'
    | 'number'
    | 'bool'
    | 'enum'
    | 'enum_list'
    | 'string'
    | 'string_list'
    | 'entry_ref'
    | 'date'
    | 'interval_list'
    | 'variations';
  required: boolean;
  min?: number;
  max?: number;
  values?: string[];
  ref_kinds?: string[];
  help?: string;
  max_items?: number;
  min_days_after?: number;
  max_days_after?: number;
  dimensions?: string[];
  comparisons?: string[];
  absolutes?: string[];
  scopes?: string[];
}

export interface KindSpec {
  id: string;
  label: string;
  drafts_from: string[];
  min_fields: number;
  interval?: boolean;
  fields: FieldSpec[];
  span_modes?: string[];
  span_amount_field?: string | null;
}

export interface PendingDiaryAction {
  actionKey: string;
  instance: string;
  actionId: string;
  intent: 'ate' | 'edit_meal' | 'retract_meal' | 'quick_save';
  entryId?: string;
  expectedVersion?: number;
  occurredStart?: string;
  occurredEnd?: string;
  precision?: TimePrecision;
  tz?: string;
  payloadJson?: string;
  clearVariations?: boolean;
  backfilled?: boolean;
  createdAt: string;
  // Recap-specific snapshot so unresolved commands recover without retyping
  recapMeta?: {
    date: string; // YYYY-MM-DD
    itemsText: string;
    keepAsOne: boolean;
    part: DayPart | null;
    time: string | null; // HH:mm
    portion: string | null;
  };
}

export interface DiaryActionReceipt {
  actionId: string;
  instance: string;
  entryId: string;
  version: number;
  intent: PendingDiaryAction['intent'];
  payloadHash: string;
  createdAt: string;
}

export interface DiarySearchQuery {
  query: string;
  sort: DiarySearchSort;
  limit: number;
  dayFilter: string | null; // YYYY-MM-DD
  includeDrafts: boolean;
  includePassive: boolean;
  includeRetracted: boolean;
  privateMode: boolean;
  excludeKinds: string[];
  rolloverHour: number;
  tz: string;
}

export interface DiarySearchResult {
  entryId: string;
  version: number;
  kind: string;
  source: EntrySource;
  confirmed: boolean;
  retracted: boolean;
  occurred: Occurred;
  loggedAt: string;
  timeShape: TimeShape;
  snippet: string | null;
}

export interface DiarySearchResponse {
  results: DiarySearchResult[];
  total: number;
  boundInstance: string;
}

export interface HabitItem {
  id: string;
  name: string;
  unit?: string;
  target?: number;
  archived: boolean;
  createdAt: string;
}

export interface UserSettings {
  themeMode: ThemeMode;
  rolloverHour: number;
  privateModeDefault: boolean;
  excludedKindsDefault: string[];
  foodLevel: FoodLevel;
  homeLand: 'dry' | 'marshy' | 'mixed' | null;
  intakeEnabled: boolean;
}

export interface OtherSleepReport {
  entryId: string;
  version: number;
  occurred: Occurred;
  quality: number | null;
  awakenings: number | null;
  nap: boolean;
}

export interface PulseDay {
  date: string; // YYYY-MM-DD
  mood: number | null;
  energy: number | null;
  sleepHours: number | null;
  sleepQuality: number | null;
  sleepAwakenings: number | null;
  sleepEntryId: string | null;
  otherSleepReports: OtherSleepReport[];
  missingReason: 'not_logged' | 'interval_unknown' | 'nap_only' | null;
}

export interface CalendarContinuation {
  entryId: string;
  kind: string;
  continuedFrom: string; // YYYY-MM-DD
  occurred: Occurred;
  label: string;
}

export interface CalendarDayData {
  date: string;
  state: 'has_entries' | 'empty' | 'unknown';
  entries: EntryVersion[];
  continuations: CalendarContinuation[];
  hasDraft: boolean;
  hasPassiveOnly: boolean;
}

export interface GuidePage {
  id: string;
  title: string;
  intents: string[];
  destination: string;
  destination_label: string;
  tap_path: string[];
  minimum_answers: string;
  example: Record<string, unknown>;
  gets_saved: string;
  stays_unknown: string;
  how_to_repair: string;
  retention: string;
  privacy_notes: string;
  related_fields: string[];
  related_permissions: string[];
}

export interface RecapRow {
  rowKey: string; // stable unique key generated once per row (NOT array index!)
  actionId: string; // stable persistent action ID bound to this row
  items: string;
  part: DayPart | null;
  time: string | null; // HH:mm
  portion: string | null;
  keepAsOne: boolean;
}

export type ScreenRoute =
  | { name: 'home' }
  | { name: 'pulse' }
  | { name: 'patterns' }
  | { name: 'more' }
  | { name: 'search' }
  | { name: 'recap'; date?: string }
  | { name: 'calendar'; initialDate?: string }
  | { name: 'drafts' }
  | { name: 'habits' }
  | { name: 'settings' }
  | { name: 'guide'; pageId?: string }
  | {
      name: 'form';
      kind: string;
      entryId?: string;
      date?: string;
      mealRef?: string;
      exposureRef?: string;
      presetItems?: string[];
      presetPortion?: string;
    }
  | { name: 'detail'; entryId: string }
  | { name: 'similar'; entryId: string }
  | { name: 'food_variations'; dish?: string }
  | { name: 'weekly_review' }
  | { name: 'claims' }
  | { name: 'comparisons' }
  | { name: 'hunches' }
  | { name: 'suggestions' }
  | { name: 'intake' };

export type StoreErrorCode =
  | 'stale_instance'
  | 'version_conflict'
  | 'invalid_payload'
  | 'not_found'
  | 'persistence_failed'
  | 'retracted'
  | 'action_mismatch';

export type StoreResult<T> =
  | { ok: true; value: T }
  | { ok: false; code: StoreErrorCode; message: string; currentVersion?: number };

export interface SaveMealResponse {
  entryId: string;
  version: number;
  currentVersion: number;
  retracted: boolean;
  replayed: boolean;
  entry: EntryVersion;
}
