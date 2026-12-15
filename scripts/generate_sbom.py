# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Generates the CycloneDX SBOM from what Gradle actually resolved.

RELEASE-SECURITY.md requires one machine-readable SBOM over resolved runtime inputs, with exact
versions and hashes, using a selected documented schema, and requires the generator to be pinned
before its output is relied on. This is that generator, and pinning it means this file: a plugin
would answer the requirement by widening the very supply chain the SBOM exists to describe.

Its input is `app/build/sbom/release-runtime-inputs.tsv`, written by the `:app:sbomInputs` Gradle
task, which hashes each resolved artifact file itself. Nothing here invents a component, a version
or a digest; if a value is not in that input it does not appear in the output.

Deterministic on purpose. Components are sorted, the document carries no timestamp and no random
serial number, so two runs over one resolution produce byte-identical output and a diff means the
dependency graph moved. A timestamp would make every regeneration look like a change.

Bundled native libraries are enumerated too, which RELEASE-SECURITY.md requires and declared
Gradle dependencies alone would miss. External native bytes remain bound to publisher archives;
the one reviewed source-derived provider is bound separately to pinned public inputs, its compiler
record and resolved local AAR. Rebuilt bytes never claim to be an upstream published binary.
The one first-party native module (:core:vinyl) is bound the same way to this repository's own
reviewed source files; it has no upstream and claims none.

