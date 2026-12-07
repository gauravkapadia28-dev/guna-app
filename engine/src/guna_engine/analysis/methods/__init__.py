"""The method portfolio (ADR-004 §3). Importing this package registers the baselines."""

from .base import Forecast, Method, get_method, methods, register_method
from .baselines import CLIMATOLOGY, PERSISTENCE

register_method(CLIMATOLOGY)
register_method(PERSISTENCE)

__all__ = [
    "CLIMATOLOGY",
    "PERSISTENCE",
    "Forecast",
    "Method",
    "get_method",
    "methods",
    "register_method",
]
