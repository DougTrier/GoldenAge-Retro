# Code Metrics

Updated: 2026-12-20 (Version 1.34.1.10 · build 54; generated via `scripts/generate_code_metrics.py`)

**Application source: 319,920 lines.**

| Language | Lines | Percentage |
| --- | ---: | ---: |
| Kotlin | 310,451 | 97.04% |
| XML | 7,251 | 2.27% |
| JavaScript | 1,586 | 0.50% |
| CSS | 533 | 0.17% |
| HTML | 99 | 0.03% |

Physical lines, including comments and blanks, in tracked first-party production source (`main`/`debug`/`release`). Excludes tests, tools, generated/vendor code, assets and documentation. Percentages are rounded.

## Production code attribution · Build 45

Doug Trier developed GoldenAge Retro with AI assistance. This snapshot links each surviving production line in [Build 45](https://github.com/DougTrier/GoldenAge-Retro/commit/0c7f7177bd1d36ebce7401b0829666caa582345b) to the agent associated with its last recorded change.

| Agent associated with the change | Surviving lines | Share |
| --- | ---: | ---: |
| Codex | 93,829 | 37.94% |
| Gemini / Antigravity | 92,850 | 37.55% |
| Claude | 58,847 | 23.80% |
| Unattributed | 1,777 | 0.72% |
| **Total** | **247,303** | **100%** |

The analysis followed 2,283 commits across three application histories, carrying unchanged lines across repository handoffs. It used local command records for Codex and Gemini and commit co-author credits for Claude. Branch names alone were insufficient. A commit can combine work from several people or tools, so these estimates cannot establish individual authorship, effort or ownership.

The 247,303-line sample covers production Kotlin, Java, C/C++ and JavaScript, including the vinyl engine. It excludes blank lines, common comment lines, tests, debug code, tools, bundled upstream code, markup and stylesheets. Its scope differs from the physical line count above. Percentages are rounded independently.

The public generator preserves these historical totals. Reconstructing the attribution requires earlier repositories and private session records.

## Structure and scale

Deterministic structural counts generated directly from tracked public source for Version 1.34.1.10 (build 54). Every figure below is reproducible by running `python scripts/generate_code_metrics.py` on a clean checkout. Not a behaviour, quality, compatibility or release-readiness certificate.

| Category | Metric | Measure | Notes |
| --- | --- | ---: | --- |
| Source | Production source | 1,695 files, 319,920 lines | Tracked first-party `main`/`debug`/`release` |
| Source | Public test source | 1,839 files, 361,916 lines | JVM 560, Android 1,279 |
| Source | Diagnostic source | 5 files, 307 lines | Counted separately, never shipped (`tools/`) |
| Source | Test-to-production ratio | 1.13x | Public test lines / first-party production lines |
| Kotlin | Named declarations | 4,200 classes, 1,784 objects, 523 interfaces | Anonymous objects excluded |
| Kotlin | Composable functions | 1,398 | `@Composable` annotations in production Kotlin |
| Modules | Gradle modules | 12 total | 9 first-party, 1 source-derived (`:core:sqlite`), 2 diagnostic |
| Modules | Android-kind modules | 6 | Production Android modules (`com.android.*` plugins) |
| Persistence | Room database | version 74 | `StoreDatabase`; 143 `@Entity`, 1 `@Dao`, 74 exported schemas |
| Persistence | Registered migrations | 73 | Explicit `Migration(...)` definitions in `core/persistence` |
| Invariants | Publicly referenced invariants | 689 unique IDs | Indexed with clickable file links in [docs/INVARIANTS.md](INVARIANTS.md) |
| Tests | Public declared `@Test` methods | 12,348 total | JVM 4,450 (run in CI; ~30 environment-gated `assumeTrue` skips), Android 7,898 (CI runs an API 34 emulator smoke subset) |
| Tests | Security & attack subsets | 862 security, 50 attack/abuse | Overlap with public declared tests [1] |
| Platform | Android API range | API 30..37 | `minSdk`..`targetSdk` declared in `app/build.gradle.kts` |
| Platform | Platform table | 138 entries | Distinct literal IDs ([table](critical/PLATFORM-TABLE.md)) |
| Platform | Emulator coverage | 98 qualified / 122 cataloged | Across 136 inventory packages (reviewed at 1.33.2.0 · build 31; [qualified](QUALIFIED-EMULATORS.md), [catalog](EMULATOR-CONNECTORS.md)) |
| Integration | Media roles | 9 kinds | `MediaKind` enum |
| Integration | Manifest permissions | 16 | Unique production permissions (`config/manifest-surface.json`) |
| Integration | Third-party runtime dependencies | 99 identities, 31 groups, 12 native | CycloneDX SBOM (`config/sbom-release-runtime.json`) [2] |
| Integration | Project-owned source presence | Peer: Yes, BBS: Yes, Controller: Yes | Bound first-party source [3] |

[1] Security tests in `core/security`; attack tests in named Android suites (`*Attack*`, `*Abuse*`, `*Untrusted*`, `*Probe*`, `*Hostile*`).
[2] Maven identities/groups and native entries from the runtime SBOM; no candidate binding.
[3] Verifies presence of first-party source files; does not certify feature completeness.
