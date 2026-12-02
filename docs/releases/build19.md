# GoldenAge Retro 1.33.0.0 · build 19

Historical local candidate; this build was not published separately. The [current release](v1.33.0.0.md) identifies today’s download. References below to build 17 describe the published version at the time of this candidate’s review.
Local BBS diagnostic candidate. The [published release](v1.33.0.0.md) remains build 17. Build 18 failed idle hardware qualification; its [failure record](build18.md) remains valid.

## Purpose

Record enough transport evidence to distinguish lost keep-alive responses, a stalled BBS actor, a direct-path failure and a closed session. Local Android logs contain process-local call ordinals, route/state enums, packet/probe counters and monotonic ages only. They exclude messages, BBS numbers, peer identities, addresses, file paths and keys. Samples are limited to one per ten seconds plus state changes and owner cleanup. An observation failure cannot end a call or interrupt cleanup.

Wire formats, approval expiry, routing, keep-alive scheduling and the 30-second authenticated-receive consent limit are unchanged. This diagnostic addition is not a claim that the remaining idle disconnect is fixed.

## Qualification

The unsigned production APK was built from `e47870662c608c53c638f75fdce743dfc13f896b`. Debug/release lint, release-surface, source, privacy and signing-preflight checks passed. The final source passed 336 local transport cases, including nine explicitly enabled TLS-provider cases, nine BBS network cases, and 69 BBS Android cases. App tests passed 1,181 cases with 11 environment-dependent cases skipped. Overlapping focused runs are not counted twice.

The separate live public-relay round-trip check failed and remains open. Independent host probes observed a rate-limit refusal from one configured relay, no returned event from another, and a TLS connection error from the third. These observations do not establish the cause of the handheld disconnects and do not qualify a repair.

Owner signing, in-place installation and three-device tracing remain pending. About uses the generated version fields and will identify this candidate as version 1.33.0.0, build 19. A later repair must be explained, regression-tested where possible, and pass idle and reconnection checks on Thor, Flip 2 and Odin before release promotion.

Nothing is published by preparing this local candidate.
