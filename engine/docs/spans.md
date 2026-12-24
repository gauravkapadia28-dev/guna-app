# Span days

`guna_engine.spans` turns `day_span` entries into day values, never events, as specified
in ADR-008 §4-5.

## `span_days`

`span_days(view, kind, first_day, last_day, tz) -> SpanDays`

For each local day in `[first_day, last_day]` (in `tz`) it returns one `DayValue`, or
none if the day is unknown:

1. If one or more confirmed single (non-`day_span`) entries of `kind` start that local
   day, the day value has `basis: "entries"` with `entry_ids` and, when the kind has a
   `span_amount_field`, `total` = the sum of that field over those entries (`null` if
   none has it). Single entries override spans for their day. A date-only meal (ADR-014)
   counts on its `local_date` and overrides on that date, whatever its zone or rollover.
2. Else, the `day_span` entries of `kind` covering that day (from
   `view.current(kind, ..., include_spans=True)`), minus those listing the day in
   `span.except_days`. If several, the one with the newest `occurred_start` wins. Its day
   value has `basis: "span"`, `entry_id`, `version`, `mode`, and:
   - `holds`: `fields` = the payload without `span`;
   - `typical`: `p_on` = `1 - days_off / n_days` if `days_off` is present, else `null`;
     `low` and `high` from the span, or `null`.
3. Else no day value (unknown, ADR-003).

The result includes an `input_report` built from coverage with `include_spans=True`.

## Constant

- `SPAN_WEIGHT = 0.5` — the fixed weight for span-based evidence (ADR-008 §5).

## `DayValue`

| Field | Type | Meaning |
| --- | --- | --- |
| `date` | `date` | Local calendar date |
| `kind` | `str` | Entry kind |
| `basis` | `"entries"` or `"span"` | Source of the day's value |
| `entry_ids` | `list[str]` or `None` | IDs of entries for `entries` basis |
| `total` | `float`, `int` or `None` | Sum of `span_amount_field` for `entries` basis |
| `entry_id` | `str` or `None` | Span-entry ID for `span` basis |
| `version` | `int` or `None` | Span-entry version |
| `mode` | `"holds"` or `"typical"` | Span mode |
| `fields` | `dict` or `None` | Payload without `span` for `holds` mode |
| `p_on` | `float` or `None` | Probability the thing happened on this day (`typical`) |
| `low`  | `float` or `None` | Lower bound of the amount (`typical`) |
| `high` | `float` or `None` | Upper bound of the amount (`typical`) |

## `SpanDays`

| Field | Type | Meaning |
| --- | --- | --- |
| `days` | `list[DayValue]` | One `DayValue` per day that has a value |
| `input_report` | `InputReport` | Coverage-based input report for the range |