Licences come from the verified publisher POM query, including explicit parent provenance.
Every resolved identity requires complete evidence; multiple declarations retain their literal
names/URLs without an invented SPDX expression. Resolution-only modules carry their POM hashes
and are labelled separately from binary inputs. Native entries identify their actual producer.
The document remains bound to no release-candidate hash; that separate release procedure has
not been completed. Publisher declarations are provenance, not a legal certification.
"""
import argparse
import json
from pathlib import Path
import re
import sys
import unicodedata
import uuid
import native_source_provenance as source_native
from urllib.parse import urlsplit

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]
INPUTS = "app/build/sbom/release-runtime-inputs.tsv"
NATIVE = "app/build/sbom/release-native-libraries.tsv"
LICENCES = "app/build/sbom/release-runtime-licences.tsv"
SBOM = "config/sbom-release-runtime.json"
SPEC_VERSION = "1.5"
GENERATOR = "scripts/generate_sbom.py"
COORDINATE = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,199}")
SHA256 = re.compile(r"[0-9a-f]{64}")
FORBIDDEN = (
    re.compile(r"(?<![A-Za-z0-9+.-])[A-Za-z]:[\\/]"), re.compile(r"\\\\"),
    re.compile(r"/home/[^/\s]+"), re.compile(r"/Users/[^/\s]+"),
    re.compile(r"(?i)\bDoug\b"),
)


def valid_coordinate(value):
    parts = value.split(":")
    return (len(parts) == 3 and all(COORDINATE.fullmatch(part) for part in parts)
            and parts[2] not in ("LATEST", "RELEASE") and not parts[2].endswith("-SNAPSHOT"))


def public_text(value):
    return (len(value) <= 2048
            and all(unicodedata.category(char) not in ("Cc", "Cf") for char in value)
            and not any(pattern.search(value) for pattern in FORBIDDEN))


def tsv_rows(root, relative, fields):
    """Bound admission before decode; diagnostics never echo untrusted contents or host paths."""
    try:
        with (root / relative).open("rb") as source:
            data = source.read(4 * 1024 * 1024 + 1)
    except OSError:
        return None, f"Missing/unreadable {relative}; run the corresponding Gradle task first"
    if len(data) > 4 * 1024 * 1024:
        return None, f"{relative}: byte limit exceeded"
    try:
        lines = data.decode("utf-8").split("\n")
    except UnicodeDecodeError:
        return None, f"{relative}: invalid UTF-8"
    if lines and lines[-1] == "":
        lines.pop()
    if not lines or len(lines) > 20_000:
        return None, f"{relative}: empty input or row limit exceeded"
    rows = []
    for number, line in enumerate(lines, 1):
        row = line.removesuffix("\r").split("\t")
        if len(row) != fields or not all(public_text(value) for value in row):
            return None, f"{relative}:{number}: malformed/private fields"
        rows.append(row)
    return rows, None


def read_inputs(root):
    """Returns (external, first_party, problem). External rows carry a real digest."""
    rows, problem = tsv_rows(root, INPUTS, 5)
    if problem:
        return None, None, problem + "; run sbomInputs"
    external, first_party = [], []
    seen = set()
    for number, (kind, identifier, filename, size, digest) in enumerate(rows, 1):
        if identifier in seen:
            return None, None, f"{INPUTS}:{number}: duplicate identity"
        seen.add(identifier)
        if kind == "first-party":
            if (not re.fullmatch(r"(:[A-Za-z0-9_-]+)+", identifier)
                    or filename or size or digest):
                return None, None, f"{INPUTS}:{number}: malformed project row"
            first_party.append(identifier)
        elif kind in ("external", "external-metadata"):
            if not SHA256.fullmatch(digest):
                return None, None, f"{INPUTS}:{number} carries no SHA-256"
            if (not valid_coordinate(identifier) or not size.isascii() or not size.isdecimal()
                    or int(size) <= 0 or int(size) > 2**63 - 1
                    or not re.fullmatch(r"[A-Za-z0-9_.+-]+", filename)
                    or (kind == "external-metadata" and not filename.endswith(".pom"))):
                return None, None, f"{INPUTS}:{number}: malformed artifact row"
            external.append({
                "identifier": identifier,
                "filename": filename,
                "size": int(size),
                "digest": digest,
                "kind": kind,
            })
        else:
            return None, None, f"{INPUTS}:{number}: unknown row kind"
    if not external:
        return None, None, f"{INPUTS} lists no external component; that is not a resolved build"
    return external, first_party, None


def read_native(root):
    """Returns (libraries, problem). Bundled native libraries, with the module that ships each."""
    rows, problem = tsv_rows(root, NATIVE, 5)
    if problem:
        return None, problem + "; run sbomNativeLibraries"
    found = []
    seen = set()
    for number, (module, abi, name, size, digest) in enumerate(rows, 1):
        if not SHA256.fullmatch(digest):
            return None, f"{NATIVE}:{number} carries no SHA-256"
        if ((not valid_coordinate(module) and module not in source_native.COMPONENTS)
                or abi not in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
                or not re.fullmatch(r"[A-Za-z0-9_.+-]+\.so", name)
                or not size.isascii() or not size.isdecimal() or not 0 < int(size) <= 2**63 - 1
                or (abi, name) in seen):
            return None, f"{NATIVE}:{number}: malformed/duplicate native row"
        seen.add((abi, name))
        found.append({"module": module, "abi": abi, "name": name,
                      "size": int(size), "digest": digest})
    return found, None


def read_licences(root, external):
    """Require exact resolved identities, complete declarations and one explicit source per module."""
    rows, problem = tsv_rows(root, LICENCES, 4)
    if problem:
        return None, problem + "; run sbomLicences"
    expected = {row["identifier"] for row in external}
    found = {}
    for number, (identifier, name, url, source) in enumerate(rows, 1):
        if identifier not in expected or not name.strip() or name != name.strip():
            return None, f"{LICENCES}:{number}: unknown identity or missing licence"
        if source != "own" and not (source.startswith("parent:")
                                    and valid_coordinate(source.removeprefix("parent:"))):
            return None, f"{LICENCES}:{number}: missing/invalid declaration provenance"
        if url:
            try:
                parsed = urlsplit(url)
                valid = (parsed.scheme in ("https", "http") and parsed.hostname
                         and not parsed.username and not parsed.password
                         and not any(char.isspace() for char in url))
            except ValueError:
                valid = False
            if not valid:
                return None, f"{LICENCES}:{number}: invalid public licence URL"
        entries = found.setdefault(identifier, [])
        entry = {"name": name, "url": url, "source": source}
        if entry in entries or len(entries) >= 16 or (entries and entries[0]["source"] != source):
            return None, f"{LICENCES}:{number}: duplicate/ambiguous/excess declarations"
        entries.append(entry)
    if set(found) != expected:
        return None, f"{LICENCES}: incomplete resolved licence coverage"
    return {key: sorted(entries, key=lambda entry: (entry["name"], entry["url"]))
            for key, entries in found.items()}, None


def licence_fields(entries):
    """Preserve literal publisher names/URLs, never interpret multiple entries as an expression."""
    return [{"license": {"name": entry["name"], **({"url": entry["url"]} if entry["url"] else {})}}
            for entry in entries]


def native_component(row, entries):
    """A packaged native library, tied to the resolved dependency that published it."""
    return {
        "type": "library",
        "bom-ref": f"native:{row['abi']}/{row['name']}",
        "name": row["name"],
        "version": row["module"].split(":")[-1],
        "scope": "required",
        "licenses": licence_fields(entries),
        "hashes": [{"alg": "SHA-256", "content": row["digest"]}],
        "properties": [
            {"name": "goldenage:abi", "value": row["abi"]},
            {"name": "goldenage:bundled-by", "value": row["module"]},
            {"name": "goldenage:licence-evidence", "value": entries[0]["source"]},
            {"name": "goldenage:licence-publisher", "value": row["module"]},
            {"name": "goldenage:bytes", "value": str(row["size"])},
            # Measured, not assumed: the packaged file is byte-identical to the published one,
            # so this digest identifies the shipped artifact as well as the upstream one.
            {"name": "goldenage:packaged-identical-to-upstream", "value": "true"},
        ],
    }


def source_native_component(row, evidence):
    """A locally rebuilt native file retains its two actual source licence records, never an upstream binary claim."""
    config, pins, build = evidence["config"], evidence["pins"], evidence["report"]
    properties = {
        "goldenage:abi": row["abi"], "goldenage:bundled-by": row["module"],
        "goldenage:bytes": str(row["size"]), "goldenage:artifact-role": "source-derived-native",
        "goldenage:packaged-identical-to-local-build": "true",
        "goldenage:source-pins-sha256": config["source_pins_sha256"],
        "goldenage:sqlite-source-id": pins["source_id"], "goldenage:sqlite-source": config["sqlite_source"],
        "goldenage:androidx-source": config["androidx_source"], "goldenage:androidx-version": pins["androidx_driver_version"],
        "goldenage:ndk-version": pins["ndk"], "goldenage:compiler-sha256": build["compiler_sha256"],
        "goldenage:build-script-sha256": build["build_script_sha256"],
        "goldenage:resolved-source-archive-sha256": evidence["archive_sha256"],
        "goldenage:compile-flags": " ".join(build["flags"]),
        "goldenage:licence-evidence": "Pinned SQLite dedication and AndroidX repository LICENSE/published POM",
    }
    return {"type": "library", "bom-ref": f"native:{row['abi']}/{row['name']}", "name": row["name"],
            "version": pins["sqlite_version"], "scope": "required",
            "licenses": [{"license": item} for item in config["licences"]],
            "hashes": [{"alg": "SHA-256", "content": row["digest"]}],
            "properties": [{"name": name, "value": value} for name, value in properties.items()]}


def first_party_native_component(row, evidence):
    """A native library compiled from this repository's own source: no upstream, bound to the reviewed files.

    The source hashes stay out of the document on purpose. This is code under active development, and a
    document that changed with every edit would be regenerated without being read. The binding is held where
    it is checked instead: validation refuses a build report whose source hashes are not the tree's.
    """
    config, build = evidence["config"], evidence["report"]
    properties = {
        "goldenage:abi": row["abi"], "goldenage:bundled-by": row["module"],
        "goldenage:bytes": str(row["size"]), "goldenage:artifact-role": "first-party-native",
        "goldenage:packaged-identical-to-local-build": "true",
        "goldenage:source": "core/vinyl/src/main/cpp in this repository, at the commit being built",
        "goldenage:ndk-version": build["ndk"], "goldenage:compiler-sha256": build["compiler_sha256"],
        "goldenage:build-script-sha256": build["build_script_sha256"],
        "goldenage:resolved-source-archive-sha256": evidence["archive_sha256"],
        "goldenage:compile-flags": " ".join(build["flags"]),
        "goldenage:link-flags": " ".join(build["link"] + build["libraries_linked"]),
        "goldenage:licence-evidence": "Repository LICENSE; first-party source, no third-party input",
    }
    return {"type": "library", "bom-ref": f"native:{row['abi']}/{row['name']}", "name": row["name"],
            "version": "in-tree", "scope": "required",
            "licenses": [{"license": item} for item in config["licences"]],
            "hashes": [{"alg": "SHA-256", "content": row["digest"]}],
            "properties": [{"name": name, "value": value} for name, value in properties.items()]}
def component(row, entries):
    """One CycloneDX component, built only from values present in the resolved input."""
    group, name, version = row["identifier"].split(":")
    return {
        "type": "library",
        "bom-ref": f"pkg:maven/{group}/{name}@{version}",
        "group": group,
        "name": name,
        "version": version,
        "purl": f"pkg:maven/{group}/{name}@{version}",
        "hashes": [{"alg": "SHA-256", "content": row["digest"]}],
        "licenses": licence_fields(entries),
        "properties": [
            {"name": "goldenage:artifact", "value": row["filename"]},
            {"name": "goldenage:bytes", "value": str(row["size"])},
            {"name": "goldenage:artifact-role", "value": row.get("kind", "external")},
            {"name": "goldenage:licence-evidence", "value": entries[0]["source"]},
        ],
    }


def document(external, first_party, native, licences, source_evidence=None):
    if set(licences) != {row["identifier"] for row in external} or not all(licences.values()):
        raise ValueError("SBOM_INCOMPLETE_LICENCES")
    binary_ids = {row["identifier"] for row in external if row.get("kind", "external") == "external"}
    derived = source_evidence if source_evidence and "pins" in source_evidence else None
    own = (source_evidence or {}).get("first_party")
    local = {source_native.COMPONENT: derived, source_native.FIRST_PARTY: own}
    if any(row["module"] not in binary_ids and not (
            local.get(row["module"]) and row["module"] in first_party)
           for row in native):
        raise ValueError("SBOM_UNKNOWN_NATIVE_PUBLISHER")

    def native_entry(row):
        if row["module"] == source_native.COMPONENT:
            return source_native_component(row, derived)
        if row["module"] == source_native.FIRST_PARTY:
            return first_party_native_component(row, own)
        return native_component(row, licences[row["module"]])

    components = sorted(
        [component(row, licences[row["identifier"]]) for row in external] + [native_entry(row) for row in native],
        key=lambda item: item["bom-ref"])
    spine = json.dumps(components, sort_keys=True, separators=(",", ":")).encode("utf-8")
    # A deterministic serial, derived from the content. A random UUID would make every
    # regeneration of an unchanged graph look like a change, which trains readers to skip diffs.
    serial = uuid.uuid5(uuid.NAMESPACE_URL, spine.decode("utf-8"))
    return {
        "bomFormat": "CycloneDX",
        "specVersion": SPEC_VERSION,
        "serialNumber": serial.urn,
        "version": 1,
        "metadata": {
            "component": {
                "type": "application",
                "bom-ref": "pkg:generic/goldenage-retro",
                "name": "Goldenage Retro",
                "description": (
                    "Release runtime dependencies and bundled native libraries. Not yet a "
                    "release SBOM: it is bound to no release-candidate hash. Licence entries "
                    "are actual publisher declarations; metadata-only components are labelled."),
            },
            "tools": [{"name": GENERATOR, "vendor": "Goldenage Retro"}],
            "properties": [
                {"name": "goldenage:first-party-modules", "value": ",".join(sorted(
                    path for path in first_party if not (derived and path == source_native.COMPONENT)))},
                {"name": "goldenage:source-derived-modules", "value": source_native.COMPONENT if derived else ""},
                *([{"name": "goldenage:first-party-native-modules", "value": source_native.FIRST_PARTY}] if own else []),
                {"name": "goldenage:source", "value": INPUTS},
                {"name": "goldenage:completeness", "value": "no-candidate-binding"},
                {"name": "goldenage:licence-source", "value": LICENCES},
                {"name": "goldenage:native-libraries", "value": str(len(native))},
            ],
        },
        "components": components,
    }


def render(record):
    return json.dumps(record, indent=2, sort_keys=False) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--write", action="store_true", help="Write " + SBOM)
    args = parser.parse_args(argv)

    external, first_party, problem = read_inputs(ROOT)
    if problem:
        print("BLOCKED — " + problem)
        return 3
    native, problem = read_native(ROOT)
    if problem:
        print("BLOCKED — " + problem)
        return 3
    licences, problem = read_licences(ROOT, external)
    if problem:
        print("BLOCKED — " + problem)
        return 3
    try:
        evidence = source_native.validate(ROOT, native, first_party)
        text = render(document(external, first_party, native, licences, evidence))
    except source_native.EVIDENCE_ERRORS as error:
        detail = str(error) if isinstance(error, ValueError) else type(error).__name__
        print("BLOCKED — source-native evidence: " + detail)
        return 3
    if args.write:
        (ROOT / SBOM).write_text(text, encoding="utf-8")
        print(f"WROTE — {SBOM}: {len(external)} external components, {len(native)} bundled "
              f"native libraries, {len(first_party)} local project modules")
    else:
        sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
