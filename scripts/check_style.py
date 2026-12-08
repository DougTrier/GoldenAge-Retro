# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0
"""The project's Kotlin style, enforced on the lines a change adds or edits (INV-863), plus repo-wide production guards.

Built here rather than adding external plugins, and applied to changed lines so code comes into line as it is touched
and no file is reformatted wholesale. Rules: no tab; no trailing space; at most 120 columns (a line carrying a URL is
exempt, since a URL cannot wrap); spaces around a declaration's `=`; a space after a comma; project types by import,
never written out inline; a suppression gives its reason, on its own line or in the comment just above it (INV-864);
`runBlocking` in production code only as a blocking bridge that says which callback it serves (INV-870); no Compose
state typed as a Pair or Triple (INV-871); no `!!` non-null assertions or `UNCHECKED_CAST` suppressions in production
code (`src/main`); and no `@Composable` function of 200 lines or more in production code.

Usage: check_style.py [--base REV] [--files PATH ...] [--production-guards]
  default              lines changed since the last commit, and every line of a new Kotlin file
  --base               lines changed since REV, in the working tree (a pull request's target, in CI)
  --files              every line of the named files
  --production-guards  audit all production Kotlin (`src/main`) for `!!`, `UNCHECKED_CAST`, and composables >= 200 lines
Exit 0 when nothing breaks a rule, 1 otherwise; each problem printed as path:line: rule.
"""
import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
LIMIT = 120
MAX_COMPOSABLE_LINES = 200
SUFFIXES = (".kt", ".kts")
STRING = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])\'')
DECLARATION = re.compile(r"\b(?:val|var)\s+`?\w+`?(?:\s*:\s*[\w<>?, .*]+)?(\S=(?!=)|\s*=(?=[^\s=]))")
COMMA = re.compile(r",(?=[^\s)\]>}])")
QUALIFIED = re.compile(r"(?<![\w.])com\.goldenageretro(?:\.[a-z]\w*)+\.[A-Z]")
SUPPRESSION = re.compile(r"@(?:file:)?Suppress(?:Lint)?\(")
UNCHECKED_CAST = re.compile(r'@(?:\w+:)?Suppress\([^)]*"UNCHECKED_CAST"')
NON_NULL_ASSERT = re.compile(r"!!")
RUN_BLOCKING = re.compile(r"\brunBlocking\b")
TUPLE_STATE = re.compile(r"\bmutableStateOf<(?:Pair|Triple)<")
FUN_DECL = re.compile(r"\bfun\s+([A-Za-z0-9_<>.]+)")


def code_of(line: str, in_raw_string: bool = False) -> str:
    """
    The line's code without its string and character literals or trailing comment, so rules never look inside text. A
    string template's `${...}` may itself hold quotes (`"${a ?: "-"}"`), so this scans rather than matches.
    """
    return scan_code(line, in_raw_string)[0]


def scan_code(line: str, in_raw_string: bool = False) -> tuple[str, bool]:
    """Return `(code_without_literals_or_comments, ends_in_raw_string)` for [line]."""
    out, i, n = [], 0, len(line)
    while i < n:
        if in_raw_string:
            end = line.find('"""', i)
            if end < 0:
                return "".join(out), True
            out.append('""')
            i = end + 3
            in_raw_string = False
            continue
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
            closed = False
            while i < n:
                if depth == 0 and not triple and line[i] == "\\":
                    i += 2; continue
                if line.startswith("${", i):
                    depth += 1; i += 2; continue
                if depth and line[i] == "}":
                    depth -= 1; i += 1; continue
                if depth and line[i] == '"':
                    close = line.find('"', i + 1)
                    i = n if close < 0 else close + 1; continue
                if depth == 0 and (line.startswith('"""', i) if triple else line[i] == '"'):
                    i += 3 if triple else 1
                    closed = True
                    break
                i += 1
            out.append('""')
            if triple and not closed:
                return "".join(out), True
            continue
        out.append(ch); i += 1
    return "".join(out), False


def raw_string_states(lines: list[str]) -> list[bool]:
    """For each line index, whether that line begins inside an open multi-line triple-quoted string."""
    states = []
    in_raw = False
    for line in lines:
        states.append(in_raw)
        _, in_raw = scan_code(line.rstrip("\r"), in_raw)
    return states


def problems(line: str, previous: str = "", production: bool = False, in_raw_string: bool = False) -> list[str]:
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
    code = code_of(line, in_raw_string)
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
    if production and NON_NULL_ASSERT.search(code):
        found.append("`!!` non-null assertion in production code; use checkNotNull(...) { \"why\" } or safe null handling")
    if production and UNCHECKED_CAST.search(line.split("//", 1)[0]):
        found.append("UNCHECKED_CAST suppression in production code; use a typed wrapper or runtime type check")
    if production and RUN_BLOCKING.search(code) and not reasoned:
        found.append("runBlocking in production code without saying which blocking callback it bridges; inside a "
                     "coroutine, call the suspend function instead (ARCHITECTURE.md, Concurrency)")
    if TUPLE_STATE.search(code):
        found.append("Compose state typed as a Pair or Triple; name its parts in a small data class")
    return found


