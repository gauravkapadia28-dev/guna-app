"""Core package of the tracker engine.

Importing it must not import numpy: the core is standard-library only.
"""

__version__ = "0.1.0"


def ping() -> dict[str, str | bool]:
    """Report the engine version, for the app's bridge smoke test."""
    return {"engine": __version__, "ok": True}
