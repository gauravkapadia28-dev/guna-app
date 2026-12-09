"""Small statistics helpers for the analysis engine: Student's t, lag-1 autocorrelation and
the variance inflation it implies, least squares (ADR-004 §2-3), the
Benjamini–Hochberg false-discovery filter (ADR-004 §4), and Welch's two-sample interval
(ADR-006 §7).

Standard library only, so analysis runs if numpy fails to load (ADR-001 §3, ADR-004 §2).
"""

from __future__ import annotations

import math
import statistics
from collections.abc import Sequence
from itertools import pairwise

_EPS = 3e-16
_TINY = 1e-300
#: Bounds on lag-1 autocorrelation used for inflation (ADR-004 §2).
R_MIN, R_MAX = 0.0, 0.8


def _beta_cf(a: float, b: float, x: float) -> float:
    """Continued fraction for the incomplete beta function (modified Lentz)."""
    qab, qap, qam = a + b, a + 1.0, a - 1.0
    c, d = 1.0, 1.0 - qab * x / qap
    d = 1.0 / (d if abs(d) > _TINY else _TINY)
    h = d
    for m in range(1, 300):
        m2 = 2 * m
        aa = m * (b - m) * x / ((qam + m2) * (a + m2))
        d = 1.0 + aa * d
        d = 1.0 / (d if abs(d) > _TINY else _TINY)
        c = 1.0 + aa / c
        c = c if abs(c) > _TINY else _TINY
        h *= d * c
        aa = -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2))
        d = 1.0 + aa * d
        d = 1.0 / (d if abs(d) > _TINY else _TINY)
        c = 1.0 + aa / c
        c = c if abs(c) > _TINY else _TINY
        step = d * c
        h *= step
        if abs(step - 1.0) < _EPS:
            break
    return h


def betainc(a: float, b: float, x: float) -> float:
    """The regularised incomplete beta function I_x(a, b), for a, b > 0 and x in [0, 1]."""
    if a <= 0 or b <= 0:
        raise ValueError("a and b must be positive")
    if not 0.0 <= x <= 1.0:
        raise ValueError("x must be in [0, 1]")
    if x in (0.0, 1.0):
        return x
    log_front = (
        math.lgamma(a + b) - math.lgamma(a) - math.lgamma(b) + a * math.log(x) + b * math.log1p(-x)
    )
    front = math.exp(log_front)
    if x < (a + 1.0) / (a + b + 2.0):
        return front * _beta_cf(a, b, x) / a
    return 1.0 - front * _beta_cf(b, a, 1.0 - x) / b


def t_cdf(t: float, df: float) -> float:
    """P(T <= t) for Student's t with ``df`` degrees of freedom."""
    if df <= 0:
        raise ValueError("df must be positive")
    if math.isinf(t):
        return 1.0 if t > 0 else 0.0
    tail = 0.5 * betainc(df / 2.0, 0.5, df / (df + t * t))
    return 1.0 - tail if t >= 0 else tail


def t_ppf(p: float, df: float) -> float:
    """The ``p`` quantile of Student's t with ``df`` degrees of freedom (bisection)."""
    if not 0.0 < p < 1.0:
        raise ValueError("p must be strictly between 0 and 1")
    if p == 0.5:
        return 0.0
    lo, hi = -1.0, 1.0
    while t_cdf(lo, df) > p:
        lo *= 2.0
    while t_cdf(hi, df) < p:
        hi *= 2.0
    for _ in range(200):
        mid = (lo + hi) / 2.0
        if t_cdf(mid, df) < p:
            lo = mid
        else:
            hi = mid
        if hi - lo < 1e-10 * max(1.0, abs(mid)):
            break
    return (lo + hi) / 2.0


def lag1_autocorr(values: Sequence[float]) -> float:
    """Lag-1 autocorrelation of ``values`` in order (about their mean); 0 if undefined."""
    if len(values) < 3:
        return 0.0
    mean = statistics.fmean(values)
    centred = [v - mean for v in values]
    denom = sum(c * c for c in centred)
    if denom == 0:
        return 0.0
    return sum(a * b for a, b in pairwise(centred)) / denom


def inflation(r: float) -> float:
    """Standard-error inflation ``sqrt((1 + r) / (1 - r))``, with r clipped to [0, 0.8]."""
    r = min(max(r, R_MIN), R_MAX)
    return math.sqrt((1.0 + r) / (1.0 - r))


def _solve(matrix: list[list[float]], rhs: list[float]) -> list[float]:
    """Solve a small linear system by Gaussian elimination with partial pivoting."""
    n = len(rhs)
    a = [row[:] + [rhs[i]] for i, row in enumerate(matrix)]
    for col in range(n):
        pivot = max(range(col, n), key=lambda r: abs(a[r][col]))
        if abs(a[pivot][col]) < 1e-12:
            raise ValueError("singular design")
        a[col], a[pivot] = a[pivot], a[col]
        for r in range(n):
            if r != col:
                factor = a[r][col] / a[col][col]
                for c in range(col, n + 1):
                    a[r][c] -= factor * a[col][c]
    return [a[i][n] / a[i][i] for i in range(n)]


