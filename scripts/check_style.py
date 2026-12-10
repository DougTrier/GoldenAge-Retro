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
code (`src/main`); and no production function (composable or non-composable) of 200 lines or more.

Usage: check_style.py [--base REV] [--files PATH ...] [--production-guards]
  default              lines changed since the last commit, and every line of a new Kotlin file
  --base               lines changed since REV, in the working tree (a pull request's target, in CI)
  --files              every line of the named files
  --production-guards  audit all production Kotlin (`src/main`) for `!!`, `UNCHECKED_CAST`, and functions >= 200 lines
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
MAX_FUNCTION_LINES = 200
SUFFIXES = (".kt", ".kts")
DECLARATION = re.compile(r"\b(?:val|var)\s+`?\w+`?(?:\s*:\s*[\w<>?, .*]+)?(\S=(?!=)|\s*=(?=[^\s=]))")
COMMA = re.compile(r",(?=[^\s)\]>}])")
QUALIFIED = re.compile(r"(?<![\w.])com\.goldenageretro(?:\.[a-z]\w*)+\.[A-Z]")
SUPPRESSION = re.compile(r"@(?:file:)?Suppress(?:Lint)?\(")
SUPPRESS_OPEN = re.compile(r"@(?:\w+:)?Suppress\s*\(")
UNCHECKED_CAST_LITERAL = re.compile(r'"UNCHECKED_CAST"')
NON_NULL_ASSERT = re.compile(r"!!")
RUN_BLOCKING = re.compile(r"\brunBlocking\b")
MUTABLE_PAIR_STATE = re.compile(
    r"\bmutableStateOf\s*(?:<\s*(?:Pair|Triple)\b|\(\s*(?:Pair|Triple)\s*\(|\([^()\n]*\bto\b)"
)
FUN_DECL = re.compile(r"\bfun\s+(?:<[^>]+>\s*)?([A-Za-z0-9_<>.`]+)")
FUN_INTERFACE = re.compile(r"\bfun\s+interface\b")
COMPOSABLE_ANN = re.compile(r"@Composable\b")
CONTINUATION_END = (".", "?.", "&&", "||", "+", "-", "*", "/", "?:", "=", "->", ",", "(")
CONTINUATION_START = (".", "?.", "&&", "||", "?:", ")", "}", "else", "catch", "finally")


def _lex_lines(lines: list[str], keep_strings: bool = False) -> list[str]:
    """Stateful Kotlin lexer over [lines].

    Handles nested `/* ... */` block comments, `//` line comments, character literals, double-quoted strings,
    multi-line `\"\"\"...\"\"\"` raw strings, and `${...}` template expressions.
    When [keep_strings] is False (default), literal text is replaced with `""` / `''` while `${...}` template
    expressions are preserved as code so `!!` inside templates is inspected and braces/comments never fool callers.
    When [keep_strings] is True, comments are stripped while string literals remain intact (for annotation inspection).
    """
    out_lines: list[str] = []
    block_depth = 0
    in_raw = False
    # Stack for active `${...}` template expressions: entries are ("str" | "raw", open_brace_depth)
    template_stack: list[list] = []

    def emit_string_literal(line: str, i: int, out: list[str]) -> int:
        n = len(line)
        if keep_strings:
            out.append('"')
        i += 1
        while i < n:
            ch = line[i]
            if ch == "\\":
                if keep_strings:
                    out.append(line[i:i + 2])
                i += 2
                continue
            if line.startswith("${", i):
                if keep_strings:
                    out.append("${")
                else:
                    out.append('"" (')
                template_stack.append(["str", 1])
                return i + 2
            if ch == '"':
                out.append('"' if keep_strings else '""')
                return i + 1
            if keep_strings:
                out.append(ch)
            i += 1
        if not keep_strings:
            out.append('""')
        return i

    for raw_line in lines:
        line = raw_line.rstrip("\r")
        out: list[str] = []
        i, n = 0, len(line)
        while i < n:
            if block_depth > 0:
                if line.startswith("/*", i):
                    block_depth += 1
                    i += 2
                elif line.startswith("*/", i):
                    block_depth -= 1
                    i += 2
                    out.append(" ")
                else:
                    i += 1
                continue

            if in_raw:
                if line.startswith("${", i):
                    in_raw = False
                    template_stack.append(["raw", 1])
                    out.append("${" if keep_strings else " (")
                    i += 2
                elif line.startswith('"""', i):
                    start_q = i
                    i += 3
                    while i < n and line[i] == '"':
                        i += 1
                    in_raw = False
                    out.append(line[start_q:i] if keep_strings else '""')
                else:
                    if keep_strings:
                        out.append(line[i])
                    i += 1
                continue

            ch = line[i]
            if template_stack and ch == "{":
                template_stack[-1][1] += 1
                out.append(ch)
                i += 1
                continue
            if template_stack and ch == "}":
                template_stack[-1][1] -= 1
                if template_stack[-1][1] == 0:
                    kind = template_stack.pop()[0]
                    out.append("}" if keep_strings else ") ")
                    i += 1
                    if kind == "raw":
                        in_raw = True
                    else:
                        # Continue scanning the enclosing double-quoted string on this line.
                        while i < n:
                            c2 = line[i]
                            if c2 == "\\":
                                if keep_strings:
                                    out.append(line[i:i + 2])
                                i += 2
                                continue
                            if line.startswith("${", i):
                                template_stack.append(["str", 1])
                                out.append("${" if keep_strings else " (")
                                i += 2
                                break
                            if c2 == '"':
                                out.append('"' if keep_strings else '""')
                                i += 1
                                break
                            if keep_strings:
                                out.append(c2)
                            i += 1
                    continue
                out.append(ch)
                i += 1
                continue

            if line.startswith("//", i):
                break
            if line.startswith("/*", i):
                block_depth = 1
                i += 2
                continue
            if ch == "'":
                if i + 1 < n and line[i + 1] == "\\":
                    end = line.find("'", i + 3) if i + 2 < n else -1
                    end_pos = n if end < 0 else end + 1
                    out.append(line[i:end_pos] if keep_strings else "''")
                    i = end_pos
                    continue
                if i + 2 < n and line[i + 2] == "'":
                    out.append(line[i:i + 3] if keep_strings else "''")
                    i += 3
                    continue
            if ch == '"':
                if line.startswith('"""', i):
                    in_raw = True
                    if keep_strings:
                        out.append('"""')
                    i += 3
                    continue
                i = emit_string_literal(line, i, out)
                continue
            out.append(ch)
            i += 1
        out_lines.append("".join(out))
    return out_lines


def lex_kotlin_lines(lines: list[str]) -> list[str]:
    """Return comment-free, literal-stripped code for each line in [lines], preserving `${...}` template code."""
    return _lex_lines(lines, keep_strings=False)


def strip_comments_only(lines: list[str]) -> list[str]:
    """Return comment-free lines preserving string literals (used for multi-line `@Suppress` inspection)."""
    return _lex_lines(lines, keep_strings=True)


def scan_code(line: str, in_raw_string: bool = False) -> tuple[str, bool]:
    """Return `(code_without_literals_or_comments, ends_in_raw_string)` for a single [line]."""
    prefix = ['"""'] if in_raw_string else []
    lexed = _lex_lines(prefix + [line], keep_strings=False)[-1]
    # Determine whether an unclosed raw string extends past [line].
    probe = _lex_lines(prefix + [line, '"""probe_sentinel'], keep_strings=False)[-1]
    ends_in_raw = "probe_sentinel" in probe
    return lexed, ends_in_raw


def code_of(line: str, in_raw_string: bool = False) -> str:
    """Single-line helper returning code without string/char literal bodies or comments."""
    return scan_code(line, in_raw_string)[0]


def raw_string_states(lines: list[str]) -> list[bool]:
    """For each line index, whether that line begins inside an open multi-line triple-quoted string."""
    states = []
    in_raw = False
    for line in lines:
        states.append(in_raw)
        _, in_raw = scan_code(line.rstrip("\r"), in_raw)
    return states


def problems(line: str, previous: str = "", production: bool = False, in_raw_string: bool = False,
             lexed_code: str | None = None, comment_free: str | None = None) -> list[str]:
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
    code = lexed_code if lexed_code is not None else code_of(line, in_raw_string)
    if not code.strip():
        return found
    stripped = code.lstrip()
    if DECLARATION.search(code):
        found.append("a declaration's = without spaces")
    if COMMA.search(code):
        found.append("a comma without a space after it")
    if not stripped.startswith(("import ", "package ")) and QUALIFIED.search(code):
        found.append("a project type written out inline; import it")
    above = previous.strip()
    reasoned = "//" in line or "/*" in line or above.startswith(("//", "*")) or above.endswith("*/")
    if SUPPRESSION.search(code) and not reasoned:
        found.append("a suppression without its reason; say why on its line or the comment above")
    if production and NON_NULL_ASSERT.search(code):
        found.append("`!!` non-null assertion in production code; use checkNotNull(...) { \"why\" } or safe null handling")
    no_comments = comment_free if comment_free is not None else strip_comments_only([line])[0]
    if production and SUPPRESS_OPEN.search(no_comments) and UNCHECKED_CAST_LITERAL.search(no_comments):
        found.append("UNCHECKED_CAST suppression in production code; use a typed wrapper or runtime type check")
    if production and RUN_BLOCKING.search(code) and not reasoned:
        found.append("runBlocking in production code without saying which blocking callback it bridges; inside a "
                     "coroutine, call the suspend function instead (ARCHITECTURE.md, Concurrency)")
    if MUTABLE_PAIR_STATE.search(code):
        found.append("Compose state typed as a Pair or Triple; name its parts in a small data class")
    return found


def unchecked_cast_violations(path: str, lines: list[str], comment_free: list[str] | None = None) -> list[str]:
    """Detect single-line AND multi-line `@Suppress(..., "UNCHECKED_CAST", ...)` in [lines]."""
    clean = comment_free if comment_free is not None else strip_comments_only(lines)
    found: list[str] = []
    n = len(clean)
    i = 0
    while i < n:
        for match in SUPPRESS_OPEN.finditer(clean[i]):
            depth = 1
            k = i
            pos = match.end()
            flagged = False
            in_str = False
            while k < n and depth > 0:
                seg_start = pos if k == i else 0
                line = clean[k]
                j = seg_start
                while j < len(line) and depth > 0:
                    ch = line[j]
                    if in_str:
                        if ch == "\\":
                            j += 2
                            continue
                        if ch == '"':
                            in_str = False
                    else:
                        if ch == '"':
                            in_str = True
                        elif ch == "(":
                            depth += 1
                        elif ch == ")":
                            depth -= 1
                    j += 1
                chunk = line[seg_start:j]
                if not flagged and UNCHECKED_CAST_LITERAL.search(chunk):
                    found.append(
                        f"{path}:{k + 1}: UNCHECKED_CAST suppression in production code; "
                        "use a typed wrapper or runtime type check",
                    )
                    flagged = True
                k += 1
        i += 1
    return found


def _annotation_block_start_and_composable(code_lines: list[str], fun_idx: int) -> tuple[int, bool]:
    """Walk backward from [fun_idx] across annotations and blank lines; return `(start_idx, is_composable)`."""
    fun_line = code_lines[fun_idx]
    fun_pos = FUN_DECL.search(fun_line).start()
    is_composable = bool(COMPOSABLE_ANN.search(fun_line[:fun_pos]))
    start = fun_idx
    p = fun_idx - 1
    paren_balance = 0
    while p >= 0:
        s = code_lines[p].strip()
        if not s:
            p -= 1
            continue
        # Count parens in reverse so multi-line annotations like `@OptIn(\n Foo::class\n)` stay attached.
        if paren_balance > 0 or s.endswith(")"):
            opens = s.count("(")
            closes = s.count(")")
            next_balance = paren_balance + closes - opens
            if next_balance > 0 or (paren_balance > 0 and next_balance == 0):
                paren_balance = next_balance
                if COMPOSABLE_ANN.search(s):
                    is_composable = True
                start = p
                p -= 1
                continue
        if s.startswith("@"):
            if COMPOSABLE_ANN.search(s):
                is_composable = True
            start = p
            p -= 1
            continue
        break
    return start, is_composable


def _extract_fun_name(line: str, fun_match: re.Match) -> str:
    """Extract the declared function name even when generic type parameters have nested angle brackets."""
    idx = fun_match.start() + 3
    n = len(line)
    while idx < n and line[idx].isspace():
        idx += 1
    if idx < n and line[idx] == "<":
        depth = 0
        while idx < n:
            if line[idx] == "<":
                depth += 1
            elif line[idx] == ">":
                depth -= 1
                if depth == 0:
                    idx += 1
                    break
            idx += 1
        while idx < n and line[idx].isspace():
            idx += 1
    # Read receiver + identifier up to `(` or whitespace
    start = idx
    depth = 0
    while idx < n:
        ch = line[idx]
        if ch == "<":
            depth += 1
        elif ch == ">" and depth > 0:
            depth -= 1
        elif depth == 0 and (ch == "(" or ch.isspace()):
            break
        idx += 1
    name = line[start:idx].strip()
    return name or fun_match.group(1)


def _measure_function_end(code_lines: list[str], fun_idx: int) -> int | None:
    """Return inclusive end line index of the function declared at [fun_idx], or None for bodyless declarations."""
    n = len(code_lines)
    m = FUN_DECL.search(code_lines[fun_idx])
    if not m:
        return None
    k = fun_idx
    paren = 0
    angle = 0
    started_block = False
    brace = 0
    expr_mode = False
    expr_depth = 0
    expr_saw_open = False
    pos = m.start() + 3
    while k < n:
        line = code_lines[k]
        start_col = pos if k == fun_idx else 0
        if not started_block and not expr_mode:
            for col, ch in enumerate(line[start_col:], start=start_col):
                if ch == "(":
                    paren += 1
                elif ch == ")":
                    paren = max(0, paren - 1)
                elif ch == "<" and paren == 0:
                    angle += 1
                elif ch == ">" and paren == 0 and angle > 0:
                    angle -= 1
                elif ch == "=" and paren == 0 and angle == 0:
                    expr_mode = True
                    for rch in line[col + 1:]:
                        if rch in "({[":
                            expr_depth += 1
                            expr_saw_open = True
                        elif rch in ")}]":
                            expr_depth = max(0, expr_depth - 1)
                    break
                elif ch == "{" and paren == 0 and angle == 0:
                    started_block = True
                    brace = 1
                    for rch in line[col + 1:]:
                        if rch == "{":
                            brace += 1
                        elif rch == "}":
                            brace -= 1
                            if brace == 0:
                                return k
                    break
            if expr_mode:
                if expr_depth == 0:
                    if not _expr_continues(code_lines, k, expr_saw_open):
                        return k
            elif not started_block:
                if k > fun_idx and line.strip().startswith(("fun ", "val ", "var ", "class ", "interface ", "}", "@")):
                    return None
        elif started_block:
            for ch in line:
                if ch == "{":
                    brace += 1
                elif ch == "}":
                    brace -= 1
                    if brace == 0:
                        return k
        else:
            for ch in line:
                if ch in "({[":
                    expr_depth += 1
                    expr_saw_open = True
                elif ch in ")}]":
                    expr_depth = max(0, expr_depth - 1)
            if expr_depth == 0 and not _expr_continues(code_lines, k, expr_saw_open):
                return k
        k += 1
    return None


def _expr_continues(code_lines: list[str], idx: int, saw_open: bool) -> bool:
    """True when an expression-bodied function at balanced depth 0 continues on the following line."""
    cur = code_lines[idx].strip()
    if cur.endswith(CONTINUATION_END):
        return True
    nxt_idx = idx + 1
    while nxt_idx < len(code_lines) and not code_lines[nxt_idx].strip():
        nxt_idx += 1
    if nxt_idx >= len(code_lines):
        return False
    nxt = code_lines[nxt_idx].strip()
    # If the `=` line itself had nothing after `=`, the expression begins on the next non-blank line.
    if not saw_open and cur.endswith("="):
        return True
    return nxt.startswith(CONTINUATION_START)


def function_length_violations(path: str, lines: list[str], code_lines: list[str] | None = None,
                               composables_only: bool = False) -> list[str]:
    """Flag production functions spanning [MAX_FUNCTION_LINES] or more lines (all or `@Composable` only)."""
    code = code_lines if code_lines is not None else lex_kotlin_lines(lines)
    found: list[str] = []
    n = len(code)
    for i in range(n):
        line = code[i]
        if line.lstrip().startswith(("import ", "package ")):
            continue
        if FUN_INTERFACE.search(line):
            continue
        m = FUN_DECL.search(line)
        if not m:
            continue
        start_idx, is_composable = _annotation_block_start_and_composable(code, i)
        if composables_only and not is_composable:
            continue
        end_idx = _measure_function_end(code, i)
        if end_idx is None:
            continue
        span_start = start_idx if is_composable else i
        length = end_idx - span_start + 1
        limit = MAX_COMPOSABLE_LINES if is_composable else MAX_FUNCTION_LINES
        if length >= limit:
            name = _extract_fun_name(line, m)
            kind = "@Composable" if is_composable else "function"
            advice = "extract child composables or a ViewModel" if is_composable else "extract focused helper functions"
            found.append(f"{path}:{span_start + 1}: {kind} `{name}` is {length} lines (max {limit - 1}); {advice}")
    return found


def composable_length_violations(path: str, lines: list[str]) -> list[str]:
    """Flag any `@Composable` function in [lines] spanning [MAX_COMPOSABLE_LINES] or more lines."""
    return function_length_violations(path, lines, composables_only=True)


def run_blocking_in_suspend_violations(path: str, code_lines: list[str]) -> list[str]:
    """Flag `runBlocking` called inside a `suspend fun` body (deadlock / dispatcher starvation hazard)."""
    found: list[str] = []
    n = len(code_lines)
    i = 0
    while i < n:
        line = code_lines[i]
        if re.search(r"\bsuspend\s+fun\b", line):
            end_idx = _measure_function_end(code_lines, i)
            if end_idx is not None:
                for k in range(i, end_idx + 1):
                    if re.search(r"\brunBlocking\b", code_lines[k]):
                        found.append(
                            f"{path}:{k + 1}: `runBlocking` inside a `suspend fun`; "
                            "call the suspending function directly instead of blocking a coroutine thread",
                        )
                i = end_idx + 1
                continue
        i += 1
    return found


NUMERIC_SUFFIX_PROD_FILE = re.compile(r"[A-Za-z]\d{3,4}\.kt$")
ALLOWED_NUMERIC_PROD_FILES = {"Bip340.kt"}


def numeric_suffix_prod_file_violations(paths: list[str]) -> list[str]:
    """Flag newly added production Kotlin files carrying numeric ticket/baseline suffixes."""
    found: list[str] = []
    for raw in paths:
        posix = Path(raw).as_posix()
        name = Path(posix).name
        if "/src/main/" in "/" + posix and NUMERIC_SUFFIX_PROD_FILE.search(name) and name not in ALLOWED_NUMERIC_PROD_FILES:
            found.append(
                f"{posix}:1: new production Kotlin file carries a numeric ticket suffix (`{name}`); "
                "use a descriptive feature name and keep the ID in KDoc"
            )
    return found


def newly_added_kotlin_files(base: str | None) -> list[str]:
    spec = [f"*{s}" for s in SUFFIXES]
    added = git("diff", base or "HEAD", "--name-only", "--diff-filter=AR", "--", *spec).splitlines()
    untracked = git("ls-files", "--others", "--exclude-standard", "--", *spec).splitlines()
    return sorted(set(added + untracked))


def check_production_guards() -> tuple[list[str], int]:
    """Scan every production `.kt` file under `src/main` for `!!`, `UNCHECKED_CAST`, functions >= 200 lines,
    `mutableStateOf<Pair|Triple>`, and `runBlocking` inside `suspend fun`."""
    found: list[str] = []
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
            code_lines = lex_kotlin_lines(lines)
            comment_free = strip_comments_only(lines)
            for idx, code in enumerate(code_lines):
                if NON_NULL_ASSERT.search(code):
                    found.append(
                        f"{rel}:{idx + 1}: `!!` non-null assertion in production code; "
                        "use checkNotNull(...) { \"why\" } or safe null handling",
                    )
                if MUTABLE_PAIR_STATE.search(code):
                    found.append(
                        f"{rel}:{idx + 1}: `mutableStateOf<Pair|Triple>` in production code; "
                        "define a named data class instead of an anonymous tuple",
                    )
            found.extend(unchecked_cast_violations(rel, lines, comment_free))
            found.extend(function_length_violations(rel, lines, code_lines, composables_only=False))
            found.extend(run_blocking_in_suspend_violations(rel, code_lines))
    return found, scanned


def git(*args: str) -> str:
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True, encoding="utf-8", check=True).stdout


