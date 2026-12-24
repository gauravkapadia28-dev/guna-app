import entryKindsData from '../data/entry_kinds.json';
import guideData from '../data/guide.json';
import doshaClockData from '../data/dosha_clock.json';
import seasonsData from '../data/seasons.json';
import agniData from '../data/agni.json';
import kshayaData from '../data/kshaya.json';
import mahagunasData from '../data/mahagunas.json';
import incompatibilityData from '../data/rules_incompatibility.json';
import type {
  EntryPayload,
  FoodLevel,
  FoodPortion,
  FoodVariationObservation,
  FoodVariations,
  GuidePage,
  KindSpec,
  PungencyAbsolute,
  PungencyComparison,
} from '../types/guna';

export const ENTRY_KINDS: KindSpec[] = (entryKindsData as { kinds: KindSpec[] }).kinds;
export const GUIDE_PAGES: GuidePage[] = (guideData as { pages: GuidePage[] }).pages;
export const GUIDE_INTENTS: { id: string; words: string[] }[] = (
  guideData as { intents: { id: string; words: string[] }[] }
).intents;

export const DOSHA_CLOCK = doshaClockData;
export const SEASONS_DATA = seasonsData;
export const AGNI_DATA = agniData;
export const KSHAYA_DATA = kshayaData;
export const MAHAGUNAS_DATA = mahagunasData;
export const INCOMPATIBILITY_DATA = incompatibilityData;

export const FOOD_PORTIONS: FoodPortion[] = ['small', 'usual', 'large', 'overfull'];

export const FOOD_LEVEL_FIELDS: Record<FoodLevel, string[]> = {
  minimal: ['items', 'portion'],
  standard: ['hunger_before', 'previous_digested'],
  full: [
    'temperature',
    'processing',
    'ingredient_tags',
    'eaten_with',
    'amount',
    'since_last_meal',
    'place',
    'company',
    'liking',
  ],
};

export const COMMON_EXCLUDABLE_KINDS = [
  'food',
  'note',
  'substance',
  'mood_moment',
  'sleep',
  'body_signs',
  'medicine_dose',
];

export const PUNGENCY_COMPARISON_OPTIONS: { value: PungencyComparison; label: string; phrase: string }[] = [
  { value: 'less', label: 'Less spicy', phrase: 'less spicy than usual' },
  { value: 'usual', label: 'Usual spice', phrase: 'usual' },
  { value: 'more', label: 'More spicy', phrase: 'spicier than usual' },
];

export const PUNGENCY_ABSOLUTE_OPTIONS: { value: PungencyAbsolute; label: string; phrase: string }[] = [
  { value: 'spicy', label: 'Spicy', phrase: 'spicy' },
];

export function getKindSpec(kindId: string): KindSpec | undefined {
  return ENTRY_KINDS.find((k) => k.id === kindId);
}

export function getKindLabel(kindId: string): string {
  return getKindSpec(kindId)?.label ?? humanise(kindId);
}

const HUMAN_OVERRIDES: Record<string, string> = {
  food_after: 'After a meal',
  mood_moment: 'Mood now',
  phase_rating: 'Phase today',
  body_signs: 'Body signs',
  low_signs: 'Low signs',
  medicine_dose: 'Medicine taken',
  measure_log: 'Measure log',
  effect_check: 'Effect check',
  fresh_air: 'Fresh air',
  ac_fan: 'AC or fan',
  season_mark: 'Season started',
  sexual_activity: 'Sexual activity',
  hunch_outcome: 'Hunch outcome',
  within_30min: 'Around (±15m)',
  part_of_day: 'Part of day',
  day_span: 'Whole day span',
  not_yet: 'Not yet',
  under_1h: 'Under 1h',
  '1h_to_3h': '1–3h',
  '3h_to_6h': '3–6h',
  over_6h: 'Over 6h',
  with_people: 'With people',
  about_something: 'About something',
  about_nothing: 'About nothing',
  overthinking_no_output: 'Overthinking (no output)',
  crying_release: 'Crying release',
  tired_but_wired: 'Tired but wired',
  slow_start: 'Slow start',
  urge_held: 'Urge held',
  morning_light: 'Morning light',
  room_daylight: 'Room daylight',
  minutes_outdoors: 'Minutes outdoors',
  sleep_aid: 'Sleep aid',
  wake_bouts: 'Wake bouts',
  setting_c: 'Setting (°C)',
  hot_water: 'Hot water',
  black_gram: 'Black gram',
  horse_gram: 'Horse gram',
  moth_bean: 'Moth bean',
  foxtail_millet: 'Foxtail millet',
  sprouted_grain: 'Sprouted grain',
  lotus_stalk: 'Lotus stalk',
  sour_fruit: 'Sour fruit',
  black_nightshade: 'Black nightshade',
  meat_domestic: 'Domestic meat',
  meat_marsh: 'Marsh meat',
  meat_water: 'Water meat',
  meat_dryland: 'Dry-land meat',
  planned_break: 'Planned break',
  around_substance: 'Around substance',
  ran_out: 'Ran out',
  side_effects: 'Side effects',
  watching_reading: 'Watching / reading',
  alone_thinking: 'Alone thinking',
  phase_turn_down: 'Phase turning down',
  phase_turn_up: 'Phase turning up',
  other_sign: 'Other sign',
};

