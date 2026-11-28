# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0
"""The project's Kotlin style, enforced on the lines a change adds or edits (INV-863).

Built here rather than adding a formatter, and applied only to changed lines, so code comes into line as it is
touched and no file is reformatted wholesale. Rules: no tab; no trailing space; at most 120 columns (a line carrying a
URL is exempt, since a URL cannot wrap); spaces around a declaration's `=`; a space after a comma; project types by
import, never written out inline; a suppression gives its reason, on its own line or in the comment just above it
(INV-864); `runBlocking` in production code only as a blocking bridge that says which callback it serves
(INV-870); no Compose state typed as a Pair or Triple (INV-871).

Usage: check_style.py [--base REV] [--files PATH ...]
  default    lines changed since the last commit, and every line of a new Kotlin file
  --base     lines changed since REV, in the working tree (a pull request's target, in CI)
  --files    every line of the named files
Exit 0 when nothing breaks a rule, 1 otherwise; each problem printed as path:line: rule.
"""
import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
LIMIT = 120
SUFFIXES = (".kt", ".kts")
STRING = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])\'')
DECLARATION = re.compile(r"\b(?:val|var)\s+`?\w+`?(?:\s*:\s*[\w<>?, .*]+)?(\S=(?!=)|\s*=(?=[^\s=]))")
COMMA = re.compile(r",(?=[^\s)\]>}])")
QUALIFIED = re.compile(r"(?<![\w.])com\.goldenageretro(?:\.[a-z]\w*)+\.[A-Z]")
SUPPRESSION = re.compile(r"@(?:file:)?Suppress(?:Lint)?\(")
RUN_BLOCKING = re.compile(r"\brunBlocking\b")
TUPLE_STATE = re.compile(r"\bmutableStateOf<(?:Pair|Triple)<")


def code_of(line: str) -> str:
    """
    The line's code without its string and character literals or trailing comment, so rules never look inside text. A
    string template's `${...}` may itself hold quotes (`"${a ?: "-"}"`), so this scans rather than matches.
    """
    out, i, n = [], 0, len(line)
    while i < n:
        ch = line[i]
        if line.startswith("//", i):
            break
        if ch == "'" and i + 2 < n and (line[i + 1] != "\\" and line[i + 2] == "'"):
            out.append("''"); i += 3; continue
        if ch == "'" and line.startswith("\\", i + 1):
            end = line.find("'", i + 2)
            out.append("''"); i = n if end < 0 else end + 1; continue
        if ch == '"':
            triple = line.startswith('"""', i)
            i += 3 if triple else 1
            depth = 0
            while i < n:
                if depth == 0 and not triple and line[i] == "\\":
                    i += 2; continue
                if line.startswith("${", i):
                    depth += 1; i += 2; continue
                if depth and line[i] == "}":
                    depth -= 1; i += 1; continue
                if depth and line[i] == '"':
                    # A string inside the template: skip it whole.
                    close = line.find('"', i + 1)
                    i = n if close < 0 else close + 1; continue
                if depth == 0 and (line.startswith('"""', i) if triple else line[i] == '"'):
                    i += 3 if triple else 1
                    break
                i += 1
            out.append('""')
            continue
        out.append(ch); i += 1
    return "".join(out)


def problems(line: str, previous: str = "", production: bool = False) -> list[str]:
    """
    Every rule [line] breaks; [previous] is the line above it, where a suppression's reason may be; [production] says
    the line is in shipping code (a `src/main` source set).
    """
    found = []
    if "\t" in line:
        found.append("a tab")
    if line != line.rstrip():
        found.append("trailing space")
    if len(line) > LIMIT and "://" not in line:
        found.append(f"over {LIMIT} columns ({len(line)})")
    stripped = line.lstrip()
    if stripped.startswith(("*", "/*", "//")):
        return found
    code = code_of(line)
    if DECLARATION.search(code):
        found.append("a declaration's = without spaces")
    if COMMA.search(code):
        found.append("a comma without a space after it")
    if not stripped.startswith(("import ", "package ")) and QUALIFIED.search(code):
        found.append("a project type written out inline; import it")
    above = previous.strip()
    reasoned = "//" in line or above.startswith(("//", "*")) or above.endswith("*/")
    if SUPPRESSION.search(code) and not reasoned:
        found.append("a suppression without its reason; say why on its line or the comment above")
    if production and RUN_BLOCKING.search(code) and not reasoned:
        found.append("runBlocking in production code without saying which blocking callback it bridges; inside a "
                     "coroutine, call the suspend function instead (ARCHITECTURE.md, Concurrency)")
    if TUPLE_STATE.search(code):
        found.append("Compose state typed as a Pair or Triple; name its parts in a small data class")
    return found


def git(*args: str) -> str:
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True, encoding="utf-8", check=True).stdout


def changed_lines(base: str | None) -> dict[str, list[tuple[int, str]]]:
    """Each Kotlin file's added or edited lines, by number: the working tree against [base] (None: the last commit)."""
    spec = [f"*{s}" for s in SUFFIXES]
    # Against the working tree: in CI that is the commit under test, and locally it includes what is not yet committed.
    diff = git("diff", base or "HEAD", "-U0", "--no-color", "--diff-filter=AM", "--", *spec)
    lines: dict[str, list[tuple[int, str]]] = {}
    path, number = None, 0
    for raw in diff.splitlines():
        if raw.startswith("+++ "):
            path = raw[6:] if raw.startswith("+++ b/") else None
        elif raw.startswith("@@"):
            number = int(re.search(r"\+(\d+)", raw).group(1))
        elif raw.startswith("+") and path:
            lines.setdefault(path, []).append((number, raw[1:]))
            number += 1
    for path in git("ls-files", "--others", "--exclude-standard", "--", *spec).splitlines():
        text = (ROOT / path).read_text(encoding="utf-8", errors="replace").split("\n")
        lines[path] = [(i, line.rstrip("\r")) for i, line in enumerate(text, 1)]
    return lines


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--base")
    parser.add_argument("--files", nargs="+")
    args = parser.parse_args(argv)
    if args.files:
        lines = {f: [(i, line.rstrip("\r")) for i, line in enumerate(Path(f).read_text(encoding="utf-8").split("\n"), 1)]
                 for f in args.files}
    else:
        lines = changed_lines(args.base)
    found = []
    for path, entries in sorted(lines.items()):
        file = ROOT / path if not Path(path).is_absolute() else Path(path)
        text = file.read_text(encoding="utf-8", errors="replace").split("\n") if file.is_file() else []
        for number, line in entries:
            previous = text[number - 2].rstrip("\r") if 1 < number <= len(text) + 1 else ""
            production = "/src/main/" in "/" + Path(path).as_posix()
            found += [f"{path}:{number}: {rule}" for rule in problems(line, previous, production)]
    print("\n".join(found) if found else f"PASS style: {sum(map(len, lines.values()))} changed Kotlin lines")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
