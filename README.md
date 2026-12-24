# Guna Tracker

A private, offline-first guṇa–doṣa self-tracking web app rewritten in **React, Vite, and TypeScript** from the original Android project. All data stays locally in the browser (`localStorage`, schema v14) with zero network calls, no accounts, and no telemetry.

## Key features (schema v14)

- **Today & quick recording:** One-tap `"I ate now"` sparse meal logging with durable pending-action recovery and safe Undo, independent mood/energy/sleep check-ins, and sleep draft alerts.
- **Day Recap (Review C recovery):** Stable row/action IDs independent of list position, automatic recovery of unfinished attempts without retyping, separator ambiguity preview (`Keep as one` / `Split items`), duplicate detection, and future-time guards.
- **Diary Search (Review C return refresh):** Private local search separate from Guide, automatic refresh on return from Detail/History, monotonic stale-response guard, preserved filters/scroll, immediate clearing on privacy/database changes, and explicit reload prompt after backup restore.
- **Entry Form & Detail:** Dynamic form for all 27 entry kinds, sparse manual meal editing, serving reorder with key-bound pungency notes, append-only version history, conflict/instance guards, and safe Restore.
- **Pulse, Calendar, Patterns, Habits & Guide:** 14-day hollow-gap charts (missing stays blank), rollover-hour month calendar with overnight continuations, food variation comparisons, exact-meal pairing priors, habits (done/not done/skipped/unreported), and offline Recording Guide.
- **Settings & backups:** Light, dark, and pure-black themes, configurable rollover hour, search privacy defaults, and JSON backup/restore (pending actions and local receipts are excluded from exports).

## Documentation

- [docs/recording-handoff.md](docs/recording-handoff.md) — Current checkpoint, Review C fixes, and next v14-safe UI work packets.
- [docs/recording-review-c.md](docs/recording-review-c.md) — Review C findings and verification notes.
- [docs/recording-prd.md](docs/recording-prd.md) — Recording PRD and schema-gated roadmap.

## Development

```bash
npm install
npm run dev
npm run build
```

Original Android and Python engine files remain in the repository for reference alongside the React app; browser-only features do not run Health Connect, watch sync, background workers, or encrypted Android backups.
