# Keep unfinished work across Guna

Product decision for all editing surfaces. The only ways to retire a real draft are successful completion of that exact revision or deliberate deletion. The behaviour below is planned.

## What persists

- Cover Today, new records, edits to saved records, medicines, notes, nested sheets, meals, workouts, sleep corrections, reviews, configurable forms and [lock-screen recording](lock-screen-grouped-actions.md). Include incomplete and temporarily invalid fields, local time, zone, precision, selected options and child rows. Keep raw user input until validated. Editing an existing record leaves its confirmed version unchanged.
- Begin on the first meaningful selection or edit. Opening a blank form, browsing menus, transient search queries and authentication secrets are excluded. Returning all fields to blank after editing does not silently remove an existing draft.
- Back, swipe, closing a sheet, switching routes, app backgrounding, lock, reboot, process death and changing shortcuts never intentionally discard work. No expiry, oldest-first eviction or replacement by another draft of the same kind.
- Show a private Drafts list accessible from Home and the record picker. Distinguish unfinished work from imported detections awaiting confirmation. Show the type, original time and last edited time. Resume exactly where possible. Keep a separate Start new option.
- Use a labelled bin icon with “Delete draft?” and explicit confirmation after unlock. A normal close cross or Back only leaves the editor. Cancelling deletion changes nothing. Deleting an edit draft never deletes the saved record. A nested editor only deletes its own work when that scope is clearly stated.
- Keep unfinished data out of calculations, confirmed history, watch transfers and ordinary diary exports. Retain the current device-only backup boundary initially. Explain that uninstalling, clearing storage or losing the device can lose drafts. Encrypted backup inclusion needs separate design and restore tests.

## Engineering plan

1. Inventory each editable route and its current cancellation, reset and save paths. Today and new forms already use DraftScratchStore.kt. FormViewModel skips existing-record edits. Replace direct clear-on-empty and silent write failures. Keep the engine's source detection and confirmation workflow separate.
2. Provide one encrypted, app-private draft repository with stable draft ID, editor kind, schema version, original target and base revision, original instant and zone, payload, parent link, last edit time and monotonic revision. Preserve unfinished strings including partial numbers. Migrate private preference drafts idempotently, verify each read-back before clearing that exact old revision. Keep unsupported versions recoverable.
3. Serialize writes per draft. Persist each meaningful change promptly, including text edits, without depending on lifecycle callbacks. Acknowledge only committed revisions. Show pending and failed states. Retry failures while keeping current input. Prevent destructive navigation on a failed write until the user can retry or explicitly delete. Never claim a failed write was saved.
4. Compare expected revisions on update, completion and deletion. If a saved record or draft has changed elsewhere, retain both versions for review. Prevent late async writes from recreating completed or deleted drafts. Persist the engine receipt for the exact submitted revision and reconcile interrupted saves before retry. A later edit remains pending.
5. Test each route through cancellation, rotation, restart, killed process, interrupted write, declined deletion, concurrent forms, read-only storage, migrations, failed validation, repeated Save and conflicts. Verify no unfinished record changes analysis. Verify deletion is possible with TalkBack and that the card has no unauthenticated delete path.
