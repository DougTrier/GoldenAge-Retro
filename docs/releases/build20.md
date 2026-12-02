# GoldenAge Retro 1.33.0.0 · build 20

Historical local candidate; this build was not published separately. The [current release](v1.33.0.0.md) identifies today’s download. References below to build 17 describe the published version at the time of this candidate’s review.
Local BBS relay-recovery candidate. The [published release](v1.33.0.0.md) remains build 17. Build 18 failed idle qualification; build 19 added private numeric diagnostics and encountered a connection failure before host approval. Neither is described as a verified repair.

## Changes

- Add two independently probed public routes, relay.nostr.net and relay.snort.social, to the default pool. Retain nos.lol and relay.primal.net for compatibility with earlier clients. Remove the route whose TLS connection failed during qualification. The app and live network checks use one shared routing list.
- When a current ordinary public relay reports a valid rate-limited publication, pause further EVENT writes to that relay for a bounded, jittered backoff of 30 seconds to five minutes. Subscriptions, WebSocket pings and other relays continue. There is no added event queue; a late OK cannot end the pause early. The explicitly selected file writer retains its existing separate admission rules.
- Publish the current BBS announcement when another relay connects or reconnects. A successful write to an earlier route no longer leaves later routes without the announcement until the next five-minute interval.
- Retain build 19's bounded numeric local diagnostics. No message text, BBS numbers, addresses, paths or keys are included in those samples.

The 30-second authenticated-receive consent limit, approval expiry, signing-key lifetimes, handshake, encryption, replay protection, file permissions and wire formats are unchanged. Replacing routes does not guarantee third-party availability or establish the exact original disconnect trigger.

## Evidence and remaining checks

Two deterministic regressions fail on the original build 19 source: publication continued immediately after a rate-limit refusal, and a late-joining relay did not receive the running host's announcement. Both repairs require green regressions, current build/lint/packaging checks, signing, and fresh idle/chat/reconnection qualification on Thor, Flip 2 and Odin before release promotion. Both regressions passed on the repaired source. The exact production-signed build 20 passed host tests, lint and packaging checks, then a 45-minute awake foreground idle with no injected input on Thor, Flip 2 and Odin. Fresh three-way messages, each caller redial, and both redials after the host BBS was turned off and on passed. About and library preservation were verified. This qualification does not cover deep sleep or loss of the network, and does not establish the exact original disconnect trigger. Build 20 remains local and unpublished.

Operator references: [nostr.net public relay](https://relay.nostr.net/) and [Snort's relay documentation](https://docs.snort.social/packages/bot). Independent probes verified delivery of the BBS event kind; the live test must verify the configured set again for this source.
