# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Class A check: what the shipping package actually contains, against its reviewed list.

Two properties, both about things that are invisible in source and only exist in a built package.

The first is the one IMP-17.05 names: private symbol artifacts are retained **outside** runtime
packaging. R8 writes `mapping.txt`, `seeds.txt` and `usage.txt`, and each of them deobfuscates
the shipped code. They must exist beside the build, because a crash report is unreadable without
them, and they must never be inside it, because then the obfuscation protects nobody.

The second is the bundled native libraries. They are packaged by dependencies rather than
declared by this project, so nothing in source mentions them and nothing reviewed them; the same
gap the merged manifest turned out to have. Each is listed with the symbol state it was reviewed
with. A `.debug_*` section fails outright. A retained `.symtab` is compared against the review,
so a library that starts shipping one is a finding rather than a silent change.

Each packaged library is also required to be **byte-identical to what a resolved dependency
published**. That was measured rather than assumed: the initial expectation was that the Android
plugin strips native libraries on the way in, and it does not here, which is both why
`libsqliteJni.so` still carries a `.symtab` and why this exact match is available at all. It
makes provenance exact -- a `.so` that matches nothing in the dependency graph did not come from
the dependency graph, and no source file would ever have mentioned it.

Configuration only. It reads a built artifact and a reviewed list, and decides nothing about
whether a bundled library should be there at all.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import sys
import zipfile
import generate_sbom

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]
SURFACE = "config/package-surface.json"
# R8's own outputs, plus anything that reads like a symbol map. Matched against the entry name.
SYMBOL_ARTIFACTS = re.compile(r"(?i)(^|/)(mapping|seeds|usage)\.txt$|\.map$|proguard")


def sections(data):
    """ELF section names, or None when the bytes are not an ELF object.

    Read directly rather than by shelling out: readelf is not present on every machine this runs
    on, and a check that silently skips when its tool is missing reports green about nothing.
    """
    if data[:4] != b"\x7fELF":
        return None
    sixty_four = data[4] == 2
    if sixty_four:
        offset, entry_size, count, index = (
            struct.unpack_from("<Q", data, 0x28)[0],
            struct.unpack_from("<H", data, 0x3A)[0],
            struct.unpack_from("<H", data, 0x3C)[0],
            struct.unpack_from("<H", data, 0x3E)[0])
    else:
        offset, entry_size, count, index = (
            struct.unpack_from("<I", data, 0x20)[0],
            struct.unpack_from("<H", data, 0x2E)[0],
            struct.unpack_from("<H", data, 0x30)[0],
            struct.unpack_from("<H", data, 0x32)[0])
    if not offset or not count:
        return []

    def header(position):
        base = offset + position * entry_size
        name = struct.unpack_from("<I", data, base)[0]
        where = base + (0x18 if sixty_four else 0x10)
        return name, struct.unpack_from("<Q" if sixty_four else "<I", data, where)[0]

    strings = header(index)[1]
    found = []
    for position in range(count):
        start = strings + header(position)[0]
        found.append(data[start:data.index(b"\x00", start)].decode("utf-8", "replace"))
    return found


