"""Wake bouts inside a sleep (ADR-009 §3).

A ``sleep`` version can carry ``wake_bouts``: sorted, non-overlapping ``{start, end, from}``
items inside the sleep's own time. ``awakenings`` stays as he entered it; this module reads
the count from the bouts only when he gave none.

Standard library only (ADR-001 §3).
"""

from __future__ import annotations

from typing import Any


def sleep_awakenings(entry: Any) -> int | None:
    """``awakenings`` if he gave it, else the number of ``wake_bouts``, else ``None`` (unknown).

    ``entry`` is a store ``Entry`` or anything with a ``payload`` mapping. An empty bout list
    counts as 0: the bouts were looked for and none were found.
    """
    payload = entry.payload
    if payload.get("awakenings") is not None:
        return int(payload["awakenings"])
    if payload.get("wake_bouts") is not None:
        return len(payload["wake_bouts"])
    return None
