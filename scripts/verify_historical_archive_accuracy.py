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

import argparse
import contextlib
import hashlib
import io
import json
import os
import sqlite3
import sys
import tempfile
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT / "scripts") not in sys.path:
    sys.path.insert(0, str(ROOT / "scripts"))
import build_historical_archive as _builder_mod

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
    ("pocket_watch_dual_key_lookup", "SELECT r.release_id FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE e.category='GAME' AND e.platform_id='mega-drive' AND e.normalized_title IN ('golden axe', 'golden axe usa') AND r.verification_status NOT IN ('UNVERIFIED','REJECTED') ORDER BY r.year ASC, r.release_id ASC LIMIT 64", ()),
    ("newspaper_dec1989_films", "SELECT r.release_id FROM historical_releases r WHERE r.category='FILM_TV' AND r.year=1989 AND (r.month=12 OR r.month IS NULL) LIMIT 40", ()),
    ("provenance_evidence_lookup", "SELECT evidence_id FROM historical_evidence WHERE release_id = 1", ()),
    ("conflict_entity_lookup", "SELECT conflict_id FROM historical_conflicts WHERE entity_id = 1", ()),
]

PLATFORM_LAUNCH_DATES = _builder_mod.PLATFORM_LAUNCH_DATES
PLATFORM_FIRST_COMMERCIAL_YEAR = _builder_mod.PLATFORM_FIRST_COMMERCIAL_YEAR

# Exact positive assertions: (label, category, title_substr, platform_id, region, release_type, y, m, d, prec)
POSITIVE_CASES: list[tuple[str, str, str, str | None, str | None, str | None, int, int | None, int | None, str]] = [
    # --- GAMES (17 verified exact cases across eras, platforms & regional splits) ---
    ("GAME-Dec89-GoldenAxe", "GAME", "golden axe", "mega-drive", "JP", None, 1989, 12, 23, "EXACT_DAY"),
    ("GAME-Dec89-AkumajoJP", "GAME", "悪魔城伝説", "nes", "JP", None, 1989, 12, 22, "EXACT_DAY"),
    ("GAME-Dec89-Abadox", "GAME", "abadox", "nes", "JP", None, 1989, 12, 15, "EXACT_DAY"),
    ("GAME-Dec89-RedAlert", "GAME", "red alert", "pc-engine-cd", "JP", None, 1989, 12, 28, "EXACT_DAY"),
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
    ("GAME-2015-SplatoonJP", "GAME", "splatoon", "wii-u", "JP", "PHYSICAL_PACKAGE", 2015, 5, 28, "EXACT_DAY"),
    # --- ASTRA-RELEASE-012: Sega Mega CD & Super 32X structured platform routing ---
    ("GAME-SegaCD-FinalFightCD", "GAME", "final fight cd", "sega-cd", "JP", None, 1993, 4, 2, "EXACT_DAY"),
    ("GAME-SegaCD-SonicCD", "GAME", "sonic the hedgehog cd", "sega-cd", "JP", None, 1993, 9, 23, "EXACT_DAY"),
    ("GAME-SegaCD-LunarSilverStar", "GAME", "lunar the silver star", "sega-cd", "JP", None, 1992, 6, 26, "EXACT_DAY"),
    ("GAME-SegaCD-LunarEternalBlue", "GAME", "lunar eternal blue", "sega-cd", "JP", None, 1994, 12, 22, "EXACT_DAY"),
    ("GAME-SegaCD-ShiningForceCD", "GAME", "shining force cd", "sega-cd", "JP", None, 1994, 7, 22, "EXACT_DAY"),
    ("GAME-SegaCD-Silpheed", "GAME", "silpheed", "sega-cd", "JP", None, 1993, 7, 30, "EXACT_DAY"),
    ("GAME-Sega32X-VirtuaRacingDeluxe", "GAME", "バーチャレーシング デラックス", "sega-32x", "JP", None, 1994, 12, 16, "EXACT_DAY"),
    ("GAME-Sega32X-DOOM", "GAME", "doom", "sega-32x", "JP", None, 1994, 12, 3, "EXACT_DAY"),
    ("GAME-Sega32X-MortalKombat2", "GAME", "モータルコンバット2", "sega-32x", "JP", None, 1995, 5, 19, "EXACT_DAY"),
    # --- ASTRA-RELEASE-013: Distinct 3DS '+' editions must remain separate ---
    ("GAME-3DS-NewLovePlus-Digital", "GAME", "newラブプラス", "nintendo-3ds", "JP", "DIGITAL_RELEASE", 2012, 12, 27, "EXACT_DAY"),
    ("GAME-3DS-NewLovePlusPlus-Physical", "GAME", "newラブプラス+", "nintendo-3ds", "JP", "PHYSICAL_PACKAGE", 2014, 3, 27, "EXACT_DAY"),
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
    ("TV-1990-LawAndOrderNA", "FILM_TV", "law & order", None, "NA", "TV_SERIES_PREMIERE", 1990, 9, 13, "EXACT_DAY"),
    ("TV-1993-LawAndOrderEU", "FILM_TV", "law & order", None, "EU", "REGIONAL_BROADCAST", 1993, 7, 13, "EXACT_DAY"),
]

