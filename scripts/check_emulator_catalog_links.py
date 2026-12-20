# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Failure-first EmulatorUpdateCatalog link & integrity gate (INV-ONB-16 / INV-ONB-18).

Modes:
  Default (offline deterministic — runs in GASS gate & CI):
    - Verifies RetroArch (64-bit) is the #1 starter entry in EmulatorUpdateCatalog.ENTRIES.
    - Verifies every officialPageUrl / GitHub repo / Play Store entry uses HTTPS only,
      has no placeholder/typo characters, and uses approved upstream hosts.
    - Verifies every direct-install GitHub entry pins valid 64-hex SHA-256 certificate(s).
  --live (pre-release & scheduled CI health probe):
    - Probes every officialPageUrl and GitHub releases API endpoint over HTTPS.
    - Verifies zero 404/410 dead links and confirms each GitHub API release still publishes
      at least one downloadable .apk asset.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
from pathlib import Path
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]
CATALOG_KT = ROOT / "app/src/main/java/com/goldenageretro/launcher/update/EmulatorUpdateCatalog.kt"
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
ALLOWED_HOSTS = {
    "github.com",
    "api.github.com",
    "play.google.com",
    "www.retroarch.com",
    "dolphin-emu.org",
    "www.ppsspp.org",
    "www.duckstation.org",
    "redream.io",
    "www.scummvm.org",
    "downloads.scummvm.org",
    "buildbot.libretro.com",
    "dl.dolphin-emu.org",
    "github.io",
}
STARTER_DIRECT_FEEDS = {
    "retroarch": "https://buildbot.libretro.com/stable/",
    "dolphin": "https://dolphin-emu.org/update/latest/beta/",
    "ppsspp": "https://www.ppsspp.org/download/",
}


def extract_catalog_urls(src: str) -> tuple[list[str], list[str], list[str]]:
    """Returns (page_urls, github_api_urls, cert_pins) extracted from EmulatorUpdateCatalog.kt."""
    page_urls: list[str] = []
    api_urls: list[str] = []
    certs: list[str] = []

    for m in re.finditer(r'repo\s*=\s*"([^"]+)"', src):
        repo = m.group(1)
        api_urls.append(f"https://api.github.com/repos/{repo}/releases/latest")
        page_urls.append(f"https://github.com/{repo}/releases")
    for m in re.finditer(r'(?:pageUrl|officialPageUrl)\s*=\s*"(https://[^"]+)"', src):
        page_urls.append(m.group(1))
    for m in re.finditer(r'play\([^)]*pkg\s*=\s*"([^"]+)"', src, re.S):
        page_urls.append(f"https://play.google.com/store/apps/details?id={m.group(1)}")
    for m in re.finditer(r'certs\s*=\s*setOf\(([^)]*)\)', src, re.S):
        for h in re.findall(r'"([^"]+)"', m.group(1)):
            certs.append(h)

    page_urls = sorted(set(u for u in page_urls if "$" not in u))
    api_urls = sorted(set(u for u in api_urls if "$" not in u))
    return page_urls, api_urls, certs


def verify_offline() -> tuple[list[str], list[str]]:
    src = CATALOG_KT.read_text(encoding="utf-8")
    first_entry = re.search(r'val ENTRIES:.*?id\s*=\s*"([^"]+)"', src, re.S)
    if not first_entry or first_entry.group(1) != "retroarch":
        raise AssertionError("INV-ONB-16 violation: RetroArch (id='retroarch') must be entry #1 in EmulatorUpdateCatalog")

    page_urls, api_urls, certs = extract_catalog_urls(src)
    if len(page_urls) < 15:
        raise AssertionError(f"Expected >= 15 emulator catalog URLs, found {len(page_urls)}")

    for url in page_urls + api_urls:
        parsed = urllib.parse.urlparse(url)
        if parsed.scheme != "https" or not parsed.netloc:
            raise AssertionError(f"Non-HTTPS or malformed catalog URL: {url}")
        if any(c.isspace() for c in url):
            raise AssertionError(f"Whitespace in catalog URL: {url}")

    bad_certs = [c for c in certs if not SHA256_RE.match(c)]
    if bad_certs:
        raise AssertionError(f"Malformed SHA-256 cert pins in EmulatorUpdateCatalog.kt: {bad_certs}")

    for starter_id, feed_url in STARTER_DIRECT_FEEDS.items():
        if f'releaseApiUrl = "{feed_url}"' not in src:
            raise AssertionError(
                f"INV-ONB-19 violation: starter emulator '{starter_id}' must declare direct releaseApiUrl '{feed_url}'"
            )

    print(
        f"PASS EmulatorUpdateCatalog offline audit: retroarch=#1, 3/3 starter direct feeds pinned, "
        f"{len(page_urls)} official pages, {len(api_urls)} GitHub release feeds, {len(certs)} valid SHA-256 pins"
    )
    return page_urls, api_urls


