# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Read-only provenance for the two explicitly reviewed locally built native modules.

:core:sqlite is source-derived from pinned public inputs. :core:vinyl is first-party source in this
repository; its evidence is the reviewed files themselves, the build script, flags, compiler and AAR.

Original external publishers retain their separate Gradle verification. A local rebuilt library
is accepted only through its source pins, exact generated inputs, pinned compiler and actual AAR.
No arbitrary project/file input, APK-derived provenance, private path or guessed publisher is admitted.
"""
import hashlib
import json
from pathlib import Path
import re
import zipfile
import xml.etree.ElementTree as ET

import sqlite_native_build as native
import vinyl_native_build as vinyl

CONFIG = "config/native-source-components.json"
ARTIFACTS = "app/build/sbom/source-native-artifacts.tsv"
COMPONENT = ":core:sqlite"
FIRST_PARTY_CONFIG = "config/native-first-party-components.json"
FIRST_PARTY = ":core:vinyl"
COMPONENTS = (COMPONENT, FIRST_PARTY)
FIRST_PARTY_LICENCES = [{"name": "Apache License, Version 2.0", "url": "https://www.apache.org/licenses/LICENSE-2.0"}]
SHA256 = re.compile(r"[0-9a-f]{64}")
EVIDENCE_ERRORS = (ValueError, OSError, KeyError, TypeError, zipfile.BadZipFile, ET.ParseError)


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def bounded_json(path):
    with Path(path).open("rb") as stream:
        body = stream.read(1024 * 1024 + 1)
    if len(body) > 1024 * 1024:
        raise ValueError("SOURCE_NATIVE_JSON_BOUND")
    return json.loads(body)


def source_identity(root):
    """The exact preserved source identity is also usable by the existing quality scope collector."""
    root = Path(root)
    config = bounded_json(root / CONFIG)
    if (config.get("schema") != 1 or config.get("component") != COMPONENT
            or config.get("source_pins") != "core/sqlite/source-pins.json"
            or config.get("build_report") != "core/sqlite/build/generated/sqlite-jni/native-build.json"
            or config.get("release_archive") != "core/sqlite/build/outputs/aar/sqlite-release.aar"):
        raise ValueError("SOURCE_NATIVE_UNREVIEWED_PROVIDER")
    with (root / config["source_pins"]).open("rb") as stream:
        manifest = stream.read(64 * 1024 + 1).replace(b"\r\n", b"\n")
    if len(manifest) > 64 * 1024:
        raise ValueError("SOURCE_NATIVE_MANIFEST_BOUND")
    if hashlib.sha256(manifest).hexdigest() != config["source_pins_sha256"]:
        raise ValueError("SOURCE_NATIVE_SOURCE_PIN")
    pins = native.pinned_sources(root / "core/sqlite")
    sqlite_origins = {item["origin"] for item in pins["files"] if "/upstream/sqlite/" in item["path"]}
    androidx_origin = ("https://android.googlesource.com/platform/frameworks/support/+/"
                       + pins["androidx_commit"] + "/sqlite/sqlite-bundled/")
    if sqlite_origins != {config.get("sqlite_source")} or config.get("androidx_source") != androidx_origin:
        raise ValueError("SOURCE_NATIVE_ORIGIN_EVIDENCE")
    preserved = bounded_json(root / "config/source-policy.json")["preserved"]
    if any(preserved.get(item["path"]) != item["sha256"] for item in pins["files"]):
        raise ValueError("SOURCE_NATIVE_NOTICE_PINS")
    verify_licences(root, config)
    return config, pins


def verify_licences(root, config):
    pom = ET.parse(root / "core/sqlite/upstream/androidx/sqlite-bundled-android-2.7.1.pom")
    ns = {"m": "http://maven.apache.org/POM/4.0.0"}
    declared = [{"name": x.findtext("m:name", namespaces=ns), "url": x.findtext("m:url", namespaces=ns)}
                for x in pom.findall("m:licenses/m:license", ns)]
    dedication = {"name": "SQLite public domain dedication", "url": "https://www.sqlite.org/copyright.html"}
    if config.get("licences") != [dedication, *declared] or not declared:
        raise ValueError("SOURCE_NATIVE_LICENCE_EVIDENCE")


def build_identity(root, config, pins, allow_cross_host_compiler=False):
    report = bounded_json(root / config["build_report"])
    generated = {name: hashlib.sha256(body).hexdigest()
                 for name, body in native.prepared_sources(root / "core/sqlite/upstream").items()}
    compiler_hash = report.get("compiler_sha256")
    compiler_ok = (bool(isinstance(compiler_hash, str) and SHA256.fullmatch(compiler_hash))
                   if allow_cross_host_compiler else compiler_hash == config["compiler_sha256"])
    if (report.get("status") != "PASS_PINNED_FOUR_ABI_NATIVE_BUILD"
            or report.get("component") != COMPONENT or report.get("source_id") != pins["source_id"]
            or report.get("source_pins_sha256") != sha(root / config["source_pins"])
            or report.get("build_script_sha256") != sha(root / "scripts/sqlite_native_build.py")
            or not compiler_ok
            or report.get("generated_sources") != generated or report.get("flags") != list(native.FLAGS)):
        raise ValueError("SOURCE_NATIVE_BUILD_BINDING")
    if not report.get("commands") or any(row.get("exit") != 0 for row in report["commands"]):
        raise ValueError("SOURCE_NATIVE_COMPILER_FAILURE")
    return report


def archive_record(root, component):
    """The resolved-archive record Gradle wrote for one reviewed component: one line each, no others."""
    with (Path(root) / ARTIFACTS).open("rb") as stream:
        body = stream.read(4097)
    if len(body) > 4096:
        raise ValueError("SOURCE_NATIVE_ARCHIVE_RECORD_BOUND")
    records = [line.split("\t") for line in body.decode("utf-8").splitlines() if line]
    names = [record[0] for record in records]
    if len(set(names)) != len(names) or any(len(record) != 4 or record[0] not in COMPONENTS for record in records):
        raise ValueError("SOURCE_NATIVE_RESOLVED_ARCHIVE")
    return next((record for record in records if record[0] == component), None)


def first_party_evidence(root, rows, allow_cross_host_compiler=False):
    """:core:vinyl: reviewed in-repository sources -> pinned build -> resolved AAR -> packaged rows."""
    root = Path(root)
    config = bounded_json(root / FIRST_PARTY_CONFIG)
    reviewed = {"schema": 1, "component": FIRST_PARTY, "library": vinyl.LIBRARY,
                "build_script": "scripts/vinyl_native_build.py",
                "build_report": "core/vinyl/build/generated/vinyl-jni/native-build.json",
                "release_archive": "core/vinyl/build/outputs/aar/vinyl-release.aar"}
    if any(config.get(key) != value for key, value in reviewed.items()):
        raise ValueError("FIRST_PARTY_NATIVE_UNREVIEWED_PROVIDER")
    with (root / "LICENSE").open("rb") as stream:
        licence = stream.read(64 * 1024)
    if (config.get("licences") != FIRST_PARTY_LICENCES
            or b"Apache License" not in licence or b"Version 2.0, January 2004" not in licence):
        raise ValueError("FIRST_PARTY_NATIVE_LICENCE_EVIDENCE")
    report = bounded_json(root / config["build_report"])
    compiler_hash = report.get("compiler_sha256")
    compiler_ok = (bool(isinstance(compiler_hash, str) and SHA256.fullmatch(compiler_hash))
                   if allow_cross_host_compiler else compiler_hash == config.get("compiler_sha256"))
    if (report.get("status") != vinyl.PASS or report.get("component") != FIRST_PARTY
            or report.get("ndk") != vinyl.NDK_VERSION
            or report.get("sources") != vinyl.source_hashes(root / "core/vinyl")
            or report.get("build_script_sha256") != vinyl.script_hash(root / config["build_script"])
            or not compiler_ok or report.get("flags") != list(vinyl.FLAGS)
            or report.get("link") != list(vinyl.LINK) or report.get("libraries_linked") != list(vinyl.LIBRARIES)):
        raise ValueError("FIRST_PARTY_NATIVE_BUILD_BINDING")
    if not report.get("commands") or any(row.get("exit") != 0 for row in report["commands"]):
        raise ValueError("FIRST_PARTY_NATIVE_COMPILER_FAILURE")
    archive = root / config["release_archive"]
    if archive_record(root, FIRST_PARTY) != [FIRST_PARTY, archive.name, str(archive.stat().st_size), sha(archive)]:
        raise ValueError("FIRST_PARTY_NATIVE_RESOLVED_ARCHIVE")
    abis = {abi for abi, _ in vinyl.TARGETS}
    libraries = {}
    with zipfile.ZipFile(archive) as source:
        actual = [name for name in source.namelist() if name.endswith(".so")]
        if len(actual) != len(abis) or set(actual) != {"jni/" + abi + "/" + vinyl.LIBRARY for abi in abis}:
            raise ValueError("FIRST_PARTY_NATIVE_ARCHIVE_MEMBERSHIP")
        for row in report.get("libraries", []):
            abi = row.get("abi")
            if abi not in abis or abi in libraries:
                raise ValueError("FIRST_PARTY_NATIVE_ABI_MEMBERSHIP")
            body = source.read("jni/" + abi + "/" + vinyl.LIBRARY)
            if (row.get("minimum_api") != vinyl.MINIMUM_API or len(body) != row.get("bytes")
                    or hashlib.sha256(body).hexdigest() != row.get("library_sha256")
                    or not row.get("load_alignment") or any(int(x, 16) < 16384 for x in row["load_alignment"])):
                raise ValueError("FIRST_PARTY_NATIVE_LIBRARY_BINDING")
            libraries[abi] = row
    if set(libraries) != abis:
        raise ValueError("FIRST_PARTY_NATIVE_ABI_MEMBERSHIP")
    for row in rows:
        library = libraries.get(row["abi"])
        if not library or row["digest"] != library["library_sha256"] or row["size"] != library["bytes"]:
            raise ValueError("FIRST_PARTY_NATIVE_RESOLVED_PAYLOAD")
    return {"config": config, "report": report, "archive_sha256": sha(archive)}


def archive_libraries(root, config, report):
    """A resolved archive record independently binds every packaged native byte to its producer."""
    archive = root / config["release_archive"]
    if archive_record(root, COMPONENT) != [COMPONENT, archive.name, str(archive.stat().st_size), sha(archive)]:
        raise ValueError("SOURCE_NATIVE_RESOLVED_ARCHIVE")
    expected = {"jni/" + abi + "/libsqliteJni.so" for abi, _ in native.TARGETS}
    libraries = {}
    with zipfile.ZipFile(archive) as source:
        actual = [name for name in source.namelist() if name.endswith(".so")]
        if len(actual) != len(expected) or set(actual) != expected:
            raise ValueError("SOURCE_NATIVE_ARCHIVE_MEMBERSHIP")
        for row in report["libraries"]:
            abi = row["abi"]
            body = source.read("jni/" + abi + "/libsqliteJni.so")
            if (row["minimum_api"] != 30 or len(body) != row["bytes"]
                    or hashlib.sha256(body).hexdigest() != row["library_sha256"]
                    or not row["load_alignment"] or any(int(x, 16) < 16384 for x in row["load_alignment"])
                    or abi in libraries):
                raise ValueError("SOURCE_NATIVE_LIBRARY_BINDING")
            libraries[abi] = row
    if set(libraries) != {abi for abi, _ in native.TARGETS}:
        raise ValueError("SOURCE_NATIVE_ABI_MEMBERSHIP")
    return libraries


def validate(root, rows, first_party, allow_cross_host_compiler=False):
    """Only source-derived rows require this evidence; historical/external-only fixtures stay external."""
    local = [row for row in rows if row["module"].startswith(":")]
    if any(row["module"] not in COMPONENTS for row in local):
        raise ValueError("SOURCE_NATIVE_UNRESOLVED_PROVIDER")
    for component, library in ((COMPONENT, "libsqliteJni.so"), (FIRST_PARTY, vinyl.LIBRARY)):
        mine = [row for row in local if row["module"] == component]
        if mine and component not in first_party:
            raise ValueError("SOURCE_NATIVE_UNRESOLVED_PROVIDER")
        if (component in first_party) != bool(mine) or (mine and (
                len(mine) != 4 or any(row["name"] != library for row in mine))):
            raise ValueError("SOURCE_NATIVE_ROW_MEMBERSHIP")
    evidence = None
    selected = [row for row in local if row["module"] == COMPONENT]
    if selected:
        evidence = source_derived_evidence(root, selected, allow_cross_host_compiler)
    vinyl_rows = [row for row in local if row["module"] == FIRST_PARTY]
    if vinyl_rows:
        evidence = {**(evidence or {}), "first_party": first_party_evidence(root, vinyl_rows, allow_cross_host_compiler)}
    return evidence


def source_derived_evidence(root, selected, allow_cross_host_compiler=False):
    config, pins = source_identity(root)
    report = build_identity(root, config, pins, allow_cross_host_compiler=allow_cross_host_compiler)
    libraries = archive_libraries(root, config, report)
    for row in selected:
        library = libraries.get(row["abi"])
        if not library or row["digest"] != library["library_sha256"] or row["size"] != library["bytes"]:
            raise ValueError("SOURCE_NATIVE_RESOLVED_PAYLOAD")
    return {"config": config, "pins": pins, "report": report, "archive_sha256": sha(Path(root) / config["release_archive"])}
