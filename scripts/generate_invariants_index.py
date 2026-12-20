# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Generate docs/INVARIANTS.md from all public INV-xxx references in the repository.

Gives contributors and external auditors a searchable, public map from every INV- ID
referenced in source, tests, or documentation to a complete plain-language summary and
clickable relative file links, without exposing any private records or personal data.
"""

import argparse
from collections import defaultdict
import hashlib
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "docs/INVARIANTS.md"
INV_RE = re.compile(r"\bINV-(?:(\d+)|(HOP-[A-Z0-9]+-\d+|GB-\d+|EX-\d+|FA-\d+|5D-\d+|ONB-\d+))\b")
FORBIDDEN_PERSONAL = re.compile(r"(?i)\bDoug\b|[A-Za-z]:\\|/home/|/Users/")
PERSONAL_PAREN_RE = re.compile(r"\s*\([^)]*\bDoug\b[^)]*\)", re.I)
LICENSE_HEADER_RE = re.compile(
    r"(?i)(?:Copyright\s*©|Licensed under the Apache License|Mozilla Public License|"
    r"SPDX-License-Identifier|See the LICENSE file|You may obtain a copy of the License)"
)
CODE_START = (
    "import ", "package ", "@", "fun ", "private ", "internal ", "public ", "override ",
    "class ", "data class ", "sealed ", "object ", "interface ", "val ", "var ",
    "if (", "if(", "when ", "when(", "return ", "throw ", "assert", "check(", "require(",
    "expect", "for (", "while (", "try {", "catch ", "}", "{",
)
NOISE_ONLY = re.compile(
    r"^(?:INV-(?:\d+|HOP-[A-Z0-9]+-\d+|GB-\d+|EX-\d+|FA-\d+|5D-\d+|ONB-\d+)(?:\s*[,;/]\s*INV-(?:\d+|HOP-[A-Z0-9]+-\d+|GB-\d+|EX-\d+|FA-\d+|5D-\d+|ONB-\d+))*\.?|baseline\s*\d+[^a-zA-Z]*|T\d+[-:\s]*|R\d+[-:\s]*)$",
    re.I,
)

# Canonical contract summaries for security/integrity invariants whose rules span multiple docblocks,
# preventing automated ranking from drifting away from the core enforcement predicate (ASTRA-FINAL-008).
CANONICAL_CONTRACT_SUMMARIES: dict[str, str] = {
    "INV-290": (
        "The BBS at [number] pins its key on the first answer and refuses any different key (never re-pinned); "
        "only deliberate forgetting clears the pin (INV-290)."
    ),
}

# Security & integrity contract summary SHA-256 pins in docs/INVARIANTS.md (ASTRA-FINAL-008 & CFC-010).
# Pinning the exact SHA-256 digest of each canonical summary kills semantic-negation or keyword-preserving
# dilution mutants (e.g. changing "refuses any different key" to "never refuses a different key").
PINNED_CONTRACT_SUMMARY_SHA256: dict[str, str] = {
    "INV-28": "fd579decb95c9011899f9c0aaf28921cfb38cb219f8ec36378be44947c986d70",
    "INV-179": "05f09b155591c0c4aef93956832a7866736b88bc17a8f2251d649ddac6a29017",
    "INV-290": "f6aba7d76ff2e9532ac39b4381683ee0636ee843d2f64f83ca7f5938035daada",
    "INV-613": "d74defa49d603feaf24015772c6031c90b275bd96c54d1272748743a0cafc2c1",
    "INV-860": "4cd0a3be400d377f5a1a8a9623b3bec723006bd06efd0bf59d820b7a51cb432c",
    "INV-921": "5176062980f1189f50b94e5133eb97adf9bb151ac28daa57828345ad404ee90f",
    "INV-923": "6ae32b981e78ba4136f689a1fe5224d0e11eef7ea3b0cdc425d9e00f983f52a2",
    "INV-926": "af406aab63f4a3122beebce89f6b9d408b7674977b77916411f0535349cb1bfa",
    "INV-938": "5d49d9a598e3c0fae6405c01ff1cd996fca51f3b7cfb24ab7f18c28aacae2e89",
}


def classify_area(rel_path: str) -> str:
    if rel_path.startswith("core/security/"):
        return "Security (`core/security`)"
    if rel_path.startswith("core/persistence/"):
        return "Persistence & Storage (`core/persistence`)"
    if rel_path.startswith("core/peer/"):
        return "Peer Transport & Relays (`core/peer`)"
    if rel_path.startswith("core/hardware/"):
        return "Displays & Hardware (`core/hardware`)"
    if rel_path.startswith("core/theme/"):
        return "Themes (`core/theme`)"
    if rel_path.startswith("bbs/"):
        return "Private BBS (`bbs`)"
    if rel_path.startswith("app/"):
        return "Launcher App & UI (`app`)"
    return "Docs, Build & Scripts (`docs`, `scripts`)"


def _strip_comment_prefix(line: str) -> tuple[bool, str]:
    s = line.strip()
    if s.startswith("/**"):
        body = s[3:]
        if body.endswith("*/"):
            body = body[:-2]
        return True, body.strip()
    if s.startswith("/*"):
        body = s[2:]
        if body.endswith("*/"):
            body = body[:-2]
        return True, body.strip()
    if s.startswith("*"):
        if s == "*/":
            return False, ""
        body = s[1:]
        if body.endswith("*/"):
            body = body[:-2]
        return True, body.strip()
    if s.startswith("//"):
        return True, s[2:].strip()
    if s.startswith("#") and not s.startswith("#!"):
        return True, s.lstrip("#").strip()
    return False, s


def _sanitize_summary(text: str) -> str:
    cleaned = re.sub(r"\s+", " ", text).strip()
    cleaned = PERSONAL_PAREN_RE.sub("", cleaned).strip()
    cleaned = re.sub(r"\s+([.,;:])", r"\1", cleaned)
    cleaned = cleaned.replace("|", "\\|")
    if not cleaned or FORBIDDEN_PERSONAL.search(cleaned) or LICENSE_HEADER_RE.search(cleaned):
        return ""
    if NOISE_ONLY.match(cleaned):
        return ""
    if cleaned.startswith(CODE_START):
        return ""
    if cleaned.startswith(("@param", "@return", "@see", "@throws")):
        return ""
    # Reject bare dangling fragments (e.g. closing paren without opening paren).
    if cleaned.count(")") > cleaned.count("("):
        return ""
    return cleaned


def _close_balanced(text: str) -> str:
    """Drop any trailing unclosed parenthetical fragment so summaries never end mid-paren."""
    depth = 0
    last_zero_open = -1
    for i, ch in enumerate(text):
        if ch == "(":
            if depth == 0:
                last_zero_open = i
            depth += 1
        elif ch == ")" and depth > 0:
            depth -= 1
    if depth > 0 and last_zero_open >= 32:
        return text[:last_zero_open].rstrip(" ,;:-") + "…"
    return text


def _trim_at_sentence(text: str, limit: int = 210) -> str:
    if len(text) <= limit:
        return _close_balanced(text)
    # Prefer ending at a full sentence boundary outside parentheses within limit.
    window = text[:limit]
    depth = 0
    best_period = -1
    best_semi = -1
    for i, ch in enumerate(window):
        if ch == "(":
            depth += 1
        elif ch == ")" and depth > 0:
            depth -= 1
        elif depth == 0 and i + 1 < len(window) and window[i + 1] == " ":
            if ch == "." and i >= 48:
                best_period = i
            elif ch == ";" and i >= 48:
                best_semi = i
    if best_period >= 48:
        return window[:best_period + 1].strip()
    if best_semi >= 48:
        return window[:best_semi + 1].strip()
    # Otherwise break cleanly on a word boundary outside unclosed parens.
    space = window.rfind(" ")
    trimmed = (window[:space] if space >= 48 else window).rstrip(",;:- ") + "…"
    return _close_balanced(trimmed)


def _extract_python_docstring(lines: list[str], line_index: int, inv_id: str = "") -> str:
    """Extract the paragraph/clause containing [line_index] when inside a Python triple-quoted docstring."""
    in_doc = False
    quote = ""
    doc_start = -1
    for i, raw in enumerate(lines):
        s = raw.strip()
        if not in_doc:
            for q in ('"""', "'''"):
                if q in s:
                    if s.count(q) >= 2:
                        if i == line_index:
                            body = s.split(q, 2)[1].strip()
                            return _trim_at_sentence(_sanitize_summary(_pick_matching_sentence(body, inv_id)))
                    else:
                        in_doc = True
                        quote = q
                        doc_start = i
                    break
        else:
            if quote in s:
                if doc_start <= line_index <= i:
                    # Collect contiguous paragraph lines around line_index inside [doc_start..i].
                    start = line_index
                    while start > doc_start and lines[start - 1].strip():
                        start -= 1
                    end = line_index
                    while end < i and lines[end + 1].strip():
                        end += 1
                    parts = [lines[k].strip().replace(quote, "").strip() for k in range(start, end + 1)]
                    joined = " ".join(p for p in parts if p)
                    picked = _pick_matching_sentence(joined, inv_id)
                    return _trim_at_sentence(_sanitize_summary(picked) or _sanitize_summary(joined))
                in_doc = False
                quote = ""
                doc_start = -1
    return ""