export function humanise(raw: string): string {
  if (!raw) return '';
  if (HUMAN_OVERRIDES[raw]) return HUMAN_OVERRIDES[raw];
  const spaced = raw.replace(/[_-]+/g, ' ').trim();
  return spaced.charAt(0).toUpperCase() + spaced.slice(1);
}

/**
 * Shared ordered food-item parser for Form and Recap (Food.kt parity):
 * - Preserves Unicode, internal punctuation, case, order, and duplicate servings ("A, B\nB" -> ["A", "B", "B"]).
 * - When `keepAsOne` is true, keeps commas/newlines inside a single dish name.
 */
export function hasAmbiguousFoodSeparator(raw: string): boolean {
  const trimmed = raw.trim();
  return trimmed.includes(',') || trimmed.includes('\n') || trimmed.includes('\r');
}

export function parseFoodItems(raw: string, keepAsOne: boolean = false): string[] {
  if (keepAsOne) {
    const trimmed = raw.trim();
    return trimmed ? [trimmed] : [];
  }
  return raw
    .split(/[,\r\n]+/)
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
}

export function normalizeFoodItemList(items: string[]): string[] {
  return items.map((s) => s.trim().toLowerCase()).filter((s) => s.length > 0);
}

export function nextItemKey(used: string[]): string {
  const set = new Set(used);
  let n = used.length + 1;
  while (set.has(`K${n}`)) n += 1;
  return `K${n}`;
}

export function ensureItemKeys(payload: EntryPayload): { items: string[]; keys: string[] } {
  const rawItems = Array.isArray(payload.items)
    ? payload.items.filter((x): x is string => typeof x === 'string' && x.trim().length > 0)
    : [];
  const rawKeys = Array.isArray(payload.item_keys)
    ? payload.item_keys.filter((x): x is string => typeof x === 'string' && x.trim().length > 0)
    : [];
  if (rawKeys.length === rawItems.length && new Set(rawKeys).size === rawKeys.length) {
    return { items: rawItems, keys: rawKeys };
  }
  return {
    items: rawItems,
    keys: rawItems.map((_, idx) => `K${idx + 1}`),
  };
}

export function getFoodVariations(payload: EntryPayload): FoodVariationObservation[] {
  const raw = payload.variations as FoodVariations | undefined;
  if (!raw || typeof raw !== 'object' || raw.version !== 1 || !Array.isArray(raw.observations)) {
    return [];
  }
  return raw.observations.filter(
    (o) =>
      o &&
      typeof o === 'object' &&
      o.dimension === 'pungency' &&
      (o.scope === 'item' || o.scope === 'meal') &&
      (Boolean(o.comparison) !== Boolean(o.absolute)),
  );
}

export function variationPhrase(obs: FoodVariationObservation): string {
  if (obs.comparison === 'less') return 'less spicy than usual';
  if (obs.comparison === 'usual') return 'usual';
  if (obs.comparison === 'more') return 'spicier than usual';
  if (obs.absolute === 'spicy') return 'spicy';
  return '';
}

export function variationLines(payload: EntryPayload): string[] {
  const { items, keys } = ensureItemKeys(payload);
  const byKey = new Map<string, string>();
  keys.forEach((k, i) => byKey.set(k, items[i] ?? 'Item'));
  return getFoodVariations(payload)
    .map((obs) => {
      const phrase = variationPhrase(obs);
      if (!phrase) return null;
      if (obs.scope === 'meal') return `Whole meal · ${phrase}`;
      const name = (obs.item_key && byKey.get(obs.item_key)) || 'Item';
      return `${name} · ${phrase}`;
    })
    .filter((x): x is string => Boolean(x));
}

