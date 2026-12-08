"""The analysis engine's records: registrations, comparisons, forecasts, scores and
method states (ADR-004 §6), parameter fits, claims and knowledge versions (ADR-006 §9).

All are append-only. Times the store stamps come from its clock; the newest row per
key is the current one. ``AnalysisReads`` and ``AnalysisWrites`` are the parts of
``StoreView`` and ``Store`` that handle them.

Standard library only: this module must not import numpy (ADR-001 §3).
"""

from __future__ import annotations

import json
import sqlite3
import uuid
from collections.abc import Callable, Sequence
from contextlib import AbstractContextManager, nullcontext
from dataclasses import dataclass
from datetime import datetime
from typing import Any

from .common import NotFoundError, fmt, parse

#: Where each table keeps the time the store stamped, for the store clock.
TIMESTAMP_COLUMNS = (
    ("registrations", "registered_at"),
    ("comparisons", "logged_at"),
    ("comparison_units", "drawn_at"),
    ("forecasts", "made_at"),
    ("forecast_scores", "computed_at"),
    ("method_states", "computed_at"),
    ("analysis_runs", "finished_at"),
    ("offered_sets", "offered_at"),
    ("sitting_results", "computed_at"),
    ("parameter_fits", "computed_at"),
    ("claims", "computed_at"),
    ("knowledge_versions", "first_seen_at"),
)


@dataclass(frozen=True)
class Registration:
    """What was fixed before the data it is judged on existed (ADR-004 §4)."""

    reg_id: str
    subject: str
    subject_id: str
    spec: dict[str, Any]
    registered_at: datetime


@dataclass(frozen=True)
class Comparison:
    """One version of a randomised comparison."""

    comparison_id: str
    version: int
    spec: dict[str, Any]
    status: str
    logged_at: datetime


@dataclass(frozen=True)
class ComparisonUnitIn:
    """One drawn unit, before it is stored."""

    unit_index: int
    block_index: int
    unit_start: datetime
    unit_end: datetime
    arm: str


@dataclass(frozen=True)
class ComparisonUnit:
    """One unit of a comparison's frozen schedule."""

    comparison_id: str
    unit_index: int
    block_index: int
    unit_start: datetime
    unit_end: datetime
    arm: str
    drawn_at: datetime


@dataclass(frozen=True)
class Forecast:
    """One forecast as issued."""

    forecast_id: str
    method: str
    method_version: str
    target: str
    window_start: datetime
    window_end: datetime
    origin: datetime
    mode: str
    distribution: dict[str, Any]
    input_report: dict[str, Any]
    made_at: datetime


@dataclass(frozen=True)
class ForecastScore:
    """One scoring of a forecast. ``stale``: made by another engine version.

    A withdrawal is a row with ``observed`` None: the outcome behind an earlier score is
    no longer known (hard rule 4). Its ``log_score`` is a filler and means nothing.
    """

    forecast_id: str
    observed: Any
    log_score: float
    crps: float | None
    brier: float | None
    pit: float | None
    engine_version: str
    computed_at: datetime
    stale: bool

    @property
    def withdrawn(self) -> bool:
        """Whether this row withdraws the forecast's score."""
        return self.observed is None


@dataclass(frozen=True)
class AnalysisRun:
    """One background analysis run (#80)."""

    started_at: datetime
    finished_at: datetime
    report: dict[str, Any]


@dataclass(frozen=True)
class SittingResult:
    """One version of a sitting's incompatibility checks (#139).

    ``withdrawn``: edits to the past left no sitting under this key.
    """

    sitting_key: str
    version: int
    result: dict[str, Any]
    input_report: dict[str, Any]
    engine_version: str
    computed_at: datetime
    withdrawn: bool


@dataclass(frozen=True)
class MethodState:
    """One decision about a method's state and weight for a target."""

    method: str
    method_version: str
    target: str
    state: str
    weight: float
    reason: str
    engine_version: str
    computed_at: datetime


@dataclass(frozen=True)
class OfferedSet:
    """An option set as it was offered (#112). Never rewritten."""

    set_id: str
    record: dict[str, Any]
    input_report: dict[str, Any]
    engine_version: str
    offered_at: datetime


