# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0
"""INV-199: the check of a built APK for the ScreenScraper developer credentials.

Reads the secrets from the git-ignored local.properties and searches every entry of the APK (dex, resources, assets)
for each one in UTF-8 and UTF-16LE. --configuration prints only fixed presence messages. --self-test proves the
search finds a synthetic planted value before its green is trusted.

Exit: 0 PASS, 1 FAIL, 2 BLOCKED (no APK or no secrets to look for).
"""
import argparse
import io
import pathlib
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
KEYS = ("screenscraper.devId", "screenscraper.devPassword", "screenscraper.devDebugPassword")
DEFAULT_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"


def properties(props: pathlib.Path) -> dict[str, str]:
    if not props.is_file():
        return {}
    found = {}
    for line in props.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            found[key.strip()] = value.strip()
    return found


def configuration(props: dict[str, str]) -> tuple[str, str]:
    sdk = "SDK path configured" if props.get("sdk.dir") else "SDK path missing"
    developer = "ScreenScraper developer pair configured" if all(props.get(key) for key in KEYS[:2]) else (
        "ScreenScraper developer pair missing or incomplete")
    return sdk, developer


def leaks(apk: zipfile.ZipFile, values: list[bytes]) -> int:
    hits = 0
    for entry in apk.infolist():
        data = apk.read(entry)
        for value in values:
            if value in data or value.decode("utf-8").encode("utf-16-le") in data or value in entry.filename.encode("utf-8"):
                hits += 1
    return hits


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("apk", nargs="?", default=str(DEFAULT_APK))
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--configuration", action="store_true", help="Report build setting presence without showing values")
    args = parser.parse_args()
    if args.self_test:
        values = [b"test-developer-id-canary", b"test-developer-password-canary"]
        planted = io.BytesIO()
        with zipfile.ZipFile(planted, "w") as fake:
            fake.writestr("classes.dex", b"\x00prefix" + values[0] + b"suffix\x00")
            fake.writestr("resources.arsc", b"\x00" + values[-1].decode("utf-8").encode("utf-16-le"))
        found = leaks(zipfile.ZipFile(planted), values)
        if found != 2:
            print("FAIL: self-test did not find the planted secrets")
            return 1
        print("PASS: self-test found both planted secrets (UTF-8 and UTF-16)")
        return 0
    try:
        props = properties(ROOT / "local.properties")
    except (OSError, UnicodeError):
        print("BLOCKED: could not read local build configuration")
        return 2
    if args.configuration:
        print("\n".join(configuration(props)))
        return 0
    values = [props[key].encode("utf-8") for key in KEYS if props.get(key)]
    if not values:
        print("BLOCKED: no ScreenScraper secrets in local.properties to look for")
        return 2
    apk_path = pathlib.Path(args.apk)
    if not apk_path.is_file():
        print("BLOCKED: APK unavailable")
        return 2
    try:
        with zipfile.ZipFile(apk_path) as apk:
            found = leaks(apk, values)
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile):
        print("BLOCKED: could not inspect APK")
        return 2
    if found:
        print(f"FAIL: found {found} readable ScreenScraper secret occurrences")
        return 1
    print(f"PASS: none of {len(values)} secrets readable in the APK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
