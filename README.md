# guna-app

A private, self-correcting guṇa–doṣa tracker for Android. It logs what you report and what the phone senses, estimates your state, offers small menus of corrective measures, and learns from what you actually do. All data stays on the phone.

## How it gets built

Three scheduled Claude runs (Haiku every hour, Sonnet every 2 hours, Opus every 3 hours) work this repo's issues as a queue. Opus plans from the design doc, writes the issues, reviews the risky PRs and audits merges. Sonnet and Haiku take the issues labelled for their lane. Each run does at most one issue; a run with nothing to do ends at once.

- Operating manual for the runs: [CLAUDE.md](CLAUDE.md)
- Queue protocol, labels and stages: [docs/queue.md](docs/queue.md)
- Design: the Claude Doc "Self-Correcting Guṇa–Doṣa Tracker on Android: Feasibility Study" (https://claude.ai/artifact/VRyWstr5B9YWBWL9xExgfE)

## Steering

- **Add or change work:** open an issue from the Task template, or edit one. Give it a `lane:` label and `status:ready`.
- **Pause one item:** remove `status:ready`.
- **Questions for you:** issues labelled `needs:gaurav`. Answer in a comment, then remove the label.
- **Pause or slow a lane:** pause or edit its scheduled task. (The Notion Usage gate is paused.)
- **Install a build:** each green CI run on `main` uploads a debug APK as an artifact.

## Privacy

The app has no internet permission, and nothing personal goes into this repo. Medicines, history and dish seeds are imported on the phone from a file that stays off GitHub.
