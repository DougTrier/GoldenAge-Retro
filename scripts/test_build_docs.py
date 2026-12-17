# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Unit tests for build documentation freshness, code metrics generation, and invariant indexing."""

from pathlib import Path
import re
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_build_docs  # noqa: E402
import check_manifest_surface  # noqa: E402
import check_package_surface  # noqa: E402
import generate_code_metrics  # noqa: E402
import generate_invariants_index  # noqa: E402
import run_gass_gate  # noqa: E402


def _make_minimal_fixture(tmp: Path, version="1.2.3.4", build="9", digest="a" * 64):
    (tmp / "app").mkdir(parents=True, exist_ok=True)
    (tmp / "app/build.gradle.kts").write_text(
        f'versionCode = {build}\nversionName = "{version}"\n',
        encoding="utf-8",
    )
    (tmp / "app/src/main/java/com/goldenageretro/launcher").mkdir(parents=True, exist_ok=True)
    (tmp / "app/src/main/java/com/goldenageretro/launcher/AboutCard1235.kt").write_text(
        "val v = stringResource(R.string.about1235_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)\n",
        encoding="utf-8",
    )
    apk = f"GoldenAge-Retro-{version}-build{build}.apk"
    (tmp / "README.md").write_text(
        f"**Current source: Version {version} · build {build}.**\n"
        f"**Published download: Version {version} · build {build}**\n"
        f"[apk]: https://example.invalid/{apk}\n"
        f"[checksum]: https://example.invalid/{apk}.sha256\n"
        f"{digest}\n",
        encoding="utf-8",
    )
    (tmp / "docs/releases").mkdir(parents=True, exist_ok=True)
    (tmp / "docs/BUILDING.md").write_text(
        f"**Source version: Version {version} · build {build}.**\n",
        encoding="utf-8",
    )
    (tmp / "GoldenAge Retro Features and Capabilities.md").write_text(
        f"**Current source: Version {version} · build {build}.**\n"
        f"**Published download: Version {version} · build {build}**\n",
        encoding="utf-8",
    )
    (tmp / f"docs/releases/build{build}.md").write_text(
        f"# GoldenAge Retro {version} · build {build}\n",
        encoding="utf-8",
    )
    (tmp / f"docs/releases/v{version}.md").write_text(
        f"# GoldenAge Retro {version} · build {build}\nAPK digest | `{digest}`\n",
        encoding="utf-8",
    )
    (tmp / "docs/CODE-METRICS.md").write_text(
        f"# Code Metrics\nUpdated: 2026-01-01 (Version {version} · build {build})\n",
        encoding="utf-8",
    )
    (tmp / "docs/INVARIANTS.md").write_text(
        "# Public Engineering Invariant Index\n- **Publicly indexed invariants:** 1\n",
        encoding="utf-8",
    )


class ReleaseRotationTest(unittest.TestCase):
    def test_each_host_requires_both_rotation_flags(self):
        android = check_manifest_surface.ANDROID
        app = ET.Element("application")
        for host in ("MainActivity", "CompanionActivity"):
            ET.SubElement(app, "activity", {
                android + "name": f"com.goldenageretro.launcher.{host}",
                android + "configChanges": "screenSize|keyboardHidden|orientation",
                android + "exported": "false" if host == "CompanionActivity" else "true",
            })
        self.assertEqual([], check_manifest_surface.rotation_findings(app))
        for node in list(app):
            attr = android + "configChanges"
            original = node.attrib.pop(attr)
            for flags in (None, "orientation", "screenSize", "orientation|smallestScreenSize"):
                with self.subTest(host=node.get(android + "name"), flags=flags):
                    if flags is not None:
                        node.set(attr, flags)
                    self.assertEqual(1, len(check_manifest_surface.rotation_findings(app)))
            node.set(attr, original)
            app.remove(node)
            self.assertEqual(1, len(check_manifest_surface.rotation_findings(app)))
            app.append(node)


