# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Reproducible off-device Historical Discovery Archive builder.

Ingests verified, openly licensed snapshots from admitted providers:
  - Provider A & I: Wikidata structured statements (CC0-1.0) — platform/region-qualified games,
    hardware releases, and theatrical films (excluding deprecated statements).
  - Provider B: Game Preservation Society GACN bulk JSON-LD (CC0-1.0) — physical game
    manifestations and vintage print publications/magazines with original JPY prices.
  - Provider C & I: Japan Media Arts Database (MADB v1.2.22, Agency for Cultural Affairs / NCAR,
    free secondary use with attribution) — game packages (gm301) and anime films (an205).
  - Provider D: GameDB v1 (CC0-1.0, Tier D supplemental) — North American physical releases
    across NES, SNES, Game Boy, Sega Genesis, TurboGrafx-16, and TurboGrafx-CD.
  - Provider G: MusicBrainz CC0 core metadata — original video game soundtracks, albums,
    and singles (strictly excluding noncommercial supplementary tables and reissues).
  - Provider H & J: Wikimedia Commons openly licensed historical audiovisual references and
    curated verified institutional/official references.

Outputs:
  1. Compact, indexed read-only SQLite archive (`app/src/main/assets/time-machine/historical_archive.db`)
     separate from the user library database, verified with PRAGMA integrity_check, quick_check,
     foreign_key_check, and EXPLAIN QUERY PLAN.
  2. Reproducible build manifest (`app/src/main/assets/time-machine/historical_archive_manifest.json`)
     with exact source URLs, SHA-256 checksums, transformation version, counts, and conflicts.
