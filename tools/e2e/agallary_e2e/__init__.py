"""Opaque-box E2E testing framework for Agallary."""

from .adb_driver import AdbDriver, AdbError, UiNode
from .config import AvdProfile, E2EConfig, UiSelectors
from .fixtures import FixtureManager, validate_raw_magic, validate_raw_manifest
from .image_probe import ImageProbe
from .models import CaseResult, FeatureId, RunContext, Status, TestCase, Tier
from .registry import (
    clear_registry,
    discover_cases,
    filter_cases,
    get_registered_cases,
    register_case,
)

__all__ = [
    "AdbDriver",
    "AdbError",
    "AvdProfile",
    "CaseResult",
    "E2EConfig",
    "FeatureId",
    "FixtureManager",
    "ImageProbe",
    "RunContext",
    "Status",
    "TestCase",
    "Tier",
    "UiNode",
    "UiSelectors",
    "clear_registry",
    "discover_cases",
    "filter_cases",
    "get_registered_cases",
    "register_case",
    "validate_raw_magic",
    "validate_raw_manifest",
]