class BuildDocsAndMetricsTest(unittest.TestCase):
    def test_check_build_docs_passes_on_repository_root(self):
        root = Path(__file__).resolve().parents[1]
        self.assertEqual([], check_build_docs.check(root))

    def test_code_metrics_collects_consistent_public_counts(self):
        root = Path(__file__).resolve().parents[1]
        metrics = generate_code_metrics.collect_metrics(root)
        self.assertGreater(metrics["prod_lines"], 100_000)
        self.assertGreater(metrics["test_lines"], metrics["prod_lines"])
        self.assertGreater(metrics["permissions_count"], 0)
        self.assertGreater(metrics["public_invariants"], 500)
        self.assertEqual(metrics["jvm_tests"] + metrics["android_tests"], metrics["public_tests"])
        self.assertGreater(metrics["total_mods"], 0)
        self.assertEqual(metrics["android_prod_mods"], 6)  # :core:vinyl is the sixth
        self.assertEqual(metrics["migrations_count"], metrics["db_version"] - 1)
        self.assertEqual(metrics["media_kinds"], 9)
        self.assertGreater(metrics["emu_qualified"], 0)
        self.assertEqual([], generate_code_metrics.check_freshness(root))

    def test_invariants_index_excludes_personal_paths_and_links_files(self):
        root = Path(__file__).resolve().parents[1]
        records = generate_invariants_index.collect_invariants(root)
        self.assertGreater(len(records), 500)
        rendered = generate_invariants_index.render_markdown(records)
        self.assertIn("Publicly indexed invariants:", rendered)
        self.assertIsNone(re.search(r"[A-Za-z]:\\", rendered))
        self.assertNotIn("/Users/", rendered)
        self.assertNotIn("/home/", rendered)
        self.assertIsNone(re.search(r"(?i)\bDoug\b", rendered))
        self.assertNotIn("Licensed under the Apache License", rendered)
        self.assertIn("](../", rendered)
        # Verify zero unbalanced parentheses in table summaries.
        for ln in rendered.splitlines():
            if not ln.startswith("| `INV-"):
                continue
            cols = re.split(r"(?<!\\)\|", ln)
            summary = cols[2].strip()
            self.assertEqual(summary.count("("), summary.count(")"), f"Unbalanced parens: {ln}")
        # Spot-check previously misattributed/license-header/multi-clause docstring entries.
        self.assertNotIn("at most [limit] friends", records[322]["summary"])
        self.assertNotIn("Apache License", records[863]["summary"])
        self.assertTrue(records[863]["summary"], "INV-863 should extract its Python docstring summary")
        self.assertIn("suppression", records[864]["summary"].lower())
        self.assertIn("runblocking", records[870]["summary"].lower())
        self.assertIn("pair or triple", records[871]["summary"].lower())
        # Verify named Hop (INV-HOP-*), gate-blind (INV-GB-*), exploratory (INV-EX-*), and forensic (INV-FA-*) invariants are indexed.
        self.assertIn("INV-HOP-NET-001", records)
        self.assertIn("INV-HOP-A11Y-001", records)
        self.assertIn("INV-GB-01", records)
        self.assertIn("INV-GB-20", records)
        self.assertIn("INV-EX-01", records)
        self.assertIn("INV-EX-12", records)
        self.assertIn("INV-FA-01", records)
        self.assertIn("INV-FA-23", records)
        self.assertIn("INV-5D-01", records)
        self.assertIn("INV-5D-12", records)
        self.assertIn("| `INV-HOP-NET-001` |", rendered)
        self.assertIn("| `INV-GB-01` |", rendered)
        self.assertIn("| `INV-EX-01` |", rendered)
        self.assertIn("| `INV-FA-01` |", rendered)
        self.assertIn("| `INV-5D-01` |", rendered)
        self.assertEqual([], generate_invariants_index.check_freshness(root))

    def test_package_surface_cross_host_mode_validates_contract(self):
        root = Path(__file__).resolve().parents[1]
        apk = root / "app/build/outputs/apk/release/app-release-unsigned.apk"
        if apk.is_file():
            self.assertEqual(0, check_package_surface.main(["--cross-host-native"]))
        else:
            # Without a prebuilt release APK (e.g. CI pre-build unit-test step), verify argparse accepts
            # --cross-host-native and returns exit code 3 (BLOCKED), never 2 (bad CLI flag).
            self.assertEqual(3, check_package_surface.main(["--cross-host-native"]))

    def test_check_build_docs_catches_version_and_digest_mismatch(self):
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            _make_minimal_fixture(tmp)
            self.assertEqual([], check_build_docs.check(tmp))

            # Tamper published APK digest in release notes.
            rel = tmp / "docs/releases/v1.2.3.4.md"
            rel.write_text("# GoldenAge Retro 1.2.3.4 · build 9\nAPK digest | `" + "b" * 64 + "`\n", encoding="utf-8")
            errs = check_build_docs.check(tmp)
            self.assertTrue(any("digests disagree" in e for e in errs), errs)

            # Tamper CODE-METRICS.md version claim.
            (tmp / "docs/CODE-METRICS.md").write_text("# Code Metrics\nVersion 0.0.0.0 · build 1\n", encoding="utf-8")
            errs = check_build_docs.check(tmp)
            self.assertTrue(any("CODE-METRICS.md" in e for e in errs), errs)

            # Tamper INVARIANTS.md header.
            (tmp / "docs/INVARIANTS.md").write_text("# Empty\n", encoding="utf-8")
            errs = check_build_docs.check(tmp)
            self.assertTrue(any("INVARIANTS.md" in e for e in errs), errs)

    def test_check_build_docs_catches_notice_drift_and_broken_manual_route(self):
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            _make_minimal_fixture(tmp)
            (tmp / "NOTICE").write_text("Root notice\n", encoding="utf-8")
            lic = tmp / "app/src/main/assets/licenses"
            lic.mkdir(parents=True, exist_ok=True)
            (lic / "NOTICE.txt").write_text("Stale notice\n", encoding="utf-8")
            (lic / "HISTORICAL-DATA-NOTICES.txt").write_text("Historical\n", encoding="utf-8")
            (tmp / "app/src/main/assets/platform-buttons").mkdir(parents=True, exist_ok=True)
            (tmp / "app/src/main/java/com/goldenageretro/launcher/ManualFeatureTopics.kt").write_text(
                "object ManualFeatureTopics {}\n", encoding="utf-8"
            )
            res = tmp / "app/src/main/res/values"
            res.mkdir(parents=True, exist_ok=True)
            (res / "resources-manual617.xml").write_text(
                "<resources><string name='x'>Settings, Discover &amp; Time Machine</string></resources>\n",
                encoding="utf-8",
            )
            errs = check_build_docs.check(tmp)
            self.assertTrue(any("NOTICE.txt has drifted" in e for e in errs), errs)
            self.assertTrue(any("MIT-RetroArch-Autoconfig.txt" in e for e in errs), errs)
            self.assertTrue(any("ZLIB-SDL-GameControllerDB.txt" in e for e in errs), errs)
            self.assertTrue(any("platform-buttons/LICENSING.md" in e for e in errs), errs)
            self.assertTrue(any("manual.historical_data" in e for e in errs), errs)
            self.assertTrue(any("nonexistent route" in e for e in errs), errs)

    def test_run_gass_gate_classifies_failures_and_never_rubber_stamps(self):
        from unittest import mock

        failing = [
            run_gass_gate.GateResult(
                gate_id="GASS-SEC-SECRETS", gass_tier="P0", reproducibility="B: deterministic gate",
                summary="Synthetic secret leak", status="FAIL", exit_code=1, duration_sec=0.1,
                excerpt="FAIL synthetic secret",
            ),
            run_gass_gate.GateResult(
                gate_id="GASS-FUNC-ARCHIVE", gass_tier="P1", reproducibility="B: deterministic gate",
                summary="Synthetic archive failure", status="FAIL", exit_code=1, duration_sec=0.1,
                excerpt="FAIL synthetic archive",
            ),
            run_gass_gate.GateResult(
                gate_id="GASS-REL-DOCS", gass_tier="P2", reproducibility="B: deterministic gate",
                summary="Docs OK", status="PASS", exit_code=0, duration_sec=0.1, excerpt="PASS",
            ),
        ]
        with tempfile.TemporaryDirectory() as td:
            out_json = Path(td) / "gass.json"
            with mock.patch.object(run_gass_gate, "run_gates", return_value=failing):
                rc = run_gass_gate.main(["--json", str(out_json)])
            self.assertEqual(1, rc)
            import json
            data = json.loads(out_json.read_text(encoding="utf-8"))
            self.assertEqual("FAIL", data["verdict"])
            self.assertEqual(1, data["tier_failures"]["P0"])
            self.assertEqual(1, data["tier_failures"]["P1"])
            self.assertEqual(0, data["tier_failures"]["P2"])


if __name__ == "__main__":
    unittest.main()
