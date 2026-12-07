"""Registry of functions that promise to tolerate missing data (ADR-003).

Register every public estimation or menu function here, naming the entry kinds it reads::

    tolerates_missing("sleep", "steps")(my_estimator)

``test_missing_data.py`` then runs it against full, gappy, one-sided and empty weeks.
"""

from __future__ import annotations

from collections.abc import Callable
from datetime import datetime
from typing import Any

from guna_engine.store import StoreView

Tolerant = Callable[[StoreView, datetime, datetime], Any]

#: Each function returns an object with an ``input_report`` (``coverage.InputReport``).
TOLERANT: list[Tolerant] = []

#: The entry kinds each registered function declares as its inputs.
INPUTS: dict[Tolerant, frozenset[str]] = {}


def tolerates_missing(*inputs: str) -> Callable[[Tolerant], Tolerant]:
    """Register ``function(view, start, end)`` as reading the entry kinds ``inputs``."""
    if not inputs:
        raise ValueError("name at least one input kind")

    def register(function: Tolerant) -> Tolerant:
        TOLERANT.append(function)
        INPUTS[function] = frozenset(inputs)
        return function

    return register
