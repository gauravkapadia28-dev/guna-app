"""The one interface every forecasting method meets, and the registry (ADR-004 §3).

A code change that alters a method's output bumps its ``version``; a new version starts
in shadow (#79). Every forecast carries an input report (ADR-003 §4).

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime
from typing import Any, Protocol, runtime_checkable

from ...coverage import InputReport
from ...store import StoreView
from ..targets import Target


@dataclass(frozen=True)
class Forecast:
    """A predictive distribution for one target over one window, made at ``origin``.

    ``distribution`` is ``{"type": "gaussian", "mu", "sigma"}`` or
    ``{"type": "categorical", "probs": {label: p}}``.
    """

    method: str
    method_version: str
    target: str
    window_start: datetime
    window_end: datetime
    origin: datetime
    distribution: dict[str, Any]
    input_report: InputReport


@runtime_checkable
class Method(Protocol):
    """A forecasting method. ``forecast`` reads only ``view``, which the ledger freezes."""

    name: str
    version: str
    targets: tuple[str, ...]
    key_signals: tuple[str, ...]

    def forecast(self, view: StoreView, origin: datetime, target: Target) -> Forecast: ...


_REGISTRY: dict[str, Method] = {}


def register_method(method: Method) -> Method:
    """Add a method to the portfolio. A second method with the same name is refused."""
    if not isinstance(method, Method):
        raise TypeError("a method needs name, version, targets, key_signals and forecast")
    if method.name in _REGISTRY and _REGISTRY[method.name] is not method:
        raise ValueError(f"a method named {method.name!r} is already registered")
    _REGISTRY[method.name] = method
    return method


def methods() -> tuple[Method, ...]:
    """Every registered method, in the order it was registered."""
    return tuple(_REGISTRY.values())


def get_method(name: str) -> Method:
    """The registered method with this name. Raises ``KeyError`` if there is none."""
    return _REGISTRY[name]
