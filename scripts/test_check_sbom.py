# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Unit tests for strict vs cross-host SBOM verification in scripts/check_sbom.py."""

import copy
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_sbom  # noqa: E402
import generate_sbom  # noqa: E402
import native_source_provenance  # noqa: E402


def _sample_record(compiler_sha="a" * 64, archive_sha="b" * 64, sqlite_sha="c" * 64, sqlite_bytes="1048880"):
    components = [
        {
            "type": "library",
            "bom-ref": "native:arm64-v8a/libandroidx.graphics.path.so",
            "name": "libandroidx.graphics.path.so",
            "version": "1.0.1",
            "scope": "required",
            "hashes": [{"alg": "SHA-256", "content": "1" * 64}],
            "properties": [
                {"name": "goldenage:abi", "value": "arm64-v8a"},
                {"name": "goldenage:bundled-by", "value": "androidx.graphics:graphics-path:1.0.1"},
                {"name": "goldenage:bytes", "value": "10096"},
                {"name": "goldenage:packaged-identical-to-upstream", "value": "true"},
            ],
        },
        {
            "type": "library",
            "bom-ref": "native:arm64-v8a/libsqliteJni.so",
            "name": "libsqliteJni.so",
            "version": "3.53.4",
            "scope": "required",
            "hashes": [{"alg": "SHA-256", "content": sqlite_sha}],
            "properties": [
                {"name": "goldenage:abi", "value": "arm64-v8a"},
                {"name": "goldenage:bundled-by", "value": ":core:sqlite"},
                {"name": "goldenage:bytes", "value": sqlite_bytes},
                {"name": "goldenage:artifact-role", "value": "source-derived-native"},
                {"name": "goldenage:source-pins-sha256", "value": "2" * 64},
                {"name": "goldenage:ndk-version", "value": "30.0.16248370"},
                {"name": "goldenage:compiler-sha256", "value": compiler_sha},
                {"name": "goldenage:build-script-sha256", "value": "3" * 64},
                {"name": "goldenage:resolved-source-archive-sha256", "value": archive_sha},
                {"name": "goldenage:compile-flags", "value": "-DHAVE_USLEEP=1"},
            ],
        },
        {
            "type": "library",
            "bom-ref": "pkg:maven/example/dep@1.0.0",
            "group": "example",
            "name": "dep",
            "version": "1.0.0",
            "purl": "pkg:maven/example/dep@1.0.0",
            "hashes": [{"alg": "SHA-256", "content": "4" * 64}],
            "properties": [
                {"name": "goldenage:artifact", "value": "dep-1.0.0.jar"},
                {"name": "goldenage:bytes", "value": "1234"},
            ],
        },
    ]
    record = {"bomFormat": "CycloneDX", "specVersion": "1.5", "version": 1, "components": components}
    record["serialNumber"] = check_sbom._expected_serial(record)
    return record


class CheckSbomCrossHostTest(unittest.TestCase):
    def test_cross_host_normalization_allows_linux_compiled_sqlite_outputs(self):
        windows_doc = _sample_record(
            compiler_sha="a" * 64, archive_sha="b" * 64, sqlite_sha="c" * 64, sqlite_bytes="1048880"
        )
        linux_doc = _sample_record(
            compiler_sha="d" * 64, archive_sha="e" * 64, sqlite_sha="f" * 64, sqlite_bytes="1049000"
        )
        self.assertNotEqual(windows_doc["serialNumber"], linux_doc["serialNumber"])
        self.assertEqual(
            check_sbom._normalize_cross_host(windows_doc),
            check_sbom._normalize_cross_host(linux_doc),
        )

    def test_cross_host_normalization_still_detects_external_or_upstream_native_drift(self):
        base = _sample_record()
        tampered_ext = copy.deepcopy(base)
        tampered_ext["components"][2]["hashes"][0]["content"] = "9" * 64
        self.assertNotEqual(
            check_sbom._normalize_cross_host(base),
            check_sbom._normalize_cross_host(tampered_ext),
        )

        tampered_upstream_native = copy.deepcopy(base)
        tampered_upstream_native["components"][0]["hashes"][0]["content"] = "8" * 64
        self.assertNotEqual(
            check_sbom._normalize_cross_host(base),
            check_sbom._normalize_cross_host(tampered_upstream_native),
        )

    def test_cross_host_normalization_still_detects_sqlite_flag_or_pin_drift(self):
        base = _sample_record()
        tampered_flags = copy.deepcopy(base)
        tampered_flags["components"][1]["properties"][-1]["value"] = "-DHAVE_USLEEP=0"
        self.assertNotEqual(
            check_sbom._normalize_cross_host(base),
            check_sbom._normalize_cross_host(tampered_flags),
        )

    def test_cross_host_normalization_rejects_malformed_host_digests(self):
        bad_hash = _sample_record(compiler_sha="not-a-sha256")
        with self.assertRaises(ValueError):
            check_sbom._normalize_cross_host(bad_hash)

        bad_bytes = _sample_record(sqlite_bytes="0")
        with self.assertRaises(ValueError):
            check_sbom._normalize_cross_host(bad_bytes)

    def test_build_identity_enforces_strict_compiler_by_default_and_validates_cross_host(self):
        root = Path(__file__).resolve().parents[1]
        config, pins = native_source_provenance.source_identity(root)
        generated = {
            name: generate_sbom.source_native.hashlib.sha256(body).hexdigest()
            for name, body in native_source_provenance.native.prepared_sources(root / "core/sqlite/upstream").items()
        }
        report = {
            "status": "PASS_PINNED_FOUR_ABI_NATIVE_BUILD",
            "component": ":core:sqlite",
            "source_id": pins["source_id"],
            "source_pins_sha256": native_source_provenance.sha(root / config["source_pins"]),
            "build_script_sha256": native_source_provenance.sha(root / "scripts/sqlite_native_build.py"),
            "compiler_sha256": "f" * 64,
            "generated_sources": generated,
            "flags": list(native_source_provenance.native.FLAGS),
            "commands": [{"exit": 0}],
        }
        with tempfile.TemporaryDirectory() as tmp:
            report_path = Path(tmp) / "native-build.json"
            report_path.write_text(json.dumps(report), encoding="utf-8")
            test_config = dict(config)
            test_config["build_report"] = str(report_path)

            with self.assertRaises(ValueError):
                native_source_provenance.build_identity(root, test_config, pins, allow_cross_host_compiler=False)

            accepted = native_source_provenance.build_identity(root, test_config, pins, allow_cross_host_compiler=True)
            self.assertEqual(accepted["compiler_sha256"], "f" * 64)

            report["compiler_sha256"] = "invalid"
            report_path.write_text(json.dumps(report), encoding="utf-8")
            with self.assertRaises(ValueError):
                native_source_provenance.build_identity(root, test_config, pins, allow_cross_host_compiler=True)


if __name__ == "__main__":
    unittest.main()
