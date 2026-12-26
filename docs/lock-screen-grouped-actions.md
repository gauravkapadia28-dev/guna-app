# Grouped recording from the lock screen

Pre-release plan 2. Complete eligible records from the persistent card. Open the relevant app screen at any depth by tapping the card. Every unfinished record follows the [app-wide draft rules](draft-retention.md). This supersedes the Mark, Fill now and Keep proposals in the [earlier exploration](lock-screen-recording-plan.md). [ADR-017](adr/017-quick-recording-notification.md) still describes the installed version.

## Interaction

One silent notification, updated in place. The main tap target belongs to the current selection. Use Android's [content intent](https://developer.android.com/reference/android/app/Notification.Builder#setContentIntent(android.app.PendingIntent)) with a direct immutable activity PendingIntent. Android controls the expansion arrow and system header. Test the tappable area on One UI. Never depend on intercepting a system control.

| Current page | Example buttons | Tapping the card after unlock |
|---|---|---|
| Home | Water · Meal · Groups | Recording picker with Resume drafts |
| Groups | Food · Body · More | Group picker at the same page |
| More groups | Activity · Environment · Home | Group picker at the same page |
| Body | Symptom · Bowel · Back | Body picker |
| Symptom | Headache · Other · Back | Symptom editor with time filled |
| Headache | Mild · Moderate · More | Same editor with headache selected |
| More intensity choices | Severe · Unspecified · Back | Same editor with severity still unset unless previously chosen |
| Valid draft | Save · Add detail · Back | Exact editor with all selections |
| Incomplete draft | Continue · Later · Back | Exact editor at first missing required field |
| Saved | Again · Groups · Home | Saved record detail |

The labels illustrate one configuration. In the unlocked editor an intensity can be left unknown whenever the catalogue permits. “Unspecified” never means zero. Show Save only after ordinary validation succeeds. The symptom example depends on the later symptom schema. Never fabricate a symptom field or substitute another kind to make the demo work.

**Example.** Groups → Body → Symptom → Headache → Moderate → Save. A tap on the card just after Headache opens the symptom editor with headache filled and no severity selected. After Moderate, it also carries the intensity. Neither path asks for the type twice. Cancelling authentication leaves the draft intact.

**Navigation.** Pinned shortcuts enter the same flow at a deeper node. The first concrete type creates a draft with the time and zone of that tap. Every detail updates that draft before redraw. Merely browsing groups creates nothing. Back moves up without clearing answers. A replacement choice updates the relevant field only. If it would invalidate dependent answers, defer reconciliation to the unlocked editor. Selecting another type parks the first draft and starts a separate one. Later returns home. No Save, Later or Keep tap is needed to preserve unfinished work. No standalone time marks.

## Which actions appear

The table is a rehearsal example. The notification is a shortlist. Each group resolves to a complete in-app picker, independent of which shortcuts fit. A type may belong to several groups. For example, Body can offer Exercise, Symptom, Bowel and other relevant records. Exercise under Body and Activity uses the same editor, type ID and validation.

Settings → Quick recording → Choose actions offers three modes, with an unlocked preview of each group.

- **Fixed** uses a curated order of broadly useful actions that the user can edit. It needs no history.
- **Learned** ranks eligible recording shortcuts from local usage. Fall back to the fixed order with sparse data.
- **Mixed** keeps pinned choices in their exact positions and fills remaining places from learned choices. Proposed default is one fixed slot and one adaptive slot. If all slots are pinned, explain that no slot can adapt.

These settings apply to Home and group shortlists. Groups stays accessible. The [quick-recording plan](quick-recording-plan.md) defines learning, privacy and resets. Freeze button meanings during navigation. Never reorder a posted card under a finger. Use stable neutral slots only for fixed mappings. Adaptive choices need understandable, explicitly approved labels. Otherwise keep adaptation inside the unlocked picker.