export function isValidLegacyFoodPayload(payload: EntryPayload): boolean {
  if (!Array.isArray(payload.items)) return false;
  if (payload.items.length === 0) return false;
  if (payload.items.some((x) => typeof x !== 'string' || !x.trim())) return false;
  if (typeof payload.portion !== 'string') return false;
  return FOOD_PORTIONS.includes(payload.portion as FoodPortion);
}

/**
 * Validates a food payload allowing sparse manual meals (ADR-014 v14):
 * - An explicit empty manual meal `{}` is allowed when `allowSparseManual` is true.
 * - Items can be recorded without inventing a portion.
 * - Generic/strict mode still requires items + valid portion.
 */
export function validatePayloadForKind(
  kindId: string,
  payload: EntryPayload,
  options?: { allowSparseManual?: boolean },
): string | null {
  const spec = getKindSpec(kindId);
  if (!spec) return `Unknown entry kind: ${kindId}`;

  if (kindId === 'food') {
    if (options?.allowSparseManual) {
      if (payload.items !== undefined) {
        if (!Array.isArray(payload.items) || payload.items.some((x) => typeof x !== 'string' || !x.trim())) {
          return 'Food items must be non-empty text labels.';
        }
      }
      if (payload.portion !== undefined && payload.portion !== null) {
        if (!FOOD_PORTIONS.includes(payload.portion as FoodPortion)) {
          return 'Choose a valid portion or leave it unanswered.';
        }
      }
      return null;
    }
    if (!isValidLegacyFoodPayload(payload)) {
      return 'Add at least one food item and choose a portion.';
    }
    return null;
  }

  let presentCount = 0;
  for (const field of spec.fields) {
    const val = payload[field.name];
    const hasValue =
      val !== undefined &&
      val !== null &&
      val !== '' &&
      !(Array.isArray(val) && val.length === 0);
    if (hasValue) presentCount += 1;
    if (field.required && !hasValue) {
      return `${humanise(field.name)} is required.`;
    }
    if (hasValue && (field.type === 'int' || field.type === 'number')) {
      if (typeof val !== 'number' || Number.isNaN(val)) {
        return `${humanise(field.name)} must be a number.`;
      }
      if (field.min !== undefined && val < field.min) {
        return `${humanise(field.name)} must be at least ${field.min}.`;
      }
      if (field.max !== undefined && val > field.max) {
        return `${humanise(field.name)} must be at most ${field.max}.`;
      }
    }
  }

  if (spec.min_fields > 0 && presentCount < spec.min_fields) {
    return `Fill at least ${spec.min_fields} field${spec.min_fields === 1 ? '' : 's'}.`;
  }
  return null;
}

export function getCurrentSeasonInfo(date: Date = new Date()) {
  const mmdd = `${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
  const seasons = SEASONS_DATA.seasons;
  let active = seasons[seasons.length - 1];
  for (const s of seasons) {
    if (mmdd >= s.default_start) active = s;
  }
  return active;
}

export function getGuidePage(id?: string): GuidePage | undefined {
  if (!id) return GUIDE_PAGES[0];
  return GUIDE_PAGES.find((p) => p.id === id);
}

export function searchGuidePages(query: string): GuidePage[] {
  const q = query.trim().toLowerCase();
  if (!q) return GUIDE_PAGES;
  return GUIDE_PAGES.filter((page) => {
    const haystack = [
      page.title,
      page.destination_label,
      page.minimum_answers,
      page.gets_saved,
      page.stays_unknown,
      page.how_to_repair,
      ...page.intents,
      ...page.related_fields,
    ]
      .join(' ')
      .toLowerCase();
    return haystack.includes(q);
  });
}

export const QUICK_LOG_KINDS = [
  'food',
  'mood_moment',
  'sleep',
  'body_signs',
  'exercise',
  'medicine_dose',
  'substance',
  'bowel',
  'note',
  'phase_rating',
  'mind',
  'low_signs',
  'daylight',
  'fresh_air',
  'ac_fan',
  'company',
  'measure_log',
  'hunch',
];
