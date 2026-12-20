# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Deterministically regenerate docs/CODE-METRICS.md from tracked public source.

Structural metrics come from the public checkout. The Build 45 attribution
snapshot uses fixed aggregates and never reads private history at build time.
"""

import argparse
from datetime import date
import json
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "docs/CODE-METRICS.md"

FIRST_PARTY_MODULES = (
    "app",
    "bbs",
    "bbs/android",
    "core/hardware",
    "core/peer",
    "core/persistence",
    "core/security",
    "core/theme",
)
DIAGNOSTIC_MODULES = (
    "tools/faulty-emulator",
    "tools/untrusted-probe",
)
PROD_SETS = ("main", "debug", "release")
LANG_BY_EXT = {
    ".kt": "Kotlin",
    ".xml": "XML",
    ".js": "JavaScript",
    ".css": "CSS",
    ".html": "HTML",
}


def read_text(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="replace")


def line_count(path: Path) -> int:
    return len(read_text(path).splitlines())


def _tracked_files(root: Path) -> set[str] | None:
    try:
        out = subprocess.check_output(
            ["git", "-C", str(root), "ls-files", "--cached", "--others", "--exclude-standard", "-z"],
            stderr=subprocess.DEVNULL,
        )
        return {name for name in out.decode("utf-8", "replace").split("\0") if name}
    except (OSError, subprocess.CalledProcessError):
        return None


def iter_source_files(root: Path, mod: str, source_sets: tuple[str, ...], tracked: set[str] | None):
    src = root / mod / "src"
    if not src.is_dir():
        return
    for sset in source_sets:
        base = src / sset
        if not base.is_dir():
            continue
        for path in sorted(base.rglob("*")):
            if not path.is_file():
                continue
            rel = path.relative_to(root).as_posix()
            if tracked is not None and rel not in tracked:
                continue
            parts = path.parts
            if "build" in parts or "upstream" in parts or "assets" in parts:
                continue
            if path.suffix.lower() in LANG_BY_EXT:
                yield path


def count_kotlin_declarations(files: list[Path]) -> tuple[int, int, int, int]:
    classes = objects = interfaces = composables = 0
    class_re = re.compile(
        r"^\s*(?:(?:public|internal|private|protected|abstract|open|final|sealed|data|enum|inner|value|annotation)\s+)*class\s+[A-Za-z_]",
        re.M,
    )
    obj_re = re.compile(
        r"^\s*(?:(?:public|internal|private|protected|data)\s+)*object\s+[A-Za-z_]",
        re.M,
    )
    iface_re = re.compile(
        r"^\s*(?:(?:public|internal|private|protected|sealed|fun)\s+)*interface\s+[A-Za-z_]",
        re.M,
    )
    comp_re = re.compile(r"@Composable\b")
    for path in files:
        if path.suffix != ".kt":
            continue
        text = read_text(path)
        classes += len(class_re.findall(text))
        objects += len(obj_re.findall(text))
        interfaces += len(iface_re.findall(text))
        composables += len(comp_re.findall(text))
    return classes, objects, interfaces, composables


def count_test_methods(files: list[Path]) -> int:
    test_re = re.compile(r"@Test\b")
    return sum(len(test_re.findall(read_text(p))) for p in files if p.suffix == ".kt")


def discover_gradle_modules(root: Path) -> tuple[int, int, int, int, int, tuple[str, ...], tuple[str, ...]]:
    """Parse included modules from settings.gradle.kts and classify Android vs JVM modules."""
    settings_path = root / "settings.gradle.kts"
    if not settings_path.is_file():
        return (11, 8, 1, 2, 5, FIRST_PARTY_MODULES, DIAGNOSTIC_MODULES)
    settings_text = read_text(settings_path)
    modules = []
    for m in re.finditer(r'include\(([^)]+)\)', settings_text):
        for item in re.findall(r'"(:[^"]+)"', m.group(1)):
            modules.append(item)
    modules = list(dict.fromkeys(modules))
    diag_paths = tuple(mod.lstrip(":").replace(":", "/") for mod in modules if mod.startswith(":tools:"))
    fp_paths = tuple(
        mod.lstrip(":").replace(":", "/")
        for mod in modules
        if not mod.startswith(":tools:") and mod != ":core:sqlite"
    )
    diagnostic = len(diag_paths)
    source_derived = sum(1 for mod in modules if mod == ":core:sqlite")
    first_party = len(fp_paths)
    android_prod = 0
    android_plugin_tokens = (
        "com.android.application",
        "com.android.library",
        "libs.plugins.android.application",
        "libs.plugins.android.library",
    )
    for mod in modules:
        if mod.startswith(":tools:"):
            continue
        rel = mod.lstrip(":").replace(":", "/")
        gradle_file = root / rel / "build.gradle.kts"
        if gradle_file.is_file():
            txt = read_text(gradle_file)
            if any(tok in txt for tok in android_plugin_tokens):
                android_prod += 1
    return (len(modules), first_party, source_derived, diagnostic, android_prod, fp_paths, diag_paths)


def parse_emulator_coverage(root: Path) -> tuple[int, int, int, str]:
    """Extract qualified/cataloged/inventory counts and review version directly from docs/EMULATOR-CONNECTORS.md."""
    path = root / "docs/EMULATOR-CONNECTORS.md"
    if not path.is_file():
        return (0, 0, 0, "unrecorded")
    text = read_text(path)
    qualified_m = re.search(r"Successful Android handoff/return tests[^|]*\|\s*(\d+)\s*\|", text)
    cataloged_m = re.search(r"connectors for \*\*(\d+) distinct Android app packages\*\*", text)
    inventory_m = re.search(r"Total reviewed inventory\*\*\s*\|\s*\*\*(\d+)\*\*", text)
    reviewed_m = re.search(r"against GoldenAge Retro \*\*([^*]+)\*\* source", text)
    return (
        int(qualified_m.group(1)) if qualified_m else 0,
        int(cataloged_m.group(1)) if cataloged_m else 0,
        int(inventory_m.group(1)) if inventory_m else 0,
        reviewed_m.group(1) if reviewed_m else "unrecorded",
    )


def count_registered_migrations(root: Path, tracked: set[str] | None) -> int:
    """Count explicit Room Migration(from, to) definitions in core/persistence/src/main."""
    base = root / "core/persistence/src/main"
    if not base.is_dir():
        return 0
    mig_re = re.compile(
        r"\b(?:object|class)\b[^\n]*?:\s*Migration\s*\(\s*([^,)\n]+)\s*,\s*([^)\n]+)\s*\)"
    )
    pairs: set[tuple[str, str]] = set()
    for p in sorted(base.rglob("*.kt")):
        rel = p.relative_to(root).as_posix()
        if tracked is not None and rel not in tracked:
            continue
        for m in mig_re.finditer(read_text(p)):
            pairs.add((m.group(1).strip(), m.group(2).strip()))
    return len(pairs)


def collect_metrics(root: Path) -> dict:
    tracked = _tracked_files(root)
    app_gradle = read_text(root / "app/build.gradle.kts")
    version_name = re.search(r'versionName\s*=\s*"([^"]+)"', app_gradle).group(1)
    version_code = int(re.search(r"versionCode\s*=\s*(\d+)", app_gradle).group(1))
    min_sdk = int(re.search(r"minSdk\s*=\s*(\d+)", app_gradle).group(1))
    target_sdk = int(re.search(r"targetSdk\s*=\s*(\d+)", app_gradle).group(1))

    total_mods, fp_mods, sd_mods, diag_mods, android_prod_mods, fp_module_paths, diag_module_paths = (
        discover_gradle_modules(root)
    )

    prod_files: list[Path] = []
    lang_lines = {lang: 0 for lang in LANG_BY_EXT.values()}
    for mod in fp_module_paths:
        for f in iter_source_files(root, mod, PROD_SETS, tracked):
            prod_files.append(f)
            lang_lines[LANG_BY_EXT[f.suffix.lower()]] += line_count(f)

    jvm_test_files: list[Path] = []
    android_test_files: list[Path] = []
    for mod in (*fp_module_paths, "core/sqlite"):
        jvm_test_files.extend(iter_source_files(root, mod, ("test",), tracked))
        android_test_files.extend(iter_source_files(root, mod, ("androidTest",), tracked))

    diag_files: list[Path] = []
    for mod in diag_module_paths:
        diag_files.extend(iter_source_files(root, mod, PROD_SETS, tracked))

    prod_total_lines = sum(lang_lines.values())
    jvm_test_lines = sum(line_count(f) for f in jvm_test_files)
    android_test_lines = sum(line_count(f) for f in android_test_files)
    test_total_lines = jvm_test_lines + android_test_lines
    diag_total_lines = sum(line_count(f) for f in diag_files)

    classes, objects, interfaces, composables = count_kotlin_declarations(prod_files)

    jvm_tests = count_test_methods(jvm_test_files)
    android_tests = count_test_methods(android_test_files)
    security_tests = count_test_methods(
        [f for f in jvm_test_files + android_test_files if "core/security" in f.as_posix()]
    )
    attack_tests = count_test_methods(
        [f for f in android_test_files if any(k in f.name for k in ("Attack", "Abuse", "Untrusted", "Probe", "Hostile"))]
    )

    # Room schema, entities, DAOs, migrations
    store_db = read_text(root / "core/persistence/src/main/java/com/goldenageretro/persistence/StoreDatabase.kt")
    db_version = int(re.search(r"version\s*=\s*(\d+)", store_db).group(1))
    entity_count = sum(
        len(re.findall(r"@Entity\b", read_text(f)))
        for f in prod_files
        if "core/persistence" in f.as_posix() and f.suffix == ".kt"
    )
    dao_count = sum(
        len(re.findall(r"@Dao\b", read_text(f)))
        for f in prod_files
        if "core/persistence" in f.as_posix() and f.suffix == ".kt"
    )
    migrations_dir = root / "core/persistence/schemas/com.goldenageretro.persistence.StoreDatabase"
    schema_versions = len(list(migrations_dir.glob("*.json"))) if migrations_dir.is_dir() else db_version
    migrations_count = count_registered_migrations(root, tracked)

    # Public INV- references (tracked files only when inside git)
    invariants = set()
    for base in ("app", "core", "bbs", "docs", "scripts"):
        p = root / base
        if not p.is_dir():
            continue
        for f in p.rglob("*"):
            if not f.is_file() or f.suffix not in (".kt", ".java", ".md", ".py"):
                continue
            rel = f.relative_to(root).as_posix()
            if tracked is not None and rel not in tracked:
                continue
            if "build" in f.parts or "upstream" in f.parts or f.name == "INVARIANTS.md":
                continue
            invariants.update(re.findall(r"\bINV-\d+\b", read_text(f)))

    # MediaKind count (scan all production Kotlin files under app/src/main, e.g. art/FrontEndMedia.kt)
    media_kinds = 0
    for mk in sorted((root / "app/src/main").rglob("*.kt")):
        m = re.search(r"enum\s+class\s+MediaKind\b[^{]*\{([^}]+)\}", read_text(mk), re.S)
        if m:
            body = re.sub(r"/\*.*?\*/", "", m.group(1), flags=re.S)
            body = re.sub(r"//[^\n]*", "", body)
            entries = [x.strip().split("(")[0].strip() for x in body.split(";", 1)[0].split(",") if x.strip()]
            entries = [e for e in entries if re.match(r"^[A-Z][A-Z0-9_]*$", e)]
            if entries:
                media_kinds = len(entries)
                break

    manifest_surface = json.loads(read_text(root / "config/manifest-surface.json"))
    permissions_count = len(manifest_surface.get("reviewed_permissions", []))

    sbom = json.loads(read_text(root / "config/sbom-release-runtime.json"))
    components = sbom.get("components", [])
    maven_components = [c for c in components if not c.get("bom-ref", "").startswith("native:")]
    native_components = [c for c in components if c.get("bom-ref", "").startswith("native:")]
    maven_groups = {c.get("group", "") for c in maven_components if c.get("group")}

    platform_table = read_text(root / "docs/critical/PLATFORM-TABLE.md")
    platform_entries = sum(1 for ln in platform_table.splitlines() if re.match(r"^\|\s*`[a-z0-9_-]+`\s*\|", ln))

    emu_qualified, emu_cataloged, emu_inventory, emu_reviewed = parse_emulator_coverage(root)

    has_peer = any("core/peer/" in f.as_posix() for f in prod_files)
    has_bbs = any(f.as_posix().startswith((root / "bbs").as_posix()) for f in prod_files)
    has_controller = any("Controller" in f.name for f in prod_files)

    return {
        "version_name": version_name,
        "version_code": version_code,
        "min_sdk": min_sdk,
        "target_sdk": target_sdk,
        "prod_files": len(prod_files),
        "prod_lines": prod_total_lines,
        "lang_lines": lang_lines,
        "jvm_test_files": len(jvm_test_files),
        "android_test_files": len(android_test_files),
        "test_files": len(jvm_test_files) + len(android_test_files),
        "test_lines": test_total_lines,
        "diag_files": len(diag_files),
        "diag_lines": diag_total_lines,
        "ratio": test_total_lines / prod_total_lines if prod_total_lines else 0.0,
        "classes": classes,
        "objects": objects,
        "interfaces": interfaces,
        "composables": composables,
        "total_mods": total_mods,
        "fp_mods": fp_mods,
        "sd_mods": sd_mods,
        "diag_mods": diag_mods,
        "android_prod_mods": android_prod_mods,
        "db_version": db_version,
        "schema_versions": schema_versions,
        "entity_count": entity_count,
        "dao_count": dao_count,
        "migrations_count": migrations_count,
        "public_invariants": len(invariants),
        "jvm_tests": jvm_tests,
        "android_tests": android_tests,
        "public_tests": jvm_tests + android_tests,
        "security_tests": security_tests,
        "attack_tests": attack_tests,
        "platform_entries": platform_entries,
        "emu_qualified": emu_qualified,
        "emu_cataloged": emu_cataloged,
        "emu_inventory": emu_inventory,
        "emu_reviewed": emu_reviewed,
        "media_kinds": media_kinds,
        "permissions_count": permissions_count,
        "maven_identities": len(maven_components),
        "maven_groups": len(maven_groups),
        "native_entries": len(native_components),
        "has_peer": has_peer,
        "has_bbs": has_bbs,
        "has_controller": has_controller,
    }


def build45_attribution() -> str:
    # Historical totals stay tied to the signed revision as the checkout evolves.
    counts = (
        ("Codex", 93_829),
        ("Gemini / Antigravity", 92_850),
        ("Claude", 58_847),
        ("Unattributed", 1_777),
    )
    total = sum(lines for _, lines in counts)
    rows = "\n".join(
        f"| {agent} | {lines:,} | {lines / total:.2%} |" for agent, lines in counts
    )
    return f"""## Production code attribution · Build 45