@dataclass(frozen=True)
class ParameterFit:
    """One fit of one ledger parameter (ADR-006 §3, §9).

    ``scope`` is ``global`` or an item id. ``basis`` ``prior`` says the parameter is not
    yet learned. ``low80``/``high80`` are None when there is no interval.
    """

    name: str
    scope: str
    value: float
    low80: float | None
    high80: float | None
    n: int
    basis: str
    prior: dict[str, Any]
    input_report: dict[str, Any]
    engine_version: str
    computed_at: datetime


@dataclass(frozen=True)
class Claim:
    """One version of a claim in the falsification ledger (ADR-006 §7, §9)."""

    claim_id: str
    version: int
    spec: dict[str, Any]
    state: str
    evidence: dict[str, Any]
    engine_version: str
    computed_at: datetime


@dataclass(frozen=True)
class KnowledgeVersion:
    """A content of a reference data file that the engine has seen (ADR-006 §8, §9)."""

    file: str
    version: int
    sha256: str
    first_seen_at: datetime


def _dump(value: Any) -> str:
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False)


_COMPARISON = "comparison_id, version, spec, status, logged_at"
_UNIT = "comparison_id, unit_index, block_index, unit_start, unit_end, arm, drawn_at"
_FORECAST = (
    "forecast_id, method, method_version, target, window_start, window_end, origin, mode, "
    "distribution, input_report, made_at"
)
_SCORE = "forecast_id, observed, log_score, crps, brier, pit, engine_version, computed_at, stale"
_SITTING = "sitting_key, version, result, input_report, engine_version, computed_at, withdrawn"
_STATE = "method, method_version, target, state, weight, reason, engine_version, computed_at"


_OFFERED = "set_id, record, input_report, engine_version, offered_at"
_FIT = (
    "name, scope, value, low80, high80, n, basis, prior, input_report, engine_version, computed_at"
)
_CLAIM = "claim_id, version, spec, state, evidence, engine_version, computed_at"
_KNOWLEDGE = "file, version, sha256, first_seen_at"


def _fit(row: tuple[Any, ...]) -> ParameterFit:
    return ParameterFit(
        *row[:7],
        prior=json.loads(row[7]),
        input_report=json.loads(row[8]),
        engine_version=row[9],
        computed_at=parse(row[10]),
    )


def _claim(row: tuple[Any, ...]) -> Claim:
    return Claim(
        row[0], row[1], json.loads(row[2]), row[3], json.loads(row[4]), row[5], parse(row[6])
    )


def _offered(row: tuple[Any, ...]) -> OfferedSet:
    return OfferedSet(row[0], json.loads(row[1]), json.loads(row[2]), row[3], parse(row[4]))


def _comparison(row: tuple[Any, ...]) -> Comparison:
    return Comparison(row[0], row[1], json.loads(row[2]), row[3], parse(row[4]))


def _unit(row: tuple[Any, ...]) -> ComparisonUnit:
    comparison_id, index, block, start, end, arm, drawn_at = row
    return ComparisonUnit(
        comparison_id, index, block, parse(start), parse(end), arm, parse(drawn_at)
    )


def _score(row: tuple[Any, ...]) -> ForecastScore:
    return ForecastScore(
        forecast_id=row[0],
        observed=json.loads(row[1]),
        log_score=row[2],
        crps=row[3],
        brier=row[4],
        pit=row[5],
        engine_version=row[6],
        computed_at=parse(row[7]),
        stale=bool(row[8]),
    )


def _forecast(row: tuple[Any, ...]) -> Forecast:
    return Forecast(
        forecast_id=row[0],
        method=row[1],
        method_version=row[2],
        target=row[3],
        window_start=parse(row[4]),
        window_end=parse(row[5]),
        origin=parse(row[6]),
        mode=row[7],
        distribution=json.loads(row[8]),
        input_report=json.loads(row[9]),
        made_at=parse(row[10]),
    )


def _sitting(row: tuple[Any, ...]) -> SittingResult:
    return SittingResult(
        row[0], row[1], json.loads(row[2]), json.loads(row[3]), row[4], parse(row[5]), bool(row[6])
    )


