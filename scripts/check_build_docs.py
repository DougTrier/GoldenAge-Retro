# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Check declared source/download versions and About wiring without requiring network access.

This checks named version claims, links, digests, additional-route table coverage and version-record coverage.
It is not a factual review of all prose, verification of native test results or proof of deployment.
"""
from pathlib import Path
from collections import Counter
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import generate_code_metrics  # noqa: E402
import generate_invariants_index  # noqa: E402


def check(root: Path) -> list[str]:
    errors = []
    def read(name):
        path = root / name
        if not path.is_file():
            errors.append(f"missing {name}")
            return ""
        return path.read_text(encoding="utf-8")
    gradle = read("app/build.gradle.kts")
    version = re.search(r'versionName = "([^"]+)"', gradle)
    build = re.search(r'versionCode = (\d+)', gradle)
    if not version or not build:
        return errors + ["missing source version in app/build.gradle.kts"]
    version, build = version[1], build[1]
    readme, building = read("README.md"), read("docs/BUILDING.md")
    features = read("GoldenAge Retro Features and Capabilities.md")
    for text, claim, path in [(readme, "Current source", "README.md"), (building, "Source version", "docs/BUILDING.md"),
                              (features, "Current source", "GoldenAge Retro Features and Capabilities.md")]:
        if f"**{claim}: Version {version} · build {build}.**" not in text:
            errors.append(f"{path}: source version does not match Gradle")
    notes = read(f"docs/releases/build{build}.md")
    if not notes.startswith(f"# GoldenAge Retro {version} · build {build}"):
        errors.append("source notes heading does not match Gradle")
    metrics = read("docs/CODE-METRICS.md")
    if f"Version {version} · build {build}" not in metrics:
        errors.append("docs/CODE-METRICS.md does not match Gradle version/build (run scripts/generate_code_metrics.py --write)")
    elif (root / "config/sbom-release-runtime.json").is_file() and (root / "docs/critical/PLATFORM-TABLE.md").is_file():
        errors.extend(generate_code_metrics.check_freshness(root))
    invariants_doc = read("docs/INVARIANTS.md")
    if "Publicly indexed invariants:" not in invariants_doc:
        errors.append("docs/INVARIANTS.md missing or incomplete (run scripts/generate_invariants_index.py --write)")
    elif (root / "core/persistence/src/main").is_dir():
        errors.extend(generate_invariants_index.check_freshness(root))
    about = read("app/src/main/java/com/goldenageretro/launcher/AboutCard1235.kt")
    if "R.string.about1235_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE" not in about:
        errors.append("About must use both generated version fields")
    published = re.search(r'^\*\*Published download: Version ([\d.]+) · build (\d+)\*\*', readme, re.M)
    if not published:
        return errors + ["README.md: missing explicit published download version"]
    pv, pb = published[1], published[2]
    release = read(f"docs/releases/v{pv}.md")
    if f"**Published download: Version {pv} · build {pb}**" not in features:
        errors.append("feature guide and README published versions disagree")
    if not release.startswith(f"# GoldenAge Retro {pv} · build {pb}"):
        errors.append("published release notes and README disagree")
    name = f"GoldenAge-Retro-{pv}-build{pb}.apk"
    for label, suffix in [("apk", name), ("checksum", name + ".sha256")]:
        link = re.search(r'^\[' + label + r'\]: (\S+)$', readme, re.M)
        if not link or not link[1].endswith("/" + suffix):
            errors.append(f"README.md: {label} link does not match the published download")
    readme_hashes = re.findall(r'(?m)^([0-9a-f]{64})$', readme)
    release_hashes = re.findall(r'APK digest \| `([0-9a-f]{64})`', release)
    if len(readme_hashes) != 1 or readme_hashes != release_hashes:
        errors.append("published APK digests disagree")
    # Additional reviewed editions use literal IDs/packages. Count rows as well as packages: a multi-platform app
    # can have different public activities, and a blank line must not silently split the rendered contract table.
    additions = root / "app/src/main/java/com/goldenageretro/launcher/launch/AdditionalStandaloneEditions.kt"
    if additions.is_file():
        declared = re.findall(r'(?:view|imagine|fms|pizza|EmulatorRoute)\(\s*"[^"\n]+"\s*,\s*"([^"\n]+)"',
                              additions.read_text(encoding="utf-8"))
        contracts = read("docs/EMULATOR-HANDOFFS.md")
        header = "| Edition | Package | Selected-game interface | Prerequisite or boundary |"
        lines = contracts.splitlines()
        if lines.count(header) != 1:
            errors.append("emulator handoffs: missing unique contract table")
        else:
            rows = []
            for line in lines[lines.index(header) + 2:]:
                if not line.startswith("|"):
                    break
                match = re.match(r'^\|[^|]+\|\s*`([^`]+)`\s*\|[^|]+\|[^|]+\|$', line)
                if not match:
                    errors.append("emulator handoffs: malformed contract row")
                else:
                    rows.append(match[1])
            if not declared or Counter(declared) != Counter(rows):
                errors.append("emulator handoffs: contract table does not cover every additional route exactly once")
        version_lines = read("docs/EMULATOR-VERSIONS.md").splitlines()
        version_header = "| Edition | Package | Recorded version | Evidence scope |"
        if version_lines.count(version_header) != 1:
            errors.append("emulator versions: missing unique additional-edition table")
        else:
            recorded = set()
            for line in version_lines[version_lines.index(version_header) + 2:]:
                if not line.startswith("|"):
                    break
                match = re.match(r'^\|[^|]+\|\s*`([^`]+)`\s*\|\s*`([^`]+)`\s*\|[^|]+\|$', line)
                if not match or not match[2].strip():
                    errors.append("emulator versions: malformed or empty version record")
                else:
                    recorded.add(match[1])
            for package in sorted(set(declared) - recorded):
                errors.append(f"emulator versions: missing versioned record for {package}")

    # Deterministic doc currency & relative Markdown fragment-link gate (ASTRA-RELEASE-007 & ASTRA-RELEASE-009).
    screens_doc = root / "docs/SCREENS.md"
    if screens_doc.is_file():
        screens_text = screens_doc.read_text(encoding="utf-8")
        if f"**Applies to GoldenAge Retro {version} · build {build}.**" not in screens_text:
            errors.append(f"docs/SCREENS.md: applicability header does not match Version {version} · build {build}")
    docs_root = root / "docs"
    if docs_root.is_dir():
        anchor_cache: dict[Path, set[str]] = {}

        def _doc_anchors(md_path: Path) -> set[str]:
            if md_path not in anchor_cache:
                anchors: set[str] = set()
                text = md_path.read_text(encoding="utf-8")
                counts: dict[str, int] = {}
                for h_line in text.splitlines():
                    hm = re.match(r"^#{1,6}\s+(.+?)\s*#*$", h_line)
                    if hm:
                        slug = re.sub(r"[^\w\s-]", "", hm.group(1).strip().lower()).strip()
                        slug = re.sub(r"[\s]+", "-", slug)
                        if slug:
                            n = counts.get(slug, 0)
                            anchors.add(slug if n == 0 else f"{slug}-{n}")
                            counts[slug] = n + 1
                for aid in re.findall(r'<a\s+id="([^"]+)"', text):
                    anchors.add(aid.strip().lower())
                anchor_cache[md_path] = anchors
            return anchor_cache[md_path]

        link_re = re.compile(r"\[[^\]]+\]\(([^)#\s]+)#([^)\s]+)\)")
        for md_file in sorted(docs_root.rglob("*.md")):
            md_text = md_file.read_text(encoding="utf-8")
            for rel_target, frag in link_re.findall(md_text):
                if rel_target.startswith(("http://", "https://", "mailto:")):
                    continue
                if re.fullmatch(r"L\d+(?:-L\d+)?", frag):
                    continue
                target_path = (md_file.parent / rel_target).resolve()
                if not target_path.is_file():
                    errors.append(f"{md_file.relative_to(root)}: broken link target {rel_target}#{frag}")
                elif target_path.suffix.lower() == ".md":
                    if frag.lower() not in _doc_anchors(target_path):
                        errors.append(
                            f"{md_file.relative_to(root)}: broken anchor fragment #{frag} in {rel_target}"
                        )
    # Deterministic notice, license, and Manual route sync gate (GEM-AUDIT-011 / 012 / 020).
    root_notice = root / "NOTICE"
    asset_notice = root / "app/src/main/assets/licenses/NOTICE.txt"
    if root_notice.is_file() and asset_notice.is_file():
        norm_root = root_notice.read_text(encoding="utf-8").replace("\r\n", "\n").strip()
        norm_asset = asset_notice.read_text(encoding="utf-8").replace("\r\n", "\n").strip()
        if norm_root != norm_asset:
            errors.append("app/src/main/assets/licenses/NOTICE.txt has drifted from root NOTICE")
    licenses_dir = root / "app/src/main/assets/licenses"
    if licenses_dir.is_dir():
        for req_notice in (
            "NOTICE.txt",
            "HISTORICAL-DATA-NOTICES.txt",
            "MIT-RetroArch-Autoconfig.txt",
            "ZLIB-SDL-GameControllerDB.txt",
            "THIRD-PARTY-NOTICES.txt",
        ):
            if not (licenses_dir / req_notice).is_file():
                errors.append(f"app/src/main/assets/licenses/{req_notice}: missing required bundled license notice")
    legal_xml = root / "app/src/main/res/values/resources-legal1204.xml"
    if legal_xml.is_file() and root_notice.is_file():
        import xml.etree.ElementTree as ET
        xml_root = ET.parse(legal_xml).getroot()
        xml_strings = {}
        for elem in xml_root.findall("string"):
            raw_val = elem.text or ""
            if len(raw_val) >= 2 and raw_val.startswith('"') and raw_val.endswith('"'):
                raw_val = raw_val[1:-1]
            xml_strings[elem.attrib.get("name", "")] = (
                raw_val.replace("\\n", "\n").replace("\\'", "'").replace('\\"', '"').replace("\r\n", "\n").strip()
            )
        for xml_key, src_path in (
            ("manual1204_notice_body", root_notice),
            ("manual1204_third_party_body", licenses_dir / "THIRD-PARTY-NOTICES.txt"),
            ("manual1204_historical_data_body", licenses_dir / "HISTORICAL-DATA-NOTICES.txt"),
        ):
            if src_path.is_file():
                src_norm = src_path.read_text(encoding="utf-8").replace("\r\n", "\n").strip()
                if xml_strings.get(xml_key, "") != src_norm:
                    errors.append(f"resources-legal1204.xml ({xml_key}) has drifted from {src_path.relative_to(root)}")
    platform_buttons_dir = root / "app/src/main/assets/platform-buttons"
    if platform_buttons_dir.is_dir() and not (platform_buttons_dir / "LICENSING.md").is_file():
        errors.append("app/src/main/assets/platform-buttons/LICENSING.md: missing provenance notice for bundled sprites")
    manual_topics = root / "app/src/main/java/com/goldenageretro/launcher/ManualFeatureTopics.kt"
    if manual_topics.is_file() and (licenses_dir / "HISTORICAL-DATA-NOTICES.txt").is_file():
        if "manual.historical_data" not in manual_topics.read_text(encoding="utf-8"):
            errors.append("ManualFeatureTopics.kt: missing manual.historical_data topic for HISTORICAL-DATA-NOTICES.txt")
    manual_discover = root / "app/src/main/res/values/resources-manual617.xml"
    if manual_discover.is_file():
        md_xml = manual_discover.read_text(encoding="utf-8")
        if "Settings, Discover &amp; Time Machine" in md_xml or "Settings, Discover & Time Machine" in md_xml:
            errors.append("resources-manual617.xml: cites nonexistent route 'Settings, Discover & Time Machine'")
    gass_doc = root / "docs/AUDIT-SEVERITY-STANDARD.md"
    if (root / "scripts/run_gass_gate.py").is_file():
        if not gass_doc.is_file() or "GASS v1.0" not in gass_doc.read_text(encoding="utf-8"):
            errors.append("docs/AUDIT-SEVERITY-STANDARD.md: missing or invalid GASS v1.0 audit severity standard")
    return errors


if __name__ == "__main__":
    findings = check(Path(__file__).resolve().parents[1])
    for finding in findings:
        print(f"FAIL build documentation: {finding}")
    if not findings:
        print("PASS build documentation: source, About wiring, download, handoff table and version records agree")
    raise SystemExit(bool(findings))
