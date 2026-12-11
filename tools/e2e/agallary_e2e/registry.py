"""Dynamic test-case registration and discovery using pkgutil.walk_packages."""

from __future__ import annotations

import functools
import importlib
import pkgutil
import time
from typing import Callable, Iterable, Sequence

from .models import CaseResult, FeatureId, RunContext, Status, TestCase, Tier

_CASES: dict[str, TestCase] = {}
_ORIGIN: dict[str, tuple[str, str]] = {}


def register_case(
    case_id: str,
    tier: Tier,
    features: Sequence[FeatureId],
    title: str,
    description: str = "",
    requires_low_end: bool = False,
    requires_arm64_for_full_raw: bool = False,
) -> Callable[[Callable[[RunContext], CaseResult]], Callable[[RunContext], CaseResult]]:
    """Decorator that registers an E2E TestCase in the global registry."""
    if not case_id or not case_id.strip():
        raise ValueError("case_id must be a non-empty string")
    if not isinstance(tier, Tier):
        raise TypeError(f"tier must be a Tier enum, got {tier!r}")
    feat_list = list(features)
    if not feat_list:
        raise ValueError(f"Case {case_id} must declare at least one FeatureId")
    for feat in feat_list:
        if not isinstance(feat, FeatureId):
            raise TypeError(f"Invalid feature {feat!r} in case {case_id}")

    def decorator(
        fn: Callable[[RunContext], CaseResult],
    ) -> Callable[[RunContext], CaseResult]:
        origin = (fn.__module__, fn.__qualname__)
        if case_id in _CASES and _ORIGIN.get(case_id) != origin:
            raise ValueError(
                f"Duplicate case_id {case_id!r}: already registered by {_ORIGIN[case_id]}, "
                f"cannot re-register from {origin}"
            )
        @functools.wraps(fn)
        def _guarded_run(ctx: RunContext) -> CaseResult:
            t0 = time.monotonic()
            try:
                return fn(ctx)
            except AssertionError as exc:
                msg = str(exc) or exc.__class__.__name__
                return CaseResult(
                    case_id=case_id,
                    tier=tier,
                    features=list(feat_list),
                    title=title,
                    status=Status.FAIL,
                    duration_s=time.monotonic() - t0,
                    summary=f"FAIL: {msg}",
                    details={"failure": msg, "errors": [msg]},
                )

        tc = TestCase(
            case_id=case_id,
            tier=tier,
            features=feat_list,
            title=title,
            description=description or (fn.__doc__ or "").strip(),
            run=_guarded_run,
            requires_low_end=requires_low_end,
            requires_arm64_for_full_raw=requires_arm64_for_full_raw,
        )
        _CASES[case_id] = tc
        _ORIGIN[case_id] = origin
        setattr(fn, "_e2e_case", tc)
        return _guarded_run

    return decorator


def clear_registry() -> None:
    """Clear all registered cases (intended for unit-test isolation)."""
    _CASES.clear()
    _ORIGIN.clear()


def get_registered_cases() -> list[TestCase]:
    """Return all currently registered cases sorted by (tier, case_id)."""
    return sorted(_CASES.values(), key=lambda c: (c.tier.value, c.case_id))


def discover_cases(package_name: str = "agallary_e2e.cases") -> list[TestCase]:
    """Import package_name and recursively import all submodules to trigger @register_case."""
    pkg = importlib.import_module(package_name)
    pkg_path = getattr(pkg, "__path__", None)
    if pkg_path is not None:
        for _, modname, _ in pkgutil.walk_packages(pkg_path, prefix=pkg.__name__ + "."):
            importlib.import_module(modname)
    return get_registered_cases()


def filter_cases(
    cases: Iterable[TestCase],
    tiers: Sequence[Tier] | None = None,
    features: Sequence[FeatureId] | None = None,
    case_ids: Sequence[str] | None = None,
) -> list[TestCase]:
    """Filter test cases by tier, feature, and/or case_id."""
    tier_set = set(tiers) if tiers else None
    feature_set = set(features) if features else None
    id_set = {cid.strip() for cid in case_ids if cid.strip()} if case_ids else None

    out: list[TestCase] = []
    for tc in cases:
        if tier_set is not None and tc.tier not in tier_set:
            continue
        if feature_set is not None and not (feature_set & set(tc.features)):
            continue
        if id_set is not None and tc.case_id not in id_set:
            continue
        out.append(tc)
    return out
