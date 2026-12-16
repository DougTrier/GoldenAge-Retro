# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Deterministic behavioral gate closing gate-blind defect classes (INV-GB-01..INV-GB-20).

Unlike static grep/style checks, this gate executes REAL runtime behavioral checks:
1. In-memory SQLite replays of production schema and SQL queries extracted directly from
   `HopNetworkIndexDb.kt` (album-preserving browse paging, root-scoped queries, exact paired
   Discover lookups with short names outranking competing prefix volume, and interrupted
   scan generation recovery).
2. Compiled JVM runtime behavioral regression suite (`GateBlindBehavioralRegressionTest`)
   verifying all 20 `INV-GB-01`..`INV-GB-20` runtime contracts via JUnit XML receipt.
"""

from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import sys
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]
INDEX_DB_KT = ROOT / "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkIndexDb.kt"
TEST_CLASS = "com.goldenageretro.launcher.GateBlindBehavioralRegressionTest"
JUNIT_XML = ROOT / f"app/build/test-results/testDebugUnitTest/TEST-{TEST_CLASS}.xml"


def _extract_ddls(src: str) -> tuple[list[str], list[str]]:
    tables = re.findall(r"CREATE TABLE IF NOT EXISTS net_.*?\n\s*\)", src, re.S)
    indexes = re.findall(r'"(CREATE INDEX IF NOT EXISTS idx_net_tracks[^"]+)"', src)
    if not tables:
        raise AssertionError("Failed to extract net_* CREATE TABLE DDL from HopNetworkIndexDb.kt")
    return tables, indexes


def _init_memory_db(src: str) -> sqlite3.Connection:
    tables, indexes = _extract_ddls(src)
    db = sqlite3.connect(":memory:")
    for ddl in tables:
        db.execute(ddl)
    for ddl in indexes:
        db.execute(ddl)
    return db


def _insert_track(db: sqlite3.Connection, values: dict[str, object]) -> None:
    cols = list(db.execute("PRAGMA table_info(net_tracks)"))
    row = [values.get(c[1], "" if c[2] == "TEXT" else 0) for c in cols]
    db.execute("INSERT INTO net_tracks VALUES (" + ",".join("?" * len(row)) + ")", row)


def verify_sqlite_browse_and_discover(src: str) -> None:
    """Replays production HopNetworkIndexDb SQL for INV-GB-12 (paging/root filter) and INV-GB-13 (Discover)."""
    db = _init_memory_db(src)
    for i in range(1999):
        _insert_track(
            db,
            {
                "root_id": "R",
                "canonical_key": f"track{i:05d}",
                "file_name": f"track{i:05d}.flac",
                "album_key": f"a{i:05d}",
                "title_norm": f"summer air mix {i}" if i < 40 else "fixture",
                "artist_norm": "other",
                "root_specificity": 20,
            },
        )
    # Split 2-track album right across the 2,000-row boundary on lower-specificity root S.
    _insert_track(
        db,
        {
            "root_id": "S",
            "canonical_key": "part1",
            "file_name": "01-part1.flac",
            "album_key": "middle",
            "title_norm": "sample one",
            "artist_norm": "other",
            "root_specificity": 10,
        },
    )
    _insert_track(
        db,
        {
            "root_id": "S",
            "canonical_key": "part2",
            "file_name": "02-part2.flac",
            "album_key": "middle",
            "title_norm": "sample two",
            "artist_norm": "other",
            "root_specificity": 10,
        },
    )
    _insert_track(
        db,
        {
            "root_id": "S",
            "canonical_key": "exact",
            "file_name": "summer.flac",
            "album_key": "z_exact",
            "title_norm": "summer air",
            "artist_norm": "autumn field",
            "root_specificity": 10,
        },
    )
    _insert_track(
        db,
        {
            "root_id": "S",
            "canonical_key": "u2_exact",
            "file_name": "u2.flac",
            "album_key": "z_u2",
            "title_norm": "with or without you",
            "artist_norm": "u2",
            "root_specificity": 10,
        },
    )
    _insert_track(
        db,
        {
            "root_id": "S",
            "canonical_key": "go_exact",
            "file_name": "go.flac",
            "album_key": "z_go",
            "title_norm": "go",
            "artist_norm": "autumn field",
            "root_specificity": 10,
        },
    )

    # 1. INV-GB-12: Verify root-scoped filtering in SQLite surfaces late root S immediately!
    page_sql = next(
        q for q in re.findall(r'"(SELECT \* FROM net_tracks WHERE root_id IN [^"]+)"', src)
        if "ORDER BY album_key ASC" in q
    )
    dedup_match = re.search(r'"( AND NOT EXISTS [^"]+)"', src)
    if not dedup_match:
        raise AssertionError("Failed to extract dedupClause from HopNetworkIndexDb.kt")
    dedup_clause = dedup_match.group(1)

    single_root_sql = page_sql.replace("$placeholders", "?").replace("$dedupClause", "")
    root_s_rows = list(db.execute(single_root_sql, ("S", 2000, 0)))
    root_s_keys = [r[1] for r in root_s_rows]
    if "part1" not in root_s_keys or "part2" not in root_s_keys or "exact" not in root_s_keys:
        raise AssertionError(f"INV-GB-12 FAIL: root-scoped query missed rows from late root S: {root_s_keys}")

    # 2. INV-GB-12: Verify album-boundary extension logic (`queryTracksForAlbum`) keeps split album intact.
    album_sql = next(
        q for q in re.findall(r'"(SELECT \* FROM net_tracks WHERE album_key = \?[^"]+)"', src)
    )
    two_root_sql = page_sql.replace("$placeholders", "?,?").replace(
        "$dedupClause", dedup_clause.replace("$placeholders", "?,?")
    )
    cap_match = re.search(r"DEFAULT_UI_TRACK_WINDOW\s*=\s*(\d+)", src)
    if not cap_match:
        raise AssertionError("DEFAULT_UI_TRACK_WINDOW not found")
    cap = int(cap_match.group(1))
    raw_page = list(db.execute(two_root_sql, ("R", "S", "R", "S", cap + 1, 0)))
    if len(raw_page) <= cap:
        raise AssertionError("Synthetic fixture expected more than DEFAULT_UI_TRACK_WINDOW rows")
    # Row cap-1 is part1 (album middle) and row cap is part2 (album middle) -> extension pulls full album!
    col_names = [d[0] for d in db.execute("SELECT * FROM net_tracks LIMIT 0").description]
    alb_col = col_names.index("album_key")
    ck_col = col_names.index("canonical_key")
    boundary_album = raw_page[cap - 1][alb_col]
    if raw_page[cap][alb_col] != boundary_album:
        raise AssertionError("Synthetic fixture did not place split album across boundary")
    ext_sql = album_sql.replace("$placeholders", "?,?").replace(
        "$dedupClause", dedup_clause.replace("$placeholders", "?,?")
    )
    full_album_keys = [r[ck_col] for r in db.execute(ext_sql, (boundary_album, "R", "S", "R", "S"))]
    if full_album_keys != ["part1", "part2"]:
        raise AssertionError(f"INV-GB-12 FAIL: boundary album completion returned {full_album_keys}")

    # 3. INV-GB-13: Verify Phase 0 exact paired query exists and finds exact, U2, and Go even at LIMIT 1!
    phase0_where = "(title_norm = ? AND artist_norm = ?) OR (title_norm = ? AND artist_norm = ?)"
    if phase0_where not in src:
        raise AssertionError("INV-GB-13 FAIL: Phase 0 exact paired SQL predicate missing in HopNetworkIndexDb.kt")
    search_sql = next(
        q for q in re.findall(r'"(SELECT \* FROM net_tracks WHERE root_id IN \(\$rootPlaceholders\)[^"]+)"', src)
    ).replace("$rootPlaceholders", "?,?").replace("$whereClause", phase0_where)

    for (t_a, t_b, want_key) in [
        ("summer air", "autumn field", "exact"),
        ("u2", "with or without you", "u2_exact"),
        ("go", "autumn field", "go_exact"),
    ]:
        hits = list(db.execute(search_sql, ("R", "S", t_a, t_b, t_b, t_a, 1)))
        hit_keys = [r[ck_col] for r in hits]
        if hit_keys != [want_key]:
            raise AssertionError(f"INV-GB-13 FAIL: paired lookup ({t_a}, {t_b}) returned {hit_keys}, expected [{want_key}]")


def verify_sqlite_interrupted_scan_recovery(src: str) -> None:
    """Replays Astra Probe S4 on production HopNetworkIndexDb schema & predicates (R04 / INV-GB-14)."""
    db = _init_memory_db(src)
    for k, g in [("A", 2), ("B", 1)]:
        _insert_track(db, {"root_id": "R", "folder_path": "Album", "canonical_key": k, "scan_gen": g})
    db.execute("INSERT INTO net_folders VALUES('R', 'Album', 20, 0, 1, 2)")
    db.execute(
        "INSERT INTO net_scan_checkpoints(root_id,scan_gen,folders_visited,tracks_seen,completed,completed_gen,updated_ms) "
        "VALUES('R', 2, 20, 1, 0, 1, 1)"
    )

    def pick(prefix: str) -> str:
        return next(s for s in re.findall(r'"([^"]*)"', src) if s.startswith(prefix))

    prev = db.execute(pick("SELECT completed, completed_gen"), ("R",)).fetchone()
    if prev != (0, 1):
        raise AssertionError(f"S4 FAIL: unexpected prior checkpoint {prev}")
    certified = db.execute(pick("SELECT folder_path, mtime_ms"), ("R", 1)).fetchall()
    if certified != []:
        raise AssertionError(f"S4 FAIL: interrupted folder gen=2 leaked into certified gen=1 cache: {certified}")
    db.execute(pick("UPDATE net_tracks SET scan_gen = ?, folder_path"), (3, "Album", "A", "music", "NAS", None, None, None, "R", "A"))
    del_where = re.search(r'db\.delete\("net_tracks",\s*"([^"]*scan_gen < [^"]*)"', src)
    if not del_where:
        raise AssertionError("S4 FAIL: net_tracks prune predicate not found")
    db.execute("DELETE FROM net_tracks WHERE " + del_where.group(1), ("R", 3))
    remaining = db.execute("SELECT canonical_key, scan_gen FROM net_tracks").fetchall()
    if remaining != [("A", 3)]:
        raise AssertionError(f"S4 FAIL: stale row survived refresh: {remaining}")


def _resolve_build_env() -> dict[str, str]:
    env = os.environ.copy()
    if not env.get("JAVA_HOME") or not (Path(env["JAVA_HOME"]) / "bin").is_dir():
        candidates: list[Path] = []
        pf = os.environ.get("ProgramFiles")
        if pf:
            candidates.append(Path(pf) / "Android/Android Studio/jbr")
        candidates.extend([
            Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home"),
            Path("/usr/lib/jvm/java-21-openjdk-amd64"),
            Path("/usr/lib/jvm/java-17-openjdk-amd64"),
        ])
        for cand in candidates:
            if (cand / "bin").is_dir():
                env["JAVA_HOME"] = str(cand)
                break
    if not env.get("ANDROID_HOME"):
        local_props = ROOT / "local.properties"
        if local_props.is_file():
            for ln in local_props.read_text(encoding="utf-8", errors="replace").splitlines():
                if ln.strip().startswith("sdk.dir="):
                    sdk = ln.split("=", 1)[1].strip().replace("\\:", ":").replace("\\\\", "\\")
                    if Path(sdk).is_dir():
                        env["ANDROID_HOME"] = sdk
                        break
        if not env.get("ANDROID_HOME") and os.environ.get("LOCALAPPDATA"):
            win_sdk = Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk"
            if win_sdk.is_dir():
                env["ANDROID_HOME"] = str(win_sdk)
    return env


def run_jvm_behavioral_suite() -> int:
    """Executes GateBlindBehavioralRegressionTest via Gradle and verifies every INV-GB-01..20 receipt."""
    env = _resolve_build_env()
    gradlew = str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    cmd = [gradlew, ":app:testDebugUnitTest", "--rerun", "--tests", TEST_CLASS]
    proc = subprocess.run(
        cmd,
        cwd=ROOT,
        env=env,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=240,
    )
    if proc.returncode != 0:
        tail = "\n".join((proc.stdout + "\n" + proc.stderr).splitlines()[-25:])
        raise AssertionError(f"Gradle behavioral suite failed (exit {proc.returncode}):\n{tail}")
    if not JUNIT_XML.is_file():
        raise AssertionError(f"Expected JUnit XML receipt missing: {JUNIT_XML}")
    tree = ET.parse(JUNIT_XML)
    suite = tree.getroot()
    total = int(suite.attrib.get("tests", "0"))
    failures = int(suite.attrib.get("failures", "0"))
    errors = int(suite.attrib.get("errors", "0"))
    skipped = int(suite.attrib.get("skipped", "0"))
    names = {tc.attrib.get("name", "") for tc in suite.findall("testcase")}
    missing = [f"gb{i:02d}_" for i in range(1, 21) if not any(n.startswith(f"gb{i:02d}_") for n in names)]
    if total < 20 or failures != 0 or errors != 0 or skipped != 0 or missing:
        raise AssertionError(
            f"Behavioral suite receipt incomplete: tests={total} failures={failures} errors={errors} skipped={skipped} missing={missing}"
        )
    return total


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sqlite-only", action="store_true", help="Run only the in-memory SQLite behavioral replays")
    args = parser.parse_args(argv)

    src = INDEX_DB_KT.read_text(encoding="utf-8")
    verify_sqlite_browse_and_discover(src)
    verify_sqlite_interrupted_scan_recovery(src)
    if args.sqlite_only:
        print("PASS gate-blind SQLite behavioral replays (S-12, S-13, S4)")
        return 0
    executed = run_jvm_behavioral_suite()
    print(f"PASS gate-blind behavioral gate: {executed}/20 JVM tests + SQLite replays (S-12, S-13, S4) verified, 0 failures, 0 skipped")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except AssertionError as exc:
        print(f"FAIL {exc}", file=sys.stderr)
        raise SystemExit(1)