def _split_top_level(text: str, sep_char: str) -> list[str]:
    parts: list[str] = []
    depth = 0
    start = 0
    for i, ch in enumerate(text):
        if ch == "(":
            depth += 1
        elif ch == ")" and depth > 0:
            depth -= 1
        elif depth == 0 and ch == sep_char and i + 1 < len(text) and text[i + 1] == " ":
            parts.append(text[start:i + 1].strip())
            start = i + 2
    tail = text[start:].strip()
    if tail:
        parts.append(tail)
    return parts


def _pick_matching_sentence(paragraph: str, inv_id: str) -> str:
    """When a multi-sentence or multi-clause paragraph discusses several invariants, prefer the piece naming [inv_id]."""
    if not inv_id or inv_id not in paragraph:
        return paragraph
    distinct_invs = set(INV_RE.findall(paragraph))
    if len(paragraph) <= 210 and len(distinct_invs) <= 1:
        return paragraph
    sentences = _split_top_level(paragraph, ".")
    for sent in sentences:
        if inv_id in sent and len(sent) >= 24:
            if len(set(INV_RE.findall(sent))) > 1:
                for clause in _split_top_level(sent, ";"):
                    if inv_id in clause and len(clause) >= 20:
                        return clause.rstrip(";").strip()
            return sent
    return paragraph