def changed_lines(base: str | None) -> dict[str, list[tuple[int, str]]]:
    """Each Kotlin file's added or edited lines, by number: the working tree against [base] (None: the last commit)."""
    spec = [f"*{s}" for s in SUFFIXES]
    diff = git("diff", base or "HEAD", "-U0", "--no-color", "--diff-filter=AMR", "--", *spec)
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
              f"PASS production guards: {scanned} Kotlin files "
              f"(0 !!, 0 UNCHECKED_CAST, 0 mutableStateOf<Pair|Triple>, 0 suspend runBlocking, "
              f"0 functions >= {MAX_FUNCTION_LINES} lines)")
        return 1 if found else 0
    if args.files:
        lines = {f: [(i, line.rstrip("\r")) for i, line in enumerate(Path(f).read_text(encoding="utf-8").split("\n"), 1)]
                 for f in args.files}
    else:
        lines = changed_lines(args.base)
    found = []
    for path, entries in sorted(lines.items()):
        file = ROOT / path if not Path(path).is_absolute() else Path(path)
        text = [l.rstrip("\r") for l in file.read_text(encoding="utf-8", errors="replace").split("\n")] if file.is_file() else []
        code_lines = lex_kotlin_lines(text) if text else []
        comment_free = strip_comments_only(text) if text else []
        production = "/src/main/" in "/" + Path(path).as_posix()
        for number, line in entries:
            previous = text[number - 2] if 1 < number <= len(text) + 1 else ""
            lexed = code_lines[number - 1] if 0 < number <= len(code_lines) else None
            cf = comment_free[number - 1] if 0 < number <= len(comment_free) else None
            found += [f"{path}:{number}: {rule}" for rule in problems(line, previous, production, lexed_code=lexed, comment_free=cf)]
        if production and path.endswith(".kt") and text:
            found.extend(unchecked_cast_violations(path, text, comment_free))
            found.extend(function_length_violations(path, text, code_lines, composables_only=False))
    if not args.files:
        found.extend(numeric_suffix_prod_file_violations(newly_added_kotlin_files(args.base)))
    # Deduplicate while preserving order (single-line UNCHECKED_CAST could be reported by both per-line and multi-line)
    found = list(dict.fromkeys(found))
    print("\n".join(found) if found else f"PASS style: {sum(map(len, lines.values()))} changed Kotlin lines")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
