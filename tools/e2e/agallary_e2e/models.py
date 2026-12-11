"""Core data models for Agallary opaque-box E2E tests."""

from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path
from typing import TYPE_CHECKING, Any, Callable

if TYPE_CHECKING:
    from .adb_driver import AdbDriver
    from .config import E2EConfig
    from .fixtures import FixtureManager
    from .image_probe import ImageProbe


class FeatureId(str, Enum):
    F1 = "F1"
    F2 = "F2"
    F3 = "F3"
    F4 = "F4"
    F5 = "F5"
    F6 = "F6"
    F7 = "F7"
    F8 = "F8"
    F9 = "F9"
    F10 = "F10"
    F11 = "F11"
    F12 = "F12"
    F13 = "F13"
    F14 = "F14"
    F15 = "F15"


class Tier(str, Enum):
    TIER1 = "tier1"
    TIER2 = "tier2"
    TIER3 = "tier3"
    TIER4 = "tier4"

    @classmethod
    def from_token(cls, token: str) -> "Tier":
        norm = token.strip().lower()
        mapping = {
            "1": cls.TIER1,
            "tier1": cls.TIER1,
            "t1": cls.TIER1,
            "2": cls.TIER2,
            "tier2": cls.TIER2,
            "t2": cls.TIER2,
            "3": cls.TIER3,
            "tier3": cls.TIER3,
            "t3": cls.TIER3,
            "4": cls.TIER4,
            "tier4": cls.TIER4,
            "t4": cls.TIER4,
        }
        if norm not in mapping:
            raise ValueError(f"Unknown tier token: {token!r}")
        return mapping[norm]


class Status(str, Enum):
    PASS = "PASS"
    FAIL = "FAIL"
    ERROR = "ERROR"


@dataclass
class CaseResult:
    case_id: str
    tier: Tier
    features: list[FeatureId]
    title: str
    status: Status
    duration_s: float
    summary: str
    details: dict[str, Any] = field(default_factory=dict)
    artifacts: list[str] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return {
            "case_id": self.case_id,
            "tier": self.tier.value,
            "features": [f.value for f in self.features],
            "title": self.title,
            "status": self.status.value,
            "duration_s": round(self.duration_s, 3),
            "summary": self.summary,
            "details": self.details,
            "artifacts": list(self.artifacts),
        }


@dataclass
class TestCase:
    case_id: str
    tier: Tier
    features: list[FeatureId]
    title: str
    description: str
    run: Callable[["RunContext"], CaseResult]
    requires_low_end: bool = False
    requires_arm64_for_full_raw: bool = False


@dataclass
class RunContext:
    config: "E2EConfig"
    adb: "AdbDriver | None"
    probe: "ImageProbe"
    fixtures: "FixtureManager"
    run_dir: Path
    pkg: str = "com.agallary.debug"
    bench_pkg: str = "com.agallary.benchmark"
    dry_run: bool = False
    low_end: bool = False

    def artifact_path(self, name: str) -> Path:
        artifacts_dir = self.run_dir / "artifacts"
        artifacts_dir.mkdir(parents=True, exist_ok=True)
        return artifacts_dir / name
