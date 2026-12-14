# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Class A check: no credential material in anything Git tracks.

INV-115 requires SBOM, dependency and **secret** checks. The first two exist and run as a gate;
this is the third. It matters most for a repository that is not published yet: a secret committed
now is a secret in the history on the day it is published, and rewriting history after the fact
is the expensive way to learn that.

**Designed around the failure mode of secret scanners, which is crying wolf.** A scanner that
flags every line containing the word "password" gets muted within a day, and a muted scanner is
worse than none — this project has already had one guard nearly lost that way. So the patterns
here match credential *shapes*, not vocabulary: a PEM block, a recognisable key prefix, a URL
with an embedded password, or an assignment whose value actually looks like a secret rather than
a placeholder, a format string or a reference to one.

Documentation is scanned like anything else, deliberately. `SECURITY.md` and the evidence records
discuss keys and credentials constantly, which is precisely the environment where a lazy pattern
would be muted — and precisely where a real value pasted into a paragraph would hide.

**Scope: tracked files.** Git is the boundary that matters, because publication publishes the
repository. `local-only/` and `test-fixtures-private/` are ignored by Git and therefore out of
scope here by construction rather than by a rule this script has to remember.

Navigation only. A clean result is not a statement that no secret exists anywhere, only that
none of these shapes appears in tracked text. Entropy is not proof, and a credential a human
would recognise can still be invisible to a pattern.
"""
import argparse
import json
import math
from pathlib import Path
import re
import subprocess
import sys

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]

# Extensions whose contents are not text worth scanning line by line.
BINARY = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".ico", ".zip", ".jar", ".aar", ".apk",
          ".so", ".ttf", ".otf", ".pdf", ".keystore", ".jks", ".p12", ".bin", ".dex", ".ogg", ".mp4"}
# Files that must never be tracked at all, whatever they contain.
FORBIDDEN_NAMES = re.compile(
    r"(?i)\.(jks|keystore|p12|pfx|pem|key|p8|kdbx)$"
    r"|(^|/)(id_(rsa|dsa|ecdsa|ed25519)|local\.properties|google-services\.json)$"
)

CREDENTIAL_SHAPES = (
    ("private key block", re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----")),
    ("AWS access key id", re.compile(r"\b(AKIA|ASIA)[0-9A-Z]{16}\b")),
    ("Google API key", re.compile(r"\bAIza[0-9A-Za-z_-]{35}\b")),
    ("GitHub token", re.compile(r"\b(gh[pousr]_[0-9A-Za-z]{36,}|github_pat_[0-9A-Za-z_]{22,})\b")),
    ("Slack token", re.compile(r"\bxox[abprs]-[0-9A-Za-z-]{10,}\b")),
    ("JSON Web Token", re.compile(r"\beyJ[A-Za-z0-9_-]{10,}\.eyJ[A-Za-z0-9_-]{10,}\.")),
    ("URL with embedded password",
     re.compile(r"[a-zA-Z][a-zA-Z0-9+.-]*://[^/\s:@]+:[^/\s:@]{4,}@")),
)

# An assignment whose NAME suggests a credential, and whose VALUE is a literal.
#
# The first version of this matched any value, and immediately flagged eight lines of ordinary
# Kotlin -- `val token = KeyReservation.fresh()`, `val secret = ByteArray(n).also(input::get)`.
# A method call has mixed character classes and high entropy, so entropy alone cannot tell an
# expression from a key. Eight false positives on the first run is how a scanner gets muted.
#
# A committed secret is a literal: a quoted string, or an unquoted token running to the end of a
# properties or environment line. The bare form excludes brackets, quotes and separators, so call
# syntax cannot reach it -- code is not a credential -- while symbols a real key uses are kept,
# because an env value like one containing # or @ is exactly the shape worth catching.
ASSIGNMENT = re.compile(
    r"""(?ix)
    \b (?: password | passwd | secret | token | api[_-]?key | access[_-]?key
         | private[_-]?key | client[_-]?secret | auth[_-]?token | credential )
    \b \s* [:=]{1,2} \s*
    (?:
        " ( [^"\n]{12,} ) "            # a quoted literal
      | ' ( [^'\n]{12,} ) '
      | ( [^\s"'(){}\[\];,]{12,} ) \s* $   # or a bare token to end of line
    )
    """)

# Values that look like secrets to a regex and are obviously not. Kept explicit and short:
# a long allowlist is how a scanner stops scanning.
PLACEHOLDER = re.compile(
    r"""(?ix)
    ^ (?: \$ | % | \{ | < | \.\.\. | none$ | null$ | true$ | false$
        | your[_-] | my[_-] | example | placeholder | redacted | changeme | xxx+ | \*+
        | test[_-]?only | dummy | sample | fake | todo )
    | ^ [a-z_.]+ $                      # a bare identifier: a reference, not a value
    | ^ [A-Za-z0-9_.-]*(key|token|secret|password)[A-Za-z0-9_.-]* $   # names a secret, is not one
    """)


def entropy(value):
    """Shannon entropy per character. A real key is dense; a sentence and a path are not."""
    if not value:
        return 0.0
    counts = {}
    for character in value:
        counts[character] = counts.get(character, 0) + 1
    total = len(value)
    return -sum((n / total) * math.log2(n / total) for n in counts.values())


def looks_like_a_secret(value):
    """A value is a finding only if it is dense, mixed and not a recognisable placeholder."""
    if PLACEHOLDER.search(value):
        return False
    if len(value) < 12:
        return False
    classes = sum(bool(re.search(pattern, value))
                  for pattern in (r"[a-z]", r"[A-Z]", r"[0-9]", r"[^A-Za-z0-9]"))
    # Three character classes and high entropy together. Either alone matches ordinary text:
    # a sentence has letters and punctuation, and a hash-like identifier has neither case mix
    # nor symbols but plenty of entropy.
    return classes >= 3 and entropy(value) >= 3.5


def tracked(root):
    """Every file Git tracks. Git is the boundary, because publication publishes the repository."""
    result = subprocess.run(
        ["git", "-C", str(root), "ls-files", "-z"],
        capture_output=True, check=False)
    if result.returncode != 0:
        return None
    return [name for name in result.stdout.decode("utf-8", "replace").split("\0") if name]


def scan_text(name, text, seen=None):
    """The credential findings in one text, each as `name:line label`.

    With [seen], a line already scanned in another text is skipped: the history holds hundreds of versions of the
    same large documents, and each distinct line is reported once, where it first appears (October 14: three minutes
    became seconds).
    """
    found = []
    for number, line in enumerate(text.splitlines(), 1):
        if seen is not None:
            if line in seen:
                continue
            seen.add(line)
        # Bound per-window regex work while still scanning long lines so secrets cannot hide past column 4000.
        chunks = [line] if len(line) <= 4000 else [
            line[pos:pos + 4000] for pos in range(0, len(line), 3800)
        ]
        reported_shapes = set()
        reported_assignment = False
        for chunk in chunks:
            for label, pattern in CREDENTIAL_SHAPES:
                if label not in reported_shapes and pattern.search(chunk):
                    reported_shapes.add(label)
                    found.append(f"{name}:{number} {label}")
            if not reported_assignment:
                for match in ASSIGNMENT.finditer(chunk):
                    value = next((group for group in match.groups() if group), "")
                    if looks_like_a_secret(value):
                        reported_assignment = True
                        found.append(
                            f"{name}:{number} assignment to a credential-shaped literal")
                        break
    return found


def findings(root):
    names = tracked(root)
    if names is None:
        return "BLOCKED", ["Not a Git repository, or git is unavailable; "
                           "this check's scope is defined by what Git tracks"]
    found = []
    scanned = 0
    for name in names:
        if FORBIDDEN_NAMES.search(name):
            found.append(f"{name}: a key or keystore file must never be tracked")
            continue
        path = root / name
        if path.suffix.lower() in BINARY or not path.exists():
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except (UnicodeDecodeError, OSError):
            continue
        scanned += 1
        found.extend(scan_text(name, text))
    return ("PASS" if not found else "FAIL"), found, scanned


# History mode (REL-01.03, October 14): publication publishes every commit reachable from a ref, so a secret or a
# private file committed once and deleted later still ships. These are the paths that must never appear in it.
PRIVATE_PATH = re.compile(r"(?i)(^|/)(local-only|test-fixtures-private)/")
# Built apps, game images and saves: never source, and a ROM or save in the history is someone's copyrighted or
# personal material. Ambiguous extensions (.bin, .md, .cue, .iso used as text) are left to the private paths above.
PRIVATE_EXTENSIONS = re.compile(
    r"(?i)\.(apk|aab|apks|chd|cso|ciso|rvz|wbfs|wia|gcz|nsp|xci|nsz|3ds|cia|nds|gba|gbc|gb|nes|sfc|smc|n64|z64|v64"
    r"|32x|pce|vpk|srm|sav|state|mcr|ps2)$")
HISTORY_TEXT_LIMIT = 2 * 1024 * 1024
# Blobs a review found to hold no credential, by exact id (REL-01.03): a new blob never matches one.
REVIEWED = Path("config/secret-history-reviewed.json")


def reviewed_blobs(root):
    path = root / REVIEWED
    if not path.exists():
        return set()
    return {entry["blob"] for entry in json.loads(path.read_text(encoding="utf-8"))["reviewed"]}


def history_paths(objects):
    """Path findings over `(blob, path)` pairs: keys, private folders and private file types ever committed."""
    found = []
    for blob, name in objects:
        if FORBIDDEN_NAMES.search(name):
            found.append(f"{name} (blob {blob[:10]}): a key or keystore file was committed")
        elif PRIVATE_PATH.search(name):
            found.append(f"{name} (blob {blob[:10]}): private material was committed")
        elif PRIVATE_EXTENSIONS.search(name):
            found.append(f"{name} (blob {blob[:10]}): a built app, game image or save was committed")
    return found


def history_findings(root):
    """Every blob reachable from any ref, scanned once: its paths, and its text for credential shapes."""
    listed = subprocess.run(["git", "-C", str(root), "rev-list", "--objects", "--all"],
                            capture_output=True, check=False)
    if listed.returncode != 0:
        return "BLOCKED", ["Not a Git repository, or git is unavailable"], 0
    pairs = []
    for line in listed.stdout.decode("utf-8", "replace").splitlines():
        sha, _, name = line.partition(" ")
        if name:
            pairs.append((sha, name))
    shas = list(dict.fromkeys(sha for sha, _ in pairs))
    checked = subprocess.run(["git", "-C", str(root), "cat-file", "--batch-check"],
                             input="\n".join(shas).encode(), capture_output=True, check=False)
    if checked.returncode != 0:
        return "BLOCKED", ["git cat-file failed"], 0
    blobs = {}
    for line in checked.stdout.decode().splitlines():
        sha, kind, size = line.split(" ")
        if kind == "blob":
            blobs[sha] = int(size)
    objects = [(sha, name) for sha, name in pairs if sha in blobs]
    found = history_paths(objects)
    first_name = {}
    for sha, name in objects:
        first_name.setdefault(sha, name)
    reviewed = reviewed_blobs(root)
    readable = [sha for sha, name in first_name.items()
                if sha not in reviewed and blobs[sha] <= HISTORY_TEXT_LIMIT and Path(name).suffix.lower() not in BINARY]
    contents = subprocess.run(["git", "-C", str(root), "cat-file", "--batch"],
                              input="\n".join(readable).encode(), capture_output=True, check=False)
    if contents.returncode != 0:
        return "BLOCKED", ["git cat-file failed"], 0
    data = contents.stdout
    at = 0
    scanned = 0
    seen = set()
    while at < len(data):
        header_end = data.index(b"\n", at)
        sha, _kind, size = data[at:header_end].decode().split(" ")
        start = header_end + 1
        body = data[start:start + int(size)]
        at = start + int(size) + 1
        try:
            text = body.decode("utf-8")
        except UnicodeDecodeError:
            continue
        scanned += 1
        found.extend(f"{item} (blob {sha[:10]})" for item in scan_text(first_name[sha], text, seen))
    return ("PASS" if not found else "FAIL"), found, scanned


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--json", action="store_true", help="Emit the schema 1 record")
    parser.add_argument("--history", action="store_true",
                        help="Scan every blob reachable from any ref, as publication would ship it (REL-01.03)")
    args = parser.parse_args(argv)
    result = history_findings(ROOT) if args.history else findings(ROOT)
    if len(result) == 2:
        status, found = result
        scanned = 0
    else:
        status, found, scanned = result

    if args.json:
        print(json.dumps({"schema": 1, "status": status, "findings": found,
                          "scanned": scanned,
                          "limits": "Pattern and entropy only; not proof of absence."}, indent=2))
    else:
        scope = "text blobs in the reachable history" if args.history else "tracked text files"
        print(f"{status} — {scanned} {scope} scanned for credential material")
        for item in found:
            print(f"  {item}")
        print("\nLimits: navigation only. A clean result says none of these shapes appears in "
              "tracked text, not that no secret exists. Entropy is not proof, and a credential "
              "a human would recognise can still be invisible to a pattern.")
    return {"PASS": 0, "FAIL": 1, "BLOCKED": 3}[status]


if __name__ == "__main__":
    sys.exit(main())
