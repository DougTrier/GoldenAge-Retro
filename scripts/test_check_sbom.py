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
            "version": "3.55.0",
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

        huge_bytes = _sample_record(sqlite_bytes=str(1 << 63))
        with self.assertRaises(ValueError):
            check_sbom._normalize_cross_host(huge_bytes)

    def test_cross_host_rejects_committed_compiler_pin_tamper_and_duplicate_json_keys(self):
        doc = _sample_record(compiler_sha="a" * 64)
        with self.assertRaises(ValueError):
            check_sbom._normalize_cross_host(doc, expected_compiler_sha="b" * 64)
        # Matching expected compiler pin succeeds.
        check_sbom._normalize_cross_host(doc, expected_compiler_sha="a" * 64)
        # Duplicate keys in JSON must fail strict object_pairs_hook.
        with self.assertRaises(ValueError):
            json.loads('{"a": 1, "a": 2}', object_pairs_hook=check_sbom._strict_object_pairs)

    def test_cross_host_rejects_non_uniform_source_archive_sha_across_abis(self):
        doc = _sample_record(archive_sha="b" * 64)
        second_abi = copy.deepcopy(doc["components"][1])
        second_abi["bom-ref"] = "native:x86_64/libsqliteJni.so"
        for prop in second_abi["properties"]:
            if prop["name"] == "goldenage:resolved-source-archive-sha256":
                prop["value"] = "e" * 64
        doc["components"].append(second_abi)
        with self.assertRaises(ValueError):
            check_sbom._normalize_cross_host(doc)

    def test_verification_extension_rejects_doctype_and_modified_existing_digest(self):
        base_xml = (
            '<?xml version="1.0" encoding="UTF-8"?>\n'
            '<verification-metadata xmlns="https://schema.gradle.org/dependency-verification">\n'
            '  <configuration><verify-metadata>true</verify-metadata></configuration>\n'
            '  <components>\n'
            '    <component group="example" name="dep" version="1.0.0">\n'
            '      <artifact name="dep-1.0.0.jar"><sha256 value="' + "1" * 64 + '"/></artifact>\n'
            '    </component>\n'
            '  </components>\n'
            '</verification-metadata>\n'
        )
        with tempfile.TemporaryDirectory() as td:
            before = Path(td) / "before.xml"
            after_doctype = Path(td) / "doctype.xml"
            after_tamper = Path(td) / "tamper.xml"
            before.write_text(base_xml, encoding="utf-8")
            after_doctype.write_text("<!DOCTYPE foo>\n" + base_xml, encoding="utf-8")
            after_tamper.write_text(base_xml.replace("1" * 64, "2" * 64), encoding="utf-8")

            status, _, _ = check_sbom.verification_extension(before, after_doctype)
            self.assertEqual("BLOCKED", status)

            status, problems, _ = check_sbom.verification_extension(before, after_tamper)
            self.assertEqual("FAIL", status)
            self.assertTrue(problems)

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


def _vinyl_component(abi="arm64-v8a", compiler_sha="a" * 64, archive_sha="d" * 64, library_sha="9" * 64):
    return {
        "type": "library",
        "bom-ref": f"native:{abi}/libvinylJni.so",
        "name": "libvinylJni.so",
        "version": "in-tree",
        "scope": "required",
        "hashes": [{"alg": "SHA-256", "content": library_sha}],
        "properties": [
            {"name": "goldenage:abi", "value": abi},
            {"name": "goldenage:bundled-by", "value": ":core:vinyl"},
            {"name": "goldenage:bytes", "value": "22936"},
            {"name": "goldenage:artifact-role", "value": "first-party-native"},
            {"name": "goldenage:link-flags", "value": "-shared -laaudio"},
            {"name": "goldenage:compiler-sha256", "value": compiler_sha},
            {"name": "goldenage:build-script-sha256", "value": "6" * 64},
            {"name": "goldenage:resolved-source-archive-sha256", "value": archive_sha},
            {"name": "goldenage:compile-flags", "value": "-std=c++17 -O2"},
        ],
    }


