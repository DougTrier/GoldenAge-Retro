# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Unified deterministic gate runner classified under GoldenAge Retro Audit Severity Standard (GASS v1.0).

Runs all fast, deterministic repository verification gates in one invocation and classifies every failure
strictly under `docs/AUDIT-SEVERITY-STANDARD.md` (GASS v1.0) with Reproducibility Rule proof `[B: deterministic gate]`.

Usage:
  python scripts/run_gass_gate.py [--base main] [--include-release-surface] [--json report.json]
"""

from __future__ import annotations

import argparse
from dataclasses import asdict, dataclass
import json
from pathlib import Path
import subprocess
import sys
import time

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]


@dataclass(frozen=True)
class GateSpec:
    gate_id: str
    gass_tier: str
    reproducibility: str
    summary: str
    command: tuple[str, ...]
    requires_release_apk: bool = False


@dataclass
class GateResult:
    gate_id: str
    gass_tier: str
    reproducibility: str
    summary: str
    status: str
    exit_code: int
    duration_sec: float
    excerpt: str


def build_gate_specs(base_rev: str) -> list[GateSpec]:
    py = sys.executable
    return [
        GateSpec(
            gate_id="GASS-SEC-SECRETS",
            gass_tier="P0",
            reproducibility="B: deterministic gate",
            summary="No secrets or credentials in tracked source",
            command=(py, "-B", "scripts/check_secrets.py"),
        ),
        GateSpec(
            gate_id="GASS-SEC-SOURCE",
            gass_tier="P0",
            reproducibility="B: deterministic gate",
            summary="Source licensing, Trojan-Source, INV-112 shell ban, BBS boundary & spoken-text guard",
            command=(py, "-B", "scripts/verify_source.py", "--include-untracked"),
        ),
        GateSpec(
            gate_id="GASS-SEC-MANIFEST",
            gass_tier="P0",
            reproducibility="B: deterministic gate",
            summary="Merged release manifest permissions, exports and screen rotation on main and companion displays",
            command=(py, "-B", "scripts/check_manifest_surface.py"),
            requires_release_apk=True,
        ),
        GateSpec(
            gate_id="GASS-SEC-PACKAGE",
            gass_tier="P0",
            reproducibility="B: deterministic gate",
            summary="Release APK symbols, native libraries & bundled license notices",
            command=(py, "-B", "scripts/check_package_surface.py"),
            requires_release_apk=True,
        ),
        GateSpec(
            gate_id="GASS-FUNC-ARCHIVE",
            gass_tier="P1",
            reproducibility="B: deterministic gate",
            summary="Historical SQLite accuracy, launch floors, zero-SCAN query plans & mutation self-tests",
            command=(py, "-B", "scripts/verify_historical_archive_accuracy.py"),
        ),
        GateSpec(
            gate_id="GASS-FUNC-SBOM",
            gass_tier="P1",
            reproducibility="B: deterministic gate",
            summary="Release runtime SBOM & dependency verification-metadata integrity",
            command=(py, "-B", "scripts/check_sbom.py"),
            requires_release_apk=True,
        ),
        GateSpec(
            gate_id="GASS-FUNC-HELP",
            gass_tier="P1",
            reproducibility="B: deterministic gate",
            summary="Offline help resource schema integrity",
            command=(py, "-B", "scripts/check_help_resources.py"),
        ),
        GateSpec(
            gate_id="GASS-REL-DOCS",
            gass_tier="P2",
            reproducibility="B: deterministic gate",
            summary="Build docs, NOTICE/Manual sync, GASS standard presence & zero broken anchors",
            command=(py, "-B", "scripts/check_build_docs.py"),
        ),
        GateSpec(
            gate_id="GASS-REL-DOC-TESTS",
            gass_tier="P2",
            reproducibility="B: deterministic gate",
            summary="Deterministic gate unit tests (docs, metrics, invariants, package surface)",
            command=(py, "-B", "scripts/test_build_docs.py"),
        ),
        GateSpec(
            gate_id="GASS-PRIV-PII",
            gass_tier="P2",
            reproducibility="B: deterministic gate",
            summary="Personal information & host-path leakage scan (tracked + untracked + drive paths)",
            command=(py, "-B", "scripts/check_personal_info.py", "--tree", "--drive-paths"),
        ),
        GateSpec(
            gate_id="GASS-ENG-INVARIANTS",
            gass_tier="P2",
            reproducibility="B: deterministic gate",
            summary=f"Public invariant index freshness & ID stability vs {base_rev}",
            command=(py, "-B", "scripts/generate_invariants_index.py", "--check", "--check-stability", base_rev),
        ),
        GateSpec(
            gate_id="GASS-ENG-GUARDS",
            gass_tier="P2",
            reproducibility="B: deterministic gate",
            summary="Repo-wide production guards (0 !!, 0 UNCHECKED_CAST, 0 Pair/Triple state, <200-line fns)",
            command=(py, "-B", "scripts/check_style.py", "--base", base_rev, "--production-guards"),
        ),
        GateSpec(
            gate_id="GASS-ENG-BEHAVIOR",
            gass_tier="P1",
            reproducibility="B: deterministic gate",
            summary="Behavioral JVM and SQLite checks including rotation, player resize, screen restoration, NAS playback, Pocket Watch, CD timing, pitch and lamp clearance, tonearm base alignment, record loading and unloading clearance, cue taps, tonearm travel, needle landing and close-up Stop",
            command=(py, "-B", "scripts/check_gate_blind_behavior.py"),
        ),
    ]


def run_gates(root: Path, base_rev: str, include_release_surface: bool) -> list[GateResult]:
    apk_present = (root / "app/build/outputs/apk/release/app-release-unsigned.apk").is_file()
    results: list[GateResult] = []
    for spec in build_gate_specs(base_rev):
        if spec.requires_release_apk and not (include_release_surface or apk_present):
            results.append(
                GateResult(
                    gate_id=spec.gate_id,
                    gass_tier=spec.gass_tier,
                    reproducibility=spec.reproducibility,
                    summary=spec.summary,
                    status="SKIPPED",
                    exit_code=0,
                    duration_sec=0.0,
                    excerpt="Release APK not built; pass --include-release-surface after :app:assembleRelease.",
                )
            )
            continue
        t0 = time.monotonic()
        try:
            proc = subprocess.run(
                list(spec.command),
                cwd=root,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=300,
            )
            elapsed = round(time.monotonic() - t0, 2)
            combined = (proc.stdout + "\n" + proc.stderr).strip()
            lines = [ln for ln in combined.splitlines() if ln.strip()]
            excerpt = "\n".join(lines[:6]) if proc.returncode != 0 else (lines[-1] if lines else "OK")
            status = "PASS" if proc.returncode == 0 else "FAIL"
            rc = proc.returncode
        except (subprocess.TimeoutExpired, OSError) as exc:
            elapsed = round(time.monotonic() - t0, 2)
            excerpt = f"Gate execution error ({type(exc).__name__}): {exc}"
            status = "FAIL"
            rc = 1
        results.append(
            GateResult(
                gate_id=spec.gate_id,
                gass_tier=spec.gass_tier,
                reproducibility=spec.reproducibility,
                summary=spec.summary,
                status=status,
                exit_code=rc,
                duration_sec=elapsed,
                excerpt=excerpt,
            )
        )
    return results


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="main", help="Base git revision for style diff checks (default: main)")
    parser.add_argument(
        "--include-release-surface",
        action="store_true",
        help="Force manifest/package/SBOM built-artifact gates even if APK is missing (will fail if absent)",
    )
    parser.add_argument(
        "--require-full",
        action="store_true",
        help="Exit non-zero if any gate is SKIPPED (prevents PARTIAL_PASS from satisfying release automation)",
    )
    parser.add_argument("--json", type=Path, help="Optional JSON report output path")
    args = parser.parse_args() if argv is None else parser.parse_args(argv)

    t_start = time.monotonic()
    results = run_gates(ROOT, args.base, args.include_release_surface)
    total_sec = round(time.monotonic() - t_start, 2)

    tier_failures = {"P0": 0, "P1": 0, "P2": 0, "P3": 0, "P4": 0}
    for r in results:
        tag = f"[{r.status:7s}] [{r.gass_tier}] {r.gate_id:<20s} ({r.duration_sec:5.2f}s) — {r.summary}"
        print(tag)
        if r.status == "FAIL":
            tier_failures[r.gass_tier] = tier_failures.get(r.gass_tier, 0) + 1
            for ln in r.excerpt.splitlines():
                print(f"    ! [{r.reproducibility}] {ln}", file=sys.stderr)

    skipped_count = sum(1 for r in results if r.status == "SKIPPED")
    blocking = tier_failures["P0"] + tier_failures["P1"] + tier_failures["P2"]
    verdict = "FAIL" if (blocking > 0 or (args.require_full and skipped_count > 0)) else (
        "PARTIAL_PASS" if skipped_count > 0 else "PASS"
    )
    skip_note = f" ({skipped_count} release-surface gates skipped)" if skipped_count else ""
    print(
        f"\nGASS v1.0 Deterministic Gate {verdict}{skip_note} in {total_sec:.2f}s — "
        f"P0={tier_failures['P0']} P1={tier_failures['P1']} P2={tier_failures['P2']} "
        f"P3={tier_failures['P3']} P4={tier_failures['P4']} "
        f"(standard: docs/AUDIT-SEVERITY-STANDARD.md)"
    )

    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "standard": "GASS v1.0",
            "verdict": verdict,
            "partial": skipped_count > 0,
            "skipped_count": skipped_count,
            "duration_sec": total_sec,
            "tier_failures": tier_failures,
            "results": [asdict(r) for r in results],
        }
        args.json.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")

    return 0 if (blocking == 0 and (not args.require_full or skipped_count == 0)) else 1


if __name__ == "__main__":
    sys.exit(main())
