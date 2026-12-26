"""The method portfolio (ADR-004 §3). Importing this package registers every method."""

from .agni import AGNI
from .base import Forecast, Method, get_method, methods, register_method
from .baselines import CLIMATOLOGY, PERSISTENCE
from .bocpd import BOCPD
from .dlr import DLR
from .effect import EFFECT_METHODS
from .gunas import GUNAS, HIGH_PITTA
from .kalman import KALMAN
from .kshaya import KSHAYA
from .ledger import LEDGER_METHODS

register_method(CLIMATOLOGY)
register_method(PERSISTENCE)
register_method(KALMAN)
register_method(DLR)
register_method(BOCPD)
register_method(AGNI)
register_method(GUNAS)
register_method(HIGH_PITTA)
register_method(KSHAYA)
for _method in (*LEDGER_METHODS, *EFFECT_METHODS):
    register_method(_method)

__all__ = [
    "AGNI",
    "BOCPD",
    "CLIMATOLOGY",
    "DLR",
    "GUNAS",
    "HIGH_PITTA",
    "KALMAN",
    "KSHAYA",
    "PERSISTENCE",
    "Forecast",
    "Method",
    "get_method",
    "methods",
    "register_method",
]
