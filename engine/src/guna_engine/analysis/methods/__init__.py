"""The method portfolio (ADR-004 §3). Importing this package registers every method."""

from .base import Forecast, Method, get_method, methods, register_method
from .baselines import CLIMATOLOGY, PERSISTENCE
from .dlr import DLR
from .kalman import KALMAN
from .ledger import LEDGER_METHODS

register_method(CLIMATOLOGY)
register_method(PERSISTENCE)
register_method(KALMAN)
register_method(DLR)
for _method in LEDGER_METHODS:
    register_method(_method)

__all__ = [
    "CLIMATOLOGY",
    "DLR",
    "KALMAN",
    "PERSISTENCE",
    "Forecast",
    "Method",
    "get_method",
    "methods",
    "register_method",
]
