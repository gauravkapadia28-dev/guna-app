# Bridge

Module `guna_engine.bridge` (standard library only; ADR-001 §2). One entry point: `handle(request: str) -> str`. It never raises.

## Envelope

Request: `{"v": 1, "id": <string or null>, "op": "<area>.<verb>", "args": {...}}`.
Success: `{"v": 1, "id": <echoed>, "ok": true, "result": ...}`.
Failure: `{"v": 1, "id": <echoed>, "ok": false, "error": {"code", "message", "detail"}}`.

`id` is echoed when the request parsed far enough to read it, otherwise `null`. Instants are ISO-8601 UTC strings ending in `Z`; requests may use any offset but must include one.

| Code | When |
| --- | --- |
| `bad_request` | Not strict JSON (`NaN` and `Infinity` are refused), not an object, or `v`, `id`, `op`, `args` have the wrong type |
| `unsupported_version` | `v` is an integer the engine doesn't speak; `detail.bridge_versions` lists the ones it does |
| `unknown_op` | No such op |
| `invalid_args` | An argument is missing or malformed (`detail.field` when known), or the store rejected a value |
| `invalid_payload` | An entry payload doesn't match its kind (`detail.field` names the field, `kind` for an unknown kind, or `payload` for too few fields) |
| `not_found` | No such entry |
| `conflict` | The entry's state forbids it (retracted, or not an unconfirmed draft) |
| `not_open` | A store op before `engine.open` |
| `internal` | Anything else; `detail.traceback` is set only when opened with `debug: true` |

Ops register with the `@op("<area>.<verb>")` decorator, so later issues add ops without touching dispatch.

## Entry JSON

`{entry_id, version, kind, payload, occurred: {start, end, precision, tz}, logged_at, supersedes, retracted, source, confirmed, backfilled, external_ref}`.

## Ops