def extract_comment_paragraph(
    lines: list[str],
    line_index: int,
    is_markdown: bool,
    is_python: bool = False,
    inv_id: str = "",
) -> str:
    if is_markdown:
        raw = lines[line_index].strip().lstrip("-*# ").strip()
        return _trim_at_sentence(_sanitize_summary(raw))

    if is_python:
        py_doc = _extract_python_docstring(lines, line_index, inv_id=inv_id)
        if py_doc:
            return py_doc

    is_comment, current = _strip_comment_prefix(lines[line_index])
    if is_comment:
        # Walk backward/forward across contiguous comment lines belonging to the same paragraph/bullet.
        start = line_index
        while start > 0:
            _, cur_body = _strip_comment_prefix(lines[start])
            if cur_body.startswith("- "):
                break
            prev_s = lines[start - 1].strip()
            if not prev_s or prev_s == "*" or prev_s == "/**" or prev_s.startswith("*/"):
                break
            prev_c, prev_body = _strip_comment_prefix(lines[start - 1])
            if not prev_c or not prev_body or prev_body.startswith(("@param", "@return", "@see")):
                break
            if prev_s.endswith("*/"):
                break
            start -= 1
            if prev_body.startswith("- ") or lines[start].strip().startswith(("/**", "/*")):
                break
        end = line_index
        while end + 1 < len(lines):
            if lines[end].strip().endswith("*/"):
                break
            nxt_s = lines[end + 1].strip()
            if not nxt_s or nxt_s in ("*", "*/"):
                break
            nxt_c, nxt_body = _strip_comment_prefix(lines[end + 1])
            if not nxt_c or not nxt_body or nxt_body.startswith(("@param", "@return", "@see", "- ")):
                break
            end += 1
        parts = []
        for idx in range(start, end + 1):
            _, body = _strip_comment_prefix(lines[idx])
            if body:
                parts.append(body)
        raw_joined = " ".join(parts)
        picked = _pick_matching_sentence(raw_joined, inv_id)
        joined = _sanitize_summary(picked) or _sanitize_summary(raw_joined)
        if joined:
            return _trim_at_sentence(joined)
        # Never fall through to a chopped single-line `//` fragment when an entire comment block was rejected.
        return ""

    # Fallback: check trailing inline comment on the same line (e.g., `code // explanation (INV-123)`).
    if "//" in lines[line_index]:
        tail = lines[line_index].split("//", 1)[1].strip()
        cleaned = _sanitize_summary(tail)
        if cleaned:
            return _trim_at_sentence(cleaned)

    # Fallback: check immediately preceding comment line(s).
    for offset in (-1, -2):
        idx = line_index + offset
        if 0 <= idx < len(lines):
            c, _ = _strip_comment_prefix(lines[idx])
            if c:
                para = extract_comment_paragraph(lines, idx, is_markdown=False, is_python=is_python, inv_id=inv_id)
                if para:
                    return para
    return ""