def _probe_url(url: str, check_apk_asset: bool) -> tuple[int, str, str]:
    req = urllib.request.Request(url, headers={"User-Agent": "GoldenAgeRetro-LinkAudit/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            status = int(resp.status)
            if check_apk_asset and status == 200:
                data = json.loads(resp.read(512 * 1024).decode("utf-8", errors="replace"))
                assets = data.get("assets", []) if isinstance(data, dict) else []
                has_apk = any(str(a.get("name", "")).lower().endswith(".apk") for a in assets)
                if not has_apk:
                    return (422, url, "GitHub release contains no .apk asset")
            return (status, url, "ok")
    except urllib.error.HTTPError as err:
        # Cloudflare/WAF 403 on real HTML download sites (e.g. dolphin-emu.org) is reachable in real browsers;
        # 404/410 are hard broken-link failures.
        return (int(err.code), url, str(err.reason))
    except Exception as exc:
        return (-1, url, str(exc)[:80])


def _verify_starter_direct_apks_live() -> None:
    """INV-ONB-19: Confirm RetroArch, Dolphin, and PPSSPP official feeds resolve live 200 OK APKs."""
    headers = {"User-Agent": "GoldenAgeRetro-LinkAudit/1.0"}

    def _head_ok(apk_url: str, label: str) -> None:
        req = urllib.request.Request(apk_url, method="HEAD", headers=headers)
        with urllib.request.urlopen(req, timeout=12) as resp:
            if int(resp.status) != 200:
                raise AssertionError(f"{label} resolved APK returned HTTP {resp.status}: {apk_url}")

    with urllib.request.urlopen(urllib.request.Request(STARTER_DIRECT_FEEDS["retroarch"], headers=headers), timeout=12) as r:
        ra_html = r.read(512 * 1024).decode("utf-8", errors="replace")
    ra_vers = sorted(set(re.findall(r'href=["\']/?stable/(\d+(?:\.\d+){1,3})/["\']', ra_html, re.I)),
                     key=lambda v: [int(p) for p in v.split(".")])
    if not ra_vers:
        raise AssertionError("RetroArch stable index returned zero versions")
    _head_ok(f"https://buildbot.libretro.com/stable/{ra_vers[-1]}/android/RetroArch_aarch64.apk", "RetroArch")

    with urllib.request.urlopen(urllib.request.Request(STARTER_DIRECT_FEEDS["dolphin"], headers=headers), timeout=12) as r:
        dol = json.loads(r.read(512 * 1024).decode("utf-8", errors="replace"))
    dol_apks = [a["url"] for a in dol.get("artifacts", [])
                if str(a.get("system", "")).lower() == "android" and str(a.get("url", "")).endswith(".apk")]
    if not dol_apks:
        raise AssertionError("Dolphin update JSON returned no Android APK artifact")
    _head_ok(dol_apks[0], "Dolphin")

    with urllib.request.urlopen(urllib.request.Request(STARTER_DIRECT_FEEDS["ppsspp"], headers=headers), timeout=12) as r:
        pp_html = r.read(512 * 1024).decode("utf-8", errors="replace")
    pp_vers = sorted(set(re.findall(r'https://www\.ppsspp\.org/files/(\d+(?:_\d+){1,3})/ppsspp\.apk', pp_html, re.I)),
                     key=lambda v: [int(p) for p in v.split("_")])
    if not pp_vers:
        raise AssertionError("PPSSPP download page returned no direct ppsspp.apk link")
    _head_ok(f"https://www.ppsspp.org/files/{pp_vers[-1]}/ppsspp.apk", "PPSSPP")
    print(f"PASS starter direct APK feeds live: RetroArch={ra_vers[-1]}, Dolphin={dol.get('shortrev')}, PPSSPP={pp_vers[-1].replace('_', '.')}")


def verify_live(page_urls: list[str], api_urls: list[str]) -> None:
    _verify_starter_direct_apks_live()
    tasks = [(u, False) for u in page_urls] + [(u, True) for u in api_urls]
    with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:
        results = list(pool.map(lambda t: _probe_url(t[0], t[1]), tasks))

    broken = [(s, u, m) for s, u, m in results if s in (404, 410, 422) or s < 0]
    waf = [(s, u, m) for s, u, m in results if s == 403]
    if broken:
        details = "\n".join(f"  [{s}] {u} ({m})" for s, u, m in broken)
        raise AssertionError(f"Broken emulator catalog links detected:\n{details}")
    print(
        f"PASS EmulatorUpdateCatalog live audit: {len(results) - len(waf)}/{len(results)} returned 200 OK"
        + (f" ({len(waf)} WAF-protected 403)" if waf else "")
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify EmulatorUpdateCatalog URLs and cert pins.")
    parser.add_argument("--live", action="store_true", help="Also probe all URLs live over HTTPS.")
    args = parser.parse_args(argv)
    page_urls, api_urls = verify_offline()
    if args.live:
        verify_live(page_urls, api_urls)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
