# Code Metrics

Updated: 2026-12-16 (Version 1.33.9.3 · build 41; generated via `scripts/generate_code_metrics.py`)

**Application source: 306,910 lines.**

| Language | Lines | Percentage |
| --- | ---: | ---: |
| Kotlin | 297,553 | 96.95% |
| XML | 7,139 | 2.33% |
| JavaScript | 1,586 | 0.52% |
| CSS | 533 | 0.17% |
| HTML | 99 | 0.03% |

Physical lines, including comments and blanks, in tracked first-party production source (`main`/`debug`/`release`). Excludes tests, tools, generated/vendor code, assets and documentation. Percentages are rounded.

## Structure and scale

Deterministic structural counts generated directly from tracked public source for Version 1.33.9.3 (build 41). Every figure below is reproducible by running `python scripts/generate_code_metrics.py` on a clean checkout. Not a behaviour, quality, compatibility or release-readiness certificate.

| Category | Metric | Measure | Notes |
| --- | --- | ---: | --- |
| Source | Production source | 1,671 files, 306,910 lines | Tracked first-party `main`/`debug`/`release` |
| Source | Public test source | 1,830 files, 355,776 lines | JVM 551, Android 1,279 |
| Source | Diagnostic source | 5 files, 307 lines | Counted separately, never shipped (`tools/`) |
| Source | Test-to-production ratio | 1.16x | Public test lines / first-party production lines |
| Kotlin | Named declarations | 4,084 classes, 1,746 objects, 511 interfaces | Anonymous objects excluded |
| Kotlin | Composable functions | 1,325 | `@Composable` annotations in production Kotlin |
| Modules | Gradle modules | 12 total | 9 first-party, 1 source-derived (`:core:sqlite`), 2 diagnostic |
| Modules | Android-kind modules | 6 | Production Android modules (`com.android.*` plugins) |
| Persistence | Room database | version 74 | `StoreDatabase`; 143 `@Entity`, 1 `@Dao`, 74 exported schemas |
| Persistence | Registered migrations | 73 | Explicit `Migration(...)` definitions in `core/persistence` |
| Invariants | Publicly referenced invariants | 689 unique IDs | Indexed with clickable file links in [docs/INVARIANTS.md](INVARIANTS.md) |
| Tests | Public declared `@Test` methods | 12,178 total | JVM 4,280 (run in CI; ~30 environment-gated `assumeTrue` skips), Android 7,898 (CI runs an API 34 emulator smoke subset) |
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