def composable_length_violations(path: str, lines: list[str]) -> list[str]:
    """Flag any `@Composable` function in [lines] that spans [MAX_COMPOSABLE_LINES] or more lines."""
    found = []
    states = raw_string_states(lines)
    i, n = 0, len(lines)
    while i < n:
        if not states[i] and lines[i].strip().startswith("@Composable"):
            j = i + 1
            while j < n and (lines[j].strip().startswith("@") or lines[j].strip() == ""):
                j += 1
            if j < n and FUN_DECL.search(code_of(lines[j], states[j])):
                k = j
                paren = 0
                brace = 0
                started = False
                expr_body = False
                while k < n:
                    code = code_of(lines[k], states[k])
                    for ch in code:
                        if not started:
                            if ch == "(":
                                paren += 1
                            elif ch == ")":
                                paren -= 1
                            elif ch == "=" and paren == 0:
                                expr_body = True
                                break
                            elif ch == "{" and paren == 0:
                                started = True
                                brace = 1
                        else:
                            if ch == "{":
                                brace += 1
                            elif ch == "}":
                                brace -= 1
                    if expr_body or (started and brace == 0):
                        break
                    k += 1
                if started and brace == 0:
                    length = k - i + 1
                    if length >= MAX_COMPOSABLE_LINES:
                        m = FUN_DECL.search(lines[j])
                        name = m.group(1) if m else "?"
                        found.append(
                            f"{path}:{i + 1}: @Composable `{name}` is {length} lines "
                            f"(max {MAX_COMPOSABLE_LINES - 1}); extract child composables or a ViewModel",
                        )
                    i = k + 1
                    continue
        i += 1
    return found


def check_production_guards() -> tuple[list[str], int]:
    """Scan every production `.kt` file under `src/main` for `!!`, `UNCHECKED_CAST`, and composables >= 200 lines."""
    found = []
    scanned = 0
    for root_name in ("app", "core", "bbs"):
        base = ROOT / root_name
        if not base.is_dir():
            continue
        for kt in sorted(base.rglob("*.kt")):
            rel = kt.relative_to(ROOT).as_posix()
            if "/src/main/" not in "/" + rel:
                continue
            scanned += 1
            lines = kt.read_text(encoding="utf-8", errors="replace").splitlines()
            states = raw_string_states(lines)
            for idx, line in enumerate(lines):
                stripped = line.lstrip()
                if stripped.startswith(("*", "/*", "//")):
                    continue
                code = code_of(line, states[idx])
                if NON_NULL_ASSERT.search(code):
                    found.append(
                        f"{rel}:{idx + 1}: `!!` non-null assertion in production code; "
                        "use checkNotNull(...) { \"why\" } or safe null handling",
                    )
                if UNCHECKED_CAST.search(line.split("//", 1)[0]):
                    found.append(
                        f"{rel}:{idx + 1}: UNCHECKED_CAST suppression in production code; "
                        "use a typed wrapper or runtime type check",
                    )
            found.extend(composable_length_violations(rel, lines))
    return found, scanned


def git(*args: str) -> str:
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True, encoding="utf-8", check=True).stdout


def changed_lines(base: str | None) -> dict[str, list[tuple[int, str]]]:
    """Each Kotlin file's added or edited lines, by number: the working tree against [base] (None: the last commit)."""
    spec = [f"*{s}" for s in SUFFIXES]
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
    parser.add_argument("--production-guards", action="store_true")
    args = parser.parse_args(argv)
    if args.production_guards:
        found, scanned = check_production_guards()
        print("\n".join(found) if found else
              f"PASS production guards: {scanned} Kotlin files (0 !!, 0 UNCHECKED_CAST, 0 composables >= {MAX_COMPOSABLE_LINES} lines)")
        return 1 if found else 0
    if args.files:
        lines = {f: [(i, line.rstrip("\r")) for i, line in enumerate(Path(f).read_text(encoding="utf-8").split("\n"), 1)]
                 for f in args.files}
    else:
        lines = changed_lines(args.base)
    found = []
    for path, entries in sorted(lines.items()):
        file = ROOT / path if not Path(path).is_absolute() else Path(path)
        text = file.read_text(encoding="utf-8", errors="replace").split("\n") if file.is_file() else []
        states = raw_string_states(text)
        production = "/src/main/" in "/" + Path(path).as_posix()
        for number, line in entries:
            previous = text[number - 2].rstrip("\r") if 1 < number <= len(text) + 1 else ""
            in_raw = states[number - 1] if 0 < number <= len(states) else False
            found += [f"{path}:{number}: {rule}" for rule in problems(line, previous, production, in_raw)]
        if production and path.endswith(".kt") and text:
            found.extend(composable_length_violations(path, [l.rstrip("\r") for l in text]))
    print("\n".join(found) if found else f"PASS style: {sum(map(len, lines.values()))} changed Kotlin lines")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