class AnalysisReads:
    """Reads that a frozen view offers: only rows stamped at or before its cutoff."""

    _conn: sqlite3.Connection
    _cutoff: str | None

    def comparison_history(self, comparison_id: str) -> list[Comparison]:
        """Every version of a comparison, oldest first."""
        sql = f"SELECT {_COMPARISON} FROM comparisons WHERE comparison_id = ?"
        args: list[Any] = [comparison_id]
        if self._cutoff is not None:
            sql += " AND logged_at <= ?"
            args.append(self._cutoff)
        rows = self._conn.execute(sql + " ORDER BY version", args).fetchall()
        if not rows:
            raise NotFoundError(comparison_id)
        return [_comparison(r) for r in rows]

    def comparison(self, comparison_id: str) -> Comparison:
        """The newest version of a comparison."""
        return self.comparison_history(comparison_id)[-1]

    def comparisons(self, status: str | None = None) -> list[Comparison]:
        """The newest version of each comparison, in the order they were first written.

        ``status`` filters on that newest version.
        """
        sql = f"SELECT {_COMPARISON} FROM comparisons"
        args: list[Any] = []
        if self._cutoff is not None:
            sql += " WHERE logged_at <= ?"
            args.append(self._cutoff)
        # A later version replaces the value but keeps the id's first position.
        newest = {r[0]: r for r in self._conn.execute(sql + " ORDER BY row_id", args)}
        found = [_comparison(r) for r in newest.values()]
        return [c for c in found if status is None or c.status == status]

    def offered_sets(self) -> list[OfferedSet]:
        """Every offered option set, oldest first."""
        sql = f"SELECT {_OFFERED} FROM offered_sets"
        args: list[Any] = []
        if self._cutoff is not None:
            sql += " WHERE offered_at <= ?"
            args.append(self._cutoff)
        return [_offered(r) for r in self._conn.execute(sql + " ORDER BY row_id", args)]

    def offered_set(self, set_id: str) -> OfferedSet:
        """One offered set; ``NotFoundError`` if there is none (by then)."""
        for offered in self.offered_sets():
            if offered.set_id == set_id:
                return offered
        raise NotFoundError(set_id)

    def sitting_result_history(self, sitting_key: str) -> list[SittingResult]:
        """Every version stored under a sitting's key, oldest first (none: empty)."""
        sql = f"SELECT {_SITTING} FROM sitting_results WHERE sitting_key = ?"
        args: list[Any] = [sitting_key]
        if self._cutoff is not None:
            sql += " AND computed_at <= ?"
            args.append(self._cutoff)
        return [_sitting(r) for r in self._conn.execute(sql + " ORDER BY version", args)]

    def sitting_results(self) -> list[SittingResult]:
        """The newest version of each sitting that still exists, in sitting-start order."""
        sql = f"SELECT {_SITTING} FROM sitting_results"
        args: list[Any] = []
        if self._cutoff is not None:
            sql += " WHERE computed_at <= ?"
            args.append(self._cutoff)
        newest = {r[0]: r for r in self._conn.execute(sql + " ORDER BY row_id", args)}
        live = [s for s in map(_sitting, newest.values()) if not s.withdrawn]
        return sorted(live, key=lambda s: (s.result["start"], s.sitting_key))

    def _fits(self, name: str | None, scope: str | None) -> list[ParameterFit]:
        filters = (("name = ?", name), ("scope = ?", scope), ("computed_at <= ?", self._cutoff))
        used = [(clause, value) for clause, value in filters if value is not None]
        sql = f"SELECT {_FIT} FROM parameter_fits"
        if used:
            sql += " WHERE " + " AND ".join(clause for clause, _ in used)
        rows = self._conn.execute(sql + " ORDER BY row_id", [value for _, value in used])
        return [_fit(r) for r in rows]

    def parameter_fits(
        self, name: str | None = None, scope: str | None = None
    ) -> list[ParameterFit]:
        """The newest fit per (name, scope), ordered by those two."""
        newest = {(f.name, f.scope): f for f in self._fits(name, scope)}
        return [newest[key] for key in sorted(newest)]

    def parameter_fit_history(self, name: str, scope: str) -> list[ParameterFit]:
        """Every fit of one parameter, oldest first (none: empty)."""
        return self._fits(name, scope)

    def _claim_rows(self, claim_id: str | None) -> list[Claim]:
        filters = (("claim_id = ?", claim_id), ("computed_at <= ?", self._cutoff))
        used = [(clause, value) for clause, value in filters if value is not None]
        sql = f"SELECT {_CLAIM} FROM claims"
        if used:
            sql += " WHERE " + " AND ".join(clause for clause, _ in used)
        rows = self._conn.execute(sql + " ORDER BY row_id", [value for _, value in used])
        return [_claim(r) for r in rows]

    def claims(self, state: str | None = None) -> list[Claim]:
        """The newest version of each claim, in the order they were first written.

        ``state`` filters on that newest version.
        """
        # A later version replaces the value but keeps the id's first position.
        newest = {c.claim_id: c for c in self._claim_rows(None)}
        return [c for c in newest.values() if state is None or c.state == state]

    def claim_history(self, claim_id: str) -> list[Claim]:
        """Every version of a claim, oldest first; ``NotFoundError`` if there is none."""
        found = self._claim_rows(claim_id)
        if not found:
            raise NotFoundError(claim_id)
        return found

    def knowledge_versions(self) -> list[KnowledgeVersion]:
        """Every reference-file content seen, in the order first seen."""
        sql = f"SELECT {_KNOWLEDGE} FROM knowledge_versions"
        args: list[Any] = []
        if self._cutoff is not None:
            sql += " WHERE first_seen_at <= ?"
            args.append(self._cutoff)
        return [
            KnowledgeVersion(r[0], r[1], r[2], parse(r[3]))
            for r in self._conn.execute(sql + " ORDER BY row_id", args)
        ]

    def forecasts(
        self,
        target: str | None = None,
        method: str | None = None,
        window_end_before: datetime | None = None,
        mode: str | None = None,
    ) -> list[Forecast]:
        """Forecasts in the order they were made. ``window_end_before`` is exclusive."""
        filters = (
            ("target = ?", target),
            ("method = ?", method),
            ("window_end < ?", None if window_end_before is None else fmt(window_end_before)),
            ("mode = ?", mode),
            ("made_at <= ?", self._cutoff),
        )
        used = [(clause, value) for clause, value in filters if value is not None]
        sql = f"SELECT {_FORECAST} FROM forecasts"
        if used:
            sql += " WHERE " + " AND ".join(clause for clause, _ in used)
        rows = self._conn.execute(sql + " ORDER BY row_id", [value for _, value in used])
        return [_forecast(r) for r in rows]


