# Code Metrics

Updated: 2026-12-06 (Version 1.33.0.0 · build 29; product source `d7a67d547a7041d93d75193f831508c5ddb9d2c7`)

**Application source: 211,829 lines.**

| Language | Lines | Percentage |
| --- | ---: | ---: |
| Kotlin | 203,444 | 96.04% |
| XML | 6,181 | 2.92% |
| JavaScript | 1,586 | 0.75% |
| CSS | 533 | 0.25% |
| HTML | 85 | 0.04% |

Physical lines, including comments and blanks, in first-party production source (`main`/`debug`/`release`). Excludes tests, tools, generated/vendor code, assets and documentation. Percentages are rounded.

## Structure and scale

Deterministic structural counts generated from first-party reviewed source for build 29. Not a behaviour, quality, compatibility or release-readiness certificate.

| Category | Metric | Measure | Notes |
| --- | --- | ---: | --- |
| Source | Production source | 1,438 files, 211,829 lines | First-party `main`/`debug`/`release` |
| Source | Test source | 1,680 files, 326,564 lines | JVM 462, Android 1,218 |
| Source | Diagnostic source | 5 files, 307 lines | Counted separately, never shipped |
| Source | Test-to-production ratio | 1.54x | Same app-source boundary |
| Kotlin | Named declarations | 3,576 classes, 1,615 objects, 484 interfaces | Anonymous objects excluded |
| Kotlin | Composable functions | 652 | Function declarations |
| Modules | Gradle modules | 11 total | 8 first-party, 1 upstream, 2 diagnostic |
| Modules | Android-kind modules | 5 | Production Android modules |
| Persistence | Room database | version 73 | `StoreDatabase`; 146 `@Entity`, 1 `@Dao` |
| Persistence | Registered migrations | 72 | Distinct in `DatabaseGenerations` |
| Invariants | Canonical invariants | 911 total | 877 active, 34 retired |
| Tests | Declared test methods | 12,841 total | JVM 3,654, Android 7,512, private host gate suite 1,675 |
| Tests | Security & attack subsets | 862 security, 35 attack/abuse | Overlap with declared tests [1] |
| Platform | Android API range | API 30..37 | `minSdk`..`targetSdk` declared |
| Platform | Platform table | 138 entries | Recognition revision 9, distinct literal IDs ([table](critical/PLATFORM-TABLE.md)) |
| Platform | Emulator coverage | 96 qualified / 116 cataloged | Across 134 reviewed inventory packages ([qualified](QUALIFIED-EMULATORS.md), [catalog](EMULATOR-CONNECTORS.md)) |
| Integration | Media roles | 9 kinds | `MediaKind` enum |
| Integration | Manifest permissions | 15 | Unique production permissions (`config/manifest-surface.json`) |
| Integration | Third-party runtime dependencies | 99 identities, 31 groups, 8 native | CycloneDX SBOM (`config/sbom-release-runtime.json`) [2] |
| Integration | Project-owned source presence | Peer: Yes, BBS: Yes, Controller: Yes | Bound first-party source [3] |

[1] Security tests in `core/security`; attack tests in named Android suites.
[2] Maven identities/groups and native entries from the runtime SBOM; no candidate binding.
[3] Verifies presence of first-party source files; does not certify feature completeness.