Doug Trier developed GoldenAge Retro with AI assistance. This snapshot links each surviving production line in [Build 45](https://github.com/DougTrier/GoldenAge-Retro/commit/0c7f7177bd1d36ebce7401b0829666caa582345b) to the agent associated with its last recorded change.

| Agent associated with the change | Surviving lines | Share |
| --- | ---: | ---: |
{rows}
| **Total** | **{total:,}** | **100%** |

The analysis followed 2,283 commits across three application histories, carrying unchanged lines across repository handoffs. It used local command records for Codex and Gemini and commit co-author credits for Claude. Branch names alone were insufficient. A commit can combine work from several people or tools, so these estimates cannot establish individual authorship, effort or ownership.

The {total:,}-line sample covers production Kotlin, Java, C/C++ and JavaScript, including the vinyl engine. It excludes blank lines, common comment lines, tests, debug code, tools, bundled upstream code, markup and stylesheets. Its scope differs from the physical line count above. Percentages are rounded independently.

The public generator preserves these historical totals. Reconstructing the attribution requires earlier repositories and private session records."""


def render_markdown(m: dict, updated: str) -> str:
    lang_rows = []
    for lang, count in sorted(m["lang_lines"].items(), key=lambda kv: (-kv[1], kv[0])):
        pct = (count / m["prod_lines"] * 100.0) if m["prod_lines"] else 0.0
        lang_rows.append(f"| {lang} | {count:,} | {pct:.2f}% |")
    lang_table = "\n".join(lang_rows)
    yn = lambda flag: "Yes" if flag else "No"

    return f"""# Code Metrics

Updated: {updated} (Version {m['version_name']} · build {m['version_code']}; generated via `scripts/generate_code_metrics.py`)

**Application source: {m['prod_lines']:,} lines.**

| Language | Lines | Percentage |
| --- | ---: | ---: |
{lang_table}

Physical lines, including comments and blanks, in tracked first-party production source (`main`/`debug`/`release`). Excludes tests, tools, generated/vendor code, assets and documentation. Percentages are rounded.

{build45_attribution()}

## Structure and scale

Deterministic structural counts generated directly from tracked public source for Version {m['version_name']} (build {m['version_code']}). Every figure below is reproducible by running `python scripts/generate_code_metrics.py` on a clean checkout. Not a behaviour, quality, compatibility or release-readiness certificate.

| Category | Metric | Measure | Notes |
| --- | --- | ---: | --- |
| Source | Production source | {m['prod_files']:,} files, {m['prod_lines']:,} lines | Tracked first-party `main`/`debug`/`release` |
| Source | Public test source | {m['test_files']:,} files, {m['test_lines']:,} lines | JVM {m['jvm_test_files']:,}, Android {m['android_test_files']:,} |
| Source | Diagnostic source | {m['diag_files']:,} files, {m['diag_lines']:,} lines | Counted separately, never shipped (`tools/`) |
| Source | Test-to-production ratio | {m['ratio']:.2f}x | Public test lines / first-party production lines |
| Kotlin | Named declarations | {m['classes']:,} classes, {m['objects']:,} objects, {m['interfaces']:,} interfaces | Anonymous objects excluded |
| Kotlin | Composable functions | {m['composables']:,} | `@Composable` annotations in production Kotlin |
| Modules | Gradle modules | {m['total_mods']} total | {m['fp_mods']} first-party, {m['sd_mods']} source-derived (`:core:sqlite`), {m['diag_mods']} diagnostic |
| Modules | Android-kind modules | {m['android_prod_mods']} | Production Android modules (`com.android.*` plugins) |
| Persistence | Room database | version {m['db_version']} | `StoreDatabase`; {m['entity_count']} `@Entity`, {m['dao_count']} `@Dao`, {m['schema_versions']} exported schemas |
| Persistence | Registered migrations | {m['migrations_count']} | Explicit `Migration(...)` definitions in `core/persistence` |
| Invariants | Publicly referenced invariants | {m['public_invariants']:,} unique IDs | Indexed with clickable file links in [docs/INVARIANTS.md](INVARIANTS.md) |
| Tests | Public declared `@Test` methods | {m['public_tests']:,} total | JVM {m['jvm_tests']:,} (run in CI; ~30 environment-gated `assumeTrue` skips), Android {m['android_tests']:,} (CI runs an API 34 emulator smoke subset) |
| Tests | Security & attack subsets | {m['security_tests']:,} security, {m['attack_tests']:,} attack/abuse | Overlap with public declared tests [1] |
| Platform | Android API range | API {m['min_sdk']}..{m['target_sdk']} | `minSdk`..`targetSdk` declared in `app/build.gradle.kts` |
| Platform | Platform table | {m['platform_entries']} entries | Distinct literal IDs ([table](critical/PLATFORM-TABLE.md)) |
| Platform | Emulator coverage | {m['emu_qualified']} qualified / {m['emu_cataloged']} cataloged | Across {m['emu_inventory']} inventory packages (reviewed at {m['emu_reviewed']}; [qualified](QUALIFIED-EMULATORS.md), [catalog](EMULATOR-CONNECTORS.md)) |
| Integration | Media roles | {m['media_kinds']} kinds | `MediaKind` enum |
| Integration | Manifest permissions | {m['permissions_count']} | Unique production permissions (`config/manifest-surface.json`) |
| Integration | Third-party runtime dependencies | {m['maven_identities']} identities, {m['maven_groups']} groups, {m['native_entries']} native | CycloneDX SBOM (`config/sbom-release-runtime.json`) [2] |
| Integration | Project-owned source presence | Peer: {yn(m['has_peer'])}, BBS: {yn(m['has_bbs'])}, Controller: {yn(m['has_controller'])} | Bound first-party source [3] |

[1] Security tests in `core/security`; attack tests in named Android suites (`*Attack*`, `*Abuse*`, `*Untrusted*`, `*Probe*`, `*Hostile*`).
[2] Maven identities/groups and native entries from the runtime SBOM; no candidate binding.
[3] Verifies presence of first-party source files; does not certify feature completeness.
"""


def _strip_date(text: str) -> str:
    return re.sub(r"^Updated: \d{4}-\d{2}-\d{2} ", "Updated: <date> ", text.replace("\r\n", "\n"), count=1, flags=re.M)


def check_freshness(root: Path) -> list[str]:
    target = root / "docs/CODE-METRICS.md"
    if not target.is_file():
        return ["missing docs/CODE-METRICS.md (run scripts/generate_code_metrics.py --write)"]
    expected = render_markdown(collect_metrics(root), "0000-00-00")
    actual = target.read_text(encoding="utf-8")
    if _strip_date(actual) != _strip_date(expected):
        return ["docs/CODE-METRICS.md is out of date (run scripts/generate_code_metrics.py --write)"]
    return []


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--write", action="store_true", help="Write docs/CODE-METRICS.md")
    parser.add_argument("--check", action="store_true", help="Verify docs/CODE-METRICS.md matches tracked source")
    parser.add_argument("--date", default=date.today().isoformat(), help="Override Updated date (YYYY-MM-DD)")
    args = parser.parse_args(argv)
    if args.check:
        errors = check_freshness(ROOT)
        for err in errors:
            print(f"FAIL code metrics: {err}")
        if not errors:
            print("PASS code metrics: docs/CODE-METRICS.md matches tracked source")
        return 1 if errors else 0
    metrics = collect_metrics(ROOT)
    text = render_markdown(metrics, args.date)
    if args.write:
        OUTPUT.write_text(text, encoding="utf-8", newline="\n")
        print(
            f"WROTE — docs/CODE-METRICS.md (Version {metrics['version_name']} · build {metrics['version_code']}, "
            f"{metrics['prod_lines']:,} prod lines, {metrics['public_tests']:,} public @Test methods)"
        )
    else:
        sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
