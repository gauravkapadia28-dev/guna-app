"""Errors and the stored time format, shared by the store modules. Standard library only."""

from __future__ import annotations

from datetime import UTC, datetime

_TS_FORMAT = "%Y-%m-%dT%H:%M:%S.%fZ"


class StoreError(Exception):
    """Base class for store errors."""


class NotFoundError(StoreError):
    """No entry or record with that id (or none visible at that moment)."""


class ConflictError(StoreError):
    """The request clashes with the entry's current state."""


class DiaryConflictError(ConflictError):
    """A conflict on a guarded diary write, carrying structured bridge ``detail``."""

    def __init__(self, message: str, detail: dict[str, object] | None = None) -> None:
        super().__init__(message)
        self.detail = detail


def fmt(moment: datetime) -> str:
    """Canonical, lexically sortable UTC text for an aware datetime."""
    if moment.tzinfo is None or moment.utcoffset() is None:
        raise ValueError("datetimes must be timezone-aware")
    return moment.astimezone(UTC).strftime(_TS_FORMAT)


def parse(text: str) -> datetime:
    """The aware UTC datetime written by ``fmt``."""
    return datetime.strptime(text, _TS_FORMAT).replace(tzinfo=UTC)
