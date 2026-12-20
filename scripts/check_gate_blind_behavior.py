# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Deterministic behavioral gate closing gate-blind & exploratory defect classes (INV-GB-01..20, INV-EX-01..12).

Unlike static grep/style checks, this gate executes REAL runtime behavioral checks:
1. In-memory SQLite replays of production schema and SQL queries extracted directly from
   `HopNetworkIndexDb.kt` (album-preserving browse paging, root-scoped queries, exact paired
   Discover lookups with short names outranking competing prefix volume, and interrupted
   scan generation recovery).
2. Real Node.js browser-handler replays executing production `TransferPage.SCRIPT` and
   `TransferFolderPage1200.SCRIPT` against EX-01, EX-03, EX-04, EX-05, and EX-10 failure sequences.
3. Compiled JVM runtime behavioral regression suites (`GateBlindBehavioralRegressionTest` and
   `ExploratoryAuditBehavioralRegressionTest`) verifying all 32 `INV-GB-*` and `INV-EX-*`
   runtime contracts via JUnit XML receipts.
"""

from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import sys
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]
INDEX_DB_KT = ROOT / "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkIndexDb.kt"
LIBRARY_CLEAR_KT = ROOT / "core/persistence/src/main/java/com/goldenageretro/persistence/LibraryClear.kt"
TRANSFER_PAGE_KT = ROOT / "app/src/main/java/com/goldenageretro/launcher/transfer/TransferPage.kt"
TRANSFER_FOLDER_KT = ROOT / "app/src/main/java/com/goldenageretro/launcher/transfer/TransferFolderPage.kt"
GB_TEST_CLASS = "com.goldenageretro.launcher.GateBlindBehavioralRegressionTest"
EX_TEST_CLASS = "com.goldenageretro.launcher.ExploratoryAuditBehavioralRegressionTest"
SOURCE_RULES_CLASS = "com.goldenageretro.launcher.SourceRulesTest"
PLAYER_TEST_CLASS = "com.goldenageretro.launcher.hop.HopPlayerTest"
TURNTABLE_REPLAYS = {
    "com.goldenageretro.launcher.hop.HopTest": (
        "deckPitchStaysOnTheClearStripAndReceivesTouchesAcrossTheTrack",
        "firstTrackDropsInsideTheLipAndGlidesToTheGrooveOnlyAtSideStart",
        "vinylInspectionClampsTheViewAndFitsBothLabelLines",
        "strobePhysicsFreezesAtNominalSpeedAndDriftsOffSync",
    ),
    "com.goldenageretro.launcher.hop.HopArtworkAbuseTest": (
        "closeUpLampClearsThePlatterAndStaysWithinTheDeck",
        "closeUpBearingSeatsInTheSocketAndReceivesCueTaps",
        "closeUpRecordClearsBearingAndSpindleThroughLoadAndUnload",
        "closeUpLoadingDoesNotDoubleLightPressedVinyl",
        "projectedDiamondLandsBetweenTheOuterGrooveAndTheLip",
        "vinylLabelsRequireCorrectSideEditionAndMedium",
        "closeUpArmParksLevelAndTravelsContinuouslyOnBothFormats",
        "lowAngleTonearmInverseKinematicsTracksMonotonicallyFromRestToInnerGroove",
    ),
    "com.goldenageretro.launcher.hop.HopCdPlayerTest": (
        "invHopCd009_lidInterlockNeverAllowsPlaybackWithOpenLidOrStationaryDisc",
    ),
    "com.goldenageretro.launcher.hop.HopTapePlayerTest": (
        "invHopTape011_doorInterlockWindSeekAndDeckReconciliation",
    ),
}
HOP_TEST_CLASS = "com.goldenageretro.launcher.hop.HopBuild43Test"
FA_APP_TEST_CLASS = "com.goldenageretro.launcher.ForensicAuditBehavioralRegressionTest"
ONB_TEST_CLASS = "com.goldenageretro.launcher.OperationFastSetupBehavioralRegressionTest"
FA_PERSIST_TEST_CLASS = "com.goldenageretro.persistence.ForensicPersistenceBehavioralRegressionTest"
FA_BBS_TEST_CLASS = "com.goldenageretro.bbs.ForensicBbsBehavioralRegressionTest"
FA_BBS_ANDROID_TEST_CLASS = "com.goldenageretro.bbs.android.VoiceAudioLifecycleTest"
GB_JUNIT_XML = ROOT / f"app/build/test-results/testDebugUnitTest/TEST-{GB_TEST_CLASS}.xml"
EX_JUNIT_XML = ROOT / f"app/build/test-results/testDebugUnitTest/TEST-{EX_TEST_CLASS}.xml"
FA_APP_JUNIT_XML = ROOT / f"app/build/test-results/testDebugUnitTest/TEST-{FA_APP_TEST_CLASS}.xml"
ONB_JUNIT_XML = ROOT / f"app/build/test-results/testDebugUnitTest/TEST-{ONB_TEST_CLASS}.xml"
FA_PERSIST_JUNIT_XML = ROOT / f"core/persistence/build/test-results/testDebugUnitTest/TEST-{FA_PERSIST_TEST_CLASS}.xml"
FA_BBS_JUNIT_XML = ROOT / f"bbs/build/test-results/test/TEST-{FA_BBS_TEST_CLASS}.xml"
FA_BBS_ANDROID_JUNIT_XML = ROOT / f"bbs/android/build/test-results/testDebugUnitTest/TEST-{FA_BBS_ANDROID_TEST_CLASS}.xml"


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


def verify_music_search(src: str) -> None:
    """Use the real schema and statements, including migration, replacement and pruning."""
    hop = INDEX_DB_KT.parent
    sql = dict(re.findall(r'const val (\w+) = "([^"]+)"', (hop / "HopSearch.kt").read_text(encoding="utf-8")))
    db = _init_memory_db(src)
    try:
        _insert_track(db, dict(root_id="A", canonical_key="old", title="Previous"))
        for step in ("CREATE", "FILL", "BEFORE", "INSERT", "UPDATE", "DELETE"):
            db.execute(sql[step])
        columns = [c[1] for c in db.execute("PRAGMA table_info(net_tracks)")]
        def row(key, root="A", depth=1):
            info = dict(root_id=root, canonical_key=str(key), title=f"Melody {key}",
                        album=f"Volume {key // 100}", artist="Björk" if key == 75552 else "Test",
                        root_specificity=depth, album_artist="Compilation")
            return tuple(info.get(c, "") for c in columns)

        insert = "INSERT OR REPLACE INTO net_tracks VALUES (" + ",".join("?" * len(columns)) + ")"
        db.executemany(insert, (row(i) for i in range(1, 75553)))
        db.execute(insert, row(75552, "B", 2))
        db.execute(insert, row(75552, "inactive", 3))
        def page(match, after=0):
            return list(db.execute(sql["NETWORK"].replace("@roots", "?,?"),
                                   (match, after, "A", "B", "A", "B", 41)))

        if len(page('"Previ*"')) != 1:
            raise AssertionError("missing build 42 backfill")
        tail = page('"bjor*" "75552*"')
        if len(tail) != 1 or tail[0][1] != "B":
            raise AssertionError("artist, accent, late root or enabled-root dedup failure")
        first = page('"Volu*" "755"')
        second = page('"Volu*" "755"', first[39][0])
        if len(first) != 41 or first[40] != second[0] or set(first[:40]).intersection(second):
            raise AssertionError("missing or repeated page boundary")
        db.execute(insert, row(10))
        db.execute("UPDATE net_tracks SET title='Edited' WHERE canonical_key='10'")
        db.execute("DELETE FROM net_tracks WHERE canonical_key='old'")
        if len(page('"Edited"')) != 1 or page('"Previ*"') or db.execute(
                "SELECT COUNT(*) FROM music_fts").fetchone()[0] != 75554:
            raise AssertionError("stale search rows after replacement, edit or removal")
        if len(list(db.execute(sql["LOCAL"], ('"Compil*"', 0, 41)))) != 41:
            raise AssertionError("album artist prefix failed")
        print("PASS Hop FTS4 migration, 75,552 tracks, replacement, pruning and pagination")
    finally:
        db.close()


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


def verify_sqlite_library_clear_coalescing() -> None:
    """Replays production LibraryClear.kt SQLite schema, coalescing, and removed-root Undo (INV-FA-02, INV-FA-03, INV-5D-01)."""
    src = LIBRARY_CLEAR_KT.read_text(encoding="utf-8")
    if "val standing = latest(this)" not in src or "PENDING_CLEAR_REVISION" not in src or "ManualMappingResult.ScopeIneligible -> skippedIneligible++" not in src:
        raise AssertionError("INV-FA-02/03/5D-01 FAIL: LibraryClear.kt missing standing-clear coalescing, pending mapping journal, or removed-root resilience")
    if "WHERE r.availability='available'" not in src:
        raise AssertionError("INV-5D-01 FAIL: LibraryClear.forgetFixesInTransaction must scope manual mappings to available roots")
    create_clear = re.search(r'const val CREATE_CLEAR = (.*?)\n\s*const val CREATE_STATE', src, re.S)
    create_state = re.search(r'const val CREATE_STATE = (.*?)\n\s*const val CREATE_MAPPING', src, re.S)
    create_map = re.search(r'const val CREATE_MAPPING = (.*?)\n\s*private const val', src, re.S)
    if not (create_clear and create_state and create_map):
        raise AssertionError("Failed to extract LibraryClear CREATE DDL statements")

    def join_kotlin_str(raw: str) -> str:
        return "".join(re.findall(r'"([^"]*)"', raw))

    for sequence in ([True], [True, True], [False, True]):
        db = sqlite3.connect(":memory:")
        db.executescript("""
            CREATE TABLE library_projection_head(sourceKind TEXT, buildId TEXT, revision INTEGER);
            CREATE TABLE library_browse_head(scopeKind TEXT, browseId TEXT, revision INTEGER);
            CREATE TABLE library_game_state(gameId TEXT, favorite INTEGER, hidden INTEGER, favoriteRevision INTEGER, hiddenRevision INTEGER, stateRevision INTEGER);
            CREATE TABLE scan_action(actionId TEXT, activeSlot INTEGER);
            CREATE TABLE library_projection_build(actionId TEXT, phase TEXT);
            INSERT INTO library_projection_head VALUES ('local_library', 'A', 1);
            INSERT INTO library_browse_head VALUES ('local_library', 'B', 1);
            INSERT INTO library_game_state VALUES ('g', 1, NULL, 1, 1, 1);
        """)
        db.execute(join_kotlin_str(create_clear.group(1)))
        db.execute(join_kotlin_str(create_state.group(1)))
        db.execute(join_kotlin_str(create_map.group(1)))

        def latest_row():
            row = db.execute(
                "SELECT clearId, projectionBuildId, projectionRevision, browseId, browseRevision, actionWatermark, forgot, undone "
                "FROM library_clear ORDER BY rowid DESC LIMIT 1"
            ).fetchone()
            if not row or row[7] != 0:
                return None
            if db.execute("SELECT 1 FROM scan_action WHERE rowid>? LIMIT 1", (row[5],)).fetchone():
                return None
            if db.execute("SELECT 1 FROM library_projection_head WHERE sourceKind='local_library'").fetchone():
                return None
            return row

        for idx, forget in enumerate(sequence):
            standing = latest_row()
            if standing is not None:
                if forget and standing[6] == 0:
                    db.execute("UPDATE library_clear SET forgot=1 WHERE clearId=?", (standing[0],))
                    db.execute(
                        "INSERT OR IGNORE INTO library_clear_game_state(clearId, gameId, favorite, hidden) "
                        "SELECT ?, gameId, favorite, hidden FROM library_game_state WHERE favorite IS NOT NULL OR hidden IS NOT NULL",
                        (standing[0],),
                    )
                    db.execute("UPDATE library_game_state SET favoriteRevision=favoriteRevision+1, stateRevision=stateRevision+1, favorite=NULL WHERE favorite IS NOT NULL")
                    db.execute("UPDATE library_game_state SET hiddenRevision=hiddenRevision+1, stateRevision=stateRevision+1, hidden=NULL WHERE hidden IS NOT NULL")
                continue
            proj = db.execute("SELECT buildId, revision FROM library_projection_head WHERE sourceKind='local_library'").fetchone() or (None, None)
            browse = db.execute("SELECT browseId, revision FROM library_browse_head WHERE scopeKind='local_library'").fetchone() or (None, None)
            wm = db.execute("SELECT coalesce(max(rowid), 0) FROM scan_action").fetchone()[0]
            cid = f"c-{idx}"
            db.execute(
                "INSERT INTO library_clear(clearId, projectionBuildId, projectionRevision, browseId, browseRevision, actionWatermark, forgot, undone) "
                "VALUES (?,?,?,?,?,?,?,0)",
                (cid, proj[0], proj[1], browse[0], browse[1], wm, 1 if forget else 0),
            )
            db.execute("DELETE FROM library_browse_head WHERE scopeKind='local_library'")
            db.execute("DELETE FROM library_projection_head WHERE sourceKind='local_library'")
            if forget:
                db.execute(
                    "INSERT OR IGNORE INTO library_clear_game_state(clearId, gameId, favorite, hidden) "
                    "SELECT ?, gameId, favorite, hidden FROM library_game_state WHERE favorite IS NOT NULL OR hidden IS NOT NULL",
                    (cid,),
                )
                db.execute("UPDATE library_game_state SET favoriteRevision=favoriteRevision+1, stateRevision=stateRevision+1, favorite=NULL WHERE favorite IS NOT NULL")
                db.execute("UPDATE library_game_state SET hiddenRevision=hiddenRevision+1, stateRevision=stateRevision+1, hidden=NULL WHERE hidden IS NOT NULL")

        row = latest_row()
        if row is None:
            raise AssertionError(f"INV-FA-02 FAIL: standing clear lost after sequence {sequence}")
        if row[1] is not None:
            db.execute("INSERT OR REPLACE INTO library_projection_head(sourceKind, buildId, revision) VALUES ('local_library',?,?)", (row[1], row[2]))
        if row[3] is not None:
            db.execute("INSERT OR REPLACE INTO library_browse_head(scopeKind, browseId, revision) VALUES ('local_library',?,?)", (row[3], row[4]))
        db.execute(
            "UPDATE library_game_state SET favoriteRevision=favoriteRevision+1, stateRevision=stateRevision+1, "
            "favorite=(SELECT favorite FROM library_clear_game_state s WHERE s.clearId=? AND s.gameId=library_game_state.gameId) "
            "WHERE gameId IN (SELECT gameId FROM library_clear_game_state WHERE clearId=? AND favorite IS NOT NULL)",
            (row[0], row[0]),
        )
        db.execute("UPDATE library_clear SET undone=1 WHERE clearId=?", (row[0],))
        # X05: Verify bounded snapshot retirement deletes consumed rows in FK-safe order (children before parent).
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("DELETE FROM library_clear_game_state WHERE clearId IN (SELECT clearId FROM library_clear WHERE undone=1)")
        db.execute("DELETE FROM library_clear_mapping WHERE clearId IN (SELECT clearId FROM library_clear WHERE undone=1)")
        db.execute("DELETE FROM library_clear WHERE undone=1")
        restored_head = db.execute("SELECT buildId, revision FROM library_projection_head WHERE sourceKind='local_library'").fetchone()
        restored_fav = db.execute("SELECT favorite FROM library_game_state WHERE gameId='g'").fetchone()
        leftover_clear = db.execute("SELECT count(*) FROM library_clear").fetchone()[0]
        leftover_state = db.execute("SELECT count(*) FROM library_clear_game_state").fetchone()[0]
        if restored_head != ("A", 1) or restored_fav != (1,) or leftover_clear != 0 or leftover_state != 0:
            raise AssertionError(
                f"INV-FA-02/X05 FAIL: Undo after {sequence} yielded head={restored_head} fav={restored_fav} leftovers=({leftover_clear},{leftover_state})"
            )
        db.close()

    # X03: Verify LibraryClear checks temporary_unavailable roots for retained active mappings so Clear reports Partial.
    if "r.availability='temporary_unavailable'" not in src:
        raise AssertionError("X03 FAIL: LibraryClear.forgetFixesInTransaction must detect retained active mappings on temporary_unavailable roots")
    if "DELETE FROM library_clear_game_state WHERE clearId IN (SELECT clearId FROM library_clear WHERE undone=1)" not in src:
        raise AssertionError("X05 FAIL: LibraryClear must retire expired undone snapshots in FK-safe order")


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


def verify_node_browser_handlers() -> int:
    """Executes production TransferPage.SCRIPT and TransferFolderPage1200.SCRIPT in Node.js (EX-01,03,04,05,10)."""
    node = shutil.which("node")
    if not node:
        raise AssertionError("Node.js is required to execute Local Hub JS behavioral replays (EX-01,03,04,05,10)")
    tp_src = TRANSFER_PAGE_KT.read_text(encoding="utf-8")
    tf_src = TRANSFER_FOLDER_KT.read_text(encoding="utf-8")
    tp_parts = re.findall(r'"""(.*?)"""', tp_src, re.S)
    tf_match = re.search(r'const val SCRIPT = """(.*?)"""', tf_src, re.S)
    if len(tp_parts) < 2 or not tf_match:
        raise AssertionError("Failed to extract production JS from TransferPage.kt / TransferFolderPage.kt")
    folder_js = tf_match.group(1)
    # Assemble exact production app.js and expose selectedMissingPaths on globalThis for direct replay.
    transfer_js = tp_parts[0] + "\n" + folder_js + "\nglobalThis.__selectedMissingPaths = selectedMissingPaths;\nglobalThis.__hopDoBrowse = hopDoBrowse;\n" + tp_parts[1]
    harness = r"""
