# GoldenAge Retro 1.33.0.0 · build 19

Local BBS diagnostic candidate. The [published release](v1.33.0.0.md) remains build 17. Build 18 failed idle hardware qualification; its [failure record](build18.md) remains valid.

## Purpose

Record enough transport evidence to distinguish lost keep-alive responses, a stalled BBS actor, a direct-path failure and a closed session. Local Android logs contain process-local call ordinals, route/state enums, packet/probe counters and monotonic ages only. They exclude messages, BBS numbers, peer identities, addresses, file paths and keys. Samples are limited to one per ten seconds plus state changes and owner cleanup. An observation failure cannot end a call or interrupt cleanup.

Wire formats, approval expiry, routing, keep-alive scheduling and the 30-second authenticated-receive consent limit are unchanged. This diagnostic addition is not a claim that the remaining idle disconnect is fixed.

## Qualification

Host checks, release build/signature verification and three-device investigation are pending. About uses the generated version fields and will identify this candidate as version 1.33.0.0, build 19. A later repair must be explained, regression-tested where possible, and pass idle and reconnection checks on Thor, Flip 2 and Odin before release promotion.

Nothing is published by preparing this local candidate.