def _inverse(matrix: list[list[float]]) -> list[list[float]]:
    n = len(matrix)
    columns = [_solve(matrix, [1.0 if i == j else 0.0 for i in range(n)]) for j in range(n)]
    return [[columns[j][i] for j in range(n)] for i in range(n)]


def ols(
    rows: Sequence[Sequence[float]], y: Sequence[float]
) -> tuple[list[float], list[float], int]:
    """Least squares: coefficients, their standard errors, and residual degrees of freedom.

    Raises ``ValueError`` when the design is singular or has no residual degrees of freedom.
    """
    n, k = len(rows), len(rows[0]) if rows else 0
    if n <= k:
        raise ValueError("need more rows than columns")
    xtx = [[sum(r[i] * r[j] for r in rows) for j in range(k)] for i in range(k)]
    xty = [sum(r[i] * yy for r, yy in zip(rows, y, strict=True)) for i in range(k)]
    beta = _solve(xtx, xty)
    resid = [
        yy - sum(b * x for b, x in zip(beta, r, strict=True)) for r, yy in zip(rows, y, strict=True)
    ]
    df = n - k
    sigma2 = sum(e * e for e in resid) / df
    inv = _inverse(xtx)
    return beta, [math.sqrt(max(sigma2 * inv[i][i], 0.0)) for i in range(k)], df


def benjamini_hochberg(p_values: Sequence[float | None], q: float = 0.10) -> list[bool | None]:
    """Mark which results survive the Benjamini–Hochberg step-up procedure at FDR ``q``.

    Returns one value per input, in input order: ``True`` if the result survives, ``False`` if
    it is filtered, ``None`` if its p-value is unknown. Unknown p-values are left out of the
    count ``m`` and out of the ranking (ADR-003). Ties are ranked in input order; the outcome
    does not depend on that order.

    Raises ``ValueError`` if ``q`` is not in ``(0, 1]`` or a known p-value is outside ``[0, 1]``.
    Benjamini Y, Hochberg Y (1995), J R Stat Soc B 57:289–300; ADR-004 §4, ADR-006 §4 and §7.
    """
    if not 0 < q <= 1:
        raise ValueError("q must be in (0, 1]")
    known = [(p, i) for i, p in enumerate(p_values) if p is not None]
    for p, _ in known:
        if not 0 <= p <= 1:
            raise ValueError("p-values must be in [0, 1]")
    ranked = sorted(known, key=lambda item: (item[0], item[1]))
    m = len(ranked)
    cutoff = 0
    for rank, (p, _) in enumerate(ranked, start=1):
        if p <= rank * q / m:
            cutoff = rank
    survives = {i for _, i in ranked[:cutoff]}
    return [None if p is None else (i in survives) for i, p in enumerate(p_values)]


def welch_interval(
    a: Sequence[float | None], b: Sequence[float | None], level: float = 0.80
) -> dict | None:
    """Welch two-sample interval for ``mean(a) - mean(b)``, unequal variances allowed.

    Unknown values (``None``) are dropped and the counts kept (ADR-003). Returns ``None`` when
    either side has fewer than two known values, so a gap never reads as a zero difference.
    A zero standard error returns the exact difference with ``p`` 1.0 or 0.0.
    Welch BL (1947), Biometrika 34:28–35; ADR-006 §7.
    """
    known_a = [x for x in a if x is not None]
    known_b = [x for x in b if x is not None]
    n_a, n_b = len(known_a), len(known_b)
    if n_a < 2 or n_b < 2:
        return None
    if not 0 < level < 1:
        raise ValueError("level must be in (0, 1)")
    diff = statistics.fmean(known_a) - statistics.fmean(known_b)
    va = statistics.variance(known_a) / n_a
    vb = statistics.variance(known_b) / n_b
    se = math.sqrt(va + vb)
    if se == 0:
        return {
            "diff": diff,
            "low": diff,
            "high": diff,
            "df": float(n_a + n_b - 2),
            "p": 1.0 if diff == 0 else 0.0,
            "n_a": n_a,
            "n_b": n_b,
            "level": level,
        }
    df = (va + vb) ** 2 / (va**2 / (n_a - 1) + vb**2 / (n_b - 1))
    t = t_ppf(0.5 + level / 2, df)
    p = 2 * (1 - t_cdf(abs(diff) / se, df))
    return {
        "diff": diff,
        "low": diff - t * se,
        "high": diff + t * se,
        "df": df,
        "p": p,
        "n_a": n_a,
        "n_b": n_b,
        "level": level,
    }