"""

from __future__ import annotations

import argparse
import calendar
import csv
import hashlib
import json
import re
import sqlite3
import unicodedata
import zipfile
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

BUILDER_VERSION = "1.0.0"
SCHEMA_VERSION = 1
MIN_VALID_YEAR = 1958
MAX_VALID_YEAR = 2026

# Canonical platform mapping for MADB Japanese platform strings & GPS platform IRIs.
MADB_PLATFORM_MAP: dict[str, str] = {
    "ファミリーコンピュータ": "nes",
    "ファミコン": "nes",
    "ファミリーコンピュータ ディスクシステム": "famicom-disk",
    "ディスクシステム": "famicom-disk",
    "スーパーファミコン": "super-nintendo",
    "NINTENDO64": "nintendo-64",
    "ニンテンドウ64": "nintendo-64",
    "ニンテンドーゲームキューブ": "gamecube",
    "ゲームキューブ": "gamecube",
    "Wii": "wii",
    "Wii U": "wii-u",
    "Nintendo Switch": "switch",
    "ゲームボーイ": "gameboy",
    "ゲームボーイカラー": "gameboy-color",
    "ゲームボーイアドバンス": "gameboy-advance",
    "ニンテンドーDS": "nintendo-ds",
    "ニンテンドー3DS": "nintendo-3ds",
    "バーチャルボーイ": "virtual-boy",
    "SG-1000": "sg-1000",
    "セガ・マークIII": "master-system",
    "マスターシステム": "master-system",
    "ゲームギア": "game-gear",
    "メガドライブ": "mega-drive",
    "メガCD": "sega-cd",
    "スーパー32X": "sega-32x",
    "セガサターン": "saturn",
    "ドリームキャスト": "dreamcast",
    "プレイステーション": "playstation",
    "PlayStation": "playstation",
    "プレイステーション2": "playstation-2",
    "PlayStation 2": "playstation-2",
    "プレイステーション3": "playstation-3",
    "PlayStation 3": "playstation-3",
    "プレイステーション・ポータブル": "psp",
    "PSP": "psp",
    "プレイステーション Vita": "ps-vita",
    "PlayStation Vita": "ps-vita",
    "Xbox": "xbox",
    "Xbox 360": "xbox-360",
    "PCエンジン": "pc-engine",
    "PCエンジンCD-ROM2": "pc-engine-cd",
    "PCエンジンSUPER CD-ROM2": "pc-engine-cd",
    "PCエンジンスーパーグラフィックス": "supergrafx",
    "PC-FX": "pc-fx",
    "ネオジオ": "arcade",
    "ネオジオCD": "neo-geo-cd",
    "ネオジオポケット": "neo-geo-pocket",
    "ネオジオポケットカラー": "neo-geo-pocket-color",
    "ワンダースワン": "wonderswan",
    "ワンダースワンカラー": "wonderswan-color",
    "3DO": "3do",
    "3DO REAL": "3do",
    "アーケード": "arcade",
    "MSX": "msx",
    "MSX2": "msx",
    "MSX2+": "msx",
    "MSXturboR": "msx",
    "PC-8801": "pc-88",
    "PC-8801mkIISR": "pc-88",
    "PC-9801": "pc-98",
    "PC-6001": "pc-6000",
    "FM-7": "fm-7",
    "FM77AV": "fm-7",
    "FM TOWNS": "fm-towns",
    "X1": "sharp-x1",
    "X68000": "sharp-x68000",
    "Microsoft Windows": "windows",
    "Windows": "windows",
    "MS-DOS": "dos",
    "DOS": "dos",
    "Macintosh": "macintosh",
    "Atari Lynx": "atari-lynx",
    "Atari Jaguar": "atari-jaguar",
    "コモドール64": "c64",
    "Amiga": "amiga",
    "ピコ": "sega-pico",
}

GAMEDB_PLATFORM_MAP: dict[str, str] = {
    "NES": "nes",
    "SNES": "super-nintendo",
    "GB": "gameboy",
    "Genesis": "mega-drive",
    "TG16": "pc-engine",
    "TGCD": "pc-engine-cd",
}

REGION_MAP: dict[str, str] = {
    "japan": "JP",
    "jp": "JP",
    "united states": "NA",
    "united states of america": "NA",
    "north america": "NA",
    "us": "NA",
    "usa": "NA",
    "canada": "NA",
    "europe": "EU",
    "eu": "EU",
    "united kingdom": "EU",
    "germany": "EU",
    "france": "EU",
    "spain": "EU",
    "italy": "EU",
    "sweden": "EU",
    "australia": "AU",
    "au": "AU",
    "south korea": "KR",
    "kr": "KR",
    "worldwide": "WORLD",
    "global": "WORLD",
}

TIER_RANK = {"A": 5, "B": 4, "C": 3, "D": 2, "E": 1}
PREC_RANK = {"EXACT_DAY": 4, "EXACT_MONTH": 3, "YEAR_ONLY": 2, "APPROXIMATE": 1, "UNKNOWN": 0}

# Authoritative commercial hardware launch dates (year, month, day) per platform — global earliest
# plus regional launch dates where distinct (D01 / CFC-001 / ASTRA-FINAL-001).
PLATFORM_LAUNCH_DATES: dict[str, dict[str, tuple[int, int, int]]] = {
    "arcade": {"GLOBAL": (1971, 1, 1)},
    "apple-ii": {"GLOBAL": (1977, 6, 10)},
    "atari-2600": {"GLOBAL": (1977, 9, 11), "NA": (1977, 9, 11)},
    "intellivision": {"GLOBAL": (1979, 12, 1), "NA": (1979, 12, 1)},
    "dos": {"GLOBAL": (1981, 8, 12)},
    "pc-6000": {"GLOBAL": (1981, 11, 1), "JP": (1981, 11, 1)},
    "pc-88": {"GLOBAL": (1981, 11, 1), "JP": (1981, 11, 1)},
    "atari-5200": {"GLOBAL": (1982, 11, 1), "NA": (1982, 11, 1)},
    "c64": {"GLOBAL": (1982, 8, 1)},
    "colecovision": {"GLOBAL": (1982, 8, 1), "NA": (1982, 8, 1)},
    "fm-7": {"GLOBAL": (1982, 11, 1), "JP": (1982, 11, 1)},
    "pc-98": {"GLOBAL": (1982, 10, 1), "JP": (1982, 10, 1)},
    "sharp-x1": {"GLOBAL": (1982, 11, 1), "JP": (1982, 11, 1)},
    "zx-spectrum": {"GLOBAL": (1982, 4, 23), "EU": (1982, 4, 23)},
    "msx": {"GLOBAL": (1983, 10, 1)},
    "nes": {"GLOBAL": (1983, 7, 15), "JP": (1983, 7, 15), "NA": (1985, 10, 18), "EU": (1986, 9, 1)},
    "sg-1000": {"GLOBAL": (1983, 7, 15), "JP": (1983, 7, 15)},
    "atari-7800": {"GLOBAL": (1984, 5, 1), "NA": (1984, 5, 1)},
    "amiga": {"GLOBAL": (1985, 7, 23)},
    "atari-st": {"GLOBAL": (1985, 6, 1)},
    "master-system": {"GLOBAL": (1985, 10, 20), "JP": (1985, 10, 20), "NA": (1986, 9, 1), "EU": (1987, 6, 1)},
    "windows": {"GLOBAL": (1985, 11, 20)},
    "famicom-disk": {"GLOBAL": (1986, 2, 21), "JP": (1986, 2, 21)},
    "pc-engine": {"GLOBAL": (1987, 10, 30), "JP": (1987, 10, 30), "NA": (1989, 8, 29)},
    "sharp-x68000": {"GLOBAL": (1987, 3, 28), "JP": (1987, 3, 28)},
    "mega-drive": {"GLOBAL": (1988, 10, 29), "JP": (1988, 10, 29), "NA": (1989, 8, 14), "EU": (1990, 9, 1)},
    "pc-engine-cd": {"GLOBAL": (1988, 12, 4), "JP": (1988, 12, 4), "NA": (1989, 11, 1)},
    "atari-lynx": {"GLOBAL": (1989, 9, 1), "NA": (1989, 9, 1)},
    "fm-towns": {"GLOBAL": (1989, 2, 28), "JP": (1989, 2, 28)},
    "gameboy": {"GLOBAL": (1989, 4, 21), "JP": (1989, 4, 21), "NA": (1989, 7, 31), "EU": (1990, 9, 28)},
    "game-gear": {"GLOBAL": (1990, 10, 6), "JP": (1990, 10, 6), "NA": (1991, 4, 1), "EU": (1991, 4, 1)},
    "neo-geo": {"GLOBAL": (1990, 4, 26), "JP": (1990, 4, 26)},
    "super-nintendo": {"GLOBAL": (1990, 11, 21), "JP": (1990, 11, 21), "NA": (1991, 8, 23), "EU": (1992, 4, 11)},
    "sega-cd": {"GLOBAL": (1991, 12, 12), "JP": (1991, 12, 12), "NA": (1992, 10, 15), "EU": (1993, 4, 2)},
    "3do": {"GLOBAL": (1993, 10, 4), "NA": (1993, 10, 4), "JP": (1994, 3, 20)},
    "atari-jaguar": {"GLOBAL": (1993, 11, 23), "NA": (1993, 11, 23)},
    "neo-geo-cd": {"GLOBAL": (1994, 9, 9), "JP": (1994, 9, 9)},
    "pc-fx": {"GLOBAL": (1994, 12, 23), "JP": (1994, 12, 23)},
    "playstation": {"GLOBAL": (1994, 12, 3), "JP": (1994, 12, 3), "NA": (1995, 9, 9), "EU": (1995, 9, 29)},
    "saturn": {"GLOBAL": (1994, 11, 22), "JP": (1994, 11, 22), "NA": (1995, 5, 11), "EU": (1995, 7, 8)},
    "sega-32x": {"GLOBAL": (1994, 11, 21), "NA": (1994, 11, 21), "EU": (1994, 12, 1), "JP": (1994, 12, 3)},
    "virtual-boy": {"GLOBAL": (1995, 7, 21), "JP": (1995, 7, 21), "NA": (1995, 8, 14)},
    "nintendo-64": {"GLOBAL": (1996, 6, 23), "JP": (1996, 6, 23), "NA": (1996, 9, 26), "EU": (1997, 3, 1)},
    "dreamcast": {"GLOBAL": (1998, 11, 27), "JP": (1998, 11, 27), "NA": (1999, 9, 9), "EU": (1999, 10, 14)},
    "gameboy-color": {"GLOBAL": (1998, 10, 21), "JP": (1998, 10, 21), "NA": (1998, 11, 18), "EU": (1998, 11, 23)},
    "neo-geo-pocket": {"GLOBAL": (1998, 10, 28), "JP": (1998, 10, 28)},
    "wonderswan": {"GLOBAL": (1999, 3, 4), "JP": (1999, 3, 4)},
    "playstation-2": {"GLOBAL": (2000, 3, 4), "JP": (2000, 3, 4), "NA": (2000, 10, 26), "EU": (2000, 11, 24)},
    "gameboy-advance": {"GLOBAL": (2001, 3, 21), "JP": (2001, 3, 21), "NA": (2001, 6, 11), "EU": (2001, 6, 22)},
    "gamecube": {"GLOBAL": (2001, 9, 14), "JP": (2001, 9, 14), "NA": (2001, 11, 18), "EU": (2002, 5, 3)},
    "xbox": {"GLOBAL": (2001, 11, 15), "NA": (2001, 11, 15), "JP": (2002, 2, 22), "EU": (2002, 3, 14)},
    "nintendo-ds": {"GLOBAL": (2004, 11, 21), "NA": (2004, 11, 21), "JP": (2004, 12, 2), "EU": (2005, 3, 11)},
    "psp": {"GLOBAL": (2004, 12, 12), "JP": (2004, 12, 12), "NA": (2005, 3, 24), "EU": (2005, 9, 1)},
    "xbox-360": {"GLOBAL": (2005, 11, 22), "NA": (2005, 11, 22), "EU": (2005, 12, 2), "JP": (2005, 12, 10)},
    "playstation-3": {"GLOBAL": (2006, 11, 11), "JP": (2006, 11, 11), "NA": (2006, 11, 17), "EU": (2007, 3, 23)},
    "wii": {"GLOBAL": (2006, 11, 19), "NA": (2006, 11, 19), "JP": (2006, 12, 2), "EU": (2006, 12, 8)},
    "nintendo-3ds": {"GLOBAL": (2011, 2, 26), "JP": (2011, 2, 26), "EU": (2011, 3, 25), "NA": (2011, 3, 27)},
    "ps-vita": {"GLOBAL": (2011, 12, 17), "JP": (2011, 12, 17), "NA": (2012, 2, 15), "EU": (2012, 2, 22)},
    "wii-u": {"GLOBAL": (2012, 11, 18), "NA": (2012, 11, 18), "EU": (2012, 11, 30), "JP": (2012, 12, 8)},
    "switch": {"GLOBAL": (2017, 3, 3), "JP": (2017, 3, 3), "NA": (2017, 3, 3), "EU": (2017, 3, 3)},
}

# Backwards-compatible year-only view derived from PLATFORM_LAUNCH_DATES.
PLATFORM_FIRST_COMMERCIAL_YEAR: dict[str, int] = {
    plat: dates["GLOBAL"][0] for plat, dates in PLATFORM_LAUNCH_DATES.items()
}

# Discontinued console MADB physical-catalog upper bounds (catches decade-typo dates like 1998 for a 1988 Famicom release).
MADB_PLATFORM_MAX_COMMERCIAL_YEAR: dict[str, int] = {
    "sg-1000": 1987,
    "famicom-disk": 1992,
    "master-system": 1991,
    "nes": 1995,
    "virtual-boy": 1996,
    "sega-32x": 1996,
    "pc-fx": 1999,
}

# Canonical Wikidata QIDs per platform for strict pq:P400 stmtPlat verification (D06 / CFC-001).
WIKIDATA_PLATFORM_QIDS: dict[str, frozenset[str]] = {
    "3do": frozenset({"Q229429"}),
    "amiga": frozenset({"Q100047"}),
    "apple-ii": frozenset({"Q201652"}),
    "arcade": frozenset({"Q192851"}),
    "atari-2600": frozenset({"Q206261"}),
    "atari-5200": frozenset({"Q743222"}),
    "atari-7800": frozenset({"Q753600"}),
    "atari-jaguar": frozenset({"Q650601"}),
    "atari-lynx": frozenset({"Q499630"}),
    "atari-st": frozenset({"Q627302"}),
    "c64": frozenset({"Q99775"}),
    "colecovision": frozenset({"Q1046862"}),
    "dos": frozenset({"Q47604"}),
    "dreamcast": frozenset({"Q184198"}),
    "famicom-disk": frozenset({"Q135321"}),
    "game-gear": frozenset({"Q751719"}),
    "gameboy": frozenset({"Q186437"}),
    "gameboy-advance": frozenset({"Q188642"}),
    "gameboy-color": frozenset({"Q203992"}),
    "gamecube": frozenset({"Q182172"}),
    "intellivision": frozenset({"Q1061441"}),
    "master-system": frozenset({"Q209868"}),
    "mega-drive": frozenset({"Q10676"}),
    "msx": frozenset({"Q106834"}),
    "neo-geo": frozenset({"Q1054350"}),
    "neo-geo-cd": frozenset({"Q1054363"}),
    "neo-geo-pocket": frozenset({"Q1060205"}),
    "nes": frozenset({"Q172742"}),
    "nintendo-3ds": frozenset({"Q203597"}),
    "nintendo-64": frozenset({"Q184839"}),
    "nintendo-ds": frozenset({"Q170323"}),
    "pc-engine": frozenset({"Q1057377"}),
    "pc-engine-cd": frozenset({"Q1057377", "Q1153559"}),
    "pc-fx": frozenset({"Q1070353"}),
    "playstation": frozenset({"Q10677"}),
    "playstation-2": frozenset({"Q10680"}),
    "playstation-3": frozenset({"Q10683"}),
    "ps-vita": frozenset({"Q188808"}),
    "psp": frozenset({"Q170325"}),
    "saturn": frozenset({"Q200912"}),
    "sega-32x": frozenset({"Q1063978"}),
    "sega-cd": frozenset({"Q1047516"}),
    "sg-1000": frozenset({"Q1136956"}),
    "super-nintendo": frozenset({"Q183259"}),
    "switch": frozenset({"Q19610114"}),
    "virtual-boy": frozenset({"Q164651"}),
    "wii": frozenset({"Q8079"}),
    "wii-u": frozenset({"Q56942"}),
    "wonderswan": frozenset({"Q1065792"}),
    "xbox": frozenset({"Q132020"}),
    "xbox-360": frozenset({"Q48263"}),
    "zx-spectrum": frozenset({"Q23882"}),
}

MADB_ARCHIVE_REISSUE_RE = re.compile(
    r"(?:バーチャルコンソール|ゲームアーカイブス|PS2アーカイブス|PCエンジンアーカイブス|Virtual\s+Console)",
    re.IGNORECASE,
)
MADB_DIGITAL_LABEL_RE = re.compile(
    r"(?:ダウンロード版|DL版)",
    re.IGNORECASE,
)
MADB_BUDGET_REISSUE_RE = re.compile(
    r"(?:PS\s*one\s*Books|PlayStation\s*2?\s*the\s*Best|PSP\s*the\s*Best|PS3\s*the\s*Best|"
    r"KONAMI\s*the\s*Best|\bthe\s+Best\b|Best版|ベスト版|廉価版|Ultimate\s+Hits|アルティメット\s*ヒッツ|"
    r"Mega\s+Hits|メガヒッツ|サタコレ|ドリコレ|CapKore|カプコレ|定番シリーズ|"
    r"Best\s+Collection|Best\s+Selection|Value\s+Selection|Happy\s+Price\s+Selection|ハッピープライス|"
    r"Nintendo\s+Selects|Player'?s\s+Choice|Greatest\s+Hits|Platinum\s+Hits|EA\s+BEST\s+HITS)",
    re.IGNORECASE,
)


def classify_madb_distribution_and_event(
    title: str,
    genre_raw: str,
    date_tuple: tuple[int, int, int],
    earliest_physical_date: tuple[int, int, int] | None,
) -> tuple[str, str]:
    """Separates MADB distribution format from historical chronology (ASTRA-RELEASE-002).

    Returns `(release_type, event_type)`:
      1. Explicit budget reprint label -> `("BUDGET_REISSUE", "REISSUE")`
      2. Explicit retrospective archive service (Virtual Console / Game Archives) -> `("DIGITAL_REISSUE", "REISSUE")`
      3. Online / digital package:
         - Strictly later than a verified physical package for the same `(platform, title)` -> `("DIGITAL_REISSUE", "REISSUE")`
         - Same date as (or earlier than) the verified physical launch -> `("DIGITAL_RELEASE", "ORIGINAL_RELEASE")`
         - No physical package on record (ambiguous digital-only vs later download) -> `("DIGITAL_RELEASE", "DIGITAL_DISTRIBUTION")`
      4. Standard physical package -> `("PHYSICAL_PACKAGE", "ORIGINAL_RELEASE")`
    """
    if MADB_BUDGET_REISSUE_RE.search(title):
        return ("BUDGET_REISSUE", "REISSUE")
    if MADB_ARCHIVE_REISSUE_RE.search(title):
        return ("DIGITAL_REISSUE", "REISSUE")
    is_digital = genre_raw == "オンラインパッケージ" or bool(MADB_DIGITAL_LABEL_RE.search(title))
    if is_digital:
        if earliest_physical_date is not None:
            if date_tuple > earliest_physical_date:
                return ("DIGITAL_REISSUE", "REISSUE")
            return ("DIGITAL_RELEASE", "ORIGINAL_RELEASE")
        return ("DIGITAL_RELEASE", "DIGITAL_DISTRIBUTION")
    return ("PHYSICAL_PACKAGE", "ORIGINAL_RELEASE")
DISALLOWED_FILM_TYPE_RE = re.compile(
    r"(?:home\s*video|dvd|blu-?ray|vhs|streaming|direct-to-video|disc|video\s*game|manga|comic|television|tv\s*series)",
    re.IGNORECASE,
)
DISALLOWED_TV_TYPE_RE = re.compile(
    r"(?:manga|comic|film|movie|video\s*game|novel|book|franchise|ova|home\s*video|disc)",
    re.IGNORECASE,
)


def is_before_platform_launch(
    platform_id: str | None,
    region: str | None,
    year: int,
    month: int | None,
    day: int | None,
) -> bool:
    """Returns True if (year, month, day) precedes the platform's global or regional commercial launch date."""
    if not platform_id:
        return False
    floors = PLATFORM_LAUNCH_DATES.get(platform_id)
    if not floors:
        return False
    reg_key = (region or "").upper()
    checks = [floors["GLOBAL"]]
    if reg_key in floors:
        checks.append(floors[reg_key])
    for ly, lm, ld in checks:
        if year < ly:
            return True
        if year == ly and month is not None:
            if month < lm:
                return True
            if month == lm and day is not None and day < ld:
                return True
    return False


def parse_wikidata_qid(raw: str | None) -> str:
    """Extracts a canonical Wikidata QID (e.g. Q170323) from an entity IRI or bare QID; returns '' if invalid."""
    s = str(raw or "").strip()
    if not s:
        return ""
    m = re.fullmatch(r"(?:https?://www\.wikidata\.org/entity/)?(Q\d+)", s)
    return m.group(1) if m else ""