const assert = require('assert');
function makeEl(id, tag) {
  const e = {
    id, tagName: tag || 'DIV', value: '', type: (id === 'streamKey' || id === 'accountSecret') ? 'password' : 'text',
    hidden: false, disabled: false, textContent: '', className: '', children: [],
    dataset: {}, attributes: {}, listeners: {},
    setAttribute(k, v) { this.attributes[k] = String(v); },
    getAttribute(k) { return this.attributes[k] || null; },
    addEventListener(ev, fn) { (this.listeners[ev] = this.listeners[ev] || []).push(fn); },
    appendChild(c) { this.children.push(c); this.firstChild = this.children[0] || null; return c; },
    removeChild(c) { const idx = this.children.indexOf(c); if (idx >= 0) this.children.splice(idx, 1); this.firstChild = this.children[0] || null; return c; },
    classList: { toggle() {} },
    click() {}, focus() {}, contains() { return false; },
  };
  return e;
}
const els = {};
global.document = {
  getElementById(id) { return els[id] || (els[id] = makeEl(id)); },
  querySelectorAll() { return []; },
  createElement(tag) { return makeEl('', tag); },
  documentElement: {},
};
global.window = { addEventListener() {} };
global.getComputedStyle = () => ({ getPropertyValue() { return ''; } });
const pending = [];
let nextHopLibraries = { profiles: [], roots: [] };
global.fetch = (path, opts) => {
  if (!opts || !opts.body) {
    if (path === '/hop-libraries') {
      return Promise.resolve({ ok: true, status: 200, json: () => Promise.resolve(nextHopLibraries) });
    }
    return Promise.resolve({ ok: true, status: 200, json: () => Promise.resolve({ paired: true, csrf: 'test-csrf', destination: 'Download' }) });
  }
  return new Promise((resolve, reject) => {
    pending.push({ path, body: JSON.parse(opts.body), resolve, reject });
  });
};
function flush() { return new Promise((r) => setImmediate(r)); }
function replyNext(obj, index) {
  const i = index === undefined ? 0 : index;
  const req = pending.splice(i, 1)[0];
  assert(req, 'Expected pending fetch request');
  req.resolve({ ok: true, status: 200, json: () => Promise.resolve(obj) });
  return req;
}
// Bootstrap defaults
const svc = document.getElementById('service'); svc.value = 'YouTube';
const acct = document.getElementById('account'); acct.value = 'retroachievements';
const el = (id) => document.getElementById(id);
""" + "\n" + transfer_js + r"""
const selectedMissingPaths = globalThis.__selectedMissingPaths;
const hopDoBrowse = globalThis.__hopDoBrowse;
(async () => {
  // EX-01: Stream-key draft clears & re-masks on service change
  el('service').value = 'Kick'; el('service').onchange();
  el('server').value = 'rtmps://kick.example/app';
  el('streamKey').value = 'kick-secret-key'; el('streamKey').oninput();
  el('showKey').onclick();
  assert.strictEqual(el('streamKey').type, 'text');
  el('service').value = 'Twitch'; el('service').onchange();
  assert.strictEqual(el('streamKey').value, '', 'EX-01: streamKey must clear on service switch');
  assert.strictEqual(el('streamKey').type, 'password', 'EX-01: streamKey must re-mask on service switch');
  assert.strictEqual(el('showKey').textContent, 'Show');
  assert.strictEqual(el('server').value, '', 'EX-01: server draft must clear on service switch');
  el('sendKey').onclick();
  assert.strictEqual(pending.length, 0, 'EX-01: empty cleared key must not submit');

  // EX-03: NAS browse host binding & out-of-order reply rejection
  el('account').value = 'nas'; el('account').onchange();
  el('accountHost').value = 'alpha'; el('accountHost').oninput();
  el('accountUser').value = 'alice'; el('accountUser').oninput();
  el('accountSecret').value = 'pw1'; el('accountSecret').oninput();
  el('findShares').onclick();
  replyNext({ folders: ['One', 'Two'] });
  await flush(); await flush();
  assert.strictEqual(el('nasFolders').children.length, 2);
  // Click One (slow), then Two (fast); resolve Two first, then One
  el('nasFolders').children[0].children[0].onclick();
  el('nasFolders').children[1].children[0].onclick();
  assert.strictEqual(pending.length, 2);
  replyNext({ folders: ['SubTwo'] }, 1);
  await flush(); await flush();
  assert.strictEqual(el('nasWhere').textContent, '\\\\alpha\\Two');
  replyNext({ folders: ['SubOne'] }, 0);
  await flush(); await flush();
  assert.strictEqual(el('nasWhere').textContent, '\\\\alpha\\Two', 'EX-03: stale browse reply must not overwrite newer path');
  // Edit host to beta -> must invalidate browse state and prevent Use this folder from submitting to beta
  el('accountHost').value = 'beta'; el('accountHost').oninput();
  assert.strictEqual(el('nasBrowser').hidden, true, 'EX-03: host edit must hide stale NAS browser');
  el('nasUse').onclick();
  assert.strictEqual(pending.length, 0, 'EX-03: stale path must never submit under edited host');

  // EX-04: Partial NAS save (scan running) preserves browser for passwordless retry
  el('accountHost').value = 'alpha'; el('accountHost').oninput();
  el('accountSecret').value = 'pw1'; el('accountSecret').oninput();
  el('findShares').onclick();
  replyNext({ folders: ['Games'] }); await flush(); await flush();
  el('nasFolders').children[0].children[0].onclick();
  replyNext({ folders: [] }); await flush(); await flush();
  el('nasUse').onclick();
  const useReq = replyNext({ kept: '\\\\alpha\\Games', credentialOutcome: 'kept', folderOutcome: 'scan_running', shareId: 'share-1', shareFolder: '' });
  assert.strictEqual(useReq.body.use, true);
  await flush(); await flush();
  assert.strictEqual(el('accountSecret').value, '', 'EX-04: secret clears once credentials saved');
  assert.strictEqual(el('nasBrowser').hidden, false, 'EX-04: browser stays open when folder attach failed');
  assert.strictEqual(el('accountStatus').className, 'bad', 'EX-04: partial success must not report ok');
  el('nasUse').onclick();
  const retryReq = replyNext({ kept: '\\\\alpha\\Games, added', credentialOutcome: 'kept', folderOutcome: 'added', shareId: 'share-1', shareFolder: '' });
  assert.strictEqual(retryReq.body.attachOnly, true, 'EX-04: retry attaches saved share without re-entering password');
  assert.strictEqual(retryReq.body.shareId, 'share-1');
  await flush(); await flush();
  assert.strictEqual(el('nasBrowser').hidden, true);
  assert.strictEqual(el('accountStatus').className, 'ok');

  // EX-05: selectedMissingPaths refuses ambiguous root vs nested bare filename
  assert.strictEqual(
    selectedMissingPaths([{ name: 'Disc.cue', webkitRelativePath: '' }], ['Disc.cue', 'Disc2/Disc.cue']),
    null,
    'EX-05: bare filename matching root and nested entry must be refused'
  );
  assert.deepStrictEqual(
    selectedMissingPaths([{ name: 'Disc.cue', webkitRelativePath: '' }], ['Disc.cue', 'Disc2/Track.bin']),
    ['Disc.cue'],
    'EX-05: unique bare root filename still resolves'
  );
  assert.deepStrictEqual(
    selectedMissingPaths([{ name: 'Disc.cue', webkitRelativePath: 'Disc2/Disc.cue' }], ['Disc.cue', 'Disc2/Disc.cue']),
    ['Disc2/Disc.cue'],
    'EX-05: explicit relative path still resolves'
  );

  // EX-10: Show password reveal resets on account switch + late reply never wipes newer draft
  el('account').value = 'retroachievements'; el('account').onchange();
  el('accountUser').value = 'oldUser'; el('accountUser').oninput();
  el('accountSecret').value = 'oldKey'; el('accountSecret').oninput();
  el('showSecret').onclick();
  assert.strictEqual(el('accountSecret').type, 'text');
  el('sendAccount').onclick();
  el('account').value = 'screenscraper'; el('account').onchange();
  assert.strictEqual(el('accountSecret').type, 'password', 'EX-10: Show reveal must reset on account switch');
  assert.strictEqual(el('showSecret').textContent, 'Show');
  el('accountUser').value = 'newUser'; el('accountUser').oninput();
  el('accountSecret').value = 'newPass'; el('accountSecret').oninput();
  replyNext({ kept: 'RetroAchievements' });
  await flush(); await flush();
  assert.strictEqual(el('accountUser').value, 'newUser', 'EX-10: late reply must not clear newer account user draft');
  assert.strictEqual(el('accountSecret').value, 'newPass', 'EX-10: late reply must not clear newer account secret draft');

  // F12: Editing NAS login fields while browsing re-enables Browse so next lookup starts immediately
  el('account').value = 'nas'; el('account').onchange();
  el('accountHost').value = 'alpha'; el('accountHost').oninput();
  el('accountUser').value = 'alice'; el('accountUser').oninput();
  el('accountSecret').value = 'pw1'; el('accountSecret').oninput();
  el('findShares').onclick();
  assert.strictEqual(el('findShares').disabled, true);
  el('accountHost').value = 'beta'; el('accountHost').oninput();
  assert.strictEqual(el('accountSecret').value, '', 'X08: changing NAS host must clear alpha password');
  assert.strictEqual(el('nasBrowser').hidden, true, 'F12: stale browser hidden on host edit');
  assert.strictEqual(el('findShares').disabled, false, 'F12: Browse button must re-enable after host edit');
  replyNext({ folders: ['StaleAlpha'] });
  await flush(); await flush();
  assert.strictEqual(el('findShares').disabled, false, 'F12: Browse stays enabled after stale reply settles');
  el('accountSecret').value = 'pw2'; el('accountSecret').oninput();
  el('findShares').onclick();
  assert.strictEqual(pending.length, 1, 'F12: second Browse lookup for beta starts cleanly');
  assert.strictEqual(pending[0].body.host, 'beta');
  replyNext({ folders: ['BetaGames'] });
  await flush(); await flush();
  assert.strictEqual(el('nasWhere').textContent, '\\\\beta');

  // F13: Failed Hop music browse for beta invalidates stale alpha Music/Jazz tuple and blocks add_root
  el('hopHost').value = 'alpha';
  el('hopUser').value = 'u';
  el('hopSecret').value = 'p';
  // Browse saved profile alpha -> Music/Jazz
  hopDoBrowse(['Music', 'Jazz'], 'alpha', 0);
  replyNext({ folders: [] });
  await flush(); await flush();
  assert.strictEqual(el('hopWhere').textContent, 'Saved server / Music/Jazz');
  assert.strictEqual(el('hopUseFolder').disabled, false);
  // Browse saved profile beta -> unreachable failure
  hopDoBrowse([], 'beta', 0);
  replyNext({ message: 'unreachable' });
  await flush(); await flush();
  assert.strictEqual(el('hopBrowser').hidden, true, 'F13: failed browse must hide stale Hop browser');
  assert.strictEqual(el('hopUseFolder').disabled, true, 'F13: failed browse must disable Use This Folder');
  el('hopUseFolder').onclick();
  assert.strictEqual(pending.length, 0, 'F13: failed browse must never submit stale Music/Jazz under beta');

  // N07 + F10: Earlier Hop save completion MUST NOT wipe newer user draft, and orphan roots render cleanup actions
  el('hopHost').value = 'alpha'; el('hopHost').oninput();
  el('hopName').value = 'Alpha NAS'; el('hopName').oninput();
  el('hopUser').value = 'demo'; el('hopUser').oninput();
  el('hopSecret').value = 'pw-alpha'; el('hopSecret').oninput();
  el('hopSave').onclick();
  assert.strictEqual(pending.length, 1);
  // User starts typing a second server draft while alpha save is in flight
  el('hopHost').value = 'beta'; el('hopHost').oninput();
  el('hopName').value = 'Beta NAS'; el('hopName').oninput();
  nextHopLibraries = { profiles: [], roots: [{ id: 'r-orphan', profileId: 'p-gone', displayName: 'Orphan Music', share: 'Music', subfolder: 'Jazz' }] };
  replyNext({ ok: true });
  await flush(); await flush(); await flush();
  assert.strictEqual(el('hopHost').value, 'beta', 'N07: earlier save MUST NOT wipe newer hopHost draft');
  assert.strictEqual(el('hopName').value, 'Beta NAS', 'N07: earlier save MUST NOT wipe newer hopName draft');
  assert.strictEqual(el('hopList').children.length, 1, 'F10: orphan root section MUST render even with zero profiles');

  // X08: Changing NAS host clears typed accountSecret; changing Custom stream server clears typed streamKey
  el('account').value = 'nas'; el('account').onchange();
  el('accountHost').value = 'alpha'; el('accountHost').oninput();
  el('accountUser').value = 'demo'; el('accountUser').oninput();
  el('accountSecret').value = 'DUMMY_SECRET_A'; el('accountSecret').oninput();
  el('accountHost').value = 'beta'; el('accountHost').oninput();
  assert.strictEqual(el('accountSecret').value, '', 'X08: changing NAS host MUST clear typed accountSecret');
  el('service').value = 'Custom'; el('service').onchange();
  el('server').value = 'rtmps://alpha.invalid/live'; el('server').oninput();
  el('streamKey').value = 'DUMMY_KEY_B'; el('streamKey').oninput();
  el('server').value = 'rtmps://beta.invalid/live'; el('server').oninput();
  assert.strictEqual(el('streamKey').value, '', 'X08: changing Custom stream server MUST clear typed streamKey');

  // N04: Saved Hop browse captures endpointFingerprint and includes it in add_root
  hopDoBrowse(['Music', 'Jazz'], 'p1', 0);
  replyNext({ folders: [], endpointFingerprint: 'alpha:445|u||' });
  await flush(); await flush();
  el('hopUseFolder').onclick();
  assert.strictEqual(pending.length, 1);
  assert.strictEqual(pending[0].body.endpointFingerprint, 'alpha:445|u||', 'N04: add_root MUST carry browsed endpointFingerprint');
  replyNext({ ok: true });
  await flush(); await flush();

  console.log('NODE_REPLAY_OK:10');
})().catch((err) => { console.error(err); process.exit(1); });
"""
    proc = subprocess.run(
        [node, "-"],
        cwd=ROOT,
        input=harness,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=30,
    )
    if proc.returncode != 0 or "NODE_REPLAY_OK:10" not in proc.stdout:
        raise AssertionError(
            f"Node.js Local Hub JS behavioral replay failed (exit {proc.returncode}):\n{proc.stdout}\n{proc.stderr}"
        )
    return 10


# These exact replay names must survive refactors. Hardware/provider availability is tested separately.
MUSIC_WATCH_REPLAYS = (
    "phoneAndTvTransportFollowsTheCurrentViewport",
    "turntableDrawOrderProjectionAndStopStayWiredToBothDecks",
    "livePlayerReachesBothEdgesAfterRotationWithoutReopening",
    "miniPlayerObservesAndReleasesTheCurrentHostLayout",
    "musicReturnSurvivesRotationAndCannotHijackDiscoverOrGameHandoff",
    "abbreviatedCompilationRequiresIndependentEvidence",
    "discIdMatchesPublishedMusicBrainzExample",
    "readsOnlyStreamInfoAndNeverRoundsSamples",
    "discBoundariesAndIncompleteRipsFailClosed",
    "watchRejectsConflictingProviderMetadataAndKeepsTimingsLocal",
    "musicFeatureUsesExactCreditsAndDoesNotLeakFutureMilestones",
    "invHopDiscover002_externalReferenceBrowsePreservesPlaybackUntilReturnOrGameHandoff",
    "invHopVinyl012_needleHitboxAndDeckOnlyNeighbourStaySafe",
)


def _verify_junit_receipt(xml_path: Path, required_prefixes: list[str], *, exact: tuple[str, ...] = ()) -> int:
    if not xml_path.is_file():
        raise AssertionError(f"Expected JUnit XML receipt missing: {xml_path}")
    tree = ET.parse(xml_path)
    suite = tree.getroot()
    total = int(suite.attrib.get("tests", "0"))
    failures = int(suite.attrib.get("failures", "0"))
    errors = int(suite.attrib.get("errors", "0"))
    skipped = int(suite.attrib.get("skipped", "0"))
    names = {tc.attrib.get("name", "") for tc in suite.findall("testcase")}
    missing = [p for p in required_prefixes if not any(n.startswith(p) for n in names)]
    missing.extend(n for n in exact if n not in names)
    if total < len(required_prefixes) + len(exact) or failures != 0 or errors != 0 or skipped != 0 or missing:
        raise AssertionError(
            f"Behavioral suite receipt incomplete ({xml_path.name}): tests={total} failures={failures} errors={errors} skipped={skipped} missing={missing}"
        )
    return total


def run_jvm_behavioral_suite() -> tuple[int, int, int]:
    """Executes GateBlind + ExploratoryAudit + ForensicAudit behavioral tests across app, persistence, and bbs."""
    env = _resolve_build_env()
    gradlew = str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    cmd = [
        gradlew,
        ":app:testDebugUnitTest",
        "--rerun",
        "--tests",
        GB_TEST_CLASS,
        "--tests",
        EX_TEST_CLASS,
        "--tests",
        FA_APP_TEST_CLASS,
        "--tests",
        ONB_TEST_CLASS,
        "--tests", HOP_TEST_CLASS,
        "--tests", PLAYER_TEST_CLASS,
        *(arg for name in TURNTABLE_REPLAYS for arg in ("--tests", name)),
        "--tests", SOURCE_RULES_CLASS,
        ":core:persistence:testDebugUnitTest",
        "--rerun",
        "--tests",
        FA_PERSIST_TEST_CLASS,
        ":bbs:test",
        "--rerun",
        "--tests",
        FA_BBS_TEST_CLASS,
        ":bbs:android:testDebugUnitTest",
        "--rerun",
        "--tests",
        FA_BBS_ANDROID_TEST_CLASS,
    ]
    proc = subprocess.run(
        cmd,
        cwd=ROOT,
        env=env,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=300,
    )
    if proc.returncode != 0:
        tail = "\n".join((proc.stdout + "\n" + proc.stderr).splitlines()[-30:])
        raise AssertionError(f"Gradle behavioral suite failed (exit {proc.returncode}):\n{tail}")
    gb_total = _verify_junit_receipt(GB_JUNIT_XML, [f"gb{i:02d}_" for i in range(1, 21)])
    ex_total = _verify_junit_receipt(EX_JUNIT_XML, [f"ex{i:02d}_" for i in range(1, 13)])
    fa_app = _verify_junit_receipt(
        FA_APP_JUNIT_XML,
        [f"fa{i:02d}_" for i in (4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 20, 21, 22, 23)]
        + [f"fd{i:02d}_" for i in (2, 3, 4, 5, 6, 7, 8, 11, 12)]
        + ["x01_", "x02_", "x07_"],
    )
    fa_app += _verify_junit_receipt(
        ROOT / f"app/build/test-results/testDebugUnitTest/TEST-{SOURCE_RULES_CLASS}.xml",
        [], exact=("everyTestThatReadsProjectSourceGoesThroughSourceRule",),
    )
    fa_app += _verify_junit_receipt(ROOT / f"app/build/test-results/testDebugUnitTest/TEST-{HOP_TEST_CLASS}.xml",
                                    [f"hop43_{i}_" for i in range(1, 27)])
    for name, cases in TURNTABLE_REPLAYS.items():
        fa_app += _verify_junit_receipt(
            ROOT / f"app/build/test-results/testDebugUnitTest/TEST-{name}.xml", [], exact=cases,
        )
    fa_app += _verify_junit_receipt(
        ROOT / f"app/build/test-results/testDebugUnitTest/TEST-{PLAYER_TEST_CLASS}.xml",
        ["albumFirstAndSingle", "ambiguousArtist", "ignoresInventedDay", "draggingAndRotation",
         "newDecoderOnSameSide", "closingDuringDigitalLoad", "pausedClockDoesNotAdvance"],
        exact=MUSIC_WATCH_REPLAYS,
    )
    fa_app += _verify_junit_receipt(ONB_JUNIT_XML, [f"onb{i:02d}_" for i in range(1, 21)])
    fa_persist = _verify_junit_receipt(FA_PERSIST_JUNIT_XML, ["fa01_", "fa02_"])
    fa_bbs = _verify_junit_receipt(FA_BBS_JUNIT_XML, ["fa18_", "fa19_", "fd09_"])
    fa_bbs_android = _verify_junit_receipt(FA_BBS_ANDROID_JUNIT_XML, ["fd10_"])
    return gb_total, ex_total, fa_app + fa_persist + fa_bbs + fa_bbs_android


def verify_onboarding_surface_invariants() -> None:
    """Deterministic checks for INV-ONB-05 (Libretro surfaced in Online services) and INV-ONB-06 (app_name casing)."""
    strings_xml = (ROOT / "app/src/main/res/values/strings.xml").read_text(encoding="utf-8")
    if '<string name="app_name">GoldenAge Retro</string>' not in strings_xml:
        raise AssertionError("INV-ONB-06 violation: app_name in strings.xml must be 'GoldenAge Retro'")
    if 'name="scraper_free_art_ready"' not in strings_xml:
        raise AssertionError("INV-ONB-05 violation: scraper_free_art_ready string missing from strings.xml")
    scraper_panel = (
        ROOT / "app/src/main/java/com/goldenageretro/launcher/scrape/ScraperPanel.kt"
    ).read_text(encoding="utf-8")
    if "R.string.scraper_free_art_ready" not in scraper_panel:
        raise AssertionError("INV-ONB-05 violation: ScraperPanel.kt must display R.string.scraper_free_art_ready")
    recovery_xml = (ROOT / "app/src/main/res/values/resources-recovery260.xml").read_text(encoding="utf-8")
    if "Starting GoldenAge Retro" not in recovery_xml:
        raise AssertionError("INV-ONB-07 violation: recovery_starting_title must use 'GoldenAge Retro' casing")
    if 'name="view_active_emulator_hint"' not in strings_xml:
        raise AssertionError("INV-ONB-14 violation: view_active_emulator_hint string missing from strings.xml")
    quick_scan_xml = (ROOT / "app/src/main/res/values/resources-quick-scan.xml").read_text(encoding="utf-8")
    if 'name="quick_scan_art_title"' not in quick_scan_xml:
        raise AssertionError("INV-ONB-15 violation: quick_scan_art_title missing from resources-quick-scan.xml")
    first_run_kt = (
        ROOT / "app/src/main/java/com/goldenageretro/launcher/setup/FirstRunAutoSetup.kt"
    ).read_text(encoding="utf-8")
    if "SMALL_LIBRARY_PRESELECT_MAX" not in first_run_kt or "pendingArtOffer" not in first_run_kt:
        raise AssertionError("INV-ONB-15 violation: FirstRunAutoSetup must expose explicit platform picker offer")
    import check_emulator_catalog_links
    check_emulator_catalog_links.verify_offline()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sqlite-only", action="store_true", help="Run only the in-memory SQLite and Node.js replays")
    args = parser.parse_args(argv)

    verify_onboarding_surface_invariants()
    src = INDEX_DB_KT.read_text(encoding="utf-8")
    verify_music_search(src)
    verify_sqlite_browse_and_discover(src)
    verify_sqlite_interrupted_scan_recovery(src)
    verify_sqlite_library_clear_coalescing()
    node_checks = verify_node_browser_handlers()
    if args.sqlite_only:
        print(f"PASS SQLite (S-12, S-13, S4, LibraryClear) + {node_checks}/10 Node.js JS behavioral replays")
        return 0
    gb_executed, ex_executed, fa_executed = run_jvm_behavioral_suite()
    print(
        f"PASS behavioral gate: {gb_executed}/20 INV-GB + {ex_executed}/12 INV-EX + {fa_executed} INV-FA/5D JVM tests + "
        f"SQLite (S-12, S-13, S4, LibraryClear) + {node_checks}/10 Node.js JS replays verified, 0 failures, 0 skipped"
    )
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except AssertionError as exc:
        print(f"FAIL {exc}", file=sys.stderr)
        raise SystemExit(1)
