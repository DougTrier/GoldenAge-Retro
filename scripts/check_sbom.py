# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Class A check: the committed SBOM against what the build actually resolves.

An SBOM is a claim about a supply chain, and a stale one is the most convincing kind of wrong
answer — it names real components with real hashes while describing a graph that has moved. So
this compares the committed document against a regeneration from the current resolved inputs and
refuses any difference.

It also ties two records that were produced independently. `gradle/verification-metadata.xml` is
the project's supply-chain trust list, maintained for Gradle; the SBOM's digests are computed by
`:app:sbomInputs` from the artifact files themselves. Every component in the SBOM must have its
digest present in that trust list. If one does not, the build resolved an artifact the project
never verified, and the SBOM would be the first place to say so.

Finally it refuses local paths and the owner's identity in a document meant for publication, and
requires the completeness marker to still be present, so nobody can quietly read a dependency
spine as a release SBOM.

Navigation and configuration only. It compares documents; it decides nothing about whether a
dependency is appropriate, and a component it accepts is not a component anyone reviewed.
"""
import argparse
import copy
import json
from pathlib import Path
import re
import sys
import uuid
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
import generate_sbom  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
METADATA = "gradle/verification-metadata.xml"
DIGEST = re.compile(r'sha256 value="([0-9a-fA-F]{64})"')
# Shapes that carry a machine or a person into a published document. Matched against whole
# values rather than substrings: an unanchored "g:" matches "tracing:1.2.0", which is how a
# leak check earns its reputation for crying wolf and then gets muted.
FORBIDDEN = generate_sbom.FORBIDDEN


def verification_extension(before, after):
    """Observe approved POM-only trust additions while preserving every original entry/configuration."""
    def canonical(node):
        return (node.tag, tuple(sorted(node.attrib.items())), (node.text or "").strip(),
                tuple(canonical(child) for child in node))

    def inventory(path):
        with path.open("rb") as source:
            data = source.read(8 * 1024 * 1024 + 1)
        if len(data) > 8 * 1024 * 1024 or b"<!DOCTYPE" in data or b"<!ENTITY" in data:
            raise ValueError("invalid verification XML")
        root = ET.fromstring(data.decode("utf-8"))
        pending = [(root, 1)]
        while pending:
            node, depth = pending.pop()
            if depth > 128:
                raise ValueError("verification XML depth limit")
            pending.extend((child, depth + 1) for child in node)
        namespace = "{https://schema.gradle.org/dependency-verification}"
        if root.tag != namespace + "verification-metadata":
            raise ValueError("invalid verification root")
        groups = root.findall(namespace + "components")
        if len(groups) != 1:
            raise ValueError("ambiguous verification components")
        records, attributes = {}, {}
        for component in groups[0]:
            key = tuple(component.get(field) for field in ("group", "name", "version"))
            if component.tag != namespace + "component" or key in attributes:
                raise ValueError("ambiguous verification component")
            attributes[key] = tuple(sorted(component.attrib.items()))
            for artifact in component:
                identity = key + (artifact.get("name"),)
                if artifact.tag != namespace + "artifact" or identity in records:
                    raise ValueError("ambiguous verification artifact")
                records[identity] = canonical(artifact)
        controls = (root.tag, tuple(sorted(root.attrib.items())),
                    tuple(canonical(child) for child in root if child is not groups[0]),
                    tuple(sorted(groups[0].attrib.items())))
        return controls, records, attributes

    try:
        old_controls, old, old_attributes = inventory(before)
        controls, current, attributes = inventory(after)
    except (OSError, ValueError, ET.ParseError):
        return "BLOCKED", ["Malformed/unreadable verification comparison inputs"], []
    problems = []
    if controls != old_controls:
        problems.append("Verification configuration changed")
    if any(attributes.get(key) != value for key, value in old_attributes.items()):
        problems.append("Original verification component attributes changed/removed")
    if any(current.get(key) != value for key, value in old.items()):
        problems.append("Original verified artifact/checksum changed/removed")
    added = sorted(set(current) - set(old))
    for identity in added:
        entry = current[identity]
        if (not generate_sbom.valid_coordinate(":".join(identity[:3]))
                or not re.fullmatch(r"[A-Za-z0-9_.+-]+\.pom", identity[3] or "")
                or not any(child[0].endswith("}sha256")
                           and generate_sbom.SHA256.fullmatch(dict(child[1]).get("value", ""))
                           for child in entry[3])):
            problems.append("New verification artifact is not a literal POM with SHA-256")
    return ("FAIL" if problems else "PASS"), problems, added


def values(node):
    """Every string in the document, so nothing hides in a property nobody thought to read."""
    if isinstance(node, dict):
        for key, item in node.items():
            yield str(key)
            yield from values(item)
    elif isinstance(node, list):
        for item in node:
            yield from values(item)
    else:
        yield str(node)


HOST_NATIVE_PROPERTIES = frozenset({
    "goldenage:bytes",
    "goldenage:compiler-sha256",
    "goldenage:resolved-source-archive-sha256",
})


LOCAL_NATIVE_ROLES = frozenset({
    ("source-derived-native", generate_sbom.source_native.COMPONENT),
    ("first-party-native", generate_sbom.source_native.FIRST_PARTY),
})
def _expected_serial(record):
    spine = json.dumps(record.get("components", []), sort_keys=True, separators=(",", ":")).encode("utf-8")
    return uuid.uuid5(uuid.NAMESPACE_URL, spine.decode("utf-8")).urn


def _is_source_derived_native(item):
    props = {entry.get("name"): entry.get("value") for entry in item.get("properties", [])}
    return (item.get("bom-ref", "").startswith("native:")
            and (props.get("goldenage:artifact-role"), props.get("goldenage:bundled-by")) in LOCAL_NATIVE_ROLES)


def _strict_object_pairs(pairs):
    out = {}
    for key, value in pairs:
        if key in out:
            raise ValueError(f"DUPLICATE_JSON_KEY:{key}")
        out[key] = value
    return out


def _normalize_cross_host(record, expected_compiler_sha=None):
    """Strip only host-compiled binary outputs of the locally built modules while keeping every other claim exact.

    [expected_compiler_sha] is one pin for every local module, or a mapping from module to its pin.
    """
    normalized = copy.deepcopy(record)
    normalized.pop("serialNumber", None)
    archives = {}
    for item in normalized.get("components", []):
        if not _is_source_derived_native(item):
            continue
        module = next(entry.get("value") for entry in item["properties"] if entry.get("name") == "goldenage:bundled-by")
        archive_hashes = archives.setdefault(module, set())
        pin = expected_compiler_sha.get(module) if isinstance(expected_compiler_sha, dict) else expected_compiler_sha
        hashes = item.get("hashes", [])
        if (len(hashes) != 1 or hashes[0].get("alg") != "SHA-256"
                or not generate_sbom.SHA256.fullmatch(hashes[0].get("content", ""))):
            raise ValueError("MALFORMED_SOURCE_NATIVE_HASH")
        hashes[0]["content"] = "<host-native-sha256>"
        for entry in item.get("properties", []):
            name = entry.get("name")
            value = entry.get("value", "")
            if name == "goldenage:bytes":
                if (not value.isascii() or not value.isdecimal()
                        or not (0 < int(value) <= (1 << 63) - 1)):
                    raise ValueError("MALFORMED_SOURCE_NATIVE_BYTES")
                entry["value"] = "<host-native-bytes>"
            elif name in HOST_NATIVE_PROPERTIES:
                if not generate_sbom.SHA256.fullmatch(value):
                    raise ValueError("MALFORMED_SOURCE_NATIVE_PROPERTY")
                if name == "goldenage:compiler-sha256" and pin is not None:
                    if value != pin:
                        raise ValueError("COMMITTED_COMPILER_PIN_MISMATCH")
                if name == "goldenage:resolved-source-archive-sha256":
                    archive_hashes.add(value)
                entry["value"] = "<host-native-sha256>"
    if any(len(hashes) > 1 for hashes in archives.values()):
        raise ValueError("NON_UNIFORM_SOURCE_ARCHIVE_SHA256")
    return normalized


def findings(root, cross_host_native=False):
    path = root / generate_sbom.SBOM
    if not path.exists():
        return "BLOCKED", [f"No SBOM committed at {generate_sbom.SBOM}; "
                           "run `python scripts/generate_sbom.py --write`"]
    external, first_party, problem = generate_sbom.read_inputs(root)
    if problem:
        return "BLOCKED", [problem]
    native, problem = generate_sbom.read_native(root)
    if problem:
        return "BLOCKED", [problem]
    licences, problem = generate_sbom.read_licences(root, external)
    if problem:
        return "BLOCKED", [problem]

    found = []
    committed = path.read_text(encoding="utf-8")
    try:
        evidence = generate_sbom.source_native.validate(
            root, native, first_party, allow_cross_host_compiler=cross_host_native)
        current_doc = generate_sbom.document(external, first_party, native, licences, evidence)
        current = generate_sbom.render(current_doc)
    except generate_sbom.source_native.EVIDENCE_ERRORS as error:
        detail = str(error) if isinstance(error, ValueError) else type(error).__name__
        return "BLOCKED", ["Source-native evidence: " + detail]

    try:
        record = json.loads(committed, object_pairs_hook=_strict_object_pairs)
    except (json.JSONDecodeError, ValueError) as error:
        return "BLOCKED", [f"Malformed SBOM: {error}"]

    if cross_host_native:
        expected_compiler = {}
        if evidence and "pins" in evidence:
            expected_compiler[generate_sbom.source_native.COMPONENT] = evidence["config"]["compiler_sha256"]
        if evidence and "first_party" in evidence:
            expected_compiler[generate_sbom.source_native.FIRST_PARTY] = evidence["first_party"]["config"]["compiler_sha256"]
        try:
            committed_norm = _normalize_cross_host(record, expected_compiler_sha=expected_compiler)
            current_norm = _normalize_cross_host(current_doc)
        except ValueError as error:
            return "BLOCKED", ["Source-native evidence: " + str(error)]
        if (generate_sbom.render(record) != committed
                or record.get("serialNumber") != _expected_serial(record)
                or current_doc.get("serialNumber") != _expected_serial(current_doc)
                or committed_norm != current_norm):
            found.append(
                "The committed SBOM does not match what the build resolves (excluding host-compiled "
                ":core:sqlite and :core:vinyl binary outputs). Regenerate it on the release host with "
                "`gradlew :app:sbomInputs` then `python scripts/generate_sbom.py --write`, and read "
                "the diff.")
    elif committed != current:
        found.append(
            "The committed SBOM does not match what the build resolves. Regenerate it with "
            "`gradlew :app:sbomInputs` then `python scripts/generate_sbom.py --write`, and read "
            "the diff: it is the dependency graph moving, which is the thing an SBOM exists to "
            "make visible.")

    metadata = root / METADATA
    if not metadata.exists():
        return "BLOCKED", [f"Missing {METADATA}; the SBOM cannot be tied to verified artifacts"]
    verified = {digest.lower() for digest in DIGEST.findall(metadata.read_text(encoding="utf-8"))}
    for item in record.get("components", []):
        # A bundled native library is a file inside a verified archive, not a verified artifact
        # in its own right, so its digest is not expected in the trust list. Its provenance is
        # held instead by check_package_surface.py, which requires the packaged bytes to match
        # the library the resolved dependency published.
        if item.get("bom-ref", "").startswith("native:"):
            continue
        for entry in item.get("hashes", []):
            if entry.get("content", "").lower() not in verified:
                found.append(
                    f"{item.get('purl')} carries a digest absent from {METADATA}; the build "
                    "resolved an artifact the project has not verified")

    for value in values(record):
        for pattern in FORBIDDEN:
            if pattern.search(value):
                found.append("A published document contains private identity/path data")
                break

    marker = [p for p in record.get("metadata", {}).get("properties", [])
              if p.get("name") == "goldenage:completeness"]
    if len(marker) != 1 or marker[0].get("value") != "no-candidate-binding":
        found.append(
            "The completeness marker is missing or changed. It is not decoration: this document "
            "still has no release-candidate binding; that remains required before release.")
    if not any(item.get("bom-ref", "").startswith("native:")
               for item in record.get("components", [])):
        found.append(
            "The SBOM lists no bundled native library. The release package carries them, and a "
            "document that omits what ships is worse than one that admits a gap.")

    return ("PASS" if not found else "FAIL"), found


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--json", action="store_true", help="Emit the schema 1 record")
    parser.add_argument(
        "--cross-host-native",
        action="store_true",
        help="Allow non-release host NDK compiler/AAR digests for :core:sqlite and :core:vinyl while strictly "
             "verifying all source pins, compile flags, external dependencies, licences, and trust-list hashes",
    )
    args = parser.parse_args(argv)
    status, found = findings(ROOT, cross_host_native=args.cross_host_native)
    if args.json:
        print(json.dumps({"schema": 1, "status": status, "findings": found,
                          "limits": "Compares documents; reviews no dependency."}, indent=2))
    else:
        print(f"{status} — {generate_sbom.SBOM} against resolved inputs and {METADATA}")
        for item in found:
            print(f"  {item}")
        print("\nLimits: navigation and configuration only. It decides nothing about whether a "
              "dependency is appropriate, and a component it accepts is not one anyone reviewed.")
    return {"PASS": 0, "FAIL": 1, "BLOCKED": 3}[status]


if __name__ == "__main__":
    sys.exit(main())
