# Grouped recording from the lock screen

Pre-release plan 2. Refines the [earlier exploration](lock-screen-recording-plan.md) for the next phone trial. Preserve [ADR-017](adr/017-quick-recording-notification.md) until the expanded controls pass the trial and the privacy rules are updated. No new app code in this plan.

## Proposed interaction

Use one silent notification. Change its actions in place. The notification body always opens Guna after unlock. Design for at most three visible actions, with a fallback if One UI collapses the card. Android decides where the notification is shown. Do not promise lock-screen-only visibility or uninterrupted availability. See [Android notifications](https://developer.android.com/develop/ui/compose/notifications) and [authenticated actions](https://developer.android.com/reference/android/app/Notification.Action.Builder#setAuthenticationRequired(boolean)).

| Card | Buttons | Effect |
|---|---|---|
| Home | Mark · Quick · Groups | Mark keeps the time immediately. The other two navigate. |
| Quick | A · B · Back | Two pinned choices. Back returns home. |
| Groups, page 1 | 1 · 2 · More | Two preferred groups, then the second page. |
| Groups, page 2 | 3 · 4 · Home | Two further groups and an exit. Hide empty slots. |
| Inside group | A · B · Back | Choose one of two actions or return to its page. |
| After Mark | Classify · Undo · Home | Classify opens the groups for this mark. Abandoning leaves the original time intact. |
| After selecting a type | Keep · Details · Back | Keep stores a fragment only when secure storage is enabled. Details opens the ordinary form after unlock. Back cancels the selection. |
| After Keep | Undo · Again · Home | Undo targets only this capture. Again starts a fresh occurrence with a fresh timestamp. |
| Storage unavailable | Mark · Open · Home | Explain generically that no detail was saved. If a time already exists, preserve it and omit Mark. |

**Example configuration shown inside the unlocked app**

| Group | A | B |
|---|---|---|
| Food and drink | Meal | Drink |
| Body | Symptom | Bowel |
| Activity | Workout | Walk |
| Surroundings | Outdoors | Indoor conditions |

Slots are editable and order is manual. Quick can point directly to any two actions. Show the full mapping in Settings with a live preview and rehearsal mode. Start with neutral slots. Offer short static labels only with explicit disclosure consent after preview. Never derive actions from recent activity. Keep medicine names, doses, intimate details, free text, scores and personal names off the card, including after unlock. Sensitive shortcuts only open a private form. No automatic logging of a dose or practice.

**Example.** Mark at 13:02, then Classify → 1 → A → Keep. The fragment keeps 13:02 even if classification happens later. After unlocking, Kept times shows “Meal · 13:02”. The person fills in what is known, saves or discards. No invented meal, portion, ingredient or link enters the diary. Starting with Groups instead anchors the time to the action choice, never to opening the menu. Show the time for correction inside the form.

## Build sequence

1. **Measure the existing phone card.** Run the [test-mark protocol](lock-screen-trial.md) on the actual phone, including paired-watch visibility, screen privacy, unlock cancellation, double tap, swipe dismissal and process death. Record taps, shade closures and whether redrawing preserves expansion. The Samsung watch sensor test answers a different question.
2. **Prototype with fake captures.** Extend the pure reducer in QuickMarks.kt with page, selected slot, original mark ID, session token and configuration revision. Keep the page transient. Add rendering cases in QuickContent.kt and QuickNotification.kt. Navigation creates no diary data. Make every page escapable. Rehearsal uses test marks only and cannot open a real save path.
3. **Test two layouts.** Compare grouped navigation against Mark plus two pinned shortcuts. Target one action after expansion for Mark, two for a pinned selection and three for a first-page group selection. Count Keep and authentication separately. If the card folds after each tap, use the flat layout and open the full groups in an unlocked bottom sheet. If Android hides the controls, retain the existing time-only mode.
4. **Ship authenticated routes first.** In Settings add slot assignment, preview and opt-out. Open forms through a direct immutable activity PendingIntent carrying an opaque token. Resolve the route privately after unlocking and checking the token. For actions requiring unlock use authentication on API 31+ and a gated activity on older devices. Recheck lock state at execution. Back or failed authentication never confirms an entry. Offer Details and Back only until secure Keep is available.
5. **Add locked fragments only after storage review.** The existing private file contains anonymous times only. Never put categories in it. Design an encrypted pending-capture store with a unique request ID, original instant/zone, lock origin, opaque action mapping revision and pending status. Resolve the selected action at capture time so reordering cannot relabel history. If the key is unavailable, offer time only. Document backup, deletion and recovery before enabling. Require separate approval for any database migration. Keep only one authoritative pending record when classifying an existing mark. On interruption reconcile by immutable ID before retrying.
6. **Complete and recover.** In Kept times show pending fragments separately from confirmed entries. Save through the ordinary validated form. Consume a pending fragment only after a durable commit with an idempotent receipt. A crash after commit must recover the receipt without a second entry. Undo of a classification restores the original anonymous mark. Never undo a confirmed diary entry from the card.

## Release checks

- Enforce one-use tokens, invalidate actions on disable, reconfigure, dismissal and restart. Recheck at execution. Test simultaneous taps, stale notifications and a tap that races a phone lock.
- Keep the existing cap of ten unresolved locked captures across anonymous and typed marks. Locked Undo cannot touch unlocked records. Classification in place does not spend a second slot.
- Confirm the card stays quiet, local-only and generic. No timestamps, counts, dynamic health text, service, alarm, reboot receiver or automatic reminders. Keep NoPromptApiTest in force. Verify the paired watch independently.
- Check TalkBack order, large text, short labels, notification permission denied, no usable action buttons, cold start and storage failure. Test changes to shortcuts while old captures remain pending.
- Success requires no private information exposed by default, no duplicates, no unintended confirmed entries and a usable fallback on the actual device. Record trial findings before selecting the default layout.

## Decisions for the phone trial

Start with neutral slots and compare them with explicitly chosen labels. The proposed default for locked use is anonymous Mark. Classifications wait for unlock until secure fragment storage passes review. The person can opt into locked fragments separately. No direct confirmed saves from the lock screen in this stage.
