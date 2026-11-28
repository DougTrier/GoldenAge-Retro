# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0
"""Personal-information gate (INV-853): no owner identifier reaches Git.

Doug, November 6, 2026: "Part of this requirement is making sure none of my personal info is leaked in this project."

Checks every tracked or staged file (or, with --tree, every file under the root that Git would not ignore):
- the owner's own identifiers, read from the untracked config/personal-tokens.local.json (device serials, hostnames,
  addresses, folder names). They live only on the owner's machine, never in a tracked file, not even hashed: a short
  serial's hash is easily reversed. Without that file the gate says so and runs the generic rules only;
- any Windows user-profile path (C:\\Users\\<name>);
- any e-mail address outside config/personal-info-allow.json (dependency names, fixtures, licence contacts);
- Windows PC names (DESKTOP-/LAPTOP- followed by the generated suffix);
- metadata hidden in images (EXIF, GPS, PNG text chunks, XMP);
- with --drive-paths (the public repository; Doug, November 26, 2026: "We should probally scrub all drive paths from
  Git"), any absolute drive path such as K:/Games or G:\\Folder, outside the files config/personal-info-allow.json
  names as holding deliberate ones (fake hostile paths a test refuses; unmodified upstream source).

A finding prints the file, line and rule, never the matched value. Exit 0 clean, 1 findings, 2 setup error.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
from pathlib import Path

LOCAL_TOKENS = "config/personal-tokens.local.json"
ALLOW = "config/personal-info-allow.json"
IMAGE = (".png", ".jpg", ".jpeg", ".webp", ".gif")
BINARY = (".ttf", ".otf", ".zip", ".jar", ".mp3", ".ogg", ".wav", ".mp4", ".gz", ".so", ".db", ".jks", ".keystore",
          ".apk", ".aar", ".class", ".bin")
# Before a repository exists, --tree skips what .gitignore keeps out (the private folders, junctions and local config);
# once it exists, Git itself says what is ignored.
SKIP_PARTS = {".git", "build", ".gradle", "local-only", "test-fixtures-private", ".idea", ".kotlin", ".pytest_cache",
              "__pycache__"}
SKIP_NAMES = {"local.properties"}

# A real profile name; placeholders used in docs and test fixtures are allowed.
USER_PATH = re.compile(r"[A-Za-z]:[\\/]{1,2}Users[\\/]{1,2}(?!<|\.\.\.|Public\b|Default\b|someone\b|user(?:name)?\b|example\b)"
                       r"[^\\/\s\"'<>`)]+", re.IGNORECASE)
EMAIL = re.compile(r"(?<![\w@])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}\b")
PC_NAME = re.compile(r"\b(?:DESKTOP|LAPTOP)-[A-Z0-9]{7}\b")
# A drive letter starting a path: "K:/Games", `G:\\x`, "F:\\\\x" in a Kotlin string, file:///K:/x, **K:\\x**, a
# properties file's F\\:\\x. Not one: a letter inside a word or after %, _, $, . or - ("%d:\\n", "this@a:b"), or an
# escape such as "x:\\n" or "a:\\t".
DRIVE_PATH = re.compile(r"(?<![A-Za-z0-9%_$.\-])[A-Za-z]\\?:(?:/|\\+)(?![ntr](?:[^A-Za-z0-9]|$))(?=[^\s\"'`<>|?*\\/])")
IMAGE_MARKERS = (b"Exif\x00", b"tEXt", b"iTXt", b"zTXt", b"eXIf", b"GPSInfo", b"http://ns.adobe.com/xap/")


def files(root: Path, tree: bool, git_dir: str | None = None) -> list[str]:
    if git_dir:
        # Another repository over the same folder (the public one): exactly the files its index holds.
        env = dict(os.environ, GIT_DIR=str(Path(git_dir).resolve()), GIT_WORK_TREE=str(root))
        run = subprocess.run(["git", "ls-files", "-z", "--cached"], cwd=root, capture_output=True, check=True, env=env)
        return sorted(f for f in run.stdout.decode("utf-8").split("\0") if f)
    if tree and not (root / ".git").exists():
        out = []
        for p in root.rglob("*"):
            rel = p.relative_to(root)
            if set(rel.parts) & SKIP_PARTS or p.name in SKIP_NAMES or p.name.endswith(".local.json"):
                continue
            if p.is_file():
                out.append(rel.as_posix())
        return sorted(out)
    # Tracked and staged files; with --tree also every untracked file Git would let in.
    command = ["git", "ls-files", "-z", "--cached"] + (["--others", "--exclude-standard"] if tree else [])
    run = subprocess.run(command, cwd=root, capture_output=True, check=True)
    return sorted(f for f in run.stdout.decode("utf-8").split("\0") if f)


def load(root: Path) -> tuple[list[str], set[str], set[str], bool, set[str]]:
    allow = json.loads((root / ALLOW).read_text(encoding="utf-8"))
    emails = {e.lower() for e in allow.get("emails", [])}
    domains = {d.lower() for d in allow.get("email_domains", [])}
    drive_files = set(allow.get("drive_path_files", []))
    local = root / LOCAL_TOKENS
    if not local.is_file():
        return [], emails, domains, False, drive_files
    tokens = [t.lower() for t in json.loads(local.read_text(encoding="utf-8")).get("tokens", []) if t]
    return tokens, emails, domains, True, drive_files


def allowed_email(address: str, emails: set[str], domains: set[str]) -> bool:
    a = address.lower()
    domain = a.rsplit("@", 1)[1]
    return a in emails or any(domain == d or domain.endswith("." + d) for d in domains)


def scan(root: Path, names: list[str], tokens: list[str], emails: set[str], domains: set[str],
         drive_files: set[str] | None = None) -> list[str]:
    """[drive_files] is None when drive paths are not checked; else the files allowed to hold them."""
    found = []
    for name in names:
        path = root / name
        lower = name.lower()
        for t in tokens:
            if t in lower:
                found.append(f"{name}: owner identifier in the file's path")
        if lower.endswith(BINARY):
            continue
        try:
            data = path.read_bytes()
        except OSError as error:
            found.append(f"{name}: unreadable ({error.__class__.__name__})")
            continue
        if lower.endswith(IMAGE):
            if any(m in data for m in IMAGE_MARKERS):
                found.append(f"{name}: image metadata (EXIF, GPS, text or XMP)")
            continue
        text = data.decode("utf-8", errors="replace")
        for number, line in enumerate(text.splitlines(), 1):
            low = line.lower()
            for t in tokens:
                if t in low:
                    found.append(f"{name}:{number}: owner identifier")
            if USER_PATH.search(line):
                found.append(f"{name}:{number}: Windows user-profile path")
            if PC_NAME.search(line):
                found.append(f"{name}:{number}: Windows PC name")
            if drive_files is not None and name not in drive_files and DRIVE_PATH.search(line):
                found.append(f"{name}:{number}: drive path")
            for address in EMAIL.findall(line):
                # Kotlin's labelled receiver (this@Label.member) is code, not an address.
                if address.lower().startswith("this@"):
                    continue
                if not allowed_email(address, emails, domains):
                    found.append(f"{name}:{number}: e-mail address not on the allowlist")
    return found


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", default=".")
    parser.add_argument("--tree", action="store_true", help="every file Git would see under the root, before a first commit")
    parser.add_argument("--git-dir", help="scan the index of this repository instead (the public one over the same folder)")
    parser.add_argument("--drive-paths", action="store_true",
                        help="also refuse absolute drive paths (the public repository), outside the allowed files")
    args = parser.parse_args(argv)
    root = Path(args.root).resolve()
    try:
        tokens, emails, domains, has_local, drive_files = load(root)
        names = files(root, args.tree, args.git_dir)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"ERROR personal-info gate setup: {error.__class__.__name__}: {error}")
        return 2
    found = scan(root, names, tokens, emails, domains, drive_files if args.drive_paths else None)
    scope = f"{len(names)} files"
    if not has_local:
        print(f"NOTE {LOCAL_TOKENS} absent: owner identifiers not checked on this machine; generic rules only")
    if found:
        for line in found:
            print(f"FAIL {line}")
        print(f"FAIL personal information: {len(found)} finding(s) in {scope}")
        return 1
    print(f"PASS personal information: {scope}" + ("" if has_local else " (generic rules only)"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