def map_gps_platform(raw_id: str) -> str | None:
    s = raw_id.replace("gps:", "").strip().upper()
    if not s:
        return None
    if s.startswith("PC88"):
        return "pc-88"
    if s.startswith("PC98"):
        return "pc-98"
    if s.startswith("PC60") or s.startswith("PC66"):
        return "pc-6000"
    if s.startswith("MSX"):
        return "msx"
    if s.startswith("X68000"):
        return "sharp-x68000"
    if s.startswith("X1"):
        return "sharp-x1"
    if s.startswith("FM7") or s.startswith("FM77") or s.startswith("FMMICRO"):
        return "fm-7"
    if s.startswith("FMTOWNS"):
        return "fm-towns"
    if "FAMICOM" in s and "DISK" in s:
        return "famicom-disk"
    if "FAMICOM" in s or s == "FC" or s == "NES":
        return "nes"
    if "SUPERFAMICOM" in s or s == "SFC" or s == "SNES":
        return "super-nintendo"
    if "MEGADRIVE" in s or "GENESIS" in s:
        return "mega-drive"
    if "PCENGINE" in s or s == "PCE":
        return "pc-engine"
    if "GAMEBOY" in s or s == "GB":
        return "gameboy"
    if "SATURN" in s:
        return "saturn"
    if "DREAMCAST" in s:
        return "dreamcast"
    if "PLAYSTATION" in s or s == "PS1" or s == "PSX":
        return "playstation"
    if "SG1000" in s or "SC3000" in s:
        return "sg-1000"
    if "MASTERSYSTEM" in s or "MARKIII" in s:
        return "master-system"
    if "GAMEGEAR" in s:
        return "game-gear"
    if "APPLEII" in s or "APPLE2" in s:
        return "apple-ii"
    if "MAC" in s:
        return "macintosh"
    if "DOS" in s:
        return "dos"
    if "WIN" in s:
        return "windows"
    if "AMIGA" in s:
        return "amiga"
    if "C64" in s:
        return "c64"
    return None


def strip_latin_accents_preserve_kana(raw: str) -> str:
    """Normalizes NFKC and strips combining marks ONLY on Latin letters so Japanese dakuten/handakuten survive (ASTRA-RELEASE-013)."""
    out: list[str] = []
    for ch in unicodedata.normalize("NFKC", raw):
        if "\u00c0" <= ch <= "\u024f" or "\u1e00" <= ch <= "\u1eff":
            decomp = unicodedata.normalize("NFD", ch)
            out.append("".join(c for c in decomp if unicodedata.category(c) != "Mn"))
        else:
            out.append(ch)
    return "".join(out)


def normalize_title(raw: str) -> str:
    s = strip_latin_accents_preserve_kana(raw).strip().lower()
    s = re.sub(r"[^a-z0-9\u3040-\u30ff\u4e00-\u9fff]+", " ", s).strip()
    return re.sub(r"\s+", " ", s)


def edition_identity_key(raw: str) -> str:
    """Stable edition-distinguishing identity key (ASTRA-RELEASE-013).

    Preserves Japanese kana voicing (dakuten/handakuten) AND edition-discriminating symbols
    such as `+` (`NEWラブプラス` vs `NEWラブプラス+`) so distinct editions never collapse.
    """
    s = strip_latin_accents_preserve_kana(raw).strip().lower()
    s = s.replace("+", " plus ").replace("&", " and ").replace("★", " star ")
    s = re.sub(r"[^a-z0-9\u3040-\u30ff\u4e00-\u9fff]+", " ", s).strip()
    return re.sub(r"\s+", " ", s)


MADB_ADDON_PLATFORMS: frozenset[str] = frozenset({
    "sega-cd", "sega-32x", "pc-engine-cd", "supergrafx", "famicom-disk",
})


def _flatten_json_text(val: Any) -> str:
    if val is None:
        return ""
    if isinstance(val, list):
        return " ".join(_flatten_json_text(x) for x in val)
    if isinstance(val, dict):
        return str(val.get("@value") or val.get("rdfs:label") or "")
    return str(val)


def resolve_madb_platform(node: dict[str, Any]) -> str | None:
    """Maps a MADB GamePackage node to its canonical GoldenAge Retro platform ID using structured
    hardware fields (`schema:gamePlatform`, `schema:requirements`, `ma:mediaFormat`, `ma:carrierType`,
    `ma:seriesName`, `schema:version`) rather than base-console list index 0 (ASTRA-RELEASE-012).
    """
    plat_raw = node.get("schema:gamePlatform")
    plat_items = plat_raw if isinstance(plat_raw, list) else ([plat_raw] if plat_raw else [])
    mapped: list[str] = []
    for p in plat_items:
        cid = MADB_PLATFORM_MAP.get(str(p or "").strip())
        if cid:
            mapped.append(cid)
    if not mapped:
        return None
    # Prefer explicit add-on platform when schema:gamePlatform lists both base and add-on.
    for cid in mapped:
        if cid in MADB_ADDON_PLATFORMS:
            return cid
    base_plat = mapped[0]
    reqs_str = _flatten_json_text(node.get("schema:requirements"))
    media_fmt = str(node.get("ma:mediaFormat") or "").strip()
    carrier = str(node.get("ma:carrierType") or "").strip()
    series_str = _flatten_json_text(node.get("ma:seriesName")).upper()
    version_str = str(node.get("schema:version") or "").strip().upper()
    if base_plat == "mega-drive":
        if "スーパー32X" in reqs_str or "32X" in version_str:
            return "sega-32x"
        if (
            "メガCD" in reqs_str
            or "MEGA-CD" in series_str
            or media_fmt in ("Compact Disc", "CD-ROM")
            or carrier == "コンピュータ・ディスク"
        ):
            return "sega-cd"
    elif base_plat == "pc-engine":
        if (
            "CD-ROM" in reqs_str
            or media_fmt in ("Compact Disc", "CD-ROM")
            or carrier == "コンピュータ・ディスク"
        ):
            return "pc-engine-cd"
    elif base_plat == "nes":
        if "ディスクシステム" in reqs_str or "ディスクカード" in media_fmt:
            return "famicom-disk"
    return base_plat


def extract_madb_latin_aliases(node: dict[str, Any], primary_title: str) -> list[str]:
    """Extracts source-attested `en` and `ja-latn` aliases from MADB `schema:name` (zero fabrication)."""
    names = node.get("schema:name")
    if not isinstance(names, list):
        return []
    en_vals: list[str] = []
    latn_vals: list[str] = []
    for item in names:
        if not isinstance(item, dict):
            continue
        lang = str(item.get("@language") or "").lower()
        val = str(item.get("@value") or "").strip()
        if not val or val == primary_title:
            continue
        if lang == "en":
            en_vals.append(val[:140])
        elif lang == "ja-latn":
            # Cleanly title-case pure lowercase/sentence-case romanization for readable display.
            titled = " ".join(w[0].upper() + w[1:] if w and w[0].islower() else w for w in val.split())
            latn_vals.append(titled[:140])
    return list(dict.fromkeys(en_vals + latn_vals))[:4]


def normalize_region(raw: str | None, default: str = "UNSPECIFIED") -> str:
    if not raw:
        return default
    return REGION_MAP.get(raw.strip().lower(), default)


def validate_date(year: int | None, month: int | None, day: int | None, precision: str) -> tuple[int, int | None, int | None, str] | None:
    """Strictly validates historical calendar dates. Rejects invalid leap days and never fabricates missing parts."""
    if year is None or not (MIN_VALID_YEAR <= year <= MAX_VALID_YEAR):
        return None
    if precision == "EXACT_DAY":
        if month is None or day is None or not (1 <= month <= 12):
            return None
        max_day = calendar.monthrange(year, month)[1]
        if not (1 <= day <= max_day):
            return None
        return (year, month, day, "EXACT_DAY")
    if precision == "EXACT_MONTH":
        if month is None or not (1 <= month <= 12):
            return None
        return (year, month, None, "EXACT_MONTH")
    if precision in ("YEAR_ONLY", "APPROXIMATE"):
        return (year, None, None, precision)
    return None


def parse_iso_date_strict(raw: str | None) -> tuple[int, int | None, int | None, str] | None:
    """Parses YYYY, YYYY-MM, or YYYY-MM-DD strictly without fabricating missing components."""
    if not raw:
        return None
    s = str(raw).strip()
    # Full YYYY-MM-DD
    m = re.match(r"^[+]?(\d{4})-(\d{2})-(\d{2})", s)
    if m:
        y, mo, d = int(m.group(1)), int(m.group(2)), int(m.group(3))
        if mo == 0:
            return validate_date(y, None, None, "YEAR_ONLY")
        if d == 0:
            return validate_date(y, mo, None, "EXACT_MONTH")
        return validate_date(y, mo, d, "EXACT_DAY")
    # YYYY-MM
    m = re.match(r"^[+]?(\d{4})-(\d{2})$", s)
    if m:
        return validate_date(int(m.group(1)), int(m.group(2)), None, "EXACT_MONTH")
    # YYYY
    m = re.match(r"^[+]?(\d{4})$", s)
    if m:
        return validate_date(int(m.group(1)), None, None, "YEAR_ONLY")
    # Japanese YYYY年M月D日 or YYYY年M月
    m = re.match(r"^(\d{4})年(\d{1,2})月(\d{1,2})日", s)
    if m:
        return validate_date(int(m.group(1)), int(m.group(2)), int(m.group(3)), "EXACT_DAY")
    m = re.match(r"^(\d{4})年(\d{1,2})月", s)
    if m:
        return validate_date(int(m.group(1)), int(m.group(2)), None, "EXACT_MONTH")
    m = re.match(r"^(\d{4})年", s)
    if m:
        return validate_date(int(m.group(1)), None, None, "YEAR_ONLY")
    return None


def extract_best_gps_title(node: dict[str, Any]) -> tuple[str, str | None, list[str]]:
    """Extracts (display_title, original_japanese_title, aliases) from GPS JSON-LD schema:name."""
    names = node.get("schema:name")
    ja_title = node.get("rdfs:label") if isinstance(node.get("rdfs:label"), str) else None
    latn = None
    en = None
    aliases: list[str] = []
    if isinstance(names, list):
        for item in names:
            if isinstance(item, str):
                if not ja_title:
                    ja_title = item
                aliases.append(item)
            elif isinstance(item, dict):
                val = str(item.get("@value", "")).strip()
                lang = str(item.get("@language", "")).lower()
                if not val:
                    continue
                aliases.append(val)
                if lang == "en" and not en:
                    en = val
                elif lang == "ja-latn" and not latn:
                    latn = val
                elif lang == "ja" and not ja_title:
                    ja_title = val
    elif isinstance(names, str):
        if not ja_title:
            ja_title = names
        aliases.append(names)
    display = en or (latn.title() if latn and latn.islower() else latn) or ja_title or ""
    dedup_aliases = list(dict.fromkeys(a for a in aliases if a and a != display))[:6]
    return display.strip(), (ja_title.strip() if ja_title else None), dedup_aliases


def file_sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


ALLOWED_EVIDENCE_HOSTS = {
    "www.wikidata.org",
    "gacn.jp",
    "mediaarts-db.artmuseums.go.jp",
    "jasonsperske.github.io",
    "musicbrainz.org",
    "en.wikipedia.org",
    "archive.gamehistory.org",
    "www.loc.gov",
    "id.ndl.go.jp",
}