- `engine.info` (works before open): `{engine, bridge_versions: [1], schema_version, python, numpy}`; `numpy` is the version string or `null`.
- `engine.open` `{path, debug?}`: opens or creates the store and runs migrations. It also records the SHA-256 and `version` of each packaged data file (`knowledge.record_versions`); the first recording marks nothing, and later `analysis.run` calls redo sitting checks, parameter fits and claim registration when a file's content is new (ADR-006 §8). The same path again is a no-op; a different path closes the old store first. Returns `{schema_version, path}`.
- `kinds.list` `{}` (works before open): `{version, kinds: [...]}`, the entry-kinds catalogue as in `data/kinds/entry_kinds.json`; the app builds its forms from it.
- `store.record` `{kind, payload, occurred: {start, end, precision, tz}, source, external_ref?, backfilled?}`: version 1; returns the entry. `precision` may be `day_span` for a stretch or period summary (`store.md`, ADR-008), with `payload.span`; a span the store refuses is `invalid_args` with `detail.field` `occurred`, `precision` or `span`. `store.edit` checks spans the same way.
- `store.edit` `{entry_id, changes}`: `changes` may hold `payload`, `occurred` (`{start, end}`, plus `precision` and `tz` if they change), `precision`, `tz`. Returns the new version.
- `store.retract` `{entry_id}`: returns the retraction version.
- `store.confirm_draft` `{entry_id}`: returns the confirmed version.
- `store.current` `{kind?, start?, end?, exclude_passive?}` (`exclude_passive` drops `source=passive` rows): `{entries: [...]}` latest confirmed, non-retracted versions overlapping the range.
- `store.history` `{entry_id}`: `{versions: [...]}` oldest first.
- `store.drafts` `{}`: `{entries: [...]}` unconfirmed, non-retracted drafts.
- `store.record_passive` `{kind, payload, occurred: {start, end, tz}, external_ref, modified_at, source?}` (`source` is `passive`, the default, or `draft`): `{status: "added"|"updated"|"unchanged", entry_id, version}`.
- `store.retract_external` `{external_ref, keep?}`: retracts the ref and its `<ref>:<part>` entries except those in `keep`; confirmed drafts stay. `{retracted: <n>}`.
- `store.draft_duplicates` `{}`: `{duplicates: {<draft entry_id>: [entry, ...]}}`.
- `store.merge_draft` `{draft_id, entry_id}`: adds the draft's payload fields the entry lacks, retracts the draft; returns the entry.
- `store.heartbeat` `{what, at, signals?}`: appends a heartbeat (see `store.md`) and returns it.
- `store.heartbeats` `{start, end}`: `{heartbeats: [{what, at, signals?}]}` with `at` in the range, oldest first.
- `food.recent_items` `{}`: `{items: [...]}` the 50 most-used item strings of current food entries, most used first (ties: eaten most recently).
- `pack.import` `{pack}`: imports a personal pack (the parsed JSON; ADR-001 §6). Returns `{added, updated, unchanged, by_section: {medicines, phase_history, dishes, baseline: {added, updated, unchanged}}}`. On any error nothing is imported and the response is `invalid_args` with `detail.field` naming the first bad field, for example `medicines[1].doses[0].amount`. The optional `baseline` section is an object whose allowed items are `agni`, with `{"state": "sama" | "tikshna" | "manda" | "vishama"}` (ADR-011 §3), and `low_doshas`, with `{"doshas": [...]}` a non-empty list of unique values from `vata`, `pitta`, `kapha` (ADR-013 §3), for example `"baseline": {"agni": {"state": "manda"}, "low_doshas": {"doshas": ["kapha"]}}`; any other item id, state or doṣa, a repeated doṣa or an empty list is refused and nothing is imported.
- `export.dump` `{}`: `{format: "guna-export", format_version: 1, exported_at, engine, tables}`; `engine` is the `engine.info` answer and `tables` maps every table to all its rows as stored (retracted versions and unconfirmed drafts included). The result is his whole data in plain text: the app encrypts it before writing it (ADR-001 §4).
- `pack.medicines`, `pack.dishes` `{}`: `{items: [...]}` the latest data of each item, in first-import order.
- `backup.snapshot` `{path, source?}`: writes a copy of the open database to `path`, or of the unopened database at `source` without migrating it. Returns `{schema_version, engine}`. The copy is plain text: the app encrypts it before it leaves app storage.
- `backup.inspect` `{path}`: `{schema_version, entries, signals, drafts, versions, newest_entry}` of a snapshot. Needs no open store.
- `backup.restore` `{path}`: replaces the open database with the snapshot, migrated forward. Returns `{schema_version, from_schema_version, stale}`; `stale` counts derived rows marked for recomputation. A table is derived when it has both `engine_version` and `stale` columns; frozen records have no `stale` column (see `backup.py`).
- `comparison.register` `{spec: {arms, unit: {type, days?}, start, tz, washout_hours?, outcomes: [{kind, field | agg, better, role}], target_blocks}}`: freezes a randomised comparison and its whole schedule (ADR-004 §2). Only G0 measures from the engine's catalogue are accepted, and the catalogue is empty until stage 4. Returns `{comparison_id}`; a refused spec is `invalid_args` with `detail.field`.
- `comparison.propose_washout` `{arms, unit: {type, days?}}`: the washout to offer in comparison setup (ADR-006 §6): `{hours, basis, tau_hours, n, arms_unlearned}`. `basis` is `learned` (`hours` = `min(72, ceil(3 × tau_hours))`, from the longest learned fade time among the arm measures, their own or their fade class's) or `default` (0, or 24 for blocks; `tau_hours` null, `n` 0). Priors never count. `arms_unlearned` lists the arm measures with no learned fade time. `arms` and `unit` are checked as in `comparison.register`. Nothing is stored; to use the proposal, pass `hours` as `washout_hours`.
- `comparison.extend` `{comparison_id, extra_blocks}`: appends blocks (60 in total at most). `comparison.stop` `{comparison_id}`: stops it. Both return `{comparison_id, version}`; a stopped comparison answers `conflict`. Drawn units never change.
- `comparison.get` `{comparison_id}`: `{comparison_id, version, status, spec, units: [{unit_index, block_index, start, end, arm, drawn_at}]}`; `spec.seed` is a decimal string.
- `comparison.list` `{status?}`: `{comparisons: [{comparison_id, version, status, spec}]}`.
- `comparison.today` `{comparison_id, now?}`: `{unit: {arm, withheld, unit_index, start, end} | null}`; `null` outside the schedule or once stopped. If the arm's measure is no longer G0, `arm` is `null` and `withheld` is `"gate"`; otherwise `withheld` is `null`.
- `comparison.extend` is refused (`invalid_args`, `detail.field: extra_blocks`) once the new blocks would start in the past.
- `comparison.result` `{comparison_id, now?}`: `{result, plain_words}`. `result` holds `arms`, `reference`, `units_elapsed`, `units_planned`, `interim`, `stopped_early`, `input_report` and per outcome `itt` and `per_protocol` effects (`arm`, `reference`, `diff`, `sd`, `ci80`, `ci95`, `p_better`, `n_by_arm`, `autocorr`, `basis`), `n_unknown`, `unknown_units`, `n_unknown_adherence`, `exploratory`, and for the primary outcome `randomisation_p` and `carry_over`. `plain_words` has one line per outcome (ADR-004 §2).

## Calendar

What the calendar screen shows (ADR-008 §8; `calendar.md`). Both ops only read.

- `calendar.month` `{year, month, tz}`: `{days: [...], input_report}`, one item per local day of the month in `tz`: `{date, entries: {kind: {manual, confirmed_draft, passive, import}}, passive_signals, drafts, spans: [...], stays: [...], state}`. `state` is `logged` or `unknown`, never "none" or 0. A bad `year`, `month` or `tz` is `invalid_args` with `detail.field`.
- `calendar.day` `{date, tz}`: `{date, entries: [{entry_id, kind, source, confirmed, occurred, precision}], drafts: [...], passive_signals, spans, stays, state, input_report}` for one local day. A bad `date` or `tz` is `invalid_args` with `detail.field`.

## Analysis

- `analysis.ledger` `{now?}`: `{methods: [{target, method, version, state, weight, scored_prospective, scored_backtest, mean_log_score_60d, reason, input_report}]}`. `input_report.missing` has `{signal: "backtests", reason: "pending", count}` for a shadow method that still lacks backtests (count is how many). One row per target and method version that has a state or a scored forecast. The ensemble shows as `scored`: it is scored like any method but never weighted (ADR-004 §3).
- `analysis.forecast_today` `{now?}`: `{forecasts: [{target, origin, window_start, window_end, distribution, input_report}]}`, the ensemble forecasts stored for today's origin (04:00 local). A gaussian target's distribution is `{"type": "mixture", "components": [{w, mu, sigma}]}`; phase is `{"type": "categorical", "probs"}`. Empty until the analysis job has made them.
- `analysis.run` `{budget_ms, allow_heavy?, max_priority?, now?}`: works through the analysis queue for at most `budget_ms` (1 to 600000; the app calls with 500 at a time). Priorities: 1 edits to the past (recompute), 2 today's forecasts, 3 scoring with weights and states, 4 refits, daily fits and checks, 5 heavy work (backtests for shadow methods, most valuable method first, each day committed so an interrupted run resumes without repeats). `max_priority` (whole number 1 to 5, default 4) skips work above it; `allow_heavy: true` means 5 and still works. The app calls with `max_priority: 2` first (ADR-004 §5a). Returns `{done: {recomputed, forecasts_made, scored, states_written, refits, backtests}, backlog: {recompute, forecasts_due, unscored, backtests, by_priority: {"1", "2", "3", "4", "5"}}, elapsed_ms, stopped_by_budget}`. Each run is recorded in the `analysis_runs` table.
- `claims.list` `{state?}`: `{claims: [{claim_id, state, tier, n, estimate, basis, source, mapping, text, bh_filtered, label}]}`, the newest version of each claim in the falsification ledger (ADR-006 §7). `state` is `open`, `holding`, `reversed`, `weakening` or `inconclusive`; anything else is `invalid_args` (`detail.field: state`). `text` is ready to show and never says a claim is proven (hard rule 6); `mapping` says whether the mapping is `classical` or `ours`. Claims are registered by `analysis.claims.register_claims`; until then the list is empty. `bh_filtered` is `null` until the monthly check (`monthly.md`) has run; a filtered claim has `label` "may be chance" and is shown with it, never hidden (ADR-003).

## State

- `state.change_points` `{series, now?}`: where `series` shifted over the last 120 local days (`changepoint.md`). `series` is `phase` or `sleep_hours`; anything else is `invalid_args` (`detail.field: series`). Returns `{series, current_run: {started, probability}, changes: [{day, probability}], input_report}`. `started` and `day` are local dates (`YYYY-MM-DD`). `current_run` is `null`, and `changes` empty, with fewer than 3 known days. Nothing is stored and nothing is notified.
- `hunches.results` `{tz?, now?}`: every live `hunch` with its outcome, scores and references (`hunches.md`). `tz` names the zone whose local day ends each `check_by` (default: the zone each hunch was logged in); an unknown name is `invalid_args` (`detail.field: tz`). Returns `{hunches: [{entry_id, target, confidence, check_by, status, outcome, outcome_at, version, brier, log, climatology, ensemble}], last_10, all, calibration, input_report}`. Nothing is stored and nothing is notified.

## Menus

- `state.now` `{now?}`: one reading of the current state from the last 7 days of phase ratings (`state.md`). Returns `{state, band, latest_phase, latest_day, slope, low_kind, text, input_report}`. `state` is a menu state or `null` (offer only what suits every state); `band` is `low`, `rising`, `sliding`, `steady`, `high` or `unknown`. `text` is ready to show. Nothing is stored.
- `state.agni` `{at?}`: which state of digestion the signs logged in the 7 days before `at` (default now) point to (`agni.md`, ADR-011). Returns `{at, label, strong, scores, signs, baseline, thresholds_mapping, input_report}`. `label` is `sama`, `tikshna`, `manda`, `vishama`, `mixed` or `unknown`; `strong` is `true`, `false` or `null` (mixed and unknown); `scores` is `{tikshna, manda, vishama}`, each `null` without a known sign for it; `signs` is `[{id, value, evidence: {state: x}, entries, known}]`; `baseline` is his usual state from the personal pack or `null`. An `at` that is not an instant is `invalid_args` (`detail.field: at`). Nothing is stored.
- `state.regularity` `{days?, now?}`: sleep regularity over the last `days` local days (7 to 60, default 14; else `invalid_args`, `detail.field: days`), from confirmed sleep entries (`regularity.md`). Returns `{days, days_known, pairs_n, sri, wake_sd_min, bed_sd_min, mid_sd_min, text, input_report}`; each score is `null` until it has enough data, and `text` says what is missing. Nothing is stored.
- `state.night_hr` `{days?, now?}`: night heart rate over the last `days` local nights (3 to 60, default 14; else `invalid_args`, `detail.field: days`), from heart-rate buckets inside confirmed sleep (`night_hr.md`). Returns `{days, nights: [{date, bpm_low, bpm_mean, covered}], nights_known, text, input_report}`; a night with too little coverage has `null` values, and `text` says what is missing. Nothing is stored.
- `sleep.night` `{entry_id, merge_minutes?, margin_minutes?}`: one sleep entry, the phone's bouts and Health Connect's side by side, never averaged (`sleep_bouts.md`). `merge_minutes` is 1 to 30 (default 5) and `margin_minutes` 0 to 10 (default 2); else `invalid_args` with `detail.field`. An unknown, retracted or non-sleep `entry_id` is `not_found`. Returns `{entry, phone, health_connect, agreement, input_report}`. `entry` is `{entry_id, start, end, awakenings, wake_bouts, confirmed, source}`; `phone` is always an object `{status, reason, bouts, awakenings, unknown_minutes}` (`no_phone_data` gives `bouts: []` and `awakenings: null`); `health_connect` is `{entry_id, start, end, awakenings, wake_bouts, confirmed}` or `null`; `awakenings` is `null` when unknown, never 0. `agreement` has one `{pair, counts, wake_minutes, overlap_share, disagree}` per pair of sources (`entry`, `phone`, `health_connect`) that both have a bout. Instants are UTC text ending in `Z`. Nothing is stored.
- `exposures.similar` `{entry_id, limit?}`: earlier times he did the same thing, with what followed each (`similar.md`, ADR-010 §3). `limit` is 1 to 50 (default 20; else `invalid_args`, `detail.field: limit`). An `entry_id` whose kind is not `substance`, `food`, `measure_log` or `exercise`, or that is a span of days, is `invalid_args` (`detail.field: entry_id`); an unknown or retracted one is `not_found`. Returns `{current, rows, total, input_report}`. `current` and each row hold `{entry_id, kind, occurred: {start, end, precision}, amount: {value, unit} | null, amount_match, stomach, stomach_source, phase, medicine_levels, days_since_previous, effect_checks, after_48h, input_report}`. `amount_match` is `similar` (within 25% of the current amount, same unit), `unknown` (either amount missing or the units differ) or `different`; it is `null` on `current`. Rows are ordered similar, unknown, different, each newest first, cut to `limit`; `total` counts them before the cut. `stomach` is `empty`, `light`, `full`, `fed` or `unknown`; `stomach_source` is `logged`, `inferred` or `null`. `phase` is `{entry_id, occurred, phase}` or `null`. `medicine_levels` is `[{medicine_id, level, status}]` (empty without a profile). `days_since_previous` is `null` before the first logged one. Read-only; no recommendations.
- `menu.today` `{now?}`: today's menu of up to three option sets (`menu.md`). The first call in a menu day (from 04:00 local) builds and freezes it; later calls return the same sets. Returns `{menu_id, day, state, sets: [{set_id, slot, mechanism, offer_probability, purity: {verdict, reasons}, purity_text, members: [{id, english, role, gate, step, step_text, when, note, sources, watch_days}], dependencies: [{of, needs, note}]}], input_report}`. `state` has the shape `state.now` returns. `when` is an extra condition of the measure, or `null`. `sets` is `[]` when nothing can be offered. Nothing is built unless the app asks.
- `menu.warnings` `{now?}`: what the measures and food logged in the last 24 hours leave pushing the wrong way (`residual.md`). Returns `{warnings: [{kind, text, measure_ids, dosha, set_id, fix_id}], watches: [{measure_id, english, gate, since, until}], input_report}`. `kind` is `compensator_skipped`, `uncompensated` or `dependency_skipped` for measures, and `food_pair`, `food_caution`, `food_kind` or `food_learned` for food; `dosha`, `set_id` and `fix_id` may be `null` (always, for food). `text` is ready to show. Nothing is stored and nothing is notified: the app asks when it is opened (hard rule 3).
- `measures.list` `{gate?, state?}` (works before open): `{measures: [{id, english, gate, mechanism, offered_in, watch_days, note, sources}]}`, the measure catalogue in file order. Absent `gate` lists G0 and G1; `gate` may be `G0`, `G1` or `G2` (one gate only). `G3` or any other value is `invalid_args` (`detail.field: gate`); G3 is never listed. `state` keeps only measures whose `offered_in` contains it; any other value is `invalid_args` (`detail.field: state`). `watch_days` and `note` are `null` when absent.

## Settings

- `settings.get` `{}`: `{source_preference, source_preference_options: [{value, label}], source_preference_help, home_land, home_land_options: [{value, label}], home_land_help}`. The default source preference is `both_by_data`. `home_land` is `null` until he sets it; there is no default (ADR-003).
- `settings.set` `{source_preference?, home_land?}`: give at least one, otherwise `invalid_args`. Each one given is saved; both are checked before either is saved, so an invalid value saves nothing. Returns the same as `settings.get`.
