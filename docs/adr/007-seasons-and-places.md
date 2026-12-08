# ADR-007: Seasons and places: a season calendar he can correct, and land type for place

- Status: accepted
- Date: 2026-12-08
- Issue: #114 (the place and season counters left after PR #158)
- Binds: the option-set builder's season rules, habituation and pace, and the learner's context covariates ([ADR-006](006-learning-from-properties-pace-and-pairs.md))

## Context

#114 built habituation by repeated use (okasātmya), the taste-habit grade and the quarter-step pace (Ca. Sū. 7.36–38). It stopped at two counters the design asks for, habituation to season and to place, because no entry records where he is and the engine has no season calendar.

The missing calendar costs more than habituation. `option_sets` takes a `season` argument, and nothing supplies it. With the season unknown, the builder leaves out every measure that has an `avoid` season rule: today that is abhyanga, early vigorous exercise, head-and-foot oil and no daytime sleep, all G0. They are never offered in any season.

What the texts give:

- Six seasons in two halves: ādāna (śiśira, vasanta, grīṣma) and visarga (varṣā, śarad, hemanta) (Ca. Sū. 6.4). Each covers two months: śiśira Māgha and Phālguna, vasanta Caitra and Vaiśākha, grīṣma Jyeṣṭha and Āṣāḍha, varṣā Śrāvaṇa and Bhādrapada, śarad Āśvina and Kārttika, hemanta Mārgaśīrṣa and Pauṣa. carakasamhitaonline gives the months in its commentary table, not in a verse.
- The transition (ṛtusandhi) is the last seven days of one season and the first seven of the next. In it, the old season's regimen is given up and the new one taken up gradually. The seven days are usually cited as A.H. Sū. 3.58. **Not yet checked against the Sanskrit**: carakasamhitaonline puts the definition beside Ca. Sū. 7.36–37, which is the quarter-step verse. The build issue checks it.
- Habit to a regimen (okasātmya, Ca. Sū. 6.49) is given up gradually. The app already paces that through Ca. Sū. 7.36–38.
- Place (deśa) in the texts is a kind of land (dry jāṅgala, marshy ānūpa, and the mixed kind), not an address. The place incompatibility already reads humidity for this (`viruddha_place` in `rules_incompatibility.json`, ours). The season incompatibility reads temperature, not the calendar (`viruddha_season`, ours).

## Decisions

### 1. A season calendar with defaults he can move

- **Data file** `data/classical/seasons.json`: the six seasons in order, each with its half, its months as the texts name them, and a default start date. Schema in `data/schemas/`.
- **Default starts (ours).** The texts name lunar months, which drift against the calendar. The default uses the sidereal solar months, two to a season, which is how many later calendars place them: śiśira from 14 January, vasanta from 14 March, grīṣma from 15 May, varṣā from 16 July, śarad from 17 September, hemanta from 16 November. Shown as "default calendar, ours".
- **His correction: a `season_mark` entry kind** with one field, `season` (one of the six). It means "this season has started", logged when he judges it has (the rains arrive, the heat breaks). Entries already carry both clocks and edit history (hard rule 4), and nothing prompts for them (hard rule 3).
  - A mark moves that season's start for that year. The season before it ends there.
  - A mark more than 45 days from the default is accepted and shown as unusual. It is not refused.
  - Mumbai's seasons need not match the six-season pattern. If he marks varṣā in June, varṣā starts in June. If he never marks, the defaults stand.
- **`seasons.season_on(view, day)`** returns the season, its half, the day within it, whether the day is in a ṛtusandhi (seven days either side of a start, outgoing and incoming named), and whether the start came from the calendar or a mark.
- **Option sets get the season.** The bridge op that builds menus passes `season_on(today)`. Season rules then apply as written. The frozen record of an offered set already stores `season` (#112), so `residual` keeps reading it from there.
- **Missing data.** No marks is not missing data: the default calendar is a stated prior. Every result that used the season says which source it came from (calendar or mark). The season never loosens a gate.

### 2. The season counter: pacing across a ṛtusandhi

- In a ṛtusandhi, a measure whose season rule says `do` for the incoming season is paced up with the existing quarter steps (`habituation.current_step`, from the first day of the sandhi).
- A measure whose rule says `do` for the outgoing season and not for the incoming one is paced down, with the same steps in reverse (three-quarters, half, a quarter, then stop). Stepping down is our reading of "given up gradually". Doing a quarter step counts as done, as in #114.
- A measure the incoming season says to `avoid` is not offered from the first day of the incoming season. An `avoid` is a safety reading, so it isn't paced.
- Gates apply as always (hard rule 5). Paced steps never apply to medicines (G3).

### 3. Place: land type, not an address

- **Setting `home_land`**: `dry`, `marshy` or `mixed` (jāṅgala, ānūpa, sādhāraṇa), in the `settings` section (#116). It is unset until he sets it, and unset is unknown.
- **A `stay` entry kind** for time away: one field, `land` (the same three values), with the occurred range as the stay. **No place names, no coordinates.** The app has no location permission, and none is added for this.
- **`habituation.place(view, now)`** returns the current land type (from a stay covering `now`, else `home_land`, else unknown) and the days in it within the habit window (28 days, as for okasātmya). It sets `established` once half the window's days were in that land.
- **Who reads it.** Nothing in the menus. The learner (ADR-006 §5) uses "away from home land" and the days in the current land type as context covariates, because travel changes sleep, food and routine. The acute-penalty relief that okasātmya gets is not given to place until the ledger has an acute penalty, which no issue has yet.

### 4. Not built

- **A residence history.** Where he lives within a city carries no classical meaning. The moves that matter, from one kind of land to another, are covered by `stay`.
- **Weather from the internet** (hard rule 1). Temperature and humidity come from entries or sensors, as `viruddha_season` and `viruddha_place` already read them.

## Consequences

- Two entry kinds (`season_mark`, `stay`), one setting (`home_land`), one data file with its schema.
- Option sets start offering the four G0 measures that have `avoid` rules, in the seasons that allow them.
- Issues: the season calendar with `season_mark` and the season for option sets, plus the verse check at review (Sonnet, M): #166; ṛtusandhi pacing (Sonnet, S): #167; place (Sonnet, S): #168.
- `engine/docs/habituation.md` points here in place of "not built".

## Rejected

- **Season from temperature alone.** The texts' seasons carry regimens that aren't only thermal (rains clothing, autumn's pitta). Temperature already drives the season incompatibility. The calendar drives season rules.
- **Tropical (solstice) boundaries.** The months the texts name follow the lunar-solar year, and the sidereal solar months stay closer to them.
- **Asking him to set a calendar up front.** It would be a setup prompt. Defaults stand until he marks a season himself.

## Sources

- Caraka Saṃhitā, Sūtrasthāna 6.4 (six seasons, two halves), 6.49 (okasātmya), 7.36–38 (gradual change); months per the commentary table on carakasamhitaonline.com (Tasyashiteeya Adhyaya).
- Aṣṭāṅga Hṛdaya, Sūtrasthāna 3.58 (ṛtusandhi, seven days either side), as commonly cited; not yet checked.
- Caraka Saṃhitā, Sūtrasthāna 26.86–89 (place and time incompatibility), already in `rules_incompatibility.json`.