class AnalysisWrites:
    """The writes, and the reads only the live store offers."""

    _conn: sqlite3.Connection
    _now: Callable[[], datetime]
    transaction: Callable[[], AbstractContextManager[None]]

    def _insert(self, table: str, columns: str, values: Sequence[Any]) -> None:
        marks = ",".join("?" * len(values))
        self._conn.execute(f"INSERT INTO {table} ({columns}) VALUES ({marks})", values)

    def freeze_offered_set(
        self, record: dict[str, Any], input_report: dict[str, Any], engine_version: str
    ) -> str:
        """Freeze an option set as offered and return its new ``set_id``."""
        set_id = uuid.uuid4().hex
        self._insert(
            "offered_sets",
            _OFFERED,
            (set_id, _dump(record), _dump(input_report), engine_version, fmt(self._now())),
        )
        return set_id

    def register(self, subject: str, subject_id: str, spec: dict[str, Any]) -> str:
        """Freeze a registration and return its new ``reg_id``."""
        reg_id = uuid.uuid4().hex
        self._insert(
            "registrations",
            "reg_id, subject, subject_id, spec, registered_at",
            (reg_id, subject, subject_id, _dump(spec), fmt(self._now())),
        )
        return reg_id

    def registrations(self, subject: str | None = None) -> list[Registration]:
        """Registrations, oldest first, optionally of one subject."""
        sql = "SELECT reg_id, subject, subject_id, spec, registered_at FROM registrations"
        args: list[Any] = []
        if subject is not None:
            sql += " WHERE subject = ?"
            args.append(subject)
        return [
            Registration(r[0], r[1], r[2], json.loads(r[3]), parse(r[4]))
            for r in self._conn.execute(sql + " ORDER BY row_id", args)
        ]

    def put_comparison(self, comparison_id: str, spec: dict[str, Any], status: str) -> int:
        """Append the next version of a comparison and return its number."""
        last = self._conn.execute(
            "SELECT MAX(version) FROM comparisons WHERE comparison_id = ?", (comparison_id,)
        ).fetchone()[0]
        version = 1 if last is None else last + 1
        self._insert(
            "comparisons",
            _COMPARISON,
            (comparison_id, version, _dump(spec), status, fmt(self._now())),
        )
        return version

    def add_comparison_units(self, comparison_id: str, units: Sequence[ComparisonUnitIn]) -> None:
        """Freeze drawn units, all or none. A ``unit_index`` can be drawn only once.

        Inside a caller's ``transaction()`` it joins that one (so a registration, its
        first version and its units can land together); otherwise it opens its own.
        """
        own = not self._conn.in_transaction
        with self.transaction() if own else nullcontext():
            taken = {u.unit_index for u in self.comparison_units(comparison_id)}
            drawn_at = fmt(self._now())
            for unit in units:
                if unit.unit_index in taken:
                    raise ValueError(f"unit_index {unit.unit_index} is already drawn")
                taken.add(unit.unit_index)
                self._insert(
                    "comparison_units",
                    _UNIT,
                    (
                        comparison_id,
                        unit.unit_index,
                        unit.block_index,
                        fmt(unit.unit_start),
                        fmt(unit.unit_end),
                        unit.arm,
                        drawn_at,
                    ),
                )

    def comparison_units(self, comparison_id: str) -> list[ComparisonUnit]:
        """A comparison's schedule, ordered by ``unit_index``."""
        rows = self._conn.execute(
            f"SELECT {_UNIT} FROM comparison_units WHERE comparison_id = ? ORDER BY unit_index",
            (comparison_id,),
        )
        return [_unit(r) for r in rows]

    def put_forecast(
        self,
        method: str,
        method_version: str,
        target: str,
        window_start: datetime,
        window_end: datetime,
        origin: datetime,
        mode: str,
        distribution: dict[str, Any],
        input_report: dict[str, Any],
    ) -> str:
        """Freeze a forecast and return its new ``forecast_id``."""
        forecast_id = uuid.uuid4().hex
        self._insert(
            "forecasts",
            _FORECAST,
            (
                forecast_id,
                method,
                method_version,
                target,
                fmt(window_start),
                fmt(window_end),
                fmt(origin),
                mode,
                _dump(distribution),
                _dump(input_report),
                fmt(self._now()),
            ),
        )
        return forecast_id

    def put_score(
        self,
        forecast_id: str,
        observed: Any,
        log_score: float,
        engine_version: str,
        crps: float | None = None,
        brier: float | None = None,
        pit: float | None = None,
    ) -> None:
        """Append a score. A rescoring is a new row; earlier ones stay."""
        self._insert(
            "forecast_scores",
            _SCORE,
            (
                forecast_id,
                _dump(observed),
                log_score,
                crps,
                brier,
                pit,
                engine_version,
                fmt(self._now()),
                0,
            ),
        )

    def latest_score(self, forecast_id: str) -> ForecastScore | None:
        """The newest score row of a forecast, a withdrawal included, or None."""
        row = self._conn.execute(
            f"SELECT {_SCORE} FROM forecast_scores WHERE forecast_id = ?"
            " ORDER BY row_id DESC LIMIT 1",
            (forecast_id,),
        ).fetchone()
        return None if row is None else _score(row)

    def latest_scores(self) -> dict[str, ForecastScore]:
        """The newest score of every scored forecast, by ``forecast_id``.

        A forecast whose newest row is a withdrawal has no score and is left out.
        """
        rows = self._conn.execute(
            f"SELECT {_SCORE} FROM forecast_scores WHERE row_id IN"
            " (SELECT MAX(row_id) FROM forecast_scores GROUP BY forecast_id)"
        )
        scores = {r[0]: _score(r) for r in rows}
        return {key: score for key, score in scores.items() if not score.withdrawn}

    def stale_score_ids(self) -> set[str]:
        """Forecasts whose newest score row, a withdrawal included, is stale."""
        rows = self._conn.execute(
            "SELECT forecast_id FROM forecast_scores WHERE stale = 1 AND row_id IN"
            " (SELECT MAX(row_id) FROM forecast_scores GROUP BY forecast_id)"
        )
        return {r[0] for r in rows}

    def put_sitting_result(
        self,
        sitting_key: str,
        result: dict[str, Any],
        input_report: dict[str, Any],
        engine_version: str,
        withdrawn: bool = False,
    ) -> int:
        """Append the next version of a sitting's checks and return its number."""
        last = self._conn.execute(
            "SELECT MAX(version) FROM sitting_results WHERE sitting_key = ?", (sitting_key,)
        ).fetchone()[0]
        version = 1 if last is None else last + 1
        self._insert(
            "sitting_results",
            _SITTING,
            (
                sitting_key,
                version,
                _dump(result),
                _dump(input_report),
                engine_version,
                fmt(self._now()),
                int(withdrawn),
            ),
        )
        return version

    def put_method_state(
        self,
        method: str,
        method_version: str,
        target: str,
        state: str,
        weight: float,
        reason: str,
        engine_version: str,
    ) -> None:
        """Append a state decision."""
        values = (method, method_version, target, state, weight, reason, engine_version)
        self._insert("method_states", _STATE, (*values, fmt(self._now())))

    def latest_method_states(self, target: str | None = None) -> list[MethodState]:
        """The newest row per (method, version, target), ordered by those three."""
        sql = (
            f"SELECT {_STATE} FROM method_states WHERE row_id IN"
            " (SELECT MAX(row_id) FROM method_states GROUP BY method, method_version, target)"
        )
        args: list[Any] = []
        if target is not None:
            sql += " AND target = ?"
            args.append(target)
        rows = self._conn.execute(sql + " ORDER BY method, method_version, target", args)
        return [MethodState(*r[:7], computed_at=parse(r[7])) for r in rows]

    def put_parameter_fit(
        self,
        name: str,
        scope: str,
        value: float,
        low80: float | None,
        high80: float | None,
        n: int,
        basis: str,
        prior: dict[str, Any],
        input_report: dict[str, Any],
        engine_version: str,
    ) -> None:
        """Append a parameter fit. A refit is a new row; earlier ones stay."""
        self._insert(
            "parameter_fits",
            _FIT,
            (
                name,
                scope,
                value,
                low80,
                high80,
                n,
                basis,
                _dump(prior),
                _dump(input_report),
                engine_version,
                fmt(self._now()),
            ),
        )

    def put_claim(
        self,
        claim_id: str,
        spec: dict[str, Any],
        state: str,
        evidence: dict[str, Any],
        engine_version: str,
    ) -> int:
        """Append the next version of a claim and return its number."""
        last = self._conn.execute(
            "SELECT MAX(version) FROM claims WHERE claim_id = ?", (claim_id,)
        ).fetchone()[0]
        version = 1 if last is None else last + 1
        self._insert(
            "claims",
            _CLAIM,
            (
                claim_id,
                version,
                _dump(spec),
                state,
                _dump(evidence),
                engine_version,
                fmt(self._now()),
            ),
        )
        return version

    def put_knowledge_version(self, file: str, version: int, sha256: str) -> bool:
        """Record a file's content; True if new. A known (file, sha256) is a no-op."""
        known = self._conn.execute(
            "SELECT 1 FROM knowledge_versions WHERE file = ? AND sha256 = ?", (file, sha256)
        ).fetchone()
        if known is not None:
            return False
        self._insert("knowledge_versions", _KNOWLEDGE, (file, version, sha256, fmt(self._now())))
        return True

    def put_run(self, started_at: datetime, report: dict[str, Any]) -> AnalysisRun:
        """Record a finished analysis run; ``finished_at`` is stamped by the store clock."""
        finished_at = self._now()
        self._insert(
            "analysis_runs",
            "started_at, finished_at, report",
            (fmt(started_at), fmt(finished_at), _dump(report)),
        )
        return AnalysisRun(started_at, finished_at, report)

    def last_run(self) -> AnalysisRun | None:
        """The newest analysis run, or None before the first."""
        row = self._conn.execute(
            "SELECT started_at, finished_at, report FROM analysis_runs ORDER BY row_id DESC LIMIT 1"
        ).fetchone()
        if row is None:
            return None
        return AnalysisRun(parse(row[0]), parse(row[1]), json.loads(row[2]))