def _summary_rank(summary: str, source_tier: int) -> tuple[int, int, int]:
    """Rank candidate summaries: production KDoc > docs > tests, complete sentences > short stubs."""
    if not summary:
        return (-1, 0, 0)
    low = summary.lower()
    is_stub = (
        low.startswith(("t-", "t0", "t1", "t2", "t3", "t4", "t5", "t6", "t7", "t8", "t9", "baseline ", "inv-"))
        or len(summary) < 28
    )
    complete = 1 if summary.endswith((".", "…")) else 0
    return (source_tier, 0 if is_stub else 1, complete * 1000 + min(len(summary), 180))


def is_test_path(rel_path: str) -> bool:
    return "/src/test/" in rel_path or "/src/androidTest/" in rel_path or rel_path.startswith("scripts/test_")


def _iter_repo_files(root: Path) -> list[Path]:
    try:
        out = subprocess.check_output(
            ["git", "-C", str(root), "ls-files", "--cached", "--others", "--exclude-standard", "-z"],
            stderr=subprocess.DEVNULL,
        )
        paths = [root / name for name in out.decode("utf-8", "replace").split("\0") if name]
        return sorted((p for p in paths if p.is_file()), key=lambda p: p.relative_to(root).as_posix())
    except (OSError, subprocess.CalledProcessError):
        return sorted((p for p in root.rglob("*") if p.is_file()), key=lambda p: p.relative_to(root).as_posix())


def collect_invariants(root: Path) -> dict[int, dict]:
    records: dict[int, dict] = {}
    for path in _iter_repo_files(root):
        rel = path.relative_to(root).as_posix()
        if not rel.startswith(("app/", "core/", "bbs/", "docs/", "scripts/")):
            continue
        if path.suffix not in (".kt", ".java", ".md", ".py"):
            continue
        if "build" in path.parts or "upstream" in path.parts or path.name == "INVARIANTS.md":
            continue
        is_md = path.suffix == ".md"
        is_test = is_test_path(rel)
        is_doc = rel.startswith(("docs/", "scripts/")) and not is_test
        source_tier = 2 if (not is_test and not is_doc) else (1 if is_doc else 0)
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
        for idx, line in enumerate(lines):
            line_no = idx + 1
            for match in INV_RE.finditer(line):
                num_part = match.group(1)
                hop_part = match.group(2)
                key: int | str = int(num_part) if num_part is not None else f"INV-{hop_part}"
                inv_id = f"INV-{num_part}" if num_part is not None else f"INV-{hop_part}"
                rec = records.setdefault(
                    key,
                    {
                        "id": inv_id,
                        "prod": {},
                        "tests": {},
                        "docs": {},
                        "summary": "",
                        "rank": (-1, 0, 0),
                    },
                )
                if is_doc:
                    rec["docs"].setdefault(rel, line_no)
                elif is_test:
                    rec["tests"].setdefault(rel, line_no)
                else:
                    rec["prod"].setdefault(rel, line_no)
                candidate = extract_comment_paragraph(
                    lines, idx, is_markdown=is_md, is_python=(path.suffix == ".py"), inv_id=inv_id,
                )
                rank = _summary_rank(candidate, source_tier)
                if rank > rec["rank"]:
                    rec["summary"] = candidate
                    rec["rank"] = rank
    return records


