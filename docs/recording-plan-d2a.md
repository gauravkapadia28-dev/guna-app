# Recording Plan · D2a (Single-session watch sleep correction)

> **Status: PROPOSED FOR D2a — planning only; no production/test edits.**
> This document is the implementation-ready, test-first work packet for **D2a** (correcting one watch sleep session). It makes **no** changes to `engine/`, `app/`, tests, schema, or any existing doc, and performs no commits or pushes. Owner/reviewer approval is required where indicated below.

**Verified checkout baseline:** `main` at `23f5a94fa7014d0f58cb30374095ffcccaaa7b9c`, schema 13 (with pre-existing uncommitted working-tree changes already present for H01, H02a, H02b, H03a–d, H04a/H04b, H05a, and D1a, left untouched). All payloads, IDs, dates, and records below are **synthetic**.

Companion specs: [recording-watch-corrections.md](recording-watch-corrections.md) · [recording-independent-review.md](recording-independent-review.md) · [recording-handoff.md](recording-handoff.md) · [recording-plan-c1-d1.md](recording-plan-c1-d1.md) · [recording-prd.md](recording-prd.md) (§7) · [recording-ux.md](recording-ux.md) (UX4).

---

## 1 · Goal, prerequisites, affected report IDs, existing behavior, and exclusions

