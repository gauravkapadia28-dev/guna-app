"""The method portfolio (ADR-004 §3). Importing this package registers every method."""

from .base import Forecast, Method, get_method, methods, register_method
from .baselines import CLIMATOLOGY, PERSISTENCE
from .bocpd import BOCPD
from .dlr import DLR
from .effect import EFFECT_METHODS
from .kalman import KALMAN
from .ledger import LEDGER_METHODS

register_method(CLIMATOLOGY)
register_method(PERSISTENCE)
register_method(KALMAN)
register_method(DLR)
register_method(BOCPD)
for _method in (*LEDGER_METHODS, *EFFECT_METHODS):
    register_method(_method)

__all__ = [
    "BOCPD",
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
