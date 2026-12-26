# ADR-018 — Overnight watch measurements

**Proposed for [#291](https://github.com/gauravkapadia28-dev/guna-app/issues/291).**
The owner approved a direct watch link under [hard rule 1](../../CLAUDE.md).
Merge this decision before starting [#294](https://github.com/gauravkapadia28-dev/guna-app/issues/294).
The trial answers whether each sensor works overnight with the display off.
It cannot establish that a transport is private.

## Watch-only trial

Add an Android application module `:wear` in `wear/` from
`sdk/294-samsung-health-sensor`, with the pinned Samsung Sensor SDK 1.4.1
in `wear/libs/`. Keep the SDK out of the phone. Use the phone's application
ID and matching signing identity for paired builds. Disable backup and data
extraction. CI must inspect both built APKs for unexpected permissions,
including any merged `INTERNET`. Include no Data Layer dependency in the trial.

Start and Stop are explicit actions. From the visible activity, check tracker
capabilities and request permission for each enabled sensor. At target 35
both use `BODY_SENSORS`. For target 36+ on Android 16+ request
`READ_HEART_RATE` and `READ_SKIN_TEMPERATURE` independently, retaining the
legacy permission on older devices. Follow [Samsung's permission table](https://developer.samsung.com/health/sensor/guide/permission-request.html).
Use Samsung Health Sensor Service [developer mode](https://developer.samsung.com/health/sensor/guide/developer-mode.html)
only for testing.

Start a non-exported [health foreground service](https://developer.android.com/develop/background-work/services/fgs/service-types#health)
while visible, with `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_HEALTH`.
Show a silent ongoing notification with Stop and no readings. No automatic
background start. Stop unregisters listeners and ends the service. Mark an
interrupted run incomplete, including after process death.

Track [both sensors](https://developer.samsung.com/health/sensor/guide/data-specifications.html)
independently. Keep only minute counters on the watch. Use measurement time
for delayed samples and record screen transitions so a delayed callback
cannot change the screen state assigned to a minute.

- For `HEART_RATE_CONTINUOUS`, count all intervals and the good subset by
  pairing [IBI values and statuses](https://developer.samsung.com/codelab/health/heart-rate-data-transfer.html)
  by index. Unmatched values never count as good.
- For `SKIN_TEMPERATURE_CONTINUOUS`, count wrist readings only. Discard
  values immediately for both trackers. Never log samples.
- Include empty minutes. Show elapsed hours, minutes with zero intervals,
  and the percentage of full screen-off minutes with readings for each
  sensor separately. Count a minute as screen-off only if off throughout.
  An empty denominator or unavailable tracker gives “unavailable”.
  Only these four summary numbers need to leave the watch, by hand.

Record a separate decision for each signal after a real night. Require
evidence of continued screen-off delivery across the night, including
usable intervals for HRV. Investigate sparse or interrupted runs before
proceeding. A failed signal stays disabled and does not veto the other.

## Delivery gate for [#295](https://github.com/gauravkapadia28-dev/guna-app/issues/295)

**Keep transmission disabled until direct-only delivery is established.**
Google documents that [all Data Layer clients can use cloud routing](https://developer.android.com/training/wearables/data/overview).
`Node.isNearby` is a snapshot. A disconnect between checking and sending
can change the route. Removing `INTERNET` from the APK does not constrain
Play services. Require a documented direct-only guarantee and test link
loss during sends with synthetic batches and cloud connectivity available.
If that guarantee is unavailable, keep data local and seek an owner decision
on a different transport before implementing transfer.

Under the approved limits, use only `MessageClient` to the paired phone.
Recheck proximity for every send, retry and acknowledgement. Never use
`DataClient`, broadcast or switch peers. Keep unacknowledged batches in
encrypted watch-private storage. Retry the same immutable batch after
reconnection. The phone replies only with its opaque batch ID after durable
acceptance. Delete only on a matching acknowledgement from that phone.
No phone records, diagnostics or measurements travel back.

## Phone and engine contract

1. **Recorder.** Batch each signal separately for up to five minutes.
   Omit empty batches. Preserve ordered measurement times in UTC milliseconds.
   Keep only good-status intervals in integer milliseconds. Verify how the SDK
   timestamps multiple beats per sample before accepting them. Never invent
   beat times from callback arrival. Keep valid absolute wrist °C separately
   from ambient temperature. The watch computes no nightly scores.
2. **Receiver.** A phone `WearableListenerService` verifies peer and path,
   then calls a proposed `watch.ingest` bridge operation. Validate version,
   size and count limits, signal, ordered times within the batch, units and
   finite values before calling `Store.record_passive`. Add `ibi` and
   `skin_temp` to `PASSIVE_KINDS` and the recording map. Regenerate metadata.
   Use one encrypted store row per batch with measured bounds, source zone,
   origin package, stable modification time and a versioned sample list.
   Use `wear:ibi:<id>` or `wear:skin_temp:<id>` as the external reference.
   Accept exact retries idempotently. Reject conflicting reuse and never
   revive deleted rows. Check the stored record before acknowledging a
   retry, since `unchanged` alone is ambiguous. No schema bump.
3. **Reader.** Proposed `watch.night_hrv` takes a confirmed sleep ID.
   Resolve its current bounds on each read, collect overlapping live IBI
   batches, sort beats and pass them to [night_hrv](../../engine/src/guna_engine/hrv.py)
   for the half-open sleep interval. Return its JSON and input report.
   Keep artefact filtering, RMSSD and resting rate in the engine. Fewer
   than six usable windows yields null estimates. Do not write derived
   values into Health Connect's `hrv` or mix wrist °C with `skin_temp_delta`.
   Report availability per watch signal independently of manual entries
   and Health Connect. Unknown gaps remain unknown under [ADR-003](003-missing-data.md).

Test the counter with synthetic delayed and missing events. Before enabling
delivery, also exercise mismatched peers, lost acknowledgements, conflicting
retries, locked storage, deletions, sleep corrections and batch boundaries.
Check backup and restore for both passive kinds.