def primary_area(rec: dict) -> str:
    for bucket in (rec["prod"], rec["tests"], rec["docs"]):
        if bucket:
            return classify_area(sorted(bucket)[0])
    return "Docs, Build & Scripts (`docs`, `scripts`)"


def format_refs(refs: dict[str, int], limit: int = 3) -> str:
    ordered = sorted(refs.items())
    if not ordered:
        return "—"
    shown = [f"[{Path(path).name}:{line}](../{path}#L{line})" for path, line in ordered[:limit]]
    if len(ordered) > limit:
        shown.append(f"+{len(ordered) - limit} more")
    return ", ".join(shown)


def render_markdown(records: dict[int | str, dict]) -> str:
    by_area: dict[str, list[dict]] = defaultdict(list)
    for key in sorted(records, key=lambda k: (0, k, "") if isinstance(k, int) else (1, 0, str(k))):
        rec = records[key]
        by_area[primary_area(rec)].append(rec)

    area_order = [
        "Security (`core/security`)",
        "Persistence & Storage (`core/persistence`)",
        "Peer Transport & Relays (`core/peer`)",
        "Displays & Hardware (`core/hardware`)",
        "Themes (`core/theme`)",
        "Private BBS (`bbs`)",
        "Launcher App & UI (`app`)",
        "Docs, Build & Scripts (`docs`, `scripts`)",
    ]

    sections = []
    toc = []
    for area in area_order:
        items = by_area.get(area, [])
        if not items:
            continue
        anchor = re.sub(r"[^a-z0-9 -]", "", area.lower()).replace(" ", "-")
        toc.append(f"- [{area}](#{anchor}) ({len(items)} invariants)")
        rows = [
            f"## {area}",
            "",
            "| ID | Summary (from inline KDoc / comments) | Production / Docs | Tests |",
            "| --- | --- | --- | --- |",
        ]
        for rec in items:
            summary = CANONICAL_CONTRACT_SUMMARIES.get(rec["id"]) or rec["summary"] or "Enforced in referenced files"
            prod_and_docs = dict(rec["prod"])
            for k, v in rec["docs"].items():
                prod_and_docs.setdefault(k, v)
            prod_or_doc = format_refs(prod_and_docs)
            tests = format_refs(rec["tests"])
            rows.append(f"| `{rec['id']}` | {summary} | {prod_or_doc} | {tests} |")
        sections.append("\n".join(rows))

    total = len(records)
    with_prod = sum(1 for r in records.values() if r["prod"] or r["docs"])
    with_tests = sum(1 for r in records.values() if r["tests"])

    header = f"""# Public Engineering Invariant Index

Generated directly from the public repository by `scripts/generate_invariants_index.py`.

GoldenAge Retro uses inline `INV-xxx` tags in KDoc, comments, and tests to cross-reference behavioural and safety guarantees (for example, write ordering, fail-closed security gates, modal focus admission, and read-only game folder protection). This index maps every publicly referenced `INV-` ID in the repository to its plain-language summary, clickable enforcing source links, and verifying test links so contributors and auditors do not need any external register to understand why a guard exists.

- **Publicly indexed invariants:** {total:,} unique `INV-` IDs
- **Linked to production source or docs:** {with_prod:,}
- **Linked to public test files:** {with_tests:,}

See also [docs/DESIGN-RULES.md](DESIGN-RULES.md) for the high-level architectural promises behind these invariants.

## Contents

{chr(10).join(toc)}
"""
    return header + "\n" + "\n\n".join(sections) + "\n"


