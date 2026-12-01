# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Check declared source/download versions and About wiring without requiring network access.

This checks named version claims, links and digests. It is not a factual review of all prose or proof of deployment.
"""
from pathlib import Path
import re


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
    about = read("app/src/main/java/com/goldenageretro/launcher/AboutCard1235.kt")
    if "R.string.about1235_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE" not in about:
        errors.append("About must use both generated version fields")
    release = read("docs/releases/v1.33.0.0.md")
    published = re.search(r'^\*\*Published download: Version ([\d.]+) · build (\d+)\*\*', readme, re.M)
    if not published:
        return errors + ["README.md: missing explicit published download version"]
    pv, pb = published[1], published[2]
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
    return errors


if __name__ == "__main__":
    findings = check(Path(__file__).resolve().parents[1])
    for finding in findings:
        print(f"FAIL build documentation: {finding}")
    if not findings:
        print("PASS build documentation: source, About wiring and published download claims agree")
    raise SystemExit(bool(findings))
