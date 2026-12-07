# Code Metrics

Updated: 2026-12-07 (Version 1.33.2.0 · build 31; product source `dc7ed10d04c120bbe015e04ada5292eca0d7321d`)

**Application source: 216,303 lines.**

| Language | Lines | Percentage |
| --- | ---: | ---: |
| Kotlin | 207,896 | 96.11% |
| XML | 6,203 | 2.87% |
| JavaScript | 1,586 | 0.73% |
| CSS | 533 | 0.25% |
| HTML | 85 | 0.04% |

Physical lines, including comments and blanks, in first-party production source (`main`/`debug`/`release`). Excludes tests, tools, generated/vendor code, assets and documentation. Percentages are rounded.

## Structure and scale

Deterministic structural counts generated from first-party reviewed source for build 31. Not a behaviour, quality, compatibility or release-readiness certificate.

| Category | Metric | Measure | Notes |
| --- | --- | ---: | --- |
| Source | Production source | 1,442 files, 216,303 lines | First-party `main`/`debug`/`release` |
| Source | Test source | 1,683 files, 327,239 lines | JVM 463, Android 1,220 |
| Source | Diagnostic source | 5 files, 307 lines | Counted separately, never shipped |
| Source | Test-to-production ratio | 1.51x | Same app-source boundary |
| Kotlin | Named declarations | 3,617 classes, 1,619 objects, 488 interfaces | Anonymous objects excluded |
| Kotlin | Composable functions | 653 | Function declarations |
| Modules | Gradle modules | 11 total | 8 first-party, 1 upstream, 2 diagnostic |
| Modules | Android-kind modules | 5 | Production Android modules |
| Persistence | Room database | version 74 | `StoreDatabase`; 149 `@Entity`, 1 `@Dao` |
| Persistence | Registered migrations | 73 | Distinct in `DatabaseGenerations` |
| Invariants | Canonical invariants | 911 total | 877 active, 34 retired |
| Tests | Declared test methods | 12,861 total | JVM 3,659, Android 7,527, private host gate suite 1,675 |
| Tests | Security & attack subsets | 862 security, 35 attack/abuse | Overlap with declared tests [1] |
| Platform | Android API range | API 30..37 | `minSdk`..`targetSdk` declared |
| Platform | Platform table | 138 entries | Recognition revision 9, distinct literal IDs ([table](critical/PLATFORM-TABLE.md)) |
| Platform | Emulator coverage | 98 qualified / 122 cataloged | Across 136 reviewed inventory packages ([qualified](QUALIFIED-EMULATORS.md), [catalog](EMULATOR-CONNECTORS.md)) |
| Integration | Media roles | 9 kinds | `MediaKind` enum |
| Integration | Manifest permissions | 15 | Unique production permissions (`config/manifest-surface.json`) |
| Integration | Third-party runtime dependencies | 99 identities, 31 groups, 8 native | CycloneDX SBOM (`config/sbom-release-runtime.json`) [2] |
| Integration | Project-owned source presence | Peer: Yes, BBS: Yes, Controller: Yes | Bound first-party source [3] |

[1] Security tests in `core/security`; attack tests in named Android suites.
[2] Maven identities/groups and native entries from the runtime SBOM; no candidate binding.
[3] Verifies presence of first-party source files; does not certify feature completeness.
