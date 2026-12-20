# GoldenAge Retro 1.34.1.9 · build 53

## Direct 1-Tap Verified Starter Emulator Installs (No Browser Detours)

- **Dynamic direct official APK feeds for RetroArch (64-bit), Dolphin, and PPSSPP (`INV-ONB-19`, `INV-916`):** Upgrades the three core starter emulators in **Get more emulators** from external web pages (`retroarch.com/platforms.html`, `dolphin-emu.org/download/`, `ppsspp.org/download/`) to 1-tap in-app **Install** backed by their official upstream release feeds (`buildbot.libretro.com/stable/`, `dolphin-emu.org/update/latest/beta/`, and `www.ppsspp.org/download/`). Each tap dynamically resolves the newest official stable release APK (never hard-coded to an aging version), enforces strict HTTPS port-443 host allowlists (`buildbot.libretro.com`, `dl.dolphin-emu.org`, `www.ppsspp.org`), verifies APK Signature Scheme v2/v3 plus pinned official SHA-256 signing certificates (with Google Play cross-sign protection), and opens Android's native installer directly—eliminating confusing mobile browser download hunts.
- **Automated live & offline direct-feed verification (`INV-ONB-18`, `INV-ONB-19`):** Extends `scripts/check_emulator_catalog_links.py` and the GASS deterministic behavioral gate (`onb19_`) to verify offline pin integrity and live `200 OK` direct APK resolution for RetroArch, Dolphin, and PPSSPP alongside all GitHub Releases feeds.

[Install GoldenAge Retro](../../README.md#install)