class FirstPartyNativeTest(unittest.TestCase):
    """:core:vinyl, the second locally built native module, through the same two doors as :core:sqlite."""

    def _record(self, **vinyl):
        record = _sample_record()
        record["components"].append(_vinyl_component(**vinyl))
        record["serialNumber"] = check_sbom._expected_serial(record)
        return record

    def test_cross_host_normalization_covers_vinyl_outputs_and_nothing_else_of_it(self):
        windows = check_sbom._normalize_cross_host(self._record())
        linux = check_sbom._normalize_cross_host(
            self._record(compiler_sha="b" * 64, archive_sha="e" * 64, library_sha="8" * 64))
        self.assertEqual(windows, linux)
        drifted = self._record()
        for prop in drifted["components"][-1]["properties"]:
            if prop["name"] in ("goldenage:link-flags", "goldenage:compile-flags"):
                changed = copy.deepcopy(drifted)
                next(p for p in changed["components"][-1]["properties"] if p["name"] == prop["name"])["value"] = "7" * 64
                self.assertNotEqual(windows, check_sbom._normalize_cross_host(changed))

    def test_each_local_module_is_held_to_its_own_compiler_pin(self):
        record = self._record(compiler_sha="b" * 64)
        check_sbom._normalize_cross_host(record, expected_compiler_sha={":core:sqlite": "a" * 64, ":core:vinyl": "b" * 64})
        with self.assertRaises(ValueError):
            check_sbom._normalize_cross_host(record, expected_compiler_sha={":core:sqlite": "a" * 64, ":core:vinyl": "a" * 64})
        with self.assertRaises(ValueError):
            check_sbom._normalize_cross_host(record, expected_compiler_sha={":core:sqlite": "b" * 64, ":core:vinyl": "b" * 64})

    def test_vinyl_archive_digest_must_be_uniform_across_its_abis_but_may_differ_from_sqlite(self):
        record = self._record()
        record["components"].append(_vinyl_component(abi="x86_64"))
        check_sbom._normalize_cross_host(record)
        record["components"].append(_vinyl_component(abi="x86", archive_sha="e" * 64))
        with self.assertRaises(ValueError):
            check_sbom._normalize_cross_host(record)

    def _tree(self, tmp):
        """A minimal checkout holding the real reviewed sources, script, config and licence."""
        import shutil
        import zipfile
        real = Path(__file__).resolve().parents[1]
        root = Path(tmp)
        for relative in ("config/native-first-party-components.json", "LICENSE", "scripts/vinyl_native_build.py"):
            (root / relative).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(real / relative, root / relative)
        shutil.copytree(real / "core/vinyl/src/main/cpp", root / "core/vinyl/src/main/cpp")
        vinyl = native_source_provenance.vinyl
        config = json.loads((root / "config/native-first-party-components.json").read_text(encoding="utf-8"))
        bodies = {abi: ("library for " + abi).encode("utf-8") * 64 for abi, _ in vinyl.TARGETS}
        report = {
            "schema": 1, "status": vinyl.PASS, "component": ":core:vinyl", "ndk": vinyl.NDK_VERSION,
            "sources": vinyl.source_hashes(root / "core/vinyl"),
            "build_script_sha256": vinyl.script_hash(root / "scripts/vinyl_native_build.py"),
            "flags": list(vinyl.FLAGS), "link": list(vinyl.LINK), "libraries_linked": list(vinyl.LIBRARIES),
            "commands": [{"exit": 0}], "compiler_sha256": config["compiler_sha256"],
            "libraries": [{"abi": abi, "minimum_api": 30, "bytes": len(body),
                           "library_sha256": native_source_provenance.hashlib.sha256(body).hexdigest(),
                           "load_alignment": ["0x4000"]} for abi, body in bodies.items()],
        }
        archive = root / config["release_archive"]
        archive.parent.mkdir(parents=True)
        with zipfile.ZipFile(archive, "w") as out:
            out.writestr("classes.jar", b"")
            for abi, body in bodies.items():
                out.writestr(f"jni/{abi}/libvinylJni.so", body)
        rows = [{"module": ":core:vinyl", "abi": row["abi"], "name": "libvinylJni.so",
                 "size": row["bytes"], "digest": row["library_sha256"]} for row in report["libraries"]]
        self._write(root, config, report)
        return root, config, report, rows

    def _write(self, root, config, report):
        archive = root / config["release_archive"]
        (root / config["build_report"]).parent.mkdir(parents=True, exist_ok=True)
        (root / config["build_report"]).write_text(json.dumps(report), encoding="utf-8")
        record = root / native_source_provenance.ARTIFACTS
        record.parent.mkdir(parents=True, exist_ok=True)
        record.write_text("\t".join([":core:vinyl", archive.name, str(archive.stat().st_size),
                                     native_source_provenance.sha(archive)]) + "\n", encoding="utf-8")

    def test_vinyl_evidence_binds_sources_build_archive_and_rows(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, config, report, rows = self._tree(tmp)
            evidence = native_source_provenance.validate(root, rows, [":app", ":core:vinyl"])
            self.assertEqual(set(evidence), {"first_party"})
            self.assertEqual(evidence["first_party"]["report"]["sources"], report["sources"])
            document = generate_sbom.document(
                [{"identifier": "example:dep:1.0.0", "filename": "dep-1.0.0.jar", "size": 1, "digest": "4" * 64, "kind": "external"}],
                [":app", ":core:vinyl"], rows, {"example:dep:1.0.0": [{"name": "MIT", "url": "", "source": "own"}]}, evidence)
            native = [item for item in document["components"] if item["bom-ref"].startswith("native:")]
            self.assertEqual(4, len(native))
            self.assertTrue(all(check_sbom._is_source_derived_native(item) for item in native))
            self.assertEqual([{"license": {"name": "Apache License, Version 2.0", "url": "https://www.apache.org/licenses/LICENSE-2.0"}}],
                             native[0]["licenses"])
            properties = {entry["name"]: entry["value"] for entry in document["metadata"]["properties"]}
            self.assertEqual(":core:vinyl", properties["goldenage:first-party-native-modules"])
            self.assertEqual(":app,:core:vinyl", properties["goldenage:first-party-modules"])
            # An engine edit must not move the committed document; the tree binding is the validation above.
            self.assertNotIn(report["sources"]["vinyl_engine.cpp"], json.dumps(document))
            self.assertEqual({"in-tree"}, {item["version"] for item in native})

    def test_vinyl_evidence_refuses_each_broken_link(self):
        def expect(code, mutate, cross_host=False, first_party=(":app", ":core:vinyl")):
            with tempfile.TemporaryDirectory() as tmp:
                root, config, report, rows = self._tree(tmp)
                changed = mutate(root, config, report, rows)
                rows = rows if changed is None else changed
                with self.assertRaises(ValueError) as raised:
                    native_source_provenance.validate(root, rows, list(first_party), allow_cross_host_compiler=cross_host)
                self.assertEqual(code, str(raised.exception))

        def edited_source(root, config, report, rows):
            with (root / "core/vinyl/src/main/cpp/vinyl_engine.cpp").open("a", encoding="utf-8") as out:
                out.write("// changed after the build\n")

        def other_compiler(root, config, report, rows):
            report["compiler_sha256"] = "f" * 64
            self._write(root, config, report)

        def other_flags(root, config, report, rows):
            report["flags"] = report["flags"] + ["-g"]
            self._write(root, config, report)

        def other_archive(root, config, report, rows):
            import zipfile
            with zipfile.ZipFile(root / config["release_archive"], "a") as out:
                out.writestr("jni/arm64-v8a/libextra.so", b"x")
            self._write(root, config, report)

        def stale_record(root, config, report, rows):
            (root / native_source_provenance.ARTIFACTS).write_text(":core:vinyl\tvinyl-release.aar\t1\t" + "0" * 64 + "\n", encoding="utf-8")

        def other_payload(root, config, report, rows):
            return [dict(rows[0], digest="0" * 64), *rows[1:]]

        expect("FIRST_PARTY_NATIVE_BUILD_BINDING", edited_source)
        expect("FIRST_PARTY_NATIVE_BUILD_BINDING", other_compiler)
        expect("FIRST_PARTY_NATIVE_BUILD_BINDING", other_flags, cross_host=True)
        expect("FIRST_PARTY_NATIVE_ARCHIVE_MEMBERSHIP", other_archive)
        expect("FIRST_PARTY_NATIVE_RESOLVED_ARCHIVE", stale_record)
        expect("FIRST_PARTY_NATIVE_RESOLVED_PAYLOAD", other_payload)
        expect("SOURCE_NATIVE_ROW_MEMBERSHIP", lambda root, config, report, rows: rows[:3])
        expect("SOURCE_NATIVE_ROW_MEMBERSHIP", lambda root, config, report, rows: [])
        expect("SOURCE_NATIVE_UNRESOLVED_PROVIDER", lambda root, config, report, rows: None, first_party=(":app",))
        expect("SOURCE_NATIVE_UNRESOLVED_PROVIDER", lambda root, config, report, rows: [dict(rows[0], module=":core:other"), *rows[1:]])
        with tempfile.TemporaryDirectory() as tmp:
            root, config, report, rows = self._tree(tmp)
            other_compiler(root, config, report, rows)
            self.assertIn("first_party", native_source_provenance.validate(root, rows, [":core:vinyl"], allow_cross_host_compiler=True))


if __name__ == "__main__":
    unittest.main()