# Negative controls that MUST return 0 matching rows
NEGATIVE_CASES: list[tuple[str, str, tuple]] = [
    ("NEG-Bonk-PS3-1989", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='playstation-3' AND r.year=1989 AND LOWER(e.canonical_title) LIKE '%bonk%'", ()),
    ("NEG-Bonk-PSP-1989", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='psp' AND r.year=1989 AND LOWER(e.canonical_title) LIKE '%bonk%'", ()),
    ("NEG-Periscope-PS2-1966", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='playstation-2' AND r.year=1966", ()),
    ("NEG-PS2-PreLaunch-2000", "SELECT COUNT(*) FROM historical_releases r WHERE r.category='GAME' AND r.platform_id='playstation-2' AND r.year=2000 AND (r.month < 3 OR (r.month = 3 AND r.day < 4))", ()),
    ("NEG-DS-PreLaunch-2004", "SELECT COUNT(*) FROM historical_releases r WHERE r.category='GAME' AND r.platform_id='nintendo-ds' AND r.year=2004 AND (r.month < 11 OR (r.month = 11 AND r.day < 21))", ()),
    ("NEG-NES-MADB-Post1995", "SELECT COUNT(*) FROM historical_releases r WHERE r.category='GAME' AND r.platform_id='nes' AND r.primary_provider_id='madb' AND r.year > 1995", ()),
    ("NEG-PacMan-SNES-1980", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='super-nintendo' AND r.year=1980", ()),
    ("NEG-AceAttorney-Switch-2014", "SELECT COUNT(*) FROM historical_releases r WHERE r.category='GAME' AND r.platform_id='switch' AND r.year < 2017", ()),
    ("NEG-SuperMarioLand-NotDec89", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='gameboy' AND r.year=1989 AND r.month=12 AND LOWER(e.canonical_title)='super mario land'", ()),
    ("NEG-MegaMan2-NotDec89", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='nes' AND r.year=1989 AND r.month=12 AND LOWER(e.canonical_title)='mega man 2'", ()),
    ("NEG-TurboOutRun-NotDec89", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='MUSIC' AND r.year=1989 AND r.month=12 AND LOWER(e.canonical_title) LIKE '%turbo outrun%'", ()),
    ("NEG-Battlefield1942-NotJan1", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='MUSIC' AND r.date_precision='EXACT_DAY' AND r.month=1 AND r.day=1 AND LOWER(e.canonical_title) LIKE '%battlefield 1942%'", ()),
    ("NEG-SpiritedAway-No2024Outlier", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='FILM_TV' AND r.year=2024 AND LOWER(e.canonical_title)='spirited away'", ()),
    ("NEG-DragonBallManga-NotTV", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.release_type='TV_SERIES_PREMIERE' AND r.year=1984 AND LOWER(e.canonical_title)='dragon ball'", ()),
    ("NEG-Seinfeld-NotDec89", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.release_type='TV_SERIES_PREMIERE' AND r.year=1989 AND r.month=12 AND LOWER(e.canonical_title)='seinfeld'", ()),
    ("NEG-LawAndOrder-Not1993NA", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='FILM_TV' AND r.region='NA' AND r.year=1993 AND LOWER(e.canonical_title)='law & order'", ()),
    ("NEG-PSoneBooks-NotOriginal", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.event_type='ORIGINAL_RELEASE' AND LOWER(e.canonical_title) LIKE '%ps one books%'", ()),
    ("NEG-MHP2ndG-OnlineNotOriginal", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='psp' AND LOWER(e.canonical_title)='モンスターハンターポータブル 2nd g' AND r.event_type='ORIGINAL_RELEASE' AND r.edition='オンラインパッケージ'", ()),
    ("NEG-Splatoon-SameDayDigitalNotReissue", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='wii-u' AND LOWER(e.canonical_title)='splatoon' AND r.year=2015 AND r.month=5 AND r.day=28 AND r.event_type='REISSUE'", ()),
    ("NEG-NoSameDayDigitalReissue", "SELECT COUNT(*) FROM historical_releases r1 JOIN historical_releases r2 ON r1.entity_id=r2.entity_id AND r1.region=r2.region AND r1.year=r2.year AND COALESCE(r1.month,-1)=COALESCE(r2.month,-1) AND COALESCE(r1.day,-1)=COALESCE(r2.day,-1) WHERE r1.event_type='ORIGINAL_RELEASE' AND r2.release_type='DIGITAL_REISSUE'", ()),
    ("NEG-SegaCD-NotOnMegaDrive", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='mega-drive' AND LOWER(e.canonical_title) IN ('final fight cd','shining force cd','sonic the hedgehog cd','lunar eternal blue','lunar eternal blue mega-cd版','lunar the silver star','silpheed')", ()),
    ("NEG-Sega32X-NotOnMegaDrive", "SELECT COUNT(*) FROM historical_releases r JOIN historical_entities e ON e.entity_id=r.entity_id WHERE r.category='GAME' AND r.platform_id='mega-drive' AND (e.canonical_title LIKE '%32X%' OR LOWER(e.canonical_title)='doom' OR e.canonical_title LIKE '%バーチャレーシング デラックス%')", ()),
    ("NEG-NewLovePlus-NotCollapsed", "SELECT CASE WHEN COUNT(DISTINCT e.entity_id) >= 2 THEN 0 ELSE 1 END FROM historical_entities e WHERE e.platform_id='nintendo-3ds' AND e.canonical_title IN ('NEWラブプラス','NEWラブプラス+')", ()),
]


def run_synthetic_importer_admission_self_test() -> None:
    """D01/D05/D06/D07 deterministic importer admission self-test against synthetic adversarial inputs."""
    def v(x: str) -> dict[str, str]:
        return {"value": x}

    with tempfile.TemporaryDirectory() as td:
        lab = Path(td)
        raw = lab / "raw"
        raw.mkdir()
        # D01 + D06: missing stmtPlat, wrong-platform stmtPlat, blank stmtPlat, day-before-launch, day-of-launch, unknown-month in launch year
        (raw / "wikidata_games_qualified.json").write_text(json.dumps({
            "platforms": {
                "nintendo-ds": {
                    "rows": [
                        {"game": v("http://www.wikidata.org/entity/Q1"), "gameLabel": v("Missing Qual"), "precision": v("11"), "pubDate": v("2005-05-20T00:00:00Z"), "regionLabel": v("Japan")},
                        {"game": v("http://www.wikidata.org/entity/Q2"), "gameLabel": v("Wrong Plat"), "precision": v("11"), "pubDate": v("2005-05-20T00:00:00Z"), "regionLabel": v("Japan"), "stmtPlat": v("http://www.wikidata.org/entity/Q172742")},
                        {"game": v("http://www.wikidata.org/entity/Q3"), "gameLabel": v("Blank Plat"), "precision": v("11"), "pubDate": v("2005-05-20T00:00:00Z"), "regionLabel": v("Japan"), "stmtPlat": v("")},
                        {"game": v("http://www.wikidata.org/entity/Q4"), "gameLabel": v("Day Before Launch"), "precision": v("11"), "pubDate": v("2004-12-01T00:00:00Z"), "regionLabel": v("Japan"), "stmtPlat": v("http://www.wikidata.org/entity/Q170323")},
                        {"game": v("http://www.wikidata.org/entity/Q5"), "gameLabel": v("Day Of Launch"), "precision": v("11"), "pubDate": v("2004-12-02T00:00:00Z"), "regionLabel": v("Japan"), "stmtPlat": v("http://www.wikidata.org/entity/Q170323")},
                        {"game": v("http://www.wikidata.org/entity/Q6"), "gameLabel": v("Unknown Month Launch Year"), "precision": v("9"), "pubDate": v("2004-00-00T00:00:00Z"), "regionLabel": v("Japan"), "stmtPlat": v("http://www.wikidata.org/entity/Q170323")},
                    ]
                }
            }
        }), encoding="utf-8")
        # D05 + D07: Manga rejected, NBC US PreferredRank -> NA TV_SERIES_PREMIERE, Spain pq:P291 -> EU REGIONAL_BROADCAST
        (raw / "wikidata_tv_series.json").write_text(json.dumps({
            "results": {
                "bindings": [
                    {"tv": v("http://www.wikidata.org/entity/Q98765"), "tvLabel": v("Fixture Manga"), "countryLabel": v("United States"), "startDate": v("1993-07-13T00:00:00Z"), "precision": v("11"), "instanceOf": v("manga"), "placeOfPublication": v("Spain")},
                    {"tv": v("http://www.wikidata.org/entity/Q321423"), "tvLabel": v("Law & Order"), "countryLabel": v("United States"), "startDate": v("1993-07-13T00:00:00Z"), "precision": v("11"), "rank": v("http://wikiba.se/ontology#NormalRank"), "placeOfPublication": v("Spain"), "stmt": v("http://www.wikidata.org/entity/statement/Q321423-es")},
                    {"tv": v("http://www.wikidata.org/entity/Q321423"), "tvLabel": v("Law & Order"), "countryLabel": v("United States"), "startDate": v("1990-09-13T00:00:00Z"), "precision": v("11"), "rank": v("http://wikiba.se/ontology#PreferredRank"), "stmt": v("http://www.wikidata.org/entity/statement/Q321423-us")},
                ]
            }
        }), encoding="utf-8")
        # D07: Home video disc rejected from theatrical films
        (raw / "wikidata_films.json").write_text(json.dumps({
            "rows": [
                {"film": v("http://www.wikidata.org/entity/Q98764"), "filmLabel": v("Fixture Disc"), "pubDate": v("2016-05-07T00:00:00Z"), "precision": v("11"), "releaseType": v("home video")},
            ]
        }), encoding="utf-8")
        with contextlib.redirect_stdout(io.StringIO()):
            _builder_mod.build_archive(raw, lab / "test.db", lab / "test.json", None)
        con = sqlite3.connect(str(lab / "test.db"))
        rows = con.execute(
            "SELECT e.canonical_title, r.platform_id, r.region, r.year, r.month, r.day, r.release_type "
            "FROM historical_releases r JOIN historical_entities e ON e.entity_id = r.entity_id "
            "ORDER BY e.canonical_title, r.region"
        ).fetchall()
        con.close()
        expected = [
            ("Day Of Launch", "nintendo-ds", "JP", 2004, 12, 2, "PLATFORM_RELEASE"),
            ("Law & Order", None, "EU", 1993, 7, 13, "REGIONAL_BROADCAST"),
            ("Law & Order", None, "NA", 1990, 9, 13, "TV_SERIES_PREMIERE"),
            ("Unknown Month Launch Year", "nintendo-ds", "JP", 2004, None, None, "PLATFORM_RELEASE"),
        ]
        assert rows == expected, f"Synthetic importer admission mismatch:\n  actual  ={rows}\n  expected={expected}"

        # ASTRA-RELEASE-002: Verify MADB format vs chronology separation across all 4 controls:
        # simultaneous launch download, later download after physical, budget version, and ambiguous digital-only.
        assert _builder_mod.classify_madb_distribution_and_event("Splatoon", "オンラインパッケージ", (2015, 5, 28), (2015, 5, 28)) == ("DIGITAL_RELEASE", "ORIGINAL_RELEASE")
        assert _builder_mod.classify_madb_distribution_and_event("Later Download", "オンラインパッケージ", (2016, 1, 10), (2015, 5, 28)) == ("DIGITAL_REISSUE", "REISSUE")
        assert _builder_mod.classify_madb_distribution_and_event("Armored Core PS one Books", "物理パッケージ", (2002, 1, 1), None) == ("BUDGET_REISSUE", "REISSUE")
        assert _builder_mod.classify_madb_distribution_and_event("Digital Only Title", "オンラインパッケージ", (2010, 3, 18), None) == ("DIGITAL_RELEASE", "DIGITAL_DISTRIBUTION")

        # ASTRA-RELEASE-012: Verify MADB structured add-on platform routing
        assert _builder_mod.resolve_madb_platform({"schema:gamePlatform": "メガドライブ", "schema:requirements": "スーパー32X"}) == "sega-32x"
        assert _builder_mod.resolve_madb_platform({"schema:gamePlatform": "メガドライブ", "ma:mediaFormat": "Compact Disc"}) == "sega-cd"
        assert _builder_mod.resolve_madb_platform({"schema:gamePlatform": "メガドライブ", "schema:requirements": "メガCD"}) == "sega-cd"
        assert _builder_mod.resolve_madb_platform({"schema:gamePlatform": "メガドライブ"}) == "mega-drive"
        assert _builder_mod.resolve_madb_platform({"schema:gamePlatform": "PCエンジン", "ma:mediaFormat": "CD-ROM"}) == "pc-engine-cd"
        assert _builder_mod.resolve_madb_platform({"schema:gamePlatform": "ファミリーコンピュータ", "ma:mediaFormat": "ディスクカード"}) == "famicom-disk"

        # ASTRA-RELEASE-013: Verify kana voicing preserved and '+' edition identity distinct
        assert _builder_mod.normalize_title("が") != _builder_mod.normalize_title("か")
        assert _builder_mod.normalize_title("パ") != _builder_mod.normalize_title("ハ")
        assert _builder_mod.normalize_title("Pokémon") == "pokemon"
        assert _builder_mod.edition_identity_key("NEWラブプラス") != _builder_mod.edition_identity_key("NEWラブプラス+")

        # ASTRA-RELEASE-014: Verify order-independent primary selection for same-day physical + digital launch
        import zipfile
        rec_phys = {
            "@id": "https://mediaarts-db.artmuseums.go.jp/id/M999002",
            "schema:identifier": "M999002",
            "rdfs:label": "Synth Launch Game",
            "schema:name": [{"@value": "Synth Launch Game", "@language": "en"}],
            "schema:gamePlatform": "Wii U",
            "schema:datePublished": "2015-05-28",
            "ma:additionalGenre": "物理パッケージ",
        }
        rec_dig = {
            "@id": "https://mediaarts-db.artmuseums.go.jp/id/M999001",
            "schema:identifier": "M999001",
            "rdfs:label": "Synth Launch Game",
            "schema:name": [{"@value": "Synth Launch Game", "@language": "en"}],
            "schema:gamePlatform": "Wii U",
            "schema:datePublished": "2015-05-28",
            "ma:additionalGenre": "オンラインパッケージ",
        }
        order_results = []
        for idx, recs in enumerate(([rec_phys, rec_dig], [rec_dig, rec_phys])):
            sub = lab / f"order_{idx}"
            sub.mkdir()
            with zipfile.ZipFile(sub / "madb_gm301_json.zip", "w") as zf:
                zf.writestr("metadata301.json", json.dumps({"@graph": recs}))
            with contextlib.redirect_stdout(io.StringIO()):
                _builder_mod.build_archive(sub, sub / "out.db", sub / "out.json", None)
            oc = sqlite3.connect(str(sub / "out.db"))
            order_results.append(oc.execute(
                "SELECT release_type, event_type, primary_record_id FROM historical_releases"
            ).fetchall())
            oc.close()
        assert order_results[0] == order_results[1] == [("PHYSICAL_PACKAGE", "ORIGINAL_RELEASE", "M999002")], (
            f"Order-dependent same-day build detected: {order_results}"
        )

        # INV-FA-22: Verify displayed evidence-date agreement predicate catches a conflicting-date row.
        f22_db = sqlite3.connect(":memory:")
        f22_db.executescript("""
            CREATE TABLE historical_releases(
                release_id INTEGER PRIMARY KEY, year INTEGER NOT NULL, month INTEGER, day INTEGER,
                verification_status TEXT NOT NULL, conflict_status TEXT NOT NULL
            );
            CREATE TABLE historical_evidence(
                evidence_id INTEGER PRIMARY KEY, release_id INTEGER NOT NULL,
                asserted_year INTEGER, asserted_month INTEGER, asserted_day INTEGER
            );
            INSERT INTO historical_releases VALUES (1, 2000, 12, 25, 'SOURCED_SECONDARY', 'NONE');
            INSERT INTO historical_evidence VALUES (1, 1, 2001, 2, 8);
            INSERT INTO historical_releases VALUES (2, 2000, 12, 25, 'UNVERIFIED', 'EVIDENCE_DATE_MISMATCH');
            INSERT INTO historical_evidence VALUES (2, 2, 2001, 2, 8);
        """)
        mismatched = f22_db.execute(DISPLAYED_EVIDENCE_MISMATCH_SQL).fetchone()[0]
        f22_db.close()
        assert mismatched == 1, f"INV-FA-22 mutation self-test failed: expected 1 mismatch, got {mismatched}"


DISPLAYED_EVIDENCE_MISMATCH_SQL = (
    "SELECT COUNT(*) FROM historical_releases r "
    "WHERE r.verification_status NOT IN ('UNVERIFIED', 'REJECTED') "
    "AND NOT EXISTS ("
    "SELECT 1 FROM historical_evidence ev WHERE ev.release_id = r.release_id "
    "AND r.year = ev.asserted_year "
    "AND (r.month IS NULL OR r.month = ev.asserted_month) "
    "AND (r.day IS NULL OR r.day = ev.asserted_day))"
)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--title-fixture", type=Path, help="Export title and index key pairs for host JVM tests.")
    args = parser.parse_args()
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
        "displayed_evidence_date_mismatch": DISPLAYED_EVIDENCE_MISMATCH_SQL,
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

    # Exact (year, month, day) global + regional platform commercial launch-date floor check (D01 / CFC-001)
    prelaunch_violations: list[tuple] = []
    for row in con.execute(
        "SELECT r.release_id, r.platform_id, r.region, r.year, r.month, r.day, e.canonical_title "
        "FROM historical_releases r JOIN historical_entities e ON e.entity_id = r.entity_id "
        "WHERE r.category = 'GAME' AND r.platform_id IS NOT NULL"
    ).fetchall():
        if _builder_mod.is_before_platform_launch(row["platform_id"], row["region"], row["year"], row["month"], row["day"]):
            prelaunch_violations.append(tuple(row))
    if prelaunch_violations:
        errors.append(
            f"Pre-launch impossible rows across exact (Y,M,D) global/regional launch floors: "
            f"{len(prelaunch_violations)} (sample: {prelaunch_violations[:3]})"
        )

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

    if args.title_fixture and not errors:
        rows = con.execute(
            "SELECT canonical_title, normalized_title FROM historical_entities "
            "WHERE category = 'GAME' ORDER BY entity_id"
        )
        args.title_fixture.parent.mkdir(parents=True, exist_ok=True)
        tmp_fixture = args.title_fixture.with_name(f".{args.title_fixture.name}.{os.getpid()}.tmp")
        try:
            with tmp_fixture.open("w", encoding="utf-8", newline="\n") as fixture:
                count = con.execute("SELECT COUNT(*) FROM historical_entities WHERE category = 'GAME'").fetchone()[0]
                fixture.write(f"{count}\n")
                for title, key in rows:
                    if any(ch in title or ch in key for ch in "\t\r\n"):
                        errors.append("Invalid delimiter in historical game title or index key")
                        break
                    fixture.write(f"{title}\t{key}\n")
            if errors:
                tmp_fixture.unlink(missing_ok=True)
            else:
                os.replace(tmp_fixture, args.title_fixture)
        except Exception:
            tmp_fixture.unlink(missing_ok=True)
            raise
    con.close()

    # 7. Benchmark mutation self-test (ASTRA-FINAL-005 & CFC-009) + Importer admission self-test (D01/D05/D06/D07)
    try:
        import run_historical_benchmark as _bench_mod
        _bench_mod.run_mutation_self_test()
    except Exception as exc:
        errors.append(f"Benchmark mutation self-test failed: {exc}")

    try:
        run_synthetic_importer_admission_self_test()
    except Exception as exc:
        errors.append(f"Synthetic importer admission self-test failed: {exc}")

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