def findings(root, cross_host_native=False):
    path = root / SURFACE
    if not path.exists():
        return "BLOCKED", [f"Missing reviewed package surface: {SURFACE}"]
    reviewed = json.loads(path.read_text(encoding="utf-8-sig"))

    package = root / reviewed["release_apk"]
    if not package.exists():
        return "BLOCKED", [
            f"Release package not built: {reviewed['release_apk']}. Run "
            "`gradlew :app:assembleRelease`; source says nothing about what gets packaged."]

    # Actual resolved producer bytes: external publisher archives or a reviewed local AAR
    # (source-derived :core:sqlite, first-party :core:vinyl).
    published, origin = {}, {}
    native = root / "app/build/sbom/release-native-libraries.tsv"
    if not native.exists():
        return "BLOCKED", [
            "Bundled native library provenance not written: app/build/sbom/"
            "release-native-libraries.tsv. Run `gradlew :app:sbomNativeLibraries`; without it "
            "this check cannot tell a packaged library from one that arrived some other way."]
    rows, problem = generate_sbom.read_native(root)
    if problem:
        return "BLOCKED", [problem]
    external, first_party, problem = generate_sbom.read_inputs(root)
    if problem:
        return "BLOCKED", [problem]
    try:
        generate_sbom.source_native.validate(
            root, rows, first_party, allow_cross_host_compiler=cross_host_native)
    except generate_sbom.source_native.EVIDENCE_ERRORS as error:
        detail = str(error) if isinstance(error, ValueError) else type(error).__name__
        return "BLOCKED", ["Source-native evidence: " + detail]
    external_ids = {row["identifier"] for row in external if row["kind"] == "external"}
    for row in rows:
        if row["module"] not in external_ids and row["module"] not in generate_sbom.source_native.COMPONENTS:
            return "BLOCKED", ["Unresolved native publisher"]
        published[(row["abi"], row["name"])] = row["digest"]
        origin[(row["abi"], row["name"])] = row["module"]

    found = []
    for relative in reviewed.get("retained_outside_package", []):
        if not (root / relative).exists():
            found.append(
                f"{relative} was not retained. Without it a release's crash reports cannot be "
                "read back, and the obfuscation costs debuggability while buying nothing.")

    with zipfile.ZipFile(package) as archive:
        names = archive.namelist()
        for name in names:
            if SYMBOL_ARTIFACTS.search(name):
                found.append(f"A private symbol artifact is packaged inside the release: {name}")

        expected = {item["name"]: item for item in reviewed.get("native_libraries", [])}
        abis = set()
        seen = set()
        for name in names:
            if not name.endswith(".so"):
                continue
            parts = name.split("/")
            if len(parts) >= 3:
                abis.add(parts[1])
            library = parts[-1]
            seen.add(library)
            entry = expected.get(library)
            if entry is None:
                found.append(f"Unreviewed native library packaged: {name}")
                continue
            packaged = archive.read(name)
            # Compare final package bytes with the independently resolved producer artifact.
            # Source-derived libraries are stripped before their AAR is resolved; that producer
            # has already passed separate source/compiler/native binding above.
            abi = parts[1] if len(parts) >= 3 else ""
            expected_digest = published.get((abi, library))
            if expected_digest is None:
                found.append(
                    f"{name} matches no native library from any resolved producer. "
                    "Every packaged .so must come from the dependency graph.")
            elif hashlib.sha256(packaged).hexdigest() != expected_digest:
                found.append(
                    f"{name} differs from the resolved bytes produced by {origin.get((abi, library))}. "
                    "The packaged library is no longer the resolved producer artifact.")

            present = sections(packaged)
            if present is None:
                found.append(f"{name} is packaged as a native library but is not an ELF object")
                continue
            debug = [item for item in present if item.startswith(".debug")]
            if debug:
                found.append(f"{name} ships debug sections {debug}; strip before packaging")
            symtab = ".symtab" in present
            if symtab != entry["symtab"]:
                found.append(
                    f"{name} {'now ships' if symtab else 'no longer ships'} a .symtab, reviewed "
                    f"as {entry['symtab']}. Update the review deliberately or strip the library.")

        for library in sorted(set(expected) - seen):
            found.append(f"Reviewed native library is no longer packaged: {library}. "
                         "Remove it from the list rather than leaving it claimed.")
        missing_abis = set(reviewed.get("expected_abis", [])) - abis
        if missing_abis:
            found.append(f"Reviewed ABIs absent from the package: {sorted(missing_abis)}")

        # ASTRA-R01: verify required license notices are packaged inside the release APK.
        licenses_dir = root / "app" / "src" / "main" / "assets" / "licenses"
        name_set = set(names)
        if not licenses_dir.is_dir():
            found.append("Required license directory is missing from source tree: app/src/main/assets/licenses")
        else:
            lic_files = [p for p in sorted(licenses_dir.iterdir()) if p.is_file()]
            if not lic_files:
                found.append("Required license directory contains no license files: app/src/main/assets/licenses")
            for lic in lic_files:
                expected_asset = f"assets/licenses/{lic.name}"
                if expected_asset not in name_set:
                    found.append(f"Required license notice is missing from the release package: {expected_asset}")
        for extra_notice in (
            "assets/time-machine/licenses.md",
            "assets/the-hop/licenses.md",
            "assets/typewriter/audio/LICENSING.md",
            "assets/platform-buttons/LICENSING.md",
        ):
            if (root / "app" / "src" / "main" / extra_notice).is_file() and extra_notice not in name_set:
                found.append(f"Required feature license notice is missing from the release package: {extra_notice}")

    return ("PASS" if not found else "FAIL"), found


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--json", action="store_true", help="Emit the schema 1 record")
    parser.add_argument(
        "--cross-host-native",
        action="store_true",
        help="Allow a different OS host's NDK clang binary for :core:sqlite and :core:vinyl while strictly verifying "
             "packaged native bytes, ELF sections, symbol tables, and source pins.",
    )
    args = parser.parse_args(argv)
    status, found = findings(ROOT, cross_host_native=args.cross_host_native)
    if args.json:
        print(json.dumps({"schema": 1, "status": status, "findings": found,
                          "limits": "Configuration only; reviews no bundled library."}, indent=2))
    else:
        print(f"{status} — built release package against {SURFACE}")
        for item in found:
            print(f"  {item}")
        print("\nLimits: configuration only. It reads a built artifact and a reviewed list, and "
              "decides nothing about whether a bundled library should be there at all.")
    return {"PASS": 0, "FAIL": 1, "BLOCKED": 3}[status]


if __name__ == "__main__":
    sys.exit(main())