- **One goal:** Let the user review, correct, confirm, mark as a nap, dismiss, or retract **one** sleep session (watch draft or saved sleep) safely and atomically — with explicit preview of excluded wake periods, distinct handling of elapsed vs estimated asleep time, distinct `null` / `0` / `[]` awakening states, single version-guarded writes, conflict recovery that keeps user input, and sync safety that never overwrites corrections or revives user dismissals — with **no schema change**.
- **Prerequisites (status verified in current working tree):**
  - **H04a + H04b** — `sleep.night` returns `entry.version` and `interval_available`, and [`SleepNightViewModel.kt`](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNightViewModel.kt#L68-L128) now performs a **single version-guarded write** (`store.confirm_draft` with merged payload for drafts, `store.edit` for confirmed sleeps, both with `expected_version`). *Already present uncommitted.*
  - **D1a** — standalone Morning rating default on `Today` plus `"Reveal last night"` ([`TodayScreen.kt`](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt#L171-L192), [`TodayViewModel.kt`](../app/src/main/kotlin/app/guna/tracker/today/TodayViewModel.kt#L290-L315)) so Reveal never auto-confirms a draft. *Already present uncommitted.*
  - **Schema 13** — `entry_versions.retract_reason` (`'user' | 'external' | NULL`) already exists ([`schema.py`](../engine/src/guna_engine/store/schema.py#L439-L442)). **No schema change is needed for D2a.**
- **Affected D2a requirements / scope IDs:**
  - Entry points: `More → Drafts → Change time / Change details`, saved `Sleep → Edit` (from `Detail`), and proposed `"Review last night's sleep"` after Reveal on `Today` (opening, revealing, or pressing Back **never** confirms anything).
  - Manual sleep logging when the watch missed a night remains unchanged and available.
  - Editing onset, final waking, awakening count, and individual awake periods (add, move, remove), distinguishing in-bed-awake from asleep, independent restedness rating (`quality`), approximate reports retaining original precision, explicit `nap` marking, dismissing false detections, and retracting mistaken confirmations with history.
  - Elapsed start-to-end time kept distinct from estimated time asleep; count alone never supplies minutes.
- **Verified existing behavior and bugs (current facts):**
  1. **Two-write, unguarded bug in [`DraftsViewModel.kt`](../app/src/main/kotlin/app/guna/tracker/entry/DraftsViewModel.kt#L66-L120):**
     - `confirm()` calls `engine.call("store.edit", ...)` at **L100** with **no `expected_version`**, and then calls `engine.call("store.confirm_draft", confirmArgs)` at **L119** with **no `expected_version`**.
     - `confirmArgs` omits `expected_version` both for normal drafts (`idArgs`, **L88 / L145**) and incomplete exercise drafts (**L90–L95**).
     - `store.edit` (**L107–L112**) sends only `start` and `end`, omitting `precision` and `tz`.
     - If `store.edit` succeeds and `store.confirm_draft` fails (conflict, validation error, process kill), the draft is left half-mutated at `v+1` with `source_modified_at = None` (permanently severing automatic collector updates) and still unconfirmed.
     - [`DraftsViewModelTest.kt`](../app/src/test/kotlin/app/guna/tracker/entry/DraftsViewModelTest.kt#L60-L68) (`aChangedTimeIsSavedBeforeConfirming`) currently **locks in** the two-write sequence: `assertEquals(listOf("store.edit", "store.confirm_draft"), writes)`.
  2. **Other unguarded draft / sleep write paths:**
     - [`DraftsViewModel.kt:123`](../app/src/main/kotlin/app/guna/tracker/entry/DraftsViewModel.kt#L123) — `fun dismiss(draftId: String)` passes only `entry_id` to `store.retract`, with **no `expected_version`**.
     - [`DraftsViewModel.kt:126-134`](../app/src/main/kotlin/app/guna/tracker/entry/DraftsViewModel.kt#L126-L134) — `fun merge(draftId: String, entryId: String)` calls `store.merge_draft` with **neither** draft nor target `expected_version`.
     - [`DraftsViewModel.kt:147-159`](../app/src/main/kotlin/app/guna/tracker/entry/DraftsViewModel.kt#L147-L159) + [`DraftsScreen.kt:69-70`](../app/src/main/kotlin/app/guna/tracker/ui/DraftsScreen.kt#L69-L70) — `act()` unconditionally calls `load()` after an error and replaces `mutableState.value`; `rememberSaveable(entry.version)` discards the user's edited `start`/`end` (and `effort`) if `entry.version` bumped concurrently.
     - [`FormViewModel.kt:669-679`](../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt#L669-L679) — `editArgs()` calls `store.edit` with **no `expected_version`**. Also [`FormViewModel.kt:619-620`](../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt#L619-L620) silently returns `saved = true` for a no-op edit without checking whether the record changed in the background.
     - [`DetailViewModel.kt:79`](../app/src/main/kotlin/app/guna/tracker/entry/DetailViewModel.kt#L79) — `retract()` calls `store.retract` with **no `expected_version`**. *(Adjacent non-sleep unguarded writes noted for completeness, out of D2a scope: `DetailViewModel.kt:113` `fixMealRef`, `DetailViewModel.kt:135` `editSpan`, `CalendarViewModel.kt:135` `editSpan`.)*
  3. **No UI editor for `wake_bouts` in `FormScreen`:** [`FormScreen.kt:423`](../app/src/main/kotlin/app/guna/tracker/ui/FormScreen.kt#L423) falls through to `else -> Text("Not editable here")` for `FieldType.OTHER` (`wake_bouts`, `type: "interval_list"` in [`entry_kinds.json`](../engine/src/guna_engine/data/entry_kinds.json#L68-L74)). Users can currently drop/move phone-proposed bouts in `SleepNightSection`, not add/move/remove arbitrary awake periods in the sleep edit flow. *Good news:* [`Form.kt:65`](../app/src/main/kotlin/app/guna/tracker/entry/Form.kt#L65) already preserves an explicit empty array `wake_bouts: []` without dropping it.
  4. **Tiny engine / bridge gap in `confirm_draft`:**
     - [`Store.confirm_draft`](../engine/src/guna_engine/store/store.py#L759-L819) and [`bridge._confirm`](../engine/src/guna_engine/bridge.py#L303-L309) accept only `(entry_id, payload=None, expected_version=None)`. They **do not** accept `occurred`, `precision`, or `tz`, so correcting a draft's onset/final waking and confirming it in **one atomic transaction** is currently impossible via `store.confirm_draft`.
  5. **Coarse `check_intervals` error & `restore_version` retraction limit:**
     - [`check_intervals`](../engine/src/guna_engine/store/store.py#L157-L166) raises `PayloadError(name, f"every {name} item lies inside the entry's time")` without identifying *which* bout fell outside `[start, end]`.
     - [`Store.restore_version`](../engine/src/guna_engine/store/store.py#L821-L862) requires `prev = self._live(entry_id)` (**L836**) and `not target.retracted` (**L847**). It safely undoes a confirmed version back to an earlier live version (such as the original unconfirmed draft), but **cannot** reopen an already-retracted entry (dismissed draft or retracted confirmation) without an explicit reopen policy (see §6).
  6. **Sync reconciliation behavior already supports D2a safety:**
     - [`Store.record_passive`](../engine/src/guna_engine/store/store.py#L926-L1025) returns `("unchanged", prev)` whenever `prev.source_modified_at is None` (which `edit`, `confirm_draft`, and `retract` all set) or whenever `prev.retracted` and `prev.retract_reason != "external"`.
     - [`Store.retract_external`](../engine/src/guna_engine/store/store.py#L1030-L1064) skips confirmed drafts (`source == "draft" and confirmed`) and edited drafts (`source_modified_at is None`), and stamps `retract_reason = "external"` only on unconfirmed, unedited collector drafts.
  7. **Awakenings & reader behavior:**
     - [`sleep_awakenings`](../engine/src/guna_engine/sleep_bouts.py#L39-L49) returns explicit `awakenings` when present, else `len(wake_bouts)` when `wake_bouts` is present (so `[]` → `0`), else `None` (unknown).
     - [`baselines.py`](../engine/src/guna_engine/baselines.py#L144-L165) (`_sleep_wakes`, H01/H02b) reuses `sleep_awakenings` and uses `has_precise_sleep_interval` ([`sleep_time.py:19-38`](../engine/src/guna_engine/sleep_time.py#L19-L38)).
     - [`hr_tags.py:44-52`](../engine/src/guna_engine/hr_tags.py#L44-L52) and [`night_hr.py:149-156`](../engine/src/guna_engine/night_hr.py#L149-L156) read `wake_bouts` directly as UTC intervals and skip unreadable items.
     - [`HealthModels.kt:238-347`](../app/src/main/kotlin/app/guna/tracker/health/HealthModels.kt#L238-L347) produces `external_ref = "hc:sleep:<id>"`, `source = "draft"`, `awakenings`, and `wake_bouts` with `from = "health_connect"`, clipped to whole seconds inside `[start, end]`.
- **Explicit exclusions (do NOT bundle into D2a):**
  - **D2b:** splitting one session into multiple, merging multiple sessions, cross-source links, and any change to Pulse hours, forecast targets, scoring, or inference.
  - **Automatic learning** or proposed corrections derived from historical watch errors (deferred).
  - **Health Connect write-back** (never write back to Health Connect).
  - **Inferring missing sleep stages**, treating **phone silence as sleep**, or inventing precise wake minutes from an awakening count alone.
  - **Schema changes** (must stay on schema 13).
  - **Unrelated unguarded non-sleep edits** (`DetailViewModel.fixMealRef`, `DetailViewModel.editSpan`, `CalendarViewModel.editSpan`).
  - **Re-opening `store.merge_draft` identity design** beyond optional version-guarding if kept reachable (separate from D2b multi-session merge).
  - **Device validation claims** (TalkBack, large text, real watch sync, keyboard insets stay pending until tested on hardware).

---

## 2 · Exact files and symbols to inspect or edit

| File | Symbols | Role / Minimal D2a change |
|---|---|---|
| [`engine/src/guna_engine/store/store.py`](../engine/src/guna_engine/store/store.py) | `confirm_draft` (L759–L819), `check_intervals` (L157–L166), `edit` (L649–L729), `retract` (L746–L757), `restore_version` (L821–L862), `record_passive` (L926–L1025), `retract_external` (L1030–L1064) | **Edit (`confirm_draft` only, zero schema change):** add optional `occurred: Occurred \| None = None`, `precision: str \| None = None`, `tz: str \| None = None`. Inside `_do()` (single `BEGIN IMMEDIATE` tx after `expected_version` check), compute `(start, end)` via `_range(..., measured=prev.source in ("passive", "draft"), interval=is_interval(prev.kind))`, run `check_span`, `check_intervals`, `check_dates`, clear `source_modified_at=None`, preserve `source`, `external_ref`, `source_origin`, `backfilled`, and earlier versions. **Keep `check_intervals` strict** (never trim); optionally include offending index/range in its error message (`detail` stays `field="wake_bouts"`). Inspect `merge_draft` (L1079–L1102): optionally add `expected_draft_version` / `expected_target_version` if D2a keeps `"Merge into it"` on sleep drafts. **No change** to `record_passive` or `retract_external` semantics. |
| [`engine/src/guna_engine/bridge.py`](../engine/src/guna_engine/bridge.py) | `_confirm` (L303–L309), `_edit` (L271–L295), `_retract` (L297–L301), `_restore_version` (L311–L316) | **Edit (`_confirm` only):** parse optional `occurred` (via `_occurred`), `precision`, `tz` and pass through to `Store.confirm_draft`. Keep `expected_version` pass-through. |
| [`engine/src/guna_engine/sleep_bouts.py`](../engine/src/guna_engine/sleep_bouts.py) | `sleep_awakenings` (L39–L49), `sleep_night` (L259–L338) | **Inspect (no edit required):** already preserves explicit `awakenings` over `len(wake_bouts)`, keeps `null` vs `0` distinct, returns `entry.version` and `interval_available`. |
| [`engine/src/guna_engine/baselines.py`](../engine/src/guna_engine/baselines.py), [`hr_tags.py`](../engine/src/guna_engine/hr_tags.py), [`night_hr.py`](../engine/src/guna_engine/night_hr.py), [`sleep_time.py`](../engine/src/guna_engine/sleep_time.py) | `_sleep_wakes`, `hr_tags`, `_wake_minutes`, `has_precise_sleep_interval` | **Inspect / regression-verify (no edit required):** confirm corrected exact vs approximate precision, explicit `nap`, `wake_bouts`, and `retract` propagate cleanly with zero D2b target changes. |
| [`app/src/main/kotlin/app/guna/tracker/entry/DraftsViewModel.kt`](../app/src/main/kotlin/app/guna/tracker/entry/DraftsViewModel.kt) | `confirm` (L66–L121), `dismiss` (L123), `merge` (L126–L134), `act` (L147–L159), `load` (L161–L179) | **Edit:** (1) Replace the two-write `store.edit` + `store.confirm_draft` with **one** version-guarded `store.confirm_draft` call passing `expected_version = entry.version`, optional `occurred` (with `start`, `end`, `precision`, `tz`), and optional `payload`. (2) Change `dismiss(draft: EntryVersion)` to pass `expected_version = draft.version` to `store.retract`. (3) Compute excluded `wake_bouts` before sending; refuse and surface the specific bout(s) rather than calling `store.edit`. (4) On `conflict` (or error), **preserve** the user's in-progress edits in state instead of wiping them on reload, and expose a `"Review updated record"` action. |
| [`app/src/main/kotlin/app/guna/tracker/ui/DraftsScreen.kt`](../app/src/main/kotlin/app/guna/tracker/ui/DraftsScreen.kt) | `DraftsScreen` (L38–L62), `Draft` (L66–L127) | **Edit:** Do not re-key edited text on `entry.version` while the user has unsaved edits or an unresolved conflict; show retained watch bounds, inline preview (`elapsed` vs `known awake` vs `est. asleep`), excluded-bout warning blocking save until adjusted/removed, and `"Review updated record"` banner on conflict. Wire `dismiss(entry)` (not `entry.entryId`). |
| [`app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt`](../app/src/main/kotlin/app/guna/tracker/entry/FormViewModel.kt) | `editArgs` (L669–L681), `save` (L610–L655), `storedInterval` (L467–L488) | **Edit:** (1) Pass `expected_version = original.version` in `editArgs()` and add sleep-only `"Save & confirm"` single atomic `store.confirm_draft` option when editing an unconfirmed `source == "draft"` sleep (never auto-confirm on Save unless explicitly chosen, or keep separate `"Save draft changes"` vs `"Confirm sleep"` buttons). (2) On `conflict`, keep input and show `"Review updated record"` (do not set `saved = true` or overwrite state). (3) Add pure preview + wake-bout helpers (add, move, remove, mark confirmed-empty `[]` vs clear to unknown `null`, preserve explicit `awakenings` on disagreement, identify bouts excluded by shortening bounds). |
| [`app/src/main/kotlin/app/guna/tracker/ui/FormScreen.kt`](../app/src/main/kotlin/app/guna/tracker/ui/FormScreen.kt) & [`KindFields.kt`](../app/src/main/kotlin/app/guna/tracker/ui/KindFields.kt) | `FormScreen` (L98–L250), `KindFields` (L60–L100), `Field` (L312–L429) | **Edit:** Render dedicated `SleepCorrectionFields` (reusable pure helper/composable) for `sleep` showing: retained watch v1 read-only summary (when `external_ref` starts with `hc:sleep:`), onset/final waking (`exact` vs `within_30min`), `nap` toggle, independent `quality` (1–5), `awakenings` (explicit unknown vs `0` vs count + disagreement note), `wake_bouts` editor (add, move, remove, mark "No awake periods" → `[]`, clear to unknown → omitted), live preview distinguishing **Elapsed**, **Known awake**, and **Estimated asleep** (never derived from count alone), excluded-bout blocker, and conflict banner with `"Review updated record"`. |
| [`app/src/main/kotlin/app/guna/tracker/entry/DetailViewModel.kt`](../app/src/main/kotlin/app/guna/tracker/entry/DetailViewModel.kt) & [`ui/DetailScreen.kt`](../app/src/main/kotlin/app/guna/tracker/ui/DetailScreen.kt) | `retract` (L77–L88), `Details` (L80–L140) | **Edit:** Pass `expected_version = latest.version` in `retract()`. On conflict, keep screen loaded, show `"Review updated record"` (reloaded version). Show retained watch version summary alongside current corrected version in history so elapsed 9 h original stays visible. |
| [`app/src/main/kotlin/app/guna/tracker/sleep/SleepNight.kt`](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNight.kt), [`SleepNightViewModel.kt`](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNightViewModel.kt), [`SleepNightSection.kt`](../app/src/main/kotlin/app/guna/tracker/sleep/SleepNightSection.kt) | `SleepNightViewModel.useWakeTimes`, `SleepNightSection.Sources` | **Inspect / reuse pure helpers (already H04b-guarded):** Keep H04b's single version-guarded write intact. Reuse `boutsProblem`, `describeBout`, `fromName`, `STALE_SLEEP_TEXT` — **do not** silently call `clampBout` when shortening a sleep interval in D2a! (`clampBout` is only for dragging a proposed phone bout inside a fixed sleep.) |
| [`app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt`](../app/src/main/kotlin/app/guna/tracker/today/TodayScreen.kt) | `SleepDraftCandidateRow` (L171–L192) | **Minimal copy edit (optional, after D1a):** Add/adjust `"Review last night's sleep"` button label after Reveal opening `Screen.Detail(candidate.entryId)` (never confirms on open/Reveal/Back). |
| [`app/src/main/kotlin/app/guna/tracker/health/HealthModels.kt`](../app/src/main/kotlin/app/guna/tracker/health/HealthModels.kt) & [`HealthCollector.kt`](../app/src/main/kotlin/app/guna/tracker/health/HealthCollector.kt) | `passiveWrites` (L286–L350), `upsertDraft` (L680–L698), `retract` (L700–L707) | **Inspect (no edit required):** verify collector emits `hc:sleep:<id>`, `source="draft"`, `awakenings`, and `wake_bouts` (`from="health_connect"`), and passes `external_ref` + `keep` to `store.retract_external`. |
| Tests: [`engine/tests/test_store.py`](../engine/tests/test_store.py), [`engine/tests/test_sleep_night.py`](../engine/tests/test_sleep_night.py), [`app/src/test/kotlin/app/guna/tracker/entry/DraftsViewModelTest.kt`](../app/src/test/kotlin/app/guna/tracker/entry/DraftsViewModelTest.kt) (+ new focused D2a test files or sections in `FormViewModelTest.kt` / `DetailViewModelTest.kt`) | See §5 | **Edit:** Replace `aChangedTimeIsSavedBeforeConfirming` with single-tx assertion; add full D2a test matrix (§5). |

**Direct writers/readers audit:** No new tables, columns, or `entry_kinds.json` fields. Generated recording map (`tools/build_recording_map.py --check`) is unchanged. All existing fields (`awakenings`, `wake_bouts`, `quality`, `nap`, `sleep_aid`) are already in `entry_kinds.json` v1.

---

## 3 · User-visible flows and exact example copy (`UX4`)

| State | Screen behavior & exact example copy |
|---|---|
| **Entry points (read-only until explicit save/confirm)** | (1) `More → Drafts → Change time` or `Change details`; (2) saved `Sleep → Detail → Edit` (from Calendar, Pulse, or Today saved piece); (3) `Today` after tapping `"Reveal last night"` → `"Review last night's sleep"` opening `Screen.Detail(entryId)`. Opening, revealing, or pressing Back **never** confirms, edits, or dismisses anything. |
| **Manual sleep (watch missed a night)** | Existing `+ → Sleep` (`Screen.Form("sleep")`) stays available and unchanged, producing `source = "manual"`, `confirmed = true`, `external_ref = null`. |
| **Untouched watch draft / retained comparison** | Shows three clearly separated blocks (never averaged): **Watch record (retained)** `"Watch · 2026-03-07 22:30 to 2026-03-08 07:30 (9 h 00 min elapsed)"`; **Your report** (current edited/confirmed values, starting `"Not confirmed yet"`); **Phone suggestions** (from `sleep.night`, read-only until explicitly used — `"Phone silence does not show you slept."`). |
| **Editing onset, final waking, precision, nap, quality** | Exact (`"From – to"`) or approximate (`"Around these times (within 30 min)"`, keeps `precision = "within_30min"` — never turns approximate into exact minutes). Separate `"Nap"` chip (`nap: true`). Separate `"How rested did you feel? (1–5)"` rating (`quality`), independent of watch stages or duration. Label explicitly distinguishes `"In bed awake"` (user-added awake period) from `"Asleep"`. |
| **Awakenings & awake periods (`wake_bouts`)** | Three distinct controls/states: (a) **Unknown** — both blank/omitted: `"Awakenings: unknown · Awake periods: not recorded"`; (b) **Explicit zero** — `awakenings = 0`: `"Awakenings: 0 (you entered 0)"`; (c) **Confirmed empty list** — `"Confirm no awake periods"` sets `wake_bouts = []`: `"Awake periods: none confirmed"`. Users can **Add awake period**, **Move start/end**, or **Remove** any period (each marked `from = "manual"` when created/edited; untouched watch bouts keep `from = "health_connect"`). |
| **Count vs list disagreement** | Example (`awakenings = 2`, 1 listed bout `02:00–02:45`): `"You entered 2 awakenings, but 1 awake period is listed (02:00 to 02:45). Your count of 2 is kept unless you change it."` Never silently overwrites `awakenings` to `1`. |
| **Live preview (elapsed vs estimated asleep)** | Exact interval with complete awake account (synthetic UTC case): `"Elapsed time: 7 h 30 min (2026-03-07 23:15 to 2026-03-08 06:45)"`, `"Known awake time: 45 min (02:00 to 02:45)"`, `"Estimated asleep: 6 h 45 min (only if no other time was awake)"`. Exact interval with **count only** (`awakenings = 2`, no `wake_bouts`): `"Elapsed time: 7 h 30 min · Estimated asleep: unknown (a count alone cannot give minutes)"`. Approximate interval (`within_30min`): `"Approximate range (within 30 min) · Precise sleep duration not calculated"`. Retained watch copy stays visible: `"Original watch range kept in history: 9 h 00 min (22:30 to 07:30)"`. |
| **Shortening excludes an awake period (blocker)** | If new onset/end cuts off or excludes a bout (e.g. shortening end to `06:45` clips `06:30–06:50`), **Save** and **Confirm** are blocked (never silently trimmed!): `"Cannot save yet: shortening the sleep to 06:45 excludes part of the awake period 06:30 to 06:50 (watch). Move or remove that awake period before saving."` |
| **Action & saving (single atomic tx)** | On a draft: `"Save draft changes"` (`store.edit` w/ `expected_version`, stays unconfirmed) OR `"Confirm sleep"` (`store.confirm_draft` w/ `expected_version` + merged `occurred`/`precision`/`tz` + `payload`, **one transaction**). On a confirmed sleep: `"Save changes"` (`store.edit` w/ `expected_version`). On a false detection draft: `"Dismiss"` (`store.retract` w/ `expected_version`, writes `retract_reason = "user"`). On a mistaken confirmation: `"Retract"` (`store.retract` w/ `expected_version`, history kept). While saving: button disabled, `"Saving..."`. |
| **Success** | Brief confirmation: `"Sleep confirmed"` / `"Changes saved"` / `"Draft dismissed"` / `"Sleep retracted (history kept)"`. Reloads updated version; Undo on a fresh confirmation offers `restore_version(to_version = priorVersion, expected_version = newVersion)`. |
| **Partial failure / validation error** | Because correction + confirmation run in **one** transaction, a validation or bridge failure leaves **zero** new versions and **no** partial confirmation. Copy: `"Not saved: <engine message>"` with all user input preserved intact. |
| **Conflict (stale version)** | If `expected_version` fails (`code == "conflict"`), user input is **kept** (not overwritten by reload!) and a banner appears: `"This sleep changed since you opened it. Your edits are kept below."` with button `"Review updated record"` (loads latest version side-by-side or switches after user confirmation). |
| **Back / interruption / return** | Pressing Back from `Drafts`, `Detail`, or `Form` never saves or confirms. Draft scratch or unsaved edits on an existing entry are never silently committed. Process death reloads the actual persisted version from SQLite (never half-confirmed). |

---

## 4 · Synthetic before/after payloads, IDs, time semantics, compatibility, and restore

### Primary synthetic example (UTC)

- **Entry ID:** `"sleep-watch-d2a"`
- **Watch source ref:** `"hc:sleep:synth-20260307-1"` (`source_origin = "com.example.watch"`)
- **Before — v1 (imported watch draft, unconfirmed):**
  ```json
  {
    "entry_id": "sleep-watch-d2a",
    "version": 1,
    "kind": "sleep",
    "source": "draft",
    "confirmed": false,
    "retracted": false,
    "external_ref": "hc:sleep:synth-20260307-1",
    "source_origin": "com.example.watch",
    "source_modified_at": "2026-03-08T07:35:00.000000Z",
    "logged_at": "2026-03-08T07:40:00.000000Z",
    "supersedes": null,
    "backfilled": false,
    "occurred": {
      "start": "2026-03-07T22:30:00.000000Z",
      "end": "2026-03-08T07:30:00.000000Z",
      "precision": "exact",
      "tz": "UTC"
    },
    "payload": {}
  }
  ```
  - Watch elapsed range: **9 h 00 min** (`22:30`–`07:30`). Retained forever in v1 history.

- **User correction + explicit confirmation — single `store.confirm_draft` request:**
  ```json
  {
    "entry_id": "sleep-watch-d2a",
    "expected_version": 1,
    "occurred": {
      "start": "2026-03-07T23:15:00Z",
      "end": "2026-03-08T06:45:00Z",
      "precision": "exact",
      "tz": "UTC"
    },
    "payload": {
      "quality": 3,
      "wake_bouts": [
        {
          "start": "2026-03-08T02:00:00Z",
          "end": "2026-03-08T02:45:00Z",
          "from": "manual"
        }
      ]
    }
  }
  ```

- **After — v2 (single appended version, atomic):**
  ```json
  {
    "entry_id": "sleep-watch-d2a",
    "version": 2,
    "kind": "sleep",
    "source": "draft",
    "confirmed": true,
    "retracted": false,
    "external_ref": "hc:sleep:synth-20260307-1",
    "source_origin": "com.example.watch",
    "source_modified_at": null,
    "logged_at": "2026-03-08T08:00:00.000000Z",
    "supersedes": 1,
    "backfilled": false,
    "occurred": {
      "start": "2026-03-07T23:15:00.000000Z",
      "end": "2026-03-08T06:45:00.000000Z",
      "precision": "exact",
      "tz": "UTC"
    },
    "payload": {
      "quality": 3,
      "wake_bouts": [
        {
          "start": "2026-03-08T02:00:00Z",
          "end": "2026-03-08T02:45:00Z",
          "from": "manual"
        }
      ]
    }
  }
  ```
  - **Time accounting (never conflated):**
    - Watch v1 (retained in history): `22:30`–`07:30` → **9 h 00 min elapsed**.
    - Corrected v2 elapsed: `23:15`–`06:45` → **7 h 30 min elapsed**.
    - Known awake bout: `02:00`–`02:45` → **45 min**.
    - Estimated time asleep (only if all awake time is accounted for): `7 h 30 min − 45 min` = **6 h 45 min**.
    - Derived awakening count: `len(wake_bouts)` = `1` (while `payload` omits `awakenings`, so no fabricated explicit count is written).
  - **Comparison variant — count only:** `payload = {"awakenings": 2}` (no `wake_bouts`). Elapsed = `7 h 30 min`, estimated asleep = **unknown** (`null`).
  - **Comparison variant — disagreement:** `payload = {"awakenings": 2, "wake_bouts": [{"start":"2026-03-08T02:00:00Z","end":"2026-03-08T02:45:00Z","from":"manual"}]}`. `sleep_awakenings` preserves **2**; UI explains the mismatch.
  - **Comparison variant — distinct empty states:**
    - Unknown: `payload = {}` → `sleep_awakenings == None`.
    - Explicit zero: `payload = {"awakenings": 0}` → `sleep_awakenings == 0` (no `wake_bouts` key).
    - Confirmed empty list: `payload = {"wake_bouts": []}` → `sleep_awakenings == 0` (`wake_bouts` key present as `[]`).
  - **Comparison variant — approximate report:** `occurred.precision = "within_30min"` → `has_precise_sleep_interval == False`; excluded from precise durations, Regularity, Night HR, and HR tags; original approximate bounds preserved.
  - **Comparison variant — nap:** `payload = {"nap": true, "quality": 2}` → excluded from Pulse main-night selection and morning-save checks; visible in Calendar, detail, HR tags (if exact), and `other_sleep_reports`.

### Eligibility per consumer (unchanged contracts verified for D2a)

| Consumer | Exact confirmed main night | Exact confirmed `nap: true` | `within_30min` | Draft / retracted |
|---|---|---|---|---|
| `baselines.series` (Pulse) | Winner candidate; `awakenings` from winner (`sleep_awakenings`) | Excluded from main row; shown in `other_sleep_reports` | Excluded from main row; shown in `other_sleep_reports` | Excluded |
| `sleep_time.has_precise_sleep_interval` | `True` | `True` (caller filters `nap`) | `False` | Caller filters |
| `sleep_bouts.sleep_night` | `interval_available = true`, returns `entry.version` | `interval_available = true` | `interval_available = false`, `reason = "interval_unknown"` | Retracted → `NotFoundError` |
| `hr_tags` / `night_hr` | Eligible (reads `wake_bouts`) | `hr_tags` eligible; `night_hr` main-night policy unchanged | Excluded | Excluded |
| `regularity` | Eligible (civil day) | Excluded | Excluded | Excluded |

### Privacy, compatibility, and restore

- **Privacy:** `source_origin` stays local package name only; no Health Connect write-back; no raw Health Connect notes/stages beyond existing `wake_bouts`/`awakenings`; `other_sleep_reports` and Calendar stay free of free-text notes.
- **Unsupported / legacy versions:** Schema remains **13** (no migration). Older callers omitting `occurred`/`precision`/`tz` on `store.confirm_draft` keep their exact existing behavior. Android treats missing `entry.version` or `interval_available` from legacy `sleep.night` as read-only (already enforced by H04b).
- **Restore & backup:** `entry_versions` (including v1 watch record, v2 correction, and `retract_reason`) exports and restores losslessly as append-only rows; `source_modified_at = None` on v2+ survives backup/restore, so post-restore watch sync cannot overwrite corrections or revive user dismissals.

---

## 5 · Test-first matrix, runnable commands, and concrete counterexample

### Required test matrix (add failing tests BEFORE implementing)

| Category | Test | Expected result |
|---|---|---|
| **Failing regression (Kotlin)** | Replace `DraftsViewModelTest.aChangedTimeIsSavedBeforeConfirming` | Exactly **one** call: `store.confirm_draft` carrying `entry_id`, `expected_version`, `occurred` (`start`, `end`, `precision`, `tz`), and `payload`. **Zero** `store.edit` calls. |
| **Failing regression (Kotlin)** | `DraftsViewModel` `dismiss(entry)` & `FormViewModel` `editArgs()` & `DetailViewModel` `retract()` | Every write includes `expected_version` matching the displayed version. |
| **Failing regression (Engine)** | `store.confirm_draft` with `occurred` + `payload` + `expected_version` (and bridge `_confirm`) | Appends **one** version (`v+1`, `confirmed=True`, `source_modified_at=None`, preserves `source`, `external_ref`, `source_origin`, `logged_at` history); v1 retains 9 h `22:30–07:30`. |
| **Failing regression (Engine)** | `store.confirm_draft` with stale `expected_version` | Raises `ConflictError`; **zero** new versions; draft remains unconfirmed. |
| **Failing regression (Engine)** | `store.confirm_draft` shortening `end` so a `wake_bouts` item lies outside | Raises `PayloadError("wake_bouts", ...)`; **zero** new versions; draft remains unconfirmed (never silently trimmed). |
| **Positive control** | Primary UTC synthetic example (`22:30–07:30` → `23:15–06:45`, bout `02:00–02:45`, `quality=3`) | v1 preserved (9 h), v2 elapsed 7 h 30 min, known awake 45 min, estimated asleep 6 h 45 min, `sleep_awakenings == 1`. |
| **Positive control** | Distinct awakening states: omitted vs `awakenings=0` vs `wake_bouts=[]` | `None` vs `0` (no `wake_bouts`) vs `0` (`wake_bouts == []`). |
| **Ambiguous case** | Explicit `awakenings=2` + 1 bout `02:00–02:45` | `sleep_awakenings == 2`; preview explains disagreement and preserves `2`. |
| **Ambiguous case** | Count only (`awakenings=2`, no `wake_bouts`) | Elapsed 7 h 30 min; estimated asleep stays unknown (`null`). |
| **Ambiguous case** | Approximate report (`within_30min`), `nap=true`, midnight rollover (`02:59` vs `03:01` rollover 3), DST spring-forward / fall-back (`America/New_York`), watch missed night (manual `Sleep`) | Approximate keeps `within_30min` (no precise duration); `nap` excluded from main night; rollover/DST exact UTC math intact; manual `Sleep` unaffected. |
| **Recovery (conflict & failed save)** | Draft edited/synced from v1 → v2 while open; user taps Confirm/Save/Dismiss/Retract | Engine returns `conflict`; **zero** partial writes; UI keeps user's edited `start`/`end`/bouts and offers `"Review updated record"`. |
| **Recovery (Undo & restart)** | Confirm v1 → v2 (`restore_version(1, 2)`); then simulate later edit v2 → v3 and retry stale Undo `restore_version(1, 2)` | Fresh Undo restores v1 unconfirmed draft with `external_ref` & `source_modified_at` intact; stale Undo raises `ConflictError` and preserves v3. |
| **Sync vs dismissal vs external deletion** | (a) Same `external_ref` re-synced with newer `modified_at` after user **edit**, **confirm**, or **dismiss** (`retract_reason='user'`). (b) `retract_external` on unedited draft (`retract_reason='external'`) then re-sync same record vs changed source record. (c) `retract_external` on confirmed or edited draft. | (a) Always `"unchanged"` — never overwrites correction or revives dismissal. (b) Unedited externally retracted draft may reappear on exact match or newer `modified_at`; user dismissal never does. (c) Confirmed/edited drafts are skipped (`retracted == 0`). |
| **Read-only guard** | Open `Drafts`, `Detail`, `Form`, or tap `"Reveal last night"` → Back | Zero write calls (`store.edit`, `store.confirm_draft`, `store.retract`). |

### Concrete counterexample for review

> **Shortened watch night + excluded bout + concurrent version bump:**
> Synthetic draft `sleep-watch-d2a` v1 arrives from Health Connect for `2026-03-07T22:30Z`–`2026-03-08T07:30Z` with two bouts: `02:00Z–02:45Z` and `06:30Z–06:50Z` (`from="health_connect"`).
> 1. User opens `More → Drafts → Change time`, edits end to `06:45Z` (cutting off the last 5 minutes of `06:30Z–06:50Z`), and in the background a collector sync updates the draft to v2 (`modified_at` newer, `06:30Z–06:55Z`).
> 2. **What breaks today:** `DraftsViewModel.kt:100` sends an unguarded `store.edit` (overwriting v2 or failing inside `check_intervals` without naming `06:30–06:55`), then `act()` reloads v2 and `rememberSaveable(entry.version)` wipes the user's `06:45Z` input. Worse, if the edit *had* passed `check_intervals` (e.g., no bout overlapped the cut) and `store.confirm_draft` at L119 failed, v2→v3 is now **stuck** with `source_modified_at = None`, unconfirmed, permanently ignoring future watch fixes while still not counting in Pulse!
> 3. **D2a fix verified against this counterexample:** Pre-save preview catches and names `06:30–06:50` before any write; when submitted after the background v1→v2 bump, the **single** `store.confirm_draft(expected_version=1, occurred=..., payload=...)` fails atomically with `conflict`, keeps the user's `06:45Z` draft text in place, writes **zero** new versions, leaves `source_modified_at` intact, and offers `"Review updated record"`.

### Runnable commands

```shell
# Engine targeted checks (Windows UTF-8)
python -X utf8 -m pytest -q engine/tests/test_store.py engine/tests/test_sleep_night.py engine/tests/test_baselines.py
python -X utf8 -m pytest -q engine/tests/test_bridge.py engine/tests/test_hr_tags.py engine/tests/test_night_hr.py engine/tests/test_regularity.py engine/tests/test_sleep_time.py
python -X utf8 -m ruff check engine
python -X utf8 -m ruff format --check engine
git diff --check

# Android unit tests + debug build (JDK 17, Gradle)
gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

**Deferred hardware / manual checks (do NOT claim passed before device run):**
TalkBack traversal of retained watch vs user vs phone cards, excluded-bout blocker announcement, large text layout on `Drafts` and `Sleep` edit forms, real Health Connect / Watch8 sync after correction and dismissal, keyboard insets on bout time inputs, cold-start recovery.

---

## 6 · Decision owner, open questions, and status

- **Status:** **`PROPOSED FOR D2a — planning only; no production/test edits.`**
- **Decision owner:** Project owner (product/UX copy & scope) + independent reviewer (contract/atomicity check).
- **Small decisions needed before implementing D2a (do NOT block independent engine `confirm_draft` work):**
  1. **Reopening a retracted sleep / dismissed draft:** `Store.restore_version` currently rejects retracted entries (`store.py:836, 847`). Should D2a keep retracted entries permanently retracted (user logs a new manual `Sleep` entry, preserving history), OR authorize a narrow `store.reopen_entry` op (append-only new live version citing the retracted version, still preserving `retract_reason='user'` history)?
  2. **Editing an unconfirmed sleep draft in `FormScreen`:** Should `"Save draft changes"` and `"Confirm sleep"` be two explicit buttons (recommended so editing never accidentally confirms), with `"Confirm sleep"` calling the single atomic `store.confirm_draft`?
  3. **Adjacent non-sleep unguarded writes:** Leave `DetailViewModel.fixMealRef`, `DetailViewModel.editSpan`, `CalendarViewModel.editSpan` out of D2a (recommended) and file as a tiny follow-up hardening packet.
  4. **Sleep `merge_draft` from `DraftsScreen`:** Either add `expected_draft_version` / `expected_target_version` in D2a or defer `merge_draft` changes to D2b.
- **Explicitly gated / blocked beyond D2a:** **D2b** (split/merge/multi-session links, analysis/Pulse target changes) and **automatic learning from watch errors** remain separate and unapproved.