def parse_index_table(md_text: str) -> dict[str, tuple[str, str]]:
    """Extracts {INV-xxx: (section_area, summary)} from a rendered docs/INVARIANTS.md."""
    out: dict[str, tuple[str, str]] = {}
    area = ""
    for line in md_text.splitlines():
        if line.startswith("## "):
            area = line[3:].strip()
        elif line.startswith("| `INV-"):
            parts = [p.strip() for p in line.split("|")]
            if len(parts) >= 4:
                inv_id = parts[1].strip("`")
                out[inv_id] = (area, parts[2])
    return out


def check_stability_against_ref(root: Path, base_ref: str) -> list[str]:
    """Invariant-governance guard: prevents redefining or hijacking existing INV- IDs across commits."""
    proc = subprocess.run(
        ["git", "-C", str(root), "show", f"{base_ref}:docs/INVARIANTS.md"],
        capture_output=True,
        text=True,
        encoding="utf-8",
    )
    if proc.returncode != 0:
        return [f"could not read {base_ref}:docs/INVARIANTS.md for stability check"]
    old_map = parse_index_table(proc.stdout)
    new_md = render_markdown(collect_invariants(root))
    new_map = parse_index_table(new_md)
    errors: list[str] = []
    for inv_id, (old_area, old_summary) in old_map.items():
        if inv_id not in new_map:
            errors.append(f"{inv_id} disappeared compared to {base_ref} (never drop registered invariants silently)")
            continue
        new_area, _ = new_map[inv_id]
        if new_area != old_area:
            errors.append(
                f"{inv_id} moved domain area from {old_area!r} to {new_area!r} since {base_ref} "
                f"(possible ID reuse/collision — mint a fresh INV- ID instead)"
            )
    return errors


def check_freshness(root: Path) -> list[str]:
    target = root / "docs/INVARIANTS.md"
    if not target.is_file():
        return ["missing docs/INVARIANTS.md (run scripts/generate_invariants_index.py --write)"]
    expected = render_markdown(collect_invariants(root))
    actual = target.read_text(encoding="utf-8").replace("\r\n", "\n")
    if actual != expected:
        return ["docs/INVARIANTS.md is out of date (run scripts/generate_invariants_index.py --write)"]
    parsed = parse_index_table(actual)
    contract_errors: list[str] = []
    for inv_id, expected_sha in PINNED_CONTRACT_SUMMARY_SHA256.items():
        entry = parsed.get(inv_id)
        if entry is None:
            contract_errors.append(f"{inv_id} missing from docs/INVARIANTS.md")
            continue
        actual_sha = hashlib.sha256(entry[1].encode("utf-8")).hexdigest()
        if actual_sha != expected_sha:
            contract_errors.append(
                f"{inv_id} canonical summary drifted (sha256={actual_sha[:12]} != pinned {expected_sha[:12]}): "
                f"{entry[1]!r}"
            )
    return contract_errors


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--write", action="store_true", help="Write docs/INVARIANTS.md")
    parser.add_argument("--check", action="store_true", help="Verify docs/INVARIANTS.md matches tracked source")
    parser.add_argument(
        "--check-stability",
        metavar="GIT_REF",
        default=None,
        help="Verify no existing INV- ID disappeared or changed domain area relative to GIT_REF",
    )
    args = parser.parse_args(argv)
    if args.check or args.check_stability:
        errors = check_freshness(ROOT) if args.check else []
        if args.check_stability:
            errors.extend(check_stability_against_ref(ROOT, args.check_stability))
        for err in errors:
            print(f"FAIL invariants index: {err}")
        if not errors:
            print("PASS invariants index: freshness and ID stability verified")
        return 1 if errors else 0
    records = collect_invariants(ROOT)
    text = render_markdown(records)
    if args.write:
        OUTPUT.write_text(text, encoding="utf-8", newline="\n")
        print(f"WROTE — docs/INVARIANTS.md ({len(records):,} unique public INV- IDs)")
    else:
        sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
