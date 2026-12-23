# Guna · Recording from a persistent notification

> **After the report review** the [shared save rules](recording-next-steps.md#b-prove-a-deliberately-sparse-save) supersede the earlier partial-entry and inbox proposals below. An authenticated owner deliberately saving “I ate” has finished recording. It belongs in the diary even without a portion. Reserve confirmation for untrusted actions and proposals. Never infer missing details or pass a sparse record into a reader that assumes them. Keep the synthetic device trial first.

**Proposal for a staged Android feature.** The goal is to capture something true in seconds while the phone is still locked. The reference device is a Galaxy S23 with One UI. No assumption about its installed OS, administrator policy, current lock-screen settings or wearable mirroring has been verified on hardware.

## 1. What success would feel like

At lunch I pull down the shade, expand Guna if necessary, tap **Mark** and put the phone away. Later I can tell Guna it was a meal. If I have another moment now I can classify it from the same notification. If I know which of my usual actions I just did, I can select it directly. If I want to write a sentence, I can try inline entry once authenticated. Nothing insists I finish.

**Design for broad capture and selective completion.** Count these outcomes separately in testing.

1. A time was preserved with no claim about what happened.
2. A category or partial description was preserved for review.
3. A complete valid record was saved without opening an activity.
4. The person continued in a focused editor after unlocking.

The first two are useful outcomes. Neither should be counted as a confirmed entry or silently fed to analysis. For each trial separately record whether the device stayed locked, asked for authentication within the shade, or opened the app. A shortcut that launches a form is not lock-screen completion.

## 2. Constraints that shape the design

| Constraint | Consequence |
|---|---|
| Android documents up to three action buttons and updating a notification using its existing ID. Lock-screen detail and expansion are under system and user control. [Android notification guide](https://developer.android.com/develop/ui/views/notifications/build-notification) | Design for three or fewer visible choices after expansion, sometimes none. No dependency on a custom interactive layout. Each branch replaces the actions on the same item. The body opens a safe destination. |
| API 31+ supports requiring authentication for an action. Leaving the flag false still lets Android ask. [Notification.Action.Builder](https://developer.android.com/reference/android/app/Notification.Action.Builder#setAuthenticationRequired(boolean)) | Never promise that any button can bypass a secure lock. Never weaken device settings. Measure what the actual phone allows. |
| Apps need a notification channel on supported Guna versions and runtime notification permission on Android 13+. People can change the channel. [Channels](https://developer.android.com/develop/ui/views/notifications/channels) and [permission](https://developer.android.com/develop/ui/views/notifications/notification-permission) | Ask only following opt-in. Explain blocked or hidden states. Avoid permission loops. Ordinary recording must work without it. |
| On Android 14+, ongoing notifications generally allow an individual swipe while unlocked, with exceptions including locked state and Clear all. [Android 14 behaviour](https://developer.android.com/about/versions/14/behavior-changes-all#non-dismissable-notifications) | “Persistent” means an ongoing, quiet control. It cannot mean indestructible. Respect deliberate dismissal and offer an explicit way back. |
| Samsung has per-app lock-screen visibility and presentation controls. [One UI guidance](https://www.samsung.com/sa_en/support/mobile-devices/how-to-use-updated-notification-settings-in-samsung-one-ui-8/) | Test the actual installed version. Record the difference between an icon, redacted card, expanded controls and disabled visibility. No assumption about Always On Display. |
| Wear OS has notification bridging controls. Other authorised listeners can observe posted notifications. [Wear OS bridging](https://developer.android.com/training/wearables/notifications/bridger) and [notification listeners](https://developer.android.com/reference/android/service/notification/NotificationListenerService) | Request phone-only delivery with setLocalOnly(true). Test Watch8 and Samsung mirroring. Even a perfectly redacted lock screen does not make notification contents confidential. Keep all posted content safe if read elsewhere. |

## 3. Build the smallest evidence first

**Stage 0 — disposable interaction test.** Before any real data, use a debug-only build and a synthetic counter. Record OS and One UI versions, lock method, preview setting, channel importance and watch connection. Use exactly the proposed notification template, receiver and action flags. No health records or account. The existing test restriction needs the narrow exception described in section 8 even for this branch.

1. Post one quiet notification from a button inside the debug app. Lock with credentials required. Check collapsed, expanded, concealed content, lock-screen shade and unlocked shade. Repeat after reboot both before and after first unlock. No access to credential-protected data before first unlock.
2. Try Mark once and then a three-step path. Does the action arrive? Does the shade close, the card collapse, move, briefly disappear or demand authentication? Test Back, repeated taps, notification updates faster than rendering, and an old visible choice after state has changed.
3. Exercise a protected action with successful and cancelled authentication. Test inline reply using nonsense text, including cancelling, screen relock, notification history and wearable display. This tests feasibility only.
4. Swipe away, Clear all, revoke permission, change the channel, kill the process, force-stop the app, and disconnect the watch. Confirm the card never wakes the screen or nags.
5. Keep a manual test sheet with case, build, taps including expansion, unlock, time to visible acknowledgement, whether the next options remained available, what bystanders could read and whether the chosen action landed exactly once. No telemetry.

**Decision after the test.** If actions require unlocking, retain the authenticated shade workflow and describe it accurately. If replacement repeatedly loses expansion, prioritise direct favourites and a single Mark. If inline text leaks or performs poorly, leave text in the unlocked editor. If the phone presents only an icon, preserve a direct authenticated handoff. Don't build the full menu tree before this decision.

## 4. Interaction plan

### First use and control

Settings → Quick recording → Persistent notification, initially off. Explain in one short preview that anyone holding an unlocked or permissively configured device may be able to press visible controls, that Android may ask for authentication, and that the app name itself can appear. Start with **Require unlock to save**. An independent choice permits anonymous time marks while locked. A later, separate choice permits a small set of explicitly approved low-sensitivity actions. All modes remain opt-in. No loss of functionality elsewhere when declined.

A preview shows exactly what will be posted, including possible action labels. Use a neutral channel name and a low-importance, silent channel with no badge, vibration, heads-up request, countdown, sounds or progress. Use a stable tag/ID, ongoing flag, only-alert-once, no automatic cancellation from a normal tap. Disable generated replies and contextual actions where supported. Do not use messaging, media, alarm, live-update or call exemptions.

**Hide temporarily**, **Show again**, **Choose shortcuts**, **Notification settings** and **Turn off** live in Settings. Turning off cancels the card, invalidates its actions and stops restore attempts. It preserves completed records and explicitly kept partials. Surface those separately in the unlocked app. Explain any unsaved, transient selection that will be lost.

### One card, changing actions

These are example labels for the first usability trial. The notification body always leads directly to the unlocked quick editor or review queue. No action row duplicates the body tap. Use an explicit Back because Android's system Back can close the shade.

| State | Up to three buttons | Result |
|---|---|---|
| Home | Mark · Quick · More | Mark preserves the time. Quick opens two user-chosen shortcuts. More starts a broader session. |
| After Mark | Classify · Undo · Home | The saved mark remains if abandoned. Classify carries the original time forward. Undo targets this exact mark. |
| Quick | A · B · Back | Neutral slots learned in Settings. An explicitly approved short label can replace a letter. Do not derive favourites from sensitive history. |
| More | Groups · Write · Back | Groups opens the category index. Write is optional authenticated text entry. Hide Write if unavailable. |
| Category index | Group 1 · Group 2 · Next | With explicit disclosure consent, short static labels such as Body and Daily replace generic slots. Last page offers Home. The body remains an escape route. |
| Within a group | Choice A · Choice B · Next | Limit each group to a few choices. A final page always provides Back. Do not make a person traverse 27 items to reach a frequent action. |
| Pending choice | Keep · Detail · Back | Keep saves only the selected fact. Detail offers a brief branch where supported. A shortcut explicitly configured as immediate can skip this step. |
| One more detail | Choice A · Choice B · Back | A choice returns to Keep. Never require an extra answer for a valid partial. Fractions, long scales and custom values belong in the authenticated editor when awkward. |
| Confirmed success | Undo · Again · Home | Show generic “Saved”. Again begins a fresh occurrence with a new identity and timestamp. Never replay the prior commit. |
| Partial success | Undo · Add detail · Home | Show “Kept for review”. No effect on readings. An authenticated body tap retrieves the particular item. |
| Failure or uncertain result | Check · Home | Resolve the existing request before retrying. No optimistic success and no second blind write. |

**Bound the effort.** Target one action after expansion for Mark and two for an immediate favourite. A person still navigating after three actions must have an obvious path to keep the fragment or abandon the selection. Trial shortcuts that replace Quick and More with two fixed favourites while retaining Mark and the body route. Choose between layouts by actual effort on the phone. The table is a test menu, not an excuse to rebuild every form with buttons.

**Nested example.** Mark at 13:02 → Classify → Daily → Meal → Keep. This updates the same mark. A meal with no known contents or portion stays a meal fragment. On reopening it at 18:00 Guna still shows the original observation time, separate from the later edit. If a later complete event might match, offer a choice in private. Never merge solely by proximity.

**Fast path example.** Quick → A means one named, previously approved practice was done. Only enable direct completion if the exact activity, status and time policy are clear and permitted. The same label never cycles through Done, Skipped and Unknown. A second deliberate occurrence is different from a retransmitted tap.

**Time policy.** Mark captures the time of the accepted interaction, not a claim about onset. For direct “now” actions the first accepted selection of the event anchors the occurrence. Opening a menu, delayed engine work and adding details must not reset it. Authentication can delay delivery. If only receipt time is known, label it capture time and allow correction. A remembered earlier event, an ongoing start and a finished interval are separate choices. Do not manufacture a duration from a time window.

## 5. Coverage across Guna

These are proposed boundaries for testing against the current [entry catalogue](../data/kinds/entry_kinds.json). No existing required answer should be guessed. A partial is independently useful even if it is never completed. These group names are for planning. They must not all be published as lock-screen text.

| Kind or area | Useful action from the notification | Completion boundary |
|---|---|---|
| Food | Mark a meal, or explicitly choose a personal meal shortcut after authentication. | Current food needs items and portion. Reusing a familiar name cannot silently supply portion, ingredients, spice or liking. A fully disclosed preset is a later experiment. |
| After a meal | Mark a reaction now. | Select the correct meal privately and retain uncertainty. Never auto-link to the last meal. |
| Sleep | Mark going to bed, waking or a rest. | Neither bed nor wake proves sleep duration. Reconcile intervals, watch reports, naps and aids privately. |
| Exercise | Mark movement or start a named session, then explicitly finish that same session. | Preserve incomplete starts. Current completion requires type and intensity. Never infer effort from the shortcut. |
| Bowel | Neutral time mark or a private category shortcut. | No assumed Bristol value. Keep other observations without requiring one. |
| Mood now and Phase today | Capture an independent observation or choose a small, explicit, authenticated rating action. | Respect the actual scales. Mood alone stays partial while energy is required. No zero or paired answer by default. |
| Body signs, Low signs, Mind and Cravings | Pin a specific sign and choose a valid value if the supported choices fit. | Complete only a valid single observation. Open privately for other signs or longer scales. Silence conveys nothing. |
| Substance and Medicine taken | Neutral mark followed by authenticated entry. | Always review identity, intended meaning and actual use privately. Never expose drug names, make a dose recommendation, infer adherence or silently log a dose. |
| Libido and Sexual activity | Neutral mark. Private classification after unlock. | No identifiable public label, shortcut alias for a committed sexual event, sensitive receipt or automatic confirmation. |
| Company and Laughed in conversation | An explicitly chosen generic occurrence where the current kind accepts it. | Do not infer who was present, what was watched or what it meant. |
| AC or fan, Fresh air and Daylight | Mark a condition, an outdoor period or a change. | Establish actual start and end separately. No guessed duration from day part or missing minutes. Hold completion where the current reader would invent one. |
| Practice and Measure done or skipped | Explicitly pinned action and status, with direct Done only by deliberate setup. | Respect identity and safety gates. Do not treat dismissal as a skip or a suggested action as performed. Editing or retracting prior status is private. |
| Season started and Away | Preserve a transition time. | Do not infer terrain, season, destination, company or end date. |
| How strongly now | Mark an impression for later linkage. | Require private choice of the intended parent and actual rating to complete. |
| Note | Optional authenticated inline writing, otherwise a neutral mark. | A named Save note action may store local text. Generic writing stays for private review. No remote transmission. |
| A hunch and How a hunch turned out | Mark a thought or result. | The prediction, confidence, deadline, parent link and outcome belong in private review. |

**An alternative to long menus.** In a later trial, let the owner define a small number of shortcut sets in the app, using recognisable, explicitly approved labels. One set could cover a morning or an outing. Switching is intentional. Nothing changes based on guessed mood, health history, location or schedule. If more buttons only increase searching, keep the common paths and universal mark.

## 6. Privacy boundaries

1. **Default off.** In the default enabled mode, the static card is neutral and writes require unlock. Offer an unlocked-shade-only choice with secret visibility. Where a redacted version is appropriate, give it generic wording and only approved actions. A system setting can show the private version in full. Therefore even the full notification omits personal values, medication, activity history, names, counts, free text and raw identifiers. A custom label is public disclosure requiring a deliberate preview.
2. **Lock-screen marks are a separate consent.** Explain that anyone with physical access, or another authorised notification surface, may invoke a visible control. Treat an unauthenticated mark as untrusted and unconfirmed. Never allow it to change or delete an existing confirmed record. Cap outstanding anonymous marks and rate-limit accidental storms. Start with a test limit of ten unresolved locked marks. Preserve earlier ones, and display a neutral request to open privately if the limit is reached.
3. **Optional low-risk favourites come later.** Only allow known local non-sensitive actions with an explicit per-action visibility choice. Initially keep locked choices unconfirmed. A trial of direct confirmed writes while locked requires explicit acceptance of bystander injection risk and a separate decision after the prototype. A neutral letter hides meaning from casual observers but does not authenticate anyone.
4. **Authentication enforcement.** For protected actions on API 31+ request setAuthenticationRequired(true), then re-check the current lock state and policy at dispatch. For earlier versions, uncertain state, no secure credential or any action needing stronger identity, route directly to a private activity and require appropriate device authentication before disclosure or writes. A dismissed keyguard, trusted unlock and fresh proof of identity are different. Never display an activity over the keyguard to evade it. Use [KeyguardManager](https://developer.android.com/reference/android/app/KeyguardManager) as a state signal, not a substitute for authentication.
5. **Do not rely on rapid hiding.** At relock, timeout, process death or a stale card, old controls may still be visible. Design posted states to be harmless while stale and reject obsolete actions on receipt. No private content in titles, public versions, action extras, notification history, logs, clipboard, task previews or error strings. Test with screen readers, notification history, connected watch and screen sharing.
6. **Writing has a larger boundary.** RemoteInput uses system UI and the selected keyboard. Text or suggestions may be exposed independently of Guna. Never echo text or append reply history. Explain this before enabling text and keep it off initially. If a direct reply cannot meet the chosen privacy mode, use a private editor. Never use a notification to enable AI, send text to a provider or approve proposed entries. Future intake, if present, starts privately with a fresh affirmative action.

## 7. State, data and reliability

### Android side

* Own exactly one channel and one notification in a small dedicated package. The controller renders from a small state machine. All components, including the UI, rely on the same source of action availability. Avoid dynamic health-derived content in the render state.
* Use explicit PendingIntents to a non-exported receiver for button-only transitions. Assign a unique opaque token per session, revision and action using distinct intent identity. Extras alone cannot separate otherwise identical pending intents. Prefer immutable intents, cancel superseded tokens and validate every request against current state. Reserve the narrowly scoped mutable exception for an explicit receiver accepting inline replies, with length limits, text-only validation and one use. See [PendingIntent](https://developer.android.com/reference/android/app/PendingIntent) and [direct reply](https://developer.android.com/develop/ui/views/notifications/build-notification#reply-action).
* For opening a screen, use an explicit activity PendingIntent directly. No activity launched from a notification receiver or worker. Android restricts [notification trampolines](https://developer.android.com/about/versions/12/behavior-changes-12#notification-trampolines). Prefer a private routing activity or an authenticated, token-validated route. Existing exported MainActivity handles widget extras in onCreate and onNewIntent. Never extend that to trust external write requests. Preserve current navigation and unsaved forms.
* Keep the selected route and short-lived action tokens in app-private credential-protected storage. No health text in an intent URI. On expiry or mismatched revision, re-render Home if still active. On process restart, accept only a verifiably current state. A missing token must never be interpreted as a new action. Use an explicit session age limit for in-progress choices, with safe behaviour across reboot and clock changes. Idle Home remains usable.
* Serialize button events. Prevent a rapid second press from applying the next screen's option. Coalesce redundant renders and check actual visible behaviour under throttling. Do not depend on the OS showing every intermediate update. If an update is lost, stale actions do no harm and the body route remains useful.
* Receivers have [limited execution time even with goAsync](https://developer.android.com/reference/android/content/BroadcastReceiver#goAsync()). Avoid lengthy cold starts on the main thread. Finish every pending result. If startup cannot complete quickly, keep a durable private request before saying it is queued. Schedule a bounded local worker for that user request only if needed. Pass an opaque reference, never raw text in work arguments. If nothing durable was written, clearly report failure. Workers must not resurrect a dismissed card.

### Engine and storage

* Follow [the engine boundary](adr/001-engine-app-boundary.md) and [missing-data rules](adr/003-missing-data.md). The widget demonstrates existing startup, engine calls and version checks. Its optimistic status toggle is unsuitable for this flow. Keep the engine the sole owner of diary writes.
* Define a small **capture inbox** for retained fragments. Keep it separate from detector drafts and unfinished form preferences. Neither represents a deliberately saved observation. Store an opaque capture ID, source and trust state, original capture time and zone, known occurrence bounds and precision if supplied, optional category and volunteered details, version and resolution status. No fabricated values. A classification enriches the original capture. A user can keep a fragment, resolve it to one or more entries or discard it privately.
* Plan the storage change explicitly before rollout. Preserve times and versions, identify database generation, define encrypted backup, restore and export treatment and disclose retention before use. Durable user-kept fragments belong with diary data. Temporary command tokens and queues must not be restored into live actions. Invalidate pending controls across restore, reinstall, disable, profile change or shortcut removal. Never place health data in device-protected storage just to support pre-unlock use.
* A single idempotent engine operation must check action ID, canonical request, database identity, current permission mode, allowed kind, active shortcut definition and expected capture version. Commit the receipt and any change atomically. Same action plus same request returns its original receipt. A conflicting request or consumed menu revision fails closed. Two buttons from the same rendered state cannot both win. Check against the actual store again after slow startup. Mirror the transaction idea of intake.commit without making intake, AI or its receipt table a dependency.
* Promote only after current validation succeeds, with duplicate review where appropriate. Mark the source capture resolved in the same transaction as its resulting entries. Keep unresolved fragments outside confirmed entries, analytical readers and adherence totals. Make them accessible in the app even if notifications are off. A partial saved at lunch may be enough forever.
* Undo is bounded to the exact receipt, entry or fragment version and permitted trust state. No blanket “last record” action. A confirmed record requires authentication for undo. If edited later or linked elsewhere, stop and offer private review. Undo of a promotion must not leave both a confirmed record and an unresolved copy. A retried undo is harmless.
* After a durable result, refresh Today, personal history, calendar, practices and widget through their existing refresh paths as applicable. Never refresh private details into the notification. If commit status is unknown after process death, resolve by action ID first. Test competing app, widget and notification actions.

### Lifecycle

Begin with explicit Show and Hide. Use a deletion callback as a dismissal signal when available. Persist a paused state when deliberately dismissed. Query active state before updating and handle races with dismissal. If absence is ambiguous, offer manual restoration instead of repeatedly reposting. Permission denied or revoked, channel blocked and feature switched off each have a clear in-app explanation. Disabling invalidates uncommitted requests even if a worker wakes later.

After the first trial, consider an optional restore after ordinary reboot only after the first device unlock, with permission and prior opt-in rechecked. Assess the extra receiver and boot permission separately. Baseline behaviour is restoration from within Guna. No polling, exact alarms, periodic reminder jobs, foreground service, wake locks, fake calls or full-screen alerts. Force-stop may require an explicit app launch.

## 8. Implementation order and gates

The [repository rules](../CLAUDE.md) require that entries start with the user. [NoPromptApiTest](../app/src/test/kotlin/app/guna/tracker/NoPromptApiTest.kt) currently bans even passive notification APIs. [ManifestPrivacyTest](../app/src/test/kotlin/app/guna/tracker/ManifestPrivacyTest.kt) protects network, backup and foreground-service limits. The app currently targets API 35 with minimum 28. The requested feature is a narrowly scoped exception for a user-installed control, with no invitation to log, schedules or reminders.

| Step | Deliverable | Stop condition before moving on |
|---|---|---|
| 0 | Record the exception in a decision note and test policy. Scope allowed notification calls to this component and the permission declaration. Keep alarm bans and existing privacy tests. Add checks for notification wrappers, dependencies, merged manifest and permitted triggers. | No generic notification access for other modules. No new service or network permission. |
| 1 | Build the synthetic S23 prototype in section 3. | Document what actually works locked, what authenticates and what opens an activity. Discard interaction paths that leak or take too much effort. |
| 2 | Implement the private inbox and atomic receipt path behind a disabled flag. Exercise with synthetic records in the app first. | Validate cold start, migrations, failed writes, repeated actions, history, undo, backup and restore. No fragment counts as a confirmed observation. |
| 3 | Enable one quiet card with Mark, authenticated handoff, hide and off. Trial generic locked marks only after explicit consent. | No dropped successful marks, unexpected confirmed writes, sensitive output or automatic reappearance. |
| 4 | Trial two favourites, one branch and a single start/finish flow. Compare these to the existing widget and ordinary entry. | Keep only paths that reduce effort and preserve meaning. Expand to further categories using the evidence from the distilled reports. |
| 5 | Evaluate optional writing and the broader menu. Revisit reboot restoration and permission recovery. | Test keyboard privacy, cancelled unlock, stale menus and watch mirroring before enabling any optional path. |
| 6 | Run a short personal trial on low-willingness days. Review what was abandoned, kept, misunderstood or accidentally triggered. | Decide whether almost everything can usefully begin from the lock screen. Report what actually finished there separately. |

### Required verification

* Automated reducer tests for every transition, expiry, Back, discard, repeated taps, simultaneous conflicting choices, cancellation, rotation of settings and disabled states. Engine tests inject failures before and after commit and before receipt display.
* Time tests cover late confirmation, near-midnight capture, the configured rollover, timezone change, daylight saving, an unclosed session and an approximate point with no duration. A restored action cannot be applied to another store.
* Android tests cover API 28–30, 31–32, 33 and 34+ including the target and the actual installed One UI build. Include first unlock, device credential absent, biometric cancellation, background restrictions, restart, notification permission denial, hidden content, collapsed view, large text, TalkBack and one-handed use.
* Privacy checks use distinct synthetic canaries in medication, intake, notes and intimate history. Inspect notification objects, public versions, accessible text, history, logs, intent contents, watch and restored states. No private canary may appear in a posted notification. Stop release on unexpected disclosure, an unauthorised write or claimed success without durable evidence.
* Immediate rollback is the independent off switch. Existing forms, manual recovery, previously saved captures and history remain usable. No notification research, AI integration or equipment expansion is a prerequisite for the synthetic prototype.