**More choices without paging.** Tapping the main area on Body opens the full Body picker after unlock, even if the two visible actions are Symptom and Bowel. At a selected type, open its editor with all options for the current field, including those omitted from the card. Carry the current draft ID and all selections. Test Exercise reached from both groups, hidden choices, changed rankings and no history.

## Configuration and privacy

- Settings → Quick recording provides two shortcut slots, ordered groups, the mode selector and a rehearsal preview. Previews use synthetic data. No entry or real draft can result. Capture shortcuts never infer field values from recent history.
- Start with neutral slots. Allow approved static labels per route after showing exactly what a bystander could infer. Dynamic summaries, medicine names, doses, personal text, intimate details and measured values stay private. With neutral labels, require unlock to review if the selection cannot be understood reliably.
- Keep locked capture and locked confirmation as separate explicit permissions. Default to authenticated Save. Permit direct locked Save only for individually enabled, low-sensitivity, fully specified routes that pass ordinary validation. A person with the phone could otherwise insert false data. Always require authentication for sensitive records, edits to confirmed records and deletion. Use [action authentication](https://developer.android.com/reference/android/app/Notification.Action.Builder#setAuthenticationRequired(boolean)) where available and recheck authentication when handling the action. On older devices route protected actions through the unlocked editor.
- Preserve the silent, local-only channel and swipe-to-pause behaviour. No new reminders, boot receiver, alarms, service or watch mirroring. Dismissal, disabling and reboot invalidate routing tokens only. On resume offer pending records privately. Existing time-only marks remain available for completion or intentional deletion.

## Implementation order

1. **Phone trial.** Run the [existing card checks](lock-screen-trial.md) on the installed build. Then prototype a six-tap route with fake data. Measure repeated expansion, tap targets, legibility, time and accidental activation. If One UI repeatedly collapses the card, offer an unlocked sheet at the current depth and retain the deep route where usable.
2. **Route definitions.** Map each shortcut to the existing record catalogue, allowed field values, sensitivity, required fields and ordinary form route. Use a finite list of reviewed choices, never arbitrary commands. Use two choices plus More or Back, with an exit on the last page. Let a person pin a frequent deep route. Never assume a portion, duration or dose.
3. **Draft foundation.** Implement encrypted persistence and revision checking first. Keep the existing limit of ten outstanding locked captures. At capacity allow resume and authenticated completion. Block new locked captures without evicting old ones. If storage is inaccessible, explain that the selection could not be saved and require unlock before proceeding.
4. **Card reducer.** Extend QuickMarks.kt, QuickContent.kt, QuickNotification.kt and QuickMarkReceiver.kt. Model page, path, draft ID and revision, shortcut version and one-use render token. Serialize actions. Reject stale tokens. Commit the new draft revision before showing progress. Resolve old drafts from their stored type and values even after shortcut reordering.
5. **Handoff.** Give each render its own opaque content intent. Resolve it in MainActivity on cold start and onNewIntent after authentication. Pass only a token through Android. Load the current draft by ID. Preserve other open editors. A stale route must never open another person's or another draft's content. For an expired route offer the private draft list. If already saved, open the matching receipt.
6. **Confirmation.** Use the normal engine validator and save path with a stable request ID. Show generic success only after a durable commit. Require explicit Save. Again starts a new occurrence with a fresh time and no copied answers. A retry reuses the original ID. Preserve drafts on failure or uncertain results. Never delete from the card.

## Release checks

- Test handoff at every node, including every More page, cancelled unlock, changed selections, warm and cold launch, screen lock races and concurrent edits.
- Exercise double taps, late broadcasts, process death before and after commit, two drafts of the same type, storage failure, full capacity, swipe dismissal and shortcut reassignment. No duplicate entries, abandoned drafts lost or guessed fields.
- Verify TalkBack order, large text, privacy preview, paired watch, generic locked labels and blocked notifications. Update the ADR and NoPromptApiTest alongside implementation. Record device results before enabling locked Save.
