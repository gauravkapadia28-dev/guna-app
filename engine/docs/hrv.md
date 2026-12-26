# HRV and resting heart rate from inter-beat intervals

`engine/src/guna_engine/hrv.py` turns a night of inter-beat intervals (IBI) into RMSSD and
a resting heart rate. It reads nothing from the store: the caller passes the beats, so the
same code serves the watch link (#291) and an import. Storage of IBI rows is decided in
the ADR from #291 and is not part of this module. Standard library only (ADR-001 §3).

RMSSD, the artefact rules and the 30-interval floor follow the Task Force of the European
Society of Cardiology and the North American Society of Pacing and Electrophysiology
(1996), *Heart rate variability: standards of measurement, physiological interpretation,
and clinical use*, Circulation 93:1043-1065. The five-minute windowing, the coverage rule
and the resting-rate proxy are ours.

## Input

A sequence of `(at, ibi_ms)` beats in time order, `at` timezone-aware and `ibi_ms` the
milliseconds to the next beat.

## `clean_ibis(beats)`

1. Drop a beat whose `ibi_ms` is outside 300-2000 ms.
2. Drop a beat whose `ibi_ms` differs by more than 20% from the last accepted beat (the
   successive-difference artefact rule).

A dropped beat never becomes the reference for the next one, so a single artefact cannot
drag the rule along. Returns `CleanResult(beats, kept, dropped_out_of_range,
dropped_artefact)`, with `dropped` as the sum of the two counts.

## `rmssd(ibis_ms)`

`sqrt(mean((ibi[i+1] - ibi[i]) ** 2))`. Fewer than 30 intervals gives `None`: too short to
read, so unknown, never zero (ADR-003).

## `night_hrv(beats, start, end, window_min=5)`

The beats inside `[start, end)` are cleaned, then split into `window_min`-long windows by
`at`. A window is usable when it holds at least 30 clean intervals and kept at least 80%
of its own beats. Windows with no beats (a gap) are skipped, never filled (ADR-003), and
still count in `windows_total`.

- `rmssd_ms`: the median of the usable windows' RMSSD; `None` under 6 usable windows.
- `resting_bpm`: the lowest usable-window mean of `60000 / ibi_ms`, rounded to 0.1; `None`
  under 6 usable windows.
- `windows_used`, `windows_total`: the usable windows, and every window the span holds
  (empty ones included).
- `dropped_share`: dropped beats over the beats inside the span.

## Output and input report

`{rmssd_ms, windows_used, windows_total, resting_bpm, dropped_share, input_report}`;
`to_json()` gives a plain copy for the bridge. `ibi` is listed as used when any beat fell
inside the span, and as missing (`no_data`, with the span's hours) when none did or when
no window was usable. `confidence` is `windows_used / windows_total`. `basis` is `data`
only when a value was read (at least 6 usable windows); otherwise it is `prior`. No beats,
or too few usable windows, gives `None` values with `basis: prior`, never zero and never
an error (ADR-003).
