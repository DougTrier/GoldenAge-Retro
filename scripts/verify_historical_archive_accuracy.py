# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Permanent, deterministic live-DB historical accuracy regression suite.

Executes directly against the shipped `app/src/main/assets/time-machine/historical_archive.db`
during Gradle `:app:testDebugUnitTest` and `:app:verifyReleaseSurface`.

Verifies:
  1. SHA-256 integrity, SQLite structural checks, and 100% population invariants across all rows.
  2. Game History exact dates, regional splits (JP vs NA), wrong-month non-leaks, and impossible-port
     negative controls across all 60 commercial platform launch-year floors (ASTRA-FINAL-001).
  3. Hardware console/handheld launches and vintage print magazines.
  4. Music & soundtrack release dates, non-leaks, and Jan-1 / WORLD / GAME_SOUNDTRACK guards.
  5. Theatrical movie exact dates, JP/NA regional splits, and late-rerelease negative controls.
  6. Television series premieres (P580), wrong-month non-leaks, and non-TV (manga) negative controls.
"""

from __future__ import annotations

import hashlib
import json
import sqlite3
import sys
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[1]
DB_PATH = ROOT / "app/src/main/assets/time-machine/historical_archive.db"
MANIFEST_PATH = ROOT / "app/src/main/assets/time-machine/historical_archive_manifest.json"

ALLOWED_ARCHIVE_HOSTS: frozenset[str] = frozenset({
    "www.wikidata.org",
    "gacn.jp",
    "mediaarts-db.artmuseums.go.jp",
    "id.ndl.go.jp",
    "jasonsperske.github.io",
    "musicbrainz.org",
    "commons.wikimedia.org",
})

# Hot runtime queries that MUST use an index (zero full-table SCAN regressions allowed)
HOT_INDEXED_QUERIES: list[tuple[str, str, tuple]] = [
    ("dec1989_month_games", "SELECT r.release_id FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.year=1989 AND (r.month=12 OR r.month IS NULL) LIMIT 220", ()),
    ("year1989_games", "SELECT r.release_id FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.year=1989 LIMIT 220", ()),
    ("platform_nes_1989", "SELECT r.release_id FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.year=1989 AND r.platform_id='nes' LIMIT 220", ()),
    ("pocket_watch_lookup", "SELECT r.release_id FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE e.category='GAME' AND e.platform_id='mega-drive' AND e.normalized_title='golden axe' LIMIT 1", ()),
    ("newspaper_dec1989_films", "SELECT r.release_id FROM historical_releases r WHERE r.category='FILM_TV' AND r.year=1989 AND (r.month=12 OR r.month IS NULL) LIMIT 40", ()),
    ("provenance_evidence_lookup", "SELECT evidence_id FROM historical_evidence WHERE release_id = 1", ()),
    ("conflict_entity_lookup", "SELECT conflict_id FROM historical_conflicts WHERE entity_id = 1", ()),
]

PLATFORM_FIRST_COMMERCIAL_YEAR: dict[str, int] = {
    "arcade": 1971, "apple-ii": 1977, "atari-2600": 1977, "intellivision": 1979,
    "dos": 1981, "pc-6000": 1981, "pc-88": 1981,
    "atari-5200": 1982, "c64": 1982, "colecovision": 1982, "fm-7": 1982, "pc-98": 1982,
    "sharp-x1": 1982, "zx-spectrum": 1982,
    "msx": 1983, "nes": 1983, "sg-1000": 1983,
    "atari-7800": 1984,
    "amiga": 1985, "atari-st": 1985, "master-system": 1985, "windows": 1985,
    "famicom-disk": 1986,
    "pc-engine": 1987, "sharp-x68000": 1987,
    "mega-drive": 1988, "pc-engine-cd": 1988,
    "atari-lynx": 1989, "fm-towns": 1989, "gameboy": 1989,
    "game-gear": 1990, "neo-geo": 1990, "super-nintendo": 1990,
    "sega-cd": 1991,
    "3do": 1993, "atari-jaguar": 1993,
    "neo-geo-cd": 1994, "pc-fx": 1994, "playstation": 1994, "saturn": 1994, "sega-32x": 1994,
    "virtual-boy": 1995,
    "nintendo-64": 1996,
    "dreamcast": 1998, "gameboy-color": 1998, "neo-geo-pocket": 1998,
    "wonderswan": 1999,
    "playstation-2": 2000,
    "gameboy-advance": 2001, "gamecube": 2001, "xbox": 2001,
    "nintendo-ds": 2004, "psp": 2004,
    "xbox-360": 2005,
    "playstation-3": 2006, "wii": 2006,
    "nintendo-3ds": 2011, "ps-vita": 2011,
    "wii-u": 2012,
    "switch": 2017,
}

# Exact positive assertions: (label, category, title_substr, platform_id, region, release_type, y, m, d, prec)
POSITIVE_CASES: list[tuple[str, str, str, str | None, str | None, str | None, int, int | None, int | None, str]] = [
    # --- GAMES (17 verified exact cases across eras, platforms & regional splits) ---
    ("GAME-Dec89-GoldenAxe", "GAME", "golden axe", "mega-drive", "JP", None, 1989, 12, 23, "EXACT_DAY"),
    ("GAME-Dec89-AkumajoJP", "GAME", "悪魔城伝説", "nes", "JP", None, 1989, 12, 22, "EXACT_DAY"),
    ("GAME-Dec89-Abadox", "GAME", "abadox", "nes", "JP", None, 1989, 12, 15, "EXACT_DAY"),
    ("GAME-Dec89-RedAlert", "GAME", "red alert", "pc-engine", "JP", None, 1989, 12, 28, "EXACT_DAY"),
    ("GAME-Dec89-HeavyUnit", "GAME", "heavy unit", "pc-engine", "JP", None, 1989, 12, 22, "EXACT_DAY"),
    ("GAME-Dec89-CybernoidNA", "GAME", "cybernoid", "nes", "NA", None, 1989, 12, None, "EXACT_MONTH"),
    ("GAME-RegSplit-CastlevaniaIIINA", "GAME", "castlevania iii", "nes", "NA", None, 1990, 9, 19, "EXACT_DAY"),
    ("GAME-1988-SMB3JP", "GAME", "super mario bros. 3", "nes", "JP", None, 1988, 10, 23, "EXACT_DAY"),
    ("GAME-1990-SMWJP", "GAME", "super mario world", "super-nintendo", "JP", None, 1990, 11, 21, "EXACT_DAY"),
    ("GAME-1991-Sonic1NA", "GAME", "sonic the hedgehog", "mega-drive", "NA", None, 1991, 6, 23, "EXACT_DAY"),
    ("GAME-1992-SuperMarioKartJP", "GAME", "super mario kart", "super-nintendo", "JP", None, 1992, 8, 27, "EXACT_DAY"),
    ("GAME-1995-ChronoTriggerJP", "GAME", "chrono trigger", "super-nintendo", "JP", None, 1995, 3, 11, "EXACT_DAY"),
    ("GAME-1996-SuperMario64JP", "GAME", "super mario 64", "nintendo-64", "JP", None, 1996, 6, 23, "EXACT_DAY"),
    ("GAME-1997-FF7JP", "GAME", "final fantasy vii", "playstation", "JP", None, 1997, 1, 31, "EXACT_DAY"),
    ("GAME-1998-ZeldaOoTJP", "GAME", "ocarina of time", "nintendo-64", "JP", None, 1998, 11, 21, "EXACT_DAY"),
    ("GAME-2005-MarioKartDSJP", "GAME", "mario kart ds", "nintendo-ds", "JP", None, 2005, 12, 8, "EXACT_DAY"),
    ("GAME-2007-SuperMarioGalaxyJP", "GAME", "super mario galaxy", "wii", "JP", None, 2007, 11, 1, "EXACT_DAY"),
    # --- HARDWARE LAUNCHES (7 verified console/handheld launches) ---
    ("HW-1983-Famicom", "HARDWARE", "nintendo entertainment system", None, "JP", "HARDWARE_LAUNCH", 1983, 7, 15, "EXACT_DAY"),
    ("HW-1987-PCEngine", "HARDWARE", "turbografx-16", None, "JP", "HARDWARE_LAUNCH", 1987, 10, 30, "EXACT_DAY"),
    ("HW-1989-GameBoy", "HARDWARE", "game boy", None, "JP", "HARDWARE_LAUNCH", 1989, 4, 21, "EXACT_DAY"),
    ("HW-1990-SuperFamicom", "HARDWARE", "super nintendo", None, "JP", "HARDWARE_LAUNCH", 1990, 11, 21, "EXACT_DAY"),
    ("HW-2001-GameCube", "HARDWARE", "nintendo gamecube", None, "JP", "HARDWARE_LAUNCH", 2001, 9, 14, "EXACT_DAY"),
    ("HW-2004-NintendoDS", "HARDWARE", "nintendo ds", None, "NA", "HARDWARE_LAUNCH", 2004, 11, 21, "EXACT_DAY"),
    ("HW-2004-PSP", "HARDWARE", "playstation portable", None, "JP", "HARDWARE_LAUNCH", 2004, 12, 12, "EXACT_DAY"),
    # --- VINTAGE PRINT MAGAZINES (2 verified Dec 1989 issues) ---
    ("PRINT-Dec89-Technopolis", "PRINT", "テクノポリス", None, "JP", "PRINT_PUBLICATION", 1989, 12, 15, "EXACT_DAY"),
    ("PRINT-Dec89-Comptiq", "PRINT", "コンプティーク", None, "JP", "PRINT_PUBLICATION", 1989, 12, None, "EXACT_MONTH"),
    # --- MUSIC & SOUNDTRACKS (7 verified releases 1986-1990) ---
    ("MUSIC-1986-SMBOST", "MUSIC", "スーパーマリオブラザーズ", None, "UNSPECIFIED", "SOUNDTRACK", 1986, 3, 31, "EXACT_DAY"),
    ("MUSIC-1987-SegaVol1", "MUSIC", "sega game music vol.1", None, "UNSPECIFIED", "SOUNDTRACK", 1987, 1, 25, "EXACT_DAY"),
    ("MUSIC-1987-DariusVol2", "MUSIC", "darius -taito game music vol. 2-", None, "UNSPECIFIED", "SOUNDTRACK", 1987, 6, 25, "EXACT_DAY"),
    ("MUSIC-1988-FF12OST", "MUSIC", "ファイナル・ファンタジーi・ii全曲集", None, "UNSPECIFIED", "SOUNDTRACK", 1988, 12, 21, "EXACT_DAY"),
    ("MUSIC-1989-TurboOutRun", "MUSIC", "turbo outrun", None, "UNSPECIFIED", "SOUNDTRACK", 1989, 11, 28, "EXACT_DAY"),
    ("MUSIC-1989-SwordOfVermilion", "MUSIC", "sword of vermilion", None, "UNSPECIFIED", "SOUNDTRACK", 1989, 12, 16, "EXACT_DAY"),
    ("MUSIC-1990-DrMario", "MUSIC", "ドクターマリオ", None, "UNSPECIFIED", "SOUNDTRACK", 1990, 7, 27, "EXACT_DAY"),
    # --- THEATRICAL MOVIES (16 verified dates incl. JP/NA regional splits 1977-2002) ---
    ("MOVIE-1977-StarWars", "FILM_TV", "star wars: episode iv", None, "NA", "THEATRICAL_RELEASE", 1977, 5, 25, "EXACT_DAY"),
    ("MOVIE-1979-Alien", "FILM_TV", "alien", None, "NA", "THEATRICAL_RELEASE", 1979, 5, 25, "EXACT_DAY"),
    ("MOVIE-1980-TheShining", "FILM_TV", "the shining", None, "NA", "THEATRICAL_RELEASE", 1980, 5, 23, "EXACT_DAY"),
    ("MOVIE-1981-Raiders", "FILM_TV", "raiders of the lost ark", None, "NA", "THEATRICAL_RELEASE", 1981, 6, 12, "EXACT_DAY"),
    ("MOVIE-1982-ET", "FILM_TV", "e.t. the extra-terrestrial", None, "NA", "THEATRICAL_RELEASE", 1982, 6, 11, "EXACT_DAY"),
    ("MOVIE-1982-BladeRunner", "FILM_TV", "blade runner", None, "NA", "THEATRICAL_RELEASE", 1982, 6, 25, "EXACT_DAY"),
    ("MOVIE-1984-Ghostbusters", "FILM_TV", "ghostbusters", None, "NA", "THEATRICAL_RELEASE", 1984, 6, 8, "EXACT_DAY"),
    ("MOVIE-1985-BackToTheFuture", "FILM_TV", "back to the future", None, "NA", "THEATRICAL_RELEASE", 1985, 7, 3, "EXACT_DAY"),
    ("MOVIE-1988-DieHard", "FILM_TV", "die hard", None, "NA", "THEATRICAL_RELEASE", 1988, 7, 15, "EXACT_DAY"),
    ("MOVIE-1988-TotoroJP", "FILM_TV", "my neighbor totoro", None, "JP", "THEATRICAL_RELEASE", 1988, 4, 16, "EXACT_DAY"),
    ("MOVIE-1990-TotoroNA", "FILM_TV", "my neighbor totoro", None, "NA", "THEATRICAL_RELEASE", 1990, 7, 13, "EXACT_DAY"),
    ("MOVIE-1993-JurassicPark", "FILM_TV", "jurassic park", None, "NA", "THEATRICAL_RELEASE", 1993, 6, 11, "EXACT_DAY"),
    ("MOVIE-1995-ToyStory", "FILM_TV", "toy story", None, "NA", "THEATRICAL_RELEASE", 1995, 11, 22, "EXACT_DAY"),
    ("MOVIE-1999-TheMatrix", "FILM_TV", "the matrix", None, "NA", "THEATRICAL_RELEASE", 1999, 3, 31, "EXACT_DAY"),
    ("MOVIE-2001-SpiritedAwayJP", "FILM_TV", "spirited away", None, "JP", "THEATRICAL_RELEASE", 2001, 7, 20, "EXACT_DAY"),
    ("MOVIE-2002-SpiritedAwayNA", "FILM_TV", "spirited away", None, "NA", "THEATRICAL_RELEASE", 2002, 9, 20, "EXACT_DAY"),
    # --- TELEVISION SERIES PREMIERES (10 verified premieres 1975-1989 incl. Simpsons Dec 1989) ---
    ("TV-1975-SNL", "FILM_TV", "saturday night live", None, "NA", "TV_SERIES_PREMIERE", 1975, 10, 11, "EXACT_DAY"),
    ("TV-1982-KnightRider", "FILM_TV", "knight rider", None, "NA", "TV_SERIES_PREMIERE", 1982, 9, 26, "EXACT_DAY"),
    ("TV-1982-Cheers", "FILM_TV", "cheers", None, "NA", "TV_SERIES_PREMIERE", 1982, 9, 30, "EXACT_DAY"),
    ("TV-1983-ATeam", "FILM_TV", "the a-team", None, "NA", "TV_SERIES_PREMIERE", 1983, 1, 23, "EXACT_DAY"),
    ("TV-1984-MiamiVice", "FILM_TV", "miami vice", None, "NA", "TV_SERIES_PREMIERE", 1984, 9, 16, "EXACT_DAY"),
    ("TV-1985-MacGyver", "FILM_TV", "macgyver", None, "NA", "TV_SERIES_PREMIERE", 1985, 9, 29, "EXACT_DAY"),
    ("TV-1987-StarTrekTNG", "FILM_TV", "star trek: the next generation", None, "NA", "TV_SERIES_PREMIERE", 1987, 9, 28, "EXACT_DAY"),
    ("TV-1989-DragonBallZ", "FILM_TV", "dragon ball z", None, "JP", "TV_SERIES_PREMIERE", 1989, 4, 26, "EXACT_DAY"),
    ("TV-1989-Seinfeld", "FILM_TV", "seinfeld", None, "NA", "TV_SERIES_PREMIERE", 1989, 7, 5, "EXACT_DAY"),
    ("TV-Dec89-TheSimpsons", "FILM_TV", "the simpsons", None, "NA", "TV_SERIES_PREMIERE", 1989, 12, 17, "EXACT_DAY"),
]

# Negative controls that MUST return 0 matching rows
NEGATIVE_CASES: list[tuple[str, str, tuple]] = [
    ("NEG-Bonk-PS3-1989", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='playstation-3' AND r.year=1989 AND LOWER(e.canonical_title) LIKE '%bonk%'", ()),
    ("NEG-Bonk-PSP-1989", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='psp' AND r.year=1989 AND LOWER(e.canonical_title) LIKE '%bonk%'", ()),
    ("NEG-Periscope-PS2-1966", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='playstation-2' AND r.year=1966", ()),
    ("NEG-PacMan-SNES-1980", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='super-nintendo' AND r.year=1980", ()),
    ("NEG-AceAttorney-Switch-2014", "SELECT COUNT(*) FROM historical_releases r WHERE r.category='GAME' AND r.platform_id='switch' AND r.year < 2017", ()),
    ("NEG-SuperMarioLand-NotDec89", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='gameboy' AND r.year=1989 AND r.month=12 AND LOWER(e.canonical_title)='super mario land'", ()),
    ("NEG-MegaMan2-NotDec89", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='nes' AND r.year=1989 AND r.month=12 AND LOWER(e.canonical_title)='mega man 2'", ()),
    ("NEG-TurboOutRun-NotDec89", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='MUSIC' AND r.year=1989 AND r.month=12 AND LOWER(e.canonical_title) LIKE '%turbo outrun%'", ()),
    ("NEG-Battlefield1942-NotJan1", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='MUSIC' AND r.date_precision='EXACT_DAY' AND r.month=1 AND r.day=1 AND LOWER(e.canonical_title) LIKE '%battlefield 1942%'", ()),
    ("NEG-SpiritedAway-No2024Outlier", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='FILM_TV' AND r.year=2024 AND LOWER(e.canonical_title)='spirited away'", ()),
    ("NEG-DragonBallManga-NotTV", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.release_type='TV_SERIES_PREMIERE' AND r.year=1984 AND LOWER(e.canonical_title)='dragon ball'", ()),
    ("NEG-Seinfeld-NotDec89", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.release_type='TV_SERIES_PREMIERE' AND r.year=1989 AND r.month=12 AND LOWER(e.canonical_title)='seinfeld'", ()),
]


def main() -> int:
    errors: list[str] = []
    if not DB_PATH.is_file() or not MANIFEST_PATH.is_file():
        print("FAIL: bundled historical_archive.db or manifest missing", file=sys.stderr)
        return 1

    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    actual_sha = hashlib.sha256(DB_PATH.read_bytes()).hexdigest()
    if actual_sha != manifest.get("database_sha256"):
        errors.append(f"Archive SHA-256 mismatch: disk={actual_sha} manifest={manifest.get('database_sha256')}")

    con = sqlite3.connect(f"file:{DB_PATH}?mode=ro", uri=True)
    con.row_factory = sqlite3.Row

    # 1. Structural & 100% population invariants
    if con.execute("PRAGMA quick_check").fetchone()[0] != "ok":
        errors.append("PRAGMA quick_check failed")
    if con.execute("PRAGMA foreign_key_check").fetchall():
        errors.append("PRAGMA foreign_key_check returned violations")
    if con.execute("PRAGMA user_version").fetchone()[0] != 1:
        errors.append("PRAGMA user_version != 1")

    pop_checks = {
        "year_only_fabricated_month_or_day": "SELECT COUNT(*) FROM historical_releases WHERE date_precision='YEAR_ONLY' AND (month IS NOT NULL OR day IS NOT NULL)",
        "exact_month_fabricated_day": "SELECT COUNT(*) FROM historical_releases WHERE date_precision='EXACT_MONTH' AND day IS NOT NULL",
        "non_leap_feb29": "SELECT COUNT(*) FROM historical_releases WHERE month=2 AND day=29 AND NOT ((year % 4 = 0 AND year % 100 != 0) OR (year % 400 = 0))",
        "missing_provenance": "SELECT COUNT(*) FROM historical_releases r WHERE NOT EXISTS (SELECT 1 FROM historical_evidence ev WHERE ev.release_id=r.release_id)",
        "single_lineage_corroborated": "SELECT COUNT(*) FROM historical_releases WHERE verification_status='VERIFIED_CORROBORATED' AND lineage_count < 2",
        "unqualified_general_release_games": "SELECT COUNT(*) FROM historical_releases WHERE category='GAME' AND release_type='GENERAL_RELEASE'",
        "music_film_tv_jan1_placeholders": "SELECT COUNT(*) FROM historical_releases WHERE category IN ('MUSIC','FILM_TV') AND date_precision='EXACT_DAY' AND month=1 AND day=1",
        "music_fabricated_world": "SELECT COUNT(*) FROM historical_releases WHERE category='MUSIC' AND region='WORLD'",
        "music_fabricated_game_soundtrack": "SELECT COUNT(*) FROM historical_releases WHERE category='MUSIC' AND release_type='GAME_SOUNDTRACK'",
    }
    for name, sql in pop_checks.items():
        cnt = con.execute(sql).fetchone()[0]
        if cnt != 0:
            errors.append(f"Population invariant {name} failed: {cnt} rows")

    for plat, min_year in PLATFORM_FIRST_COMMERCIAL_YEAR.items():
        cnt = con.execute(
            "SELECT COUNT(*) FROM historical_releases WHERE category='GAME' AND platform_id=? AND year < ?",
            (plat, min_year),
        ).fetchone()[0]
        if cnt != 0:
            errors.append(f"Pre-launch impossible rows on {plat} (< {min_year}): {cnt}")

    # 2. Positive accuracy cases across Games, Hardware, Print, Music, Movies, and TV
    for label, cat, needle, plat, reg, rel_type, exp_y, exp_m, exp_d, exp_prec in POSITIVE_CASES:
        sql = (
            "SELECT r.year, r.month, r.day, r.date_precision, r.primary_provider_id, r.primary_record_id "
            "FROM historical_releases r JOIN historical_entities e ON e.entity_id = r.entity_id "
            "WHERE r.category = ? AND r.year = ? "
            "AND (LOWER(e.canonical_title) LIKE ? OR LOWER(COALESCE(e.original_title, '')) LIKE ?)"
        )
        params: list[object] = [cat, exp_y, f"%{needle.lower()}%", f"%{needle.lower()}%"]
        if plat is not None:
            sql += " AND r.platform_id = ?"
            params.append(plat)
        if reg is not None:
            sql += " AND r.region = ?"
            params.append(reg)
        if rel_type is not None:
            sql += " AND r.release_type = ?"
            params.append(rel_type)
        if exp_m is not None:
            sql += " AND r.month = ?"
            params.append(exp_m)
        rows = con.execute(sql, params).fetchall()
        matched = any(
            r["year"] == exp_y
            and r["month"] == exp_m
            and r["day"] == exp_d
            and r["date_precision"] == exp_prec
            and bool(r["primary_provider_id"])
            and bool(r["primary_record_id"])
            for r in rows
        )
        if not matched:
            errors.append(
                f"{label}: expected ({exp_y}-{exp_m}-{exp_d}, {exp_prec}, plat={plat}, reg={reg}, type={rel_type}), "
                f"got {[dict(x) for x in rows[:3]]}"
            )

    # 3. Negative controls (must return 0 rows)
    for label, sql, params in NEGATIVE_CASES:
        cnt = con.execute(sql, params).fetchone()[0]
        if cnt != 0:
            errors.append(f"{label}: negative control leaked {cnt} rows")

    # 4. EXPLAIN QUERY PLAN zero full-table SCAN regression guard on all hot archive queries
    for q_name, q_sql, q_params in HOT_INDEXED_QUERIES:
        plan_lines = [str(row[3]) for row in con.execute(f"EXPLAIN QUERY PLAN {q_sql}", q_params).fetchall()]
        if any(line.startswith("SCAN ") for line in plan_lines):
            errors.append(f"Query plan regression ({q_name}) performs full-table SCAN: {plan_lines}")

    # 5. Statistical day=1 placeholder spike detector across every (category, provider) with >= 50 EXACT_DAY rows
    day1_rows = con.execute("""
        SELECT category, primary_provider_id,
               SUM(CASE WHEN day = 1 THEN 1 ELSE 0 END) AS day1_cnt,
               COUNT(*) AS exact_day_cnt
        FROM historical_releases
        WHERE date_precision = 'EXACT_DAY'
        GROUP BY category, primary_provider_id
        HAVING COUNT(*) >= 50
    """).fetchall()
    for row in day1_rows:
        ratio = row["day1_cnt"] / max(1, row["exact_day_cnt"])
        if ratio > 0.10:
            errors.append(
                f"Statistical day=1 placeholder spike in ({row['category']}, {row['primary_provider_id']}): "
                f"{row['day1_cnt']}/{row['exact_day_cnt']} ({ratio*100:.1f}% > 10%)"
            )

    # 6. 100% HTTPS & allowlisted host verification across all URL columns in releases & evidence (INV-923)
    url_queries = [
        ("releases.evidence_url", "SELECT DISTINCT evidence_url FROM historical_releases WHERE evidence_url IS NOT NULL"),
        ("evidence.original_evidence_url", "SELECT DISTINCT original_evidence_url FROM historical_evidence WHERE original_evidence_url IS NOT NULL"),
    ]
    for col_name, sql in url_queries:
        for (url_val,) in con.execute(sql).fetchall():
            parsed = urlparse(url_val)
            if parsed.scheme != "https" or (parsed.hostname or "").lower() not in ALLOWED_ARCHIVE_HOSTS:
                errors.append(f"Disallowed URL in {col_name}: {url_val}")
                break

    con.close()

    # 7. Benchmark mutation self-test (ASTRA-FINAL-005): prove benchmark rejects dropped/corrupted days
    try:
        sys.path.insert(0, str(ROOT / "scripts"))
        import run_historical_benchmark as _bench_mod
        _bench_mod.run_mutation_self_test()
    except Exception as exc:
        errors.append(f"Benchmark mutation self-test failed: {exc}")

    if errors:
        for err in errors:
            print(f"FAIL: {err}", file=sys.stderr)
        print(f"Historical archive accuracy verification FAILED ({len(errors)} errors)", file=sys.stderr)
        return 1

    print(
        f"PASS historical archive accuracy: {len(POSITIVE_CASES)} positive cases "
        f"(Games/Hardware/Print/Music/Movies/TV), {len(NEGATIVE_CASES)} negative controls, "
        f"{len(pop_checks)} population invariants, {len(PLATFORM_FIRST_COMMERCIAL_YEAR)} launch floors, "
        f"{len(HOT_INDEXED_QUERIES)} zero-SCAN plans, day=1 spike + HTTPS URL allowlist + mutation self-test"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