def safe_https_url(url: str | None) -> str | None:
    if not url:
        return None
    s = str(url).strip()
    if s.startswith("http://id.ndl.go.jp/") or s.startswith("http://www.wikidata.org/"):
        s = "https://" + s[7:]
    if not s.startswith("https://"):
        return None
    if any(ord(c) < 32 or c.isspace() for c in s):
        return None
    host = s[8:].split("/", 1)[0].split("?", 1)[0].lower()
    if host not in ALLOWED_EVIDENCE_HOSTS:
        return None
    return s[:500]


def build_archive(raw_dir: Path, out_db: Path, out_manifest: Path, out_report_dir: Path | None) -> dict[str, Any]:
    built_utc = datetime.now(timezone.utc).isoformat()
    stats = Counter()

    # Provider metadata table
    providers: dict[str, dict[str, str]] = {}
    def reg_provider(pid: str, name: str, lic: str, attr: str, tier: str, url: str, ver: str, src_file: Path, status: str) -> None:
        providers[pid] = {
            "provider_id": pid,
            "name": name,
            "license": lic,
            "attribution": attr,
            "default_tier": tier,
            "source_url": url,
            "snapshot_version": ver,
            "source_sha256": file_sha256(src_file) if src_file.exists() else "unavailable",
            "retrieved_utc": built_utc,
            "admission_status": status,
        }

    gps_file = raw_dir / "gps_gacn_full.jsonld"
    madb_gm301_file = raw_dir / "madb_gm301_json.zip"
    madb_an205_file = raw_dir / "madb_an205_json.zip"
    gamedb_file = raw_dir / "gamedb_games.json"
    wd_games_file = raw_dir / "wikidata_games_qualified.json"
    wd_hw_file = raw_dir / "wikidata_hardware.json"
    wd_films_file = raw_dir / "wikidata_films.json"
    wd_films_iconic_file = raw_dir / "wikidata_films_iconic.json"
    wd_tv_file = raw_dir / "wikidata_tv_series.json"
    mb_file = raw_dir / "musicbrainz_vgm_albums.json"
    commons_file = raw_dir / "wikimedia_commons_media.json"

    reg_provider("wikidata", "Wikidata", "CC0-1.0", "Wikidata contributors (CC0 1.0 Universal)", "C",
                 "https://www.wikidata.org/wiki/Wikidata:Data_access", "sparql-snapshot-2026-12-14", wd_games_file, "QUALIFIED_FOR_PRODUCTION")
    reg_provider("gps", "Game Preservation Society (GACN)", "CC0-1.0", "NPO Game Preservation Society GACN Catalog (CC0 1.0 Universal)", "B",
                 "https://github.com/gamepres/gacn", "gacn-2026-08-27", gps_file, "QUALIFIED_FOR_PRODUCTION")
    reg_provider("madb", "Japan Media Arts Database (MADB)", "MADB-Free-Reuse",
                 "Media Arts Database Dataset v1.2.22 (National Center for Art Research / Agency for Cultural Affairs; normalized by GoldenAge Retro)", "B",
                 "https://github.com/mediaarts-db/dataset/releases/tag/1.2.22", "1.2.22", madb_gm301_file, "QUALIFIED_FOR_PRODUCTION")
    reg_provider("gamedb", "GameDB (jasonsperske/game-db)", "CC0-1.0", "GameDB public dataset v1 (CC0 1.0 Universal)", "D",
                 "https://jasonsperske.github.io/game-db/data/v1/", "v1-2026-11-27", gamedb_file, "QUALIFIED_FOR_PRODUCTION")
    reg_provider("musicbrainz", "MusicBrainz Core Metadata", "CC0-1.0", "MusicBrainz CC0 Core Metadata (MetaBrainz Foundation)", "C",
                 "https://musicbrainz.org/doc/About/Data_License", "ws2-cc0-2026-12-14", mb_file, "QUALIFIED_FOR_PRODUCTION")

    # Collect raw candidate observations grouped by canonical release key:
    # (category, platform_id or "", normalized_title, region, event_type)
    # Each observation carries full provenance + lineage_group so shared GPS/MADB lineage never inflates corroboration!
    observations: dict[tuple[str, str, str, str, str, str], list[dict[str, Any]]] = defaultdict(list)

    def add_obs(obs: dict[str, Any]) -> None:
        norm = normalize_title(obs["display_title"])
        if len(norm) < 2:
            stats["rejected_short_title"] += 1
            return
        vdate = validate_date(obs["year"], obs["month"], obs["day"], obs["precision"])
        if vdate is None:
            stats["rejected_invalid_date"] += 1
            return
        y, mo, d, prec = vdate
        # Commercial launch-date sanity floor (exact Y/M/D, global + regional) across all providers (D01 / CFC-001):
        # never emit a game release dated before the platform existed commercially in its territory.
        plat_id_check = obs.get("platform_id")
        if obs["category"] == "GAME" and plat_id_check:
            if is_before_platform_launch(plat_id_check, obs.get("region"), y, mo, d):
                stats["quarantined_prelaunch_platform_date"] += 1
                return
            if obs.get("provider_id") == "madb":
                max_madb_y = MADB_PLATFORM_MAX_COMMERCIAL_YEAR.get(plat_id_check)
                if max_madb_y is not None and y > max_madb_y:
                    stats["quarantined_madb_postlife_typo"] += 1
                    return
        obs["year"], obs["month"], obs["day"], obs["precision"] = y, mo, d, prec
        obs["normalized_title"] = norm
        ed_key = edition_identity_key(obs["display_title"])
        obs["edition_identity_key"] = ed_key
        # Each periodical PRINT issue (e.g. monthly magazine Technopolis/Comptiq) is its own distinct issue,
        # never a conflicting release date of the same single game!
        issue_disc = obs["provider_record_id"] if obs["category"] == "PRINT" else ""
        key = (obs["category"], obs["platform_id"] or "", ed_key, obs["region"], obs["event_type"], issue_disc)
        observations[key].append(obs)
        stats[f"ingested_{obs['provider_id']}_{obs['category'].lower()}"] += 1

    # --- 1. Provider B: Game Preservation Society (GACN CC0) ---
    if gps_file.exists():
        gps_data = json.loads(gps_file.read_text(encoding="utf-8"))
        for node in gps_data.get("@graph", []):
            types = node.get("@type", [])
            if isinstance(types, str):
                types = [types]
            gacn_url = safe_https_url(node.get("@id"))
            gacn_id = str(node.get("ma:materialIdentifier") or (gacn_url or "").rsplit("/", 1)[-1])
            display, orig_ja, aliases = extract_best_gps_title(node)
            if not display:
                stats["rejected_gps_notitle"] += 1
                continue
            parsed_date = parse_iso_date_strict(node.get("schema:datePublished"))
            if not parsed_date:
                stats["rejected_gps_nodate"] += 1
                continue
            y, mo, d, prec = parsed_date
            prov_note = str(node.get("dcterms:provenance") or "")
            if "secondary sources" in prov_note.lower() and prec == "YEAR_ONLY":
                tier = "C"
            else:
                tier = "B"
            price_val = node.get("schema:price")
            price_cur = node.get("schema:priceCurrency", "JPY")
            price_str = f"¥{price_val}" if price_val and price_cur == "JPY" else (f"{price_val} {price_cur}" if price_val else None)
            pub_obj = node.get("schema:publisher")
            pub_name = pub_obj.get("schema:name") if isinstance(pub_obj, dict) else (pub_obj if isinstance(pub_obj, str) else None)
            if isinstance(pub_name, list):
                pub_name = str(pub_name[0]) if pub_name else None
            # Single-provider & shared GPS/MADB JP preservation lineage (INV-929):
            # All GPS physical copies of the same game collapse into one lineage so one provider never
            # self-corroborates or self-conflicts, and GPS+MADB JP archival records share one lineage.
            lineage = "jp-preservation"

            if "schema:VideoGame" in types or "class:GamePackage" in types:
                plat_raw = node.get("schema:gamePlatform")
                plat_iri = plat_raw.get("@id", "") if isinstance(plat_raw, dict) else (plat_raw[0].get("@id", "") if isinstance(plat_raw, list) and plat_raw and isinstance(plat_raw[0], dict) else str(plat_raw or ""))
                plat_id = map_gps_platform(plat_iri)
                if not plat_id:
                    stats["skipped_gps_unmapped_platform"] += 1
                    continue
                add_obs({
                    "provider_id": "gps",
                    "provider_record_id": gacn_id,
                    "provider_record_url": gacn_url,
                    "evidence_url": gacn_url,
                    "lineage_group": lineage,
                    "tier": tier,
                    "category": "GAME",
                    "platform_id": plat_id,
                    "region": "JP",
                    "edition": str(node.get("ma:mediaFormat") or "")[:60] or None,
                    "release_type": "PHYSICAL_MANIFESTATION",
                    "event_type": "ORIGINAL_RELEASE",
                    "display_title": display,
                    "original_title": orig_ja,
                    "original_language": "ja",
                    "aliases": aliases,
                    "year": y, "month": mo, "day": d, "precision": prec,
                    "publisher": str(pub_name)[:80] if pub_name else None,
                    "developer": None,
                    "original_price": price_str,
                    "media_upload_date": None,
                    "provenance_note": prov_note[:240] if prov_note else "Physical archive manifestation catalogued by Game Preservation Society",
                })
            elif "gps:PrintedMatter" in types or "schema:PublicationIssue" in types:
                # Monthly gaming magazine cover dates encoded as YYYY-MM-01 in GPS JSON-LD are month precision (INV-924).
                if prec == "EXACT_DAY" and d == 1:
                    prec = "EXACT_MONTH"
                    d = None
                add_obs({
                    "provider_id": "gps",
                    "provider_record_id": gacn_id,
                    "provider_record_url": gacn_url,
                    "evidence_url": gacn_url,
                    "lineage_group": lineage,
                    "tier": "B",
                    "category": "PRINT",
                    "platform_id": None,
                    "region": "JP",
                    "edition": "Magazine / Strategy Guide",
                    "release_type": "PRINT_PUBLICATION",
                    "event_type": "PUBLICATION",
                    "display_title": display,
                    "original_title": orig_ja,
                    "original_language": "ja",
                    "aliases": aliases,
                    "year": y, "month": mo, "day": d, "precision": prec,
                    "publisher": str(pub_name)[:80] if pub_name else None,
                    "developer": None,
                    "original_price": price_str,
                    "media_upload_date": None,
                    "provenance_note": "Historical gaming print publication archived by Game Preservation Society",
                })

    # --- 2. Provider C: Japan Media Arts Database (MADB v1.2.22) ---
    if madb_gm301_file.exists():
        with zipfile.ZipFile(madb_gm301_file) as zf:
            m301 = json.loads(zf.read("metadata301.json"))["@graph"]
        # First pass: index the earliest verified physical-package date per (platform_id, edition_identity_key)
        # so simultaneous day-one digital launches are never misclassified as REISSUE (ASTRA-RELEASE-002)
        # and distinct editions (e.g. Base vs Plus) never collide (ASTRA-RELEASE-013).
        madb_earliest_physical: dict[tuple[str, str], tuple[int, int, int]] = {}
        for node in m301:
            plat_id = resolve_madb_platform(node)
            if not plat_id:
                continue
            title = str(node.get("rdfs:label") or "").strip()
            if not title:
                continue
            genre_raw = str(node.get("ma:additionalGenre") or "").strip()
            if (
                genre_raw == "オンラインパッケージ"
                or MADB_DIGITAL_LABEL_RE.search(title)
                or MADB_ARCHIVE_REISSUE_RE.search(title)
                or MADB_BUDGET_REISSUE_RE.search(title)
            ):
                continue
            parsed_date = parse_iso_date_strict(node.get("schema:datePublished"))
            if not parsed_date:
                continue
            py, pmo, pd, _ = parsed_date
            if is_before_platform_launch(plat_id, "JP", py, pmo, pd):
                continue
            ed_t = edition_identity_key(title[:140])
            if len(ed_t) < 2:
                continue
            dt = (py, pmo or 99, pd or 99)
            pk = (plat_id, ed_t)
            if pk not in madb_earliest_physical or dt < madb_earliest_physical[pk]:
                madb_earliest_physical[pk] = dt

        for node in m301:
            plat_id = resolve_madb_platform(node)
            if not plat_id:
                stats["skipped_madb_unmapped_platform"] += 1
                continue
            title = str(node.get("rdfs:label") or "").strip()
            if not title:
                stats["rejected_madb_notitle"] += 1
                continue
            parsed_date = parse_iso_date_strict(node.get("schema:datePublished"))
            if not parsed_date:
                stats["rejected_madb_nodate"] += 1
                continue
            y, mo, d, prec = parsed_date
            madb_id = str(node.get("schema:identifier") or "")
            madb_url = safe_https_url(node.get("@id"))
            data_pub = str(node.get("ma:dataPublisher") or "")
            data_url = safe_https_url(node.get("ma:dataUrl"))
            ext_id = str(node.get("ma:externalIdentifier") or "")
            # CRITICAL LINEAGE RULE (INV-929): Collapse all MADB copies of the same game AND shared
            # GPS/MADB Japanese archival records into one 'jp-preservation' lineage so neither a single
            # provider's multiple editions nor GPS+MADB sharing an underlying record can inflate corroboration.
            lineage = "jp-preservation"
            pub = node.get("ma:publisher") or node.get("schema:publisher")
            if isinstance(pub, list):
                pub = pub[0]
            price_raw = node.get("schema:price")
            price_str = f"¥{price_raw}" if price_raw else None
            genre_raw = str(node.get("ma:additionalGenre") or "").strip()
            ed_t = edition_identity_key(title[:140])
            madb_rel_type, madb_ev_type = classify_madb_distribution_and_event(
                title=title,
                genre_raw=genre_raw,
                date_tuple=(y, mo or 99, d or 99),
                earliest_physical_date=madb_earliest_physical.get((plat_id, ed_t)),
            )
            add_obs({
                "provider_id": "madb",
                "provider_record_id": madb_id,
                "provider_record_url": madb_url,
                "evidence_url": data_url or madb_url,
                "lineage_group": lineage,
                "tier": "B",
                "category": "GAME",
                "platform_id": plat_id,
                "region": "JP",
                "edition": genre_raw[:50] or None,
                "release_type": madb_rel_type,
                "event_type": madb_ev_type,
                "display_title": title[:140],
                "original_title": title[:140],
                "original_language": "ja",
                "aliases": extract_madb_latin_aliases(node, title[:140]),
                "year": y, "month": mo, "day": d, "precision": prec,
                "publisher": str(pub)[:80] if pub else None,
                "developer": None,
                "original_price": price_str,
                "media_upload_date": None,
                "provenance_note": f"MADB v1.2.22 GamePackage (dataPublisher={data_pub or 'MADB'}, type={madb_rel_type})",
            })

    # Provider I via MADB Anime Movies (an205)
    if madb_an205_file.exists():
        with zipfile.ZipFile(madb_an205_file) as zf:
            an205 = json.loads(zf.read("metadata205.json"))["@graph"]
        for node in an205:
            title = str(node.get("rdfs:label") or "").strip()
            parsed_date = parse_iso_date_strict(node.get("schema:datePublished") or node.get("ma:datePublished"))
            if not title or not parsed_date:
                continue
            y, mo, d, prec = parsed_date
            # MADB an205 AnimeMovies exhibits an 18.0% day==1 spike (5.5x natural rate): downgrade day==1 to EXACT_MONTH.
            if prec == "EXACT_DAY" and d == 1:
                prec, d = "EXACT_MONTH", None
            madb_id = str(node.get("schema:identifier") or "")
            madb_url = safe_https_url(node.get("@id"))
            add_obs({
                "provider_id": "madb",
                "provider_record_id": madb_id,
                "provider_record_url": madb_url,
                "evidence_url": madb_url,
                "lineage_group": "madb-anime",
                "tier": "B",
                "category": "FILM_TV",
                "platform_id": None,
                "region": "JP",
                "edition": "Theatrical Anime",
                "release_type": "THEATRICAL_RELEASE",
                "event_type": "THEATRICAL_RELEASE",
                "display_title": title[:140],
                "original_title": title[:140],
                "original_language": "ja",
                "aliases": extract_madb_latin_aliases(node, title[:140]),
                "year": y, "month": mo, "day": d, "precision": prec,
                "publisher": str(node.get("schema:publisher") or "")[:80] or None,
                "developer": None,
                "original_price": None,
                "media_upload_date": None,
                "provenance_note": "MADB v1.2.22 AnimationMovie theatrical record",
            })

    # --- 3. Provider D: GameDB v1 (CC0, Tier D Supplemental) ---
    if gamedb_file.exists():
        gdb_raw = json.loads(gamedb_file.read_text(encoding="utf-8"))
        gdb_list = gdb_raw["games"] if isinstance(gdb_raw, dict) and "games" in gdb_raw else gdb_raw
        for g in gdb_list:
            plat_id = GAMEDB_PLATFORM_MAP.get(str(g.get("platform", "")))
            if not plat_id:
                stats["skipped_gamedb_platform"] += 1
                continue
            rel = g.get("released") or {}
            # CRITICAL DATE INTEGRITY (INV-924/INV-925):
            # Read year/month/day separately; NEVER parse rel["sortable"] which pads "-01".
            # Furthermore, GameDB (Tier D) has 42% upstream day=1 placeholders; downgrade day==1 to EXACT_MONTH.
            y = rel.get("year")
            mo = rel.get("month")
            d = rel.get("day")
            if isinstance(y, int) and isinstance(mo, int) and isinstance(d, int) and d != 1:
                prec = "EXACT_DAY"
            elif isinstance(y, int) and isinstance(mo, int):
                prec = "EXACT_MONTH"
                d = None
            elif isinstance(y, int):
                prec = "YEAR_ONLY"
                mo, d = None, None
            else:
                stats["rejected_gamedb_nodate"] += 1
                continue
            gid = str(g.get("id", ""))
            title = str(g.get("name") or "").strip()
            region = normalize_region(str(g.get("region") or "us"), default="NA")
            pub = (g.get("publisher") or {}).get("name") if isinstance(g.get("publisher"), dict) else None
            devs = [x.get("name") for x in (g.get("developers") or []) if isinstance(x, dict) and x.get("name")]
            from urllib.parse import quote
            enc_gid = "/".join(quote(seg, safe="-._~") for seg in gid.split("/"))
            gdb_url = f"https://jasonsperske.github.io/game-db/data/v1/games/{enc_gid}.json"
            add_obs({
                "provider_id": "gamedb",
                "provider_record_id": gid,
                "provider_record_url": gdb_url,
                "evidence_url": gdb_url,
                "lineage_group": "gamedb",
                "tier": "D",
                "category": "GAME",
                "platform_id": plat_id,
                "region": region,
                "edition": None,
                "release_type": "PHYSICAL_RELEASE",
                "event_type": "ORIGINAL_RELEASE",
                "display_title": title[:140],
                "original_title": title[:140],
                "original_language": "en",
                "aliases": [],
                "year": y, "month": mo, "day": d, "precision": prec,
                "publisher": str(pub)[:80] if pub else None,
                "developer": ", ".join(devs)[:80] if devs else None,
                "original_price": None,
                "media_upload_date": None,
                "provenance_note": "GameDB v1 CC0 community physical release record (Tier D supplemental)",
            })

    # --- 4. Provider A: Wikidata Platform-Qualified Game Releases (CC0) ---
    if wd_games_file.exists():
        wd_data = json.loads(wd_games_file.read_text(encoding="utf-8"))
        for plat_id, payload in wd_data.get("platforms", {}).items():
            for row in payload.get("rows", []):
                game_uri = row.get("game", {}).get("value", "")
                qid = game_uri.rsplit("/", 1)[-1]
                title = row.get("gameLabel", {}).get("value", "").strip()
                if not title or re.match(r"^Q\d+$", title):
                    stats["rejected_wd_unlabeled"] += 1
                    continue
                rank = row.get("rank", {}).get("value", "")
                if "DeprecatedRank" in rank:
                    stats["rejected_wd_deprecated"] += 1
                    continue
                prec_num = int(row.get("precision", {}).get("value", "0") or 0)
                time_val = row.get("pubDate", {}).get("value", "")
                m = re.match(r"^[+]?(\d{4})-(\d{2})-(\d{2})", time_val)
                if not m:
                    stats["rejected_wd_bad_date"] += 1
                    continue
                y, mo_raw, d_raw = int(m.group(1)), int(m.group(2)), int(m.group(3))
                if prec_num >= 11:
                    # Guard upstream Wikidata bulk Jan-1 import placeholders (INV-924): treat YYYY-01-01 as YEAR_ONLY
                    # unless corroborated by a higher-authority archive.
                    if mo_raw == 1 and d_raw == 1:
                        prec, mo, d = "YEAR_ONLY", None, None
                    else:
                        prec, mo, d = "EXACT_DAY", mo_raw, d_raw
                elif prec_num == 10:
                    prec, mo, d = "EXACT_MONTH", mo_raw, None
                elif prec_num == 9:
                    prec, mo, d = "YEAR_ONLY", None, None
                else:
                    stats["rejected_wd_low_precision"] += 1
                    continue
                stmt_id = row.get("stmt", {}).get("value", "").rsplit("/", 1)[-1]
                stmt_plat_qid = parse_wikidata_qid((row.get("stmtPlat") or {}).get("value"))
                expected_qids = WIKIDATA_PLATFORM_QIDS.get(plat_id, frozenset())
                # D06 / CFC-001 / ASTRA-FINAL-001: Strictly require a parsed, non-empty pq:P400 platform
                # qualifier QID that matches the target platform's canonical Wikidata entity QID.
                if not stmt_plat_qid or (expected_qids and stmt_plat_qid not in expected_qids) or not expected_qids:
                    stats["quarantined_wd_unqualified_platform"] += 1
                    continue
                reg_label = row.get("regionLabel", {}).get("value")
                region = normalize_region(reg_label, default="UNSPECIFIED")
                tier = "C"
                add_obs({
                    "provider_id": "wikidata",
                    "provider_record_id": f"{qid}#{stmt_id}" if stmt_id else qid,
                    "provider_record_url": f"https://www.wikidata.org/wiki/{qid}",
                    "evidence_url": f"https://www.wikidata.org/wiki/{qid}",
                    "lineage_group": "wikidata",
                    "tier": tier,
                    "category": "GAME",
                    "platform_id": plat_id,
                    "region": region,
                    "edition": None,
                    "release_type": "PLATFORM_RELEASE",
                    "event_type": "ORIGINAL_RELEASE",
                    "display_title": title[:140],
                    "original_title": title[:140],
                    "original_language": "en",
                    "aliases": [],
                    "year": y, "month": mo, "day": d, "precision": prec,
                    "publisher": None,
                    "developer": None,
                    "original_price": None,
                    "media_upload_date": None,
                    "rank_priority": 2 if "PreferredRank" in rank else 1,
                    "provenance_note": f"Wikidata P577 statement (precision={prec_num}, stmtPlat={stmt_plat_qid})",
                })

    # --- 5. Provider A: Wikidata Gaming Hardware Launches ---
    if wd_hw_file.exists():
        hw_data = json.loads(wd_hw_file.read_text(encoding="utf-8")).get("data", {})
        for row in hw_data.get("results", {}).get("bindings", []):
            hw_uri = row.get("hw", {}).get("value", "")
            qid = hw_uri.rsplit("/", 1)[-1]
            title = row.get("hwLabel", {}).get("value", "").strip()
            if not title or re.match(r"^Q\d+$", title):
                continue
            prec_num = int(row.get("precision", {}).get("value", "0") or 0)
            m = re.match(r"^[+]?(\d{4})-(\d{2})-(\d{2})", row.get("pubDate", {}).get("value", ""))
            if not m:
                continue
            y, mo_raw, d_raw = int(m.group(1)), int(m.group(2)), int(m.group(3))
            if prec_num >= 11:
                prec, mo, d = "EXACT_DAY", mo_raw, d_raw
            elif prec_num == 10:
                prec, mo, d = "EXACT_MONTH", mo_raw, None
            elif prec_num == 9:
                prec, mo, d = "YEAR_ONLY", None, None
            else:
                continue
            reg = normalize_region(row.get("regionLabel", {}).get("value"), default="UNSPECIFIED")
            mfr = row.get("mfrLabel", {}).get("value")
            add_obs({
                "provider_id": "wikidata",
                "provider_record_id": qid,
                "provider_record_url": f"https://www.wikidata.org/wiki/{qid}",
                "evidence_url": f"https://www.wikidata.org/wiki/{qid}",
                "lineage_group": "wikidata",
                "tier": "C",
                "category": "HARDWARE",
                "platform_id": None,
                "region": reg,
                "edition": None,
                "release_type": "HARDWARE_LAUNCH",
                "event_type": "ORIGINAL_RELEASE",
                "display_title": title[:140],
                "original_title": title[:140],
                "original_language": "en",
                "aliases": [],
                "year": y, "month": mo, "day": d, "precision": prec,
                "publisher": mfr[:80] if mfr else None,
                "developer": mfr[:80] if mfr else None,
                "original_price": None,
                "media_upload_date": None,
                "provenance_note": f"Wikidata gaming hardware launch statement (precision={prec_num})",
            })

    # --- 6. Provider I: Wikidata Theatrical Films (Core + Landmark Retro Films, CC0) ---
    film_rows_all: list[dict[str, Any]] = []
    if wd_films_file.exists():
        film_rows_all.extend(json.loads(wd_films_file.read_text(encoding="utf-8")).get("rows", []))
    if wd_films_iconic_file.exists():
        film_rows_all.extend(
            json.loads(wd_films_iconic_file.read_text(encoding="utf-8")).get("results", {}).get("bindings", [])
        )
    for row in film_rows_all:
        qid = row.get("film", {}).get("value", "").rsplit("/", 1)[-1]
        title = row.get("filmLabel", {}).get("value", "").strip()
        if not title or re.match(r"^Q\d+$", title):
            continue
        rank = row.get("rank", {}).get("value", "")
        if "DeprecatedRank" in rank:
            continue
        # D07: Enforce upstream film/theatrical type guard when type or release-channel hints are present.
        film_type_hints = " ".join(
            str((row.get(k) or {}).get("value") or "")
            for k in ("instanceOf", "instanceOfLabel", "releaseType", "distributionFormat", "mediaType")
        ).strip()
        if film_type_hints and DISALLOWED_FILM_TYPE_RE.search(film_type_hints):
            stats["rejected_wd_film_non_theatrical"] += 1
            continue
        prec_num = int(row.get("precision", {}).get("value", "0") or 0)
        m = re.match(r"^[+]?(\d{4})-(\d{2})-(\d{2})", row.get("pubDate", {}).get("value", ""))
        if not m:
            continue
        y, mo_raw, d_raw = int(m.group(1)), int(m.group(2)), int(m.group(3))
        if prec_num >= 11:
            if mo_raw == 1 and d_raw == 1:
                prec, mo, d = "YEAR_ONLY", None, None
            else:
                prec, mo, d = "EXACT_DAY", mo_raw, d_raw
        elif prec_num == 10:
            prec, mo, d = "EXACT_MONTH", mo_raw, None
        else:
            continue
        reg = normalize_region(row.get("regionLabel", {}).get("value"), default="UNSPECIFIED")
        stmt_id = row.get("stmt", {}).get("value", "").rsplit("/", 1)[-1]
        add_obs({
            "provider_id": "wikidata",
            "provider_record_id": f"{qid}#{stmt_id}" if stmt_id else qid,
            "provider_record_url": f"https://www.wikidata.org/wiki/{qid}",
            "evidence_url": f"https://www.wikidata.org/wiki/{qid}",
            "lineage_group": "wikidata",
            "tier": "C",
            "category": "FILM_TV",
            "platform_id": None,
            "region": reg,
            "edition": "Theatrical Film",
            "release_type": "THEATRICAL_RELEASE",
            "event_type": "THEATRICAL_RELEASE",
            "display_title": title[:140],
            "original_title": title[:140],
            "original_language": "en",
            "aliases": [],
            "year": y, "month": mo, "day": d, "precision": prec,
            "publisher": None,
            "developer": None,
            "original_price": None,
            "media_upload_date": None,
            "provenance_note": f"Wikidata theatrical film release (precision={prec_num})",
        })

    # --- 6b. Provider I: Wikidata Television Series Premieres (P580, CC0) ---
    if wd_tv_file.exists():
        tv_bindings = json.loads(wd_tv_file.read_text(encoding="utf-8")).get("results", {}).get("bindings", [])
        tv_by_qid: dict[str, list[dict[str, Any]]] = defaultdict(list)
        for row in tv_bindings:
            qid = parse_wikidata_qid((row.get("tv") or {}).get("value"))
            if qid:
                tv_by_qid[qid].append(row)
        for qid, qid_rows in tv_by_qid.items():
            has_preferred = any(
                "PreferredRank" in str((r.get("rank") or {}).get("value") or "")
                and not any(
                    str((r.get(pk) or {}).get("value") or "").strip()
                    for pk in ("placeOfPublication", "placeOfPublicationLabel", "placeLabel", "regionLabel")
                )
                for r in qid_rows
            )
            for row in qid_rows:
                title = (row.get("tvLabel") or {}).get("value", "").strip()
                if not title or re.match(r"^Q\d+$", title):
                    continue
                rank = str((row.get("rank") or {}).get("value") or "")
                if "DeprecatedRank" in rank:
                    continue
                # D07: Reject non-TV upstream types (e.g., manga, film, video game, franchise) if supplied.
                tv_type_hints = " ".join(
                    str((row.get(k) or {}).get("value") or "")
                    for k in ("instanceOf", "instanceOfLabel", "mediaType")
                ).strip()
                if tv_type_hints and DISALLOWED_TV_TYPE_RE.search(tv_type_hints):
                    stats["rejected_wd_tv_non_tv"] += 1
                    continue
                prec_num = int((row.get("precision") or {}).get("value", "0") or 0)
                m = re.match(r"^[+]?(\d{4})-(\d{2})-(\d{2})", str((row.get("startDate") or {}).get("value") or ""))
                if not m:
                    continue
                y, mo_raw, d_raw = int(m.group(1)), int(m.group(2)), int(m.group(3))
                if prec_num >= 11:
                    if mo_raw == 1 and d_raw == 1:
                        prec, mo, d = "YEAR_ONLY", None, None
                    else:
                        prec, mo, d = "EXACT_DAY", mo_raw, d_raw
                elif prec_num == 10:
                    prec, mo, d = "EXACT_MONTH", mo_raw, None
                else:
                    continue
                # D05: Respect statement-level place-of-publication (pq:P291) and rank. Never stamp
                # country-of-origin (P495) onto a foreign broadcast airing or secondary NormalRank row.
                place_raw = next(
                    (
                        str((row.get(pk) or {}).get("value") or "").strip()
                        for pk in ("placeOfPublication", "placeOfPublicationLabel", "placeLabel", "regionLabel")
                        if str((row.get(pk) or {}).get("value") or "").strip()
                    ),
                    "",
                )
                country_reg = normalize_region((row.get("countryLabel") or {}).get("value"), default="UNSPECIFIED")
                is_preferred = "PreferredRank" in rank
                if place_raw:
                    reg = normalize_region(place_raw, default="UNSPECIFIED")
                    is_foreign_airing = country_reg != "UNSPECIFIED" and reg != country_reg
                    tv_rel_type = "REGIONAL_BROADCAST" if is_foreign_airing else "TV_SERIES_PREMIERE"
                    tv_ev_type = "REGIONAL_BROADCAST" if is_foreign_airing else "TV_PREMIERE"
                    tv_edition = f"Regional Broadcast ({place_raw[:32]})" if is_foreign_airing else "TV Series Premiere"
                else:
                    if has_preferred and not is_preferred:
                        stats["quarantined_wd_tv_nonpreferred_secondary"] += 1
                        continue
                    reg = country_reg
                    tv_rel_type = "TV_SERIES_PREMIERE"
                    tv_ev_type = "TV_PREMIERE"
                    tv_edition = "TV Series Premiere"
                stmt_id = str((row.get("stmt") or {}).get("value") or "").rsplit("/", 1)[-1]
                add_obs({
                    "provider_id": "wikidata",
                    "provider_record_id": f"{qid}#{stmt_id}" if stmt_id else qid,
                    "provider_record_url": f"https://www.wikidata.org/wiki/{qid}",
                    "evidence_url": f"https://www.wikidata.org/wiki/{qid}",
                    "lineage_group": "wikidata",
                    "tier": "C",
                    "category": "FILM_TV",
                    "platform_id": None,
                    "region": reg,
                    "edition": tv_edition,
                    "release_type": tv_rel_type,
                    "event_type": tv_ev_type,
                    "display_title": title[:140],
                    "original_title": title[:140],
                    "original_language": "en",
                    "aliases": [],
                    "year": y, "month": mo, "day": d, "precision": prec,
                    "publisher": None,
                    "developer": None,
                    "original_price": None,
                    "media_upload_date": None,
                    "rank_priority": 2 if is_preferred else 1,
                    "provenance_note": f"Wikidata TV P580 (precision={prec_num}, rank={'Preferred' if is_preferred else 'Normal'}, place={place_raw or 'origin'})",
                })

    # --- 7. Provider G: MusicBrainz CC0 Core Metadata (Original Soundtracks, Albums & Singles) ---
    if mb_file.exists():
        for rg in json.loads(mb_file.read_text(encoding="utf-8")).get("release_groups", []):
            mbid = str(rg.get("id") or "").strip()
            title = str(rg.get("title") or "").strip()
            frd = str(rg.get("first-release-date") or "").strip()
            if not mbid or not title or not frd:
                continue
            # Strictly exclude compilations / remixes / live reissues from ORIGINAL_RELEASE
            sec_types = [str(x).lower() for x in (rg.get("secondary-types") or [])]
            if any(x in sec_types for x in ("compilation", "remix", "dj-mix", "mixtape/street")):
                stats["skipped_mb_non_original"] += 1
                continue
            parsed = parse_iso_date_strict(frd)
            if not parsed:
                stats["rejected_mb_bad_date"] += 1
                continue
            y, mo, d, prec = parsed
            # Guard MusicBrainz bulk YYYY-01-01 placeholders (e.g. Battlefield 1942 OST 2002-01-01) -> YEAR_ONLY.
            if prec == "EXACT_DAY" and mo == 1 and d == 1:
                prec, mo, d = "YEAR_ONLY", None, None
            credits = rg.get("artist-credit") or []
            artist = "".join(
                (c.get("name") or (c.get("artist") or {}).get("name") or "") + (c.get("joinphrase") or "")
                for c in credits if isinstance(c, dict)
            ).strip()
            # ASTRA-FINAL-007: Do not assert GAME_SOUNDTRACK without an explicit game-work relation,
            # and do not fabricate WORLD territory when MusicBrainz release-groups carry no country scope.
            rel_type = "SOUNDTRACK" if "soundtrack" in sec_types else str(rg.get("primary-type") or "ALBUM").upper()
            add_obs({
                "provider_id": "musicbrainz",
                "provider_record_id": mbid,
                "provider_record_url": f"https://musicbrainz.org/release-group/{mbid}",
                "evidence_url": f"https://musicbrainz.org/release-group/{mbid}",
                "lineage_group": "musicbrainz",
                "tier": "C",
                "category": "MUSIC",
                "platform_id": None,
                "region": "UNSPECIFIED",
                "edition": rel_type,
                "release_type": rel_type,
                "event_type": "ORIGINAL_RELEASE",
                "display_title": f"{title[:100]} — {artist[:60]}" if artist else title[:140],
                "original_title": title[:140],
                "original_language": "en",
                "aliases": [],
                "year": y, "month": mo, "day": d, "precision": prec,
                "publisher": artist[:80] if artist else None,
                "developer": None,
                "original_price": None,
                "media_upload_date": None,
                "provenance_note": f"MusicBrainz CC0 core release-group ({rel_type}, first-release-date)",
            })

    # --- 8. Provider H: Wikimedia Commons Open Audiovisual References ---
    # Audit P1-1 remediation: Uncurated keyword search results on Commons (e.g. Spanish/Portuguese "amiga"
    # false positives) are strictly excluded from bundled production archives until curated human-verified
    # gaming audiovisual entries are admitted. Tracked as QUALIFIED FOR REFERENCE ONLY.

    # --- Reconcile observations -> Canonical Entities, Releases, Evidence, and Conflicts ---
    entities_rows: list[tuple[Any, ...]] = []
    releases_rows: list[tuple[Any, ...]] = []
    evidence_rows: list[tuple[Any, ...]] = []
    conflicts_rows: list[tuple[Any, ...]] = []

    seen_entities: dict[tuple[str, str, str], int] = {}
    next_entity_id = 1
    next_release_id = 1

    RELEASE_TYPE_PRIORITY: dict[str, int] = {
        "PHYSICAL_PACKAGE": 5,
        "PHYSICAL_MANIFESTATION": 5,
        "PHYSICAL_RELEASE": 5,
        "PLATFORM_RELEASE": 4,
        "HARDWARE_LAUNCH": 4,
        "THEATRICAL_RELEASE": 4,
        "TV_SERIES_PREMIERE": 4,
        "PRINT_PUBLICATION": 4,
        "SOUNDTRACK": 4,
        "ALBUM": 4,
        "SINGLE": 4,
        "DIGITAL_RELEASE": 3,
        "REGIONAL_BROADCAST": 2,
        "BUDGET_REISSUE": 1,
        "DIGITAL_REISSUE": 1,
    }

    for (cat, plat, ed_key, reg, ev_type, issue_disc), obs_list in sorted(observations.items()):
        ent_key = (cat, plat, ed_key)
        if ent_key not in seen_entities:
            entity_id = next_entity_id
            next_entity_id += 1
            seen_entities[ent_key] = entity_id
            best_disp = sorted(
                obs_list,
                key=lambda o: (
                    o["original_language"] != "en",
                    -TIER_RANK[o["tier"]],
                    len(o["display_title"]),
                    o["provider_id"],
                    o["provider_record_id"],
                ),
            )[0]
            orig_ja = next((o["original_title"] for o in obs_list if o["original_language"] == "ja" and o["original_title"]), None)
            all_aliases = list(dict.fromkeys(a for o in obs_list for a in o.get("aliases", [])))[:6]
            entities_rows.append((
                entity_id,
                cat,
                best_disp["display_title"],
                best_disp["normalized_title"],
                orig_ja if orig_ja and orig_ja != best_disp["display_title"] else None,
                best_disp["original_language"],
                json.dumps(all_aliases, ensure_ascii=False) if all_aliases else None,
                plat or None,
                best_disp.get("publisher") or best_disp.get("developer"),
            ))
        else:
            entity_id = seen_entities[ent_key]

        # Group asserted dates by independent lineage_group to check corroboration & conflicts!
        # Within one lineage, prefer higher tier -> PreferredRank -> higher precision -> earliest original date
        # -> physical launch over digital (ASTRA-RELEASE-014) -> stable ascending source record ID.
        def _lineage_obs_sort_key(o: dict[str, Any]) -> tuple[int, int, int, int, int, int, int, str, str]:
            return (
                -TIER_RANK[o["tier"]],
                -int(o.get("rank_priority", 1)),
                -PREC_RANK[o["precision"]],
                int(o["year"]),
                int(o["month"]) if o["month"] is not None else 99,
                int(o["day"]) if o["day"] is not None else 99,
                -RELEASE_TYPE_PRIORITY.get(o["release_type"], 0),
                o["provider_id"],
                o["provider_record_id"],
            )

        by_lineage: dict[str, dict[str, Any]] = {}
        for o in obs_list:
            lg = o["lineage_group"]
            if lg not in by_lineage or _lineage_obs_sort_key(o) < _lineage_obs_sort_key(by_lineage[lg]):
                by_lineage[lg] = o

        # Detect date conflicts across independent lineages (same year+month vs disagreeing year/month/day)
        unique_dates: dict[tuple[int, int | None, int | None], list[dict[str, Any]]] = defaultdict(list)
        for o in by_lineage.values():
            unique_dates[(o["year"], o["month"], o["day"])].append(o)

        # Two dates conflict if their shared precision components disagree (e.g., 1989-12 vs 1989-11 or 1989 vs 1990)
        def dates_conflict(a: dict[str, Any], b: dict[str, Any]) -> bool:
            if a["year"] != b["year"]:
                return True
            if a["month"] is not None and b["month"] is not None and a["month"] != b["month"]:
                return True
            if a["day"] is not None and b["day"] is not None and a["day"] != b["day"]:
                return True
            return False

        lineage_items = list(by_lineage.values())
        conflict_pairs: list[tuple[dict[str, Any], dict[str, Any]]] = []
        for i in range(len(lineage_items)):
            for j in range(i + 1, len(lineage_items)):
                if dates_conflict(lineage_items[i], lineage_items[j]):
                    conflict_pairs.append((lineage_items[i], lineage_items[j]))

        # Select primary observation strictly by Evidence Hierarchy Tier (A > B > C > D > E), then precision
        # NEVER by majority vote!
        sorted_lineages = sorted(
            lineage_items,
            key=lambda o: (-TIER_RANK[o["tier"]], -PREC_RANK[o["precision"]], o["provider_id"]),
        )
        primary = sorted_lineages[0]
        agreeing_lineages = [o for o in lineage_items if not dates_conflict(primary, o)]
        lineage_count = len(agreeing_lineages)

        # Determine Verification Status & Conflict Status per Section 11 & 12 Policy (P1-4 safe!)
        if conflict_pairs:
            disagreeing = [o for o in lineage_items if dates_conflict(primary, o)]
            if not disagreeing:
                # Mixed precision conflict (e.g., Tier B year-only + two Tier C disagreeing months):
                # NEVER crash and NEVER falsely mark corroborated!
                conflict_status = "DISPUTED"
                ver_status = "SOURCED_SECONDARY"
                lineage_count = 1
            else:
                max_disagree_tier = max(TIER_RANK[o["tier"]] for o in disagreeing)
                if TIER_RANK[primary["tier"]] > max_disagree_tier:
                    conflict_status = "CONFLICT_HIGHER_TIER_PREFERRED"
                    ver_status = "VERIFIED_CORROBORATED" if lineage_count >= 2 else "SOURCED_SECONDARY"
                else:
                    conflict_status = "DISPUTED"
                    ver_status = "DISPUTED"
            for a, b in conflict_pairs[:3]:
                def fmt_d(x: dict[str, Any]) -> str:
                    if x["day"] is not None:
                        return f"{x['year']:04d}-{x['month']:02d}-{x['day']:02d}"
                    if x["month"] is not None:
                        return f"{x['year']:04d}-{x['month']:02d}"
                    return f"{x['year']:04d}"
                conflicts_rows.append((
                    entity_id,
                    plat or None,
                    reg,
                    primary["display_title"],
                    a["provider_id"],
                    fmt_d(a),
                    a["tier"],
                    b["provider_id"],
                    fmt_d(b),
                    b["tier"],
                    conflict_status,
                ))
        else:
            conflict_status = "NONE"
            if primary["tier"] == "A":
                ver_status = "VERIFIED_PRIMARY"
            elif lineage_count >= 2:
                ver_status = "VERIFIED_CORROBORATED"
            elif primary["precision"] == "APPROXIMATE":
                ver_status = "APPROXIMATE"
            else:
                ver_status = "SOURCED_SECONDARY"

        release_id = next_release_id
        next_release_id += 1
        fp = hashlib.sha256(
            f"{cat}|{plat}|{ed_key}|{reg}|{ev_type}|{primary['year']}|{primary['month']}|{primary['day']}|{ver_status}".encode("utf-8")
        ).hexdigest()[:12]

        # Best publisher/developer/price across agreeing observations
        publisher = next((o["publisher"] for o in agreeing_lineages if o.get("publisher")), None)
        developer = next((o["developer"] for o in agreeing_lineages if o.get("developer")), None)
        orig_price = next((o["original_price"] for o in agreeing_lineages if o.get("original_price")), None)

        releases_rows.append((
            release_id,
            entity_id,
            cat,
            plat or None,
            reg,
            primary.get("edition"),
            primary["release_type"],
            ev_type,
            primary["year"],
            primary["month"],
            primary["day"],
            primary["precision"],
            ver_status,
            primary["tier"],
            conflict_status,
            primary["provider_id"],
            primary["provider_record_id"],
            primary.get("evidence_url") if primary.get("evidence_url") != primary.get("provider_record_url") else None,
            lineage_count,
            publisher,
            developer,
            orig_price,
            primary.get("media_upload_date"),
            fp,
        ))
        stats[f"status_{ver_status}"] += 1
        stats[f"prec_{primary['precision']}"] += 1

        # Store one evidence row per distinct (provider_id, provider_record_id)
        seen_ev = set()
        for o in obs_list:
            ev_k = (o["provider_id"], o["provider_record_id"])
            if ev_k in seen_ev:
                continue
            seen_ev.add(ev_k)
            evidence_rows.append((
                release_id,
                o["provider_id"],
                o["provider_record_id"],
                o["lineage_group"],
                o["tier"],
                o["year"],
                o["month"],
                o["day"],
                o["precision"],
                o.get("evidence_url") if o.get("evidence_url") != o.get("provider_record_url") else None,
            ))

    # --- Write compact indexed SQLite database atomically ---
    out_db.parent.mkdir(parents=True, exist_ok=True)
    tmp_db = out_db.with_suffix(".db.tmp")
    if tmp_db.exists():
        tmp_db.unlink()

    con = sqlite3.connect(str(tmp_db))
    try:
        con.execute("PRAGMA page_size = 4096")
        con.execute("PRAGMA journal_mode = DELETE")
        con.execute("PRAGMA synchronous = FULL")
        con.execute("PRAGMA foreign_keys = ON")
        con.execute(f"PRAGMA user_version = {SCHEMA_VERSION}")

        con.executescript("""
            CREATE TABLE archive_meta (
                k TEXT PRIMARY KEY NOT NULL,
                v TEXT NOT NULL
            );
            CREATE TABLE providers (
                provider_id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                license TEXT NOT NULL,
                attribution TEXT NOT NULL,
                default_tier TEXT NOT NULL,
                source_url TEXT NOT NULL,
                snapshot_version TEXT NOT NULL,
                source_sha256 TEXT NOT NULL,
                retrieved_utc TEXT NOT NULL,
                admission_status TEXT NOT NULL
            );
            CREATE TABLE historical_entities (
                entity_id INTEGER PRIMARY KEY NOT NULL,
                category TEXT NOT NULL,
                canonical_title TEXT NOT NULL,
                normalized_title TEXT NOT NULL,
                original_title TEXT,
                original_language TEXT,
                aliases_json TEXT,
                platform_id TEXT,
                maker_or_artist TEXT
            );
            CREATE TABLE historical_releases (
                release_id INTEGER PRIMARY KEY NOT NULL,
                entity_id INTEGER NOT NULL REFERENCES historical_entities(entity_id),
                category TEXT NOT NULL,
                platform_id TEXT,
                region TEXT NOT NULL,
                edition TEXT,
                release_type TEXT NOT NULL,
                event_type TEXT NOT NULL,
                year INTEGER NOT NULL,
                month INTEGER,
                day INTEGER,
                date_precision TEXT NOT NULL,
                verification_status TEXT NOT NULL,
                evidence_tier TEXT NOT NULL,
                conflict_status TEXT NOT NULL,
                primary_provider_id TEXT NOT NULL REFERENCES providers(provider_id),
                primary_record_id TEXT NOT NULL,
                evidence_url TEXT,
                lineage_count INTEGER NOT NULL,
                publisher TEXT,
                developer TEXT,
                original_price TEXT,
                media_upload_date TEXT,
                content_fingerprint TEXT NOT NULL
            );
            CREATE TABLE historical_evidence (
                evidence_id INTEGER PRIMARY KEY AUTOINCREMENT,
                release_id INTEGER NOT NULL REFERENCES historical_releases(release_id),
                provider_id TEXT NOT NULL REFERENCES providers(provider_id),
                provider_record_id TEXT NOT NULL,
                lineage_group TEXT NOT NULL,
                evidence_tier TEXT NOT NULL,
                asserted_year INTEGER,
                asserted_month INTEGER,
                asserted_day INTEGER,
                asserted_precision TEXT NOT NULL,
                original_evidence_url TEXT
            );
            CREATE TABLE historical_conflicts (
                conflict_id INTEGER PRIMARY KEY AUTOINCREMENT,
                entity_id INTEGER NOT NULL REFERENCES historical_entities(entity_id),
                platform_id TEXT,
                region TEXT NOT NULL,
                title TEXT NOT NULL,
                provider_a TEXT NOT NULL,
                date_a TEXT NOT NULL,
                tier_a TEXT NOT NULL,
                provider_b TEXT NOT NULL,
                date_b TEXT NOT NULL,
                tier_b TEXT NOT NULL,
                resolution_policy TEXT NOT NULL
            );
        """)

        con.executemany(
            "INSERT INTO providers VALUES (?,?,?,?,?,?,?,?,?,?)",
            [tuple(p.values()) for p in providers.values()],
        )
        con.executemany(
            "INSERT INTO historical_entities VALUES (?,?,?,?,?,?,?,?,?)",
            entities_rows,
        )
        con.executemany(
            "INSERT INTO historical_releases VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            releases_rows,
        )
        con.executemany(
            "INSERT INTO historical_evidence "
            "(release_id,provider_id,provider_record_id,lineage_group,evidence_tier,"
            "asserted_year,asserted_month,asserted_day,asserted_precision,original_evidence_url) "
            "VALUES (?,?,?,?,?,?,?,?,?,?)",
            evidence_rows,
        )
        con.executemany(
            "INSERT INTO historical_conflicts "
            "(entity_id,platform_id,region,title,provider_a,date_a,tier_a,provider_b,date_b,tier_b,resolution_policy) "
            "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            conflicts_rows,
        )

        # Create targeted covering indexes for sub-millisecond Time Machine, Newspaper & Pocket Watch queries
        con.executescript("""
            CREATE INDEX idx_rel_cat_ym_plat
                ON historical_releases(category, year, month, platform_id, verification_status);
            CREATE INDEX idx_rel_entity
                ON historical_releases(entity_id);
            CREATE INDEX idx_ent_cat_plat_norm
                ON historical_entities(category, platform_id, normalized_title);
            CREATE INDEX idx_ev_release
                ON historical_evidence(release_id);
            CREATE INDEX idx_conf_entity
                ON historical_conflicts(entity_id);
        """)

        meta_items = [
            ("schema_version", str(SCHEMA_VERSION)),
            ("builder_version", BUILDER_VERSION),
            ("dataset_revision", "2026-12-14-r1"),
            ("built_utc", built_utc),
            ("total_entities", str(len(entities_rows))),
            ("total_releases", str(len(releases_rows))),
            ("total_evidence", str(len(evidence_rows))),
            ("total_conflicts", str(len(conflicts_rows))),
            ("total_rejected", str(sum(v for k, v in stats.items() if k.startswith("rejected_")))),
        ]
        con.executemany("INSERT INTO archive_meta VALUES (?,?)", meta_items)
        con.commit()

        # Run mandatory SQLite integrity diagnostics
        ic = con.execute("PRAGMA integrity_check").fetchall()
        qc = con.execute("PRAGMA quick_check").fetchall()
        fk = con.execute("PRAGMA foreign_key_check").fetchall()
        assert ic == [("ok",)], f"integrity_check failed: {ic}"
        assert qc == [("ok",)], f"quick_check failed: {qc}"
        assert fk == [], f"foreign_key_check failed: {fk}"

        eqp = con.execute(
            "EXPLAIN QUERY PLAN SELECT r.release_id, e.canonical_title FROM historical_releases r "
            "JOIN historical_entities e ON e.entity_id = r.entity_id "
            "WHERE r.category = 'GAME' AND r.year = 1989 AND (r.month = 12 OR r.month IS NULL)"
        ).fetchall()

        con.execute("ANALYZE")
        con.execute("VACUUM")
    finally:
        con.close()

    if out_db.exists():
        out_db.unlink()
    tmp_db.replace(out_db)
    db_sha = file_sha256(out_db)
    db_bytes = out_db.stat().st_size

    # Measure DEFLATE compressed size (actual APK contribution!)
    import zlib
    comp_bytes = len(zlib.compress(out_db.read_bytes(), level=9))

    # Build coverage matrix & conflicts CSV if requested
    coverage_rows = []
    con_ro = sqlite3.connect(f"file:{out_db}?mode=ro", uri=True)
    try:
        for row in con_ro.execute("""
            SELECT COALESCE(platform_id, '(non-platform)') AS plat,
                   category,
                   COUNT(DISTINCT entity_id) AS distinct_entities,
                   COUNT(*) AS distinct_releases,
                   SUM(CASE WHEN date_precision = 'EXACT_DAY' THEN 1 ELSE 0 END) AS exact_day,
                   SUM(CASE WHEN date_precision = 'EXACT_MONTH' THEN 1 ELSE 0 END) AS exact_month,
                   SUM(CASE WHEN date_precision = 'YEAR_ONLY' THEN 1 ELSE 0 END) AS year_only,
                   SUM(CASE WHEN verification_status = 'VERIFIED_CORROBORATED' THEN 1 ELSE 0 END) AS corroborated,
                   SUM(CASE WHEN conflict_status != 'NONE' THEN 1 ELSE 0 END) AS conflicts,
                   MIN(year) AS min_year,
                   MAX(year) AS max_year,
                   GROUP_CONCAT(DISTINCT primary_provider_id) AS providers_present
            FROM historical_releases
            GROUP BY plat, category
            ORDER BY category, distinct_releases DESC
        """):
            coverage_rows.append({
                "platform_id": row[0], "category": row[1],
                "distinct_entities": row[2], "distinct_releases": row[3],
                "exact_day": row[4], "exact_month": row[5], "year_only": row[6],
                "corroborated": row[7], "conflicts": row[8],
                "min_year": row[9], "max_year": row[10], "providers": row[11],
            })
        dec89_summary = dict(con_ro.execute("""
            SELECT category, COUNT(*) FROM historical_releases
            WHERE year = 1989 AND month = 12
            GROUP BY category
        """).fetchall())
    finally:
        con_ro.close()

    manifest = {
        "schema_version": SCHEMA_VERSION,
        "builder_version": BUILDER_VERSION,
        "dataset_revision": "2026-12-14-r1",
        "built_utc": built_utc,
        "database_file": out_db.name,
        "database_bytes": db_bytes,
        "database_deflate_bytes": comp_bytes,
        "database_sha256": db_sha,
        "sqlite_checks": {
            "integrity_check": "ok",
            "quick_check": "ok",
            "foreign_key_check": "ok",
            "explain_query_plan_dec1989": [list(x) for x in eqp],
        },
        "counts": {
            "distinct_entities": len(entities_rows),
            "distinct_releases": len(releases_rows),
            "evidence_rows": len(evidence_rows),
            "conflicts": len(conflicts_rows),
            "december_1989_exact_month_or_day": dec89_summary,
        },
        "stats": dict(sorted(stats.items())),
        "providers": list(providers.values()),
    }
    out_manifest.write_text(json.dumps(manifest, indent=2, ensure_ascii=False), encoding="utf-8")

    if out_report_dir is not None:
        out_report_dir.mkdir(parents=True, exist_ok=True)
        with (out_report_dir / "04-GAMING-COVERAGE-MATRIX.csv").open("w", newline="", encoding="utf-8") as f:
            w = csv.DictWriter(f, fieldnames=list(coverage_rows[0].keys()))
            w.writeheader()
            w.writerows(coverage_rows)
        with (out_report_dir / "06-HISTORICAL-CONFLICTS-REGISTER.csv").open("w", newline="", encoding="utf-8") as f:
            cols = ["entity_id", "platform_id", "region", "title", "provider_a", "date_a", "tier_a",
                    "provider_b", "date_b", "tier_b", "resolution_policy"]
            w = csv.writer(f)
            w.writerow(cols)
            w.writerows(conflicts_rows)

    return manifest


def main() -> None:
    parser = argparse.ArgumentParser(description="Build GoldenAge Retro Historical Discovery SQLite Archive")
    parser.add_argument("--raw-dir", required=True, type=Path)
    parser.add_argument("--out-db", default=Path("app/src/main/assets/time-machine/historical_archive.db"), type=Path)
    parser.add_argument("--out-manifest", default=Path("app/src/main/assets/time-machine/historical_archive_manifest.json"), type=Path)
    parser.add_argument("--report-dir", default=None, type=Path)
    args = parser.parse_args()
    m = build_archive(args.raw_dir, args.out_db, args.out_manifest, args.report_dir)
    print(json.dumps(m["counts"], indent=2))
    print(f"DB size: {m['database_bytes']:,} bytes (DEFLATE: {m['database_deflate_bytes']:,} bytes) sha256={m['database_sha256'][:16]}...")


if __name__ == "__main__":
    main()
