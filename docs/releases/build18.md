# GoldenAge Retro 1.33.0.0 · build 18

Local connection-recovery candidate. The [published release page](v1.33.0.0.md) continues to identify build 17 until a new release is verified and published.

## Changes since build 17

- Lost idle keep-alive probes are retried through the existing retransmission timeout and backoff. A brief network interruption no longer has to end an otherwise working call merely because its first idle probes were lost. The 30-second authenticated-receive consent limit remains unchanged.
- A temporary server error ending an active relay subscription triggers the existing reconnect and subscription-restoration path, even when the WebSocket itself remains open. Malformed or unrelated subscription identifiers and permanent subscription refusals do not trigger reconnect churn.
- About uses the generated version name and build number and will identify this candidate as version 1.33.0.0, build 18.

## Validation scope

The connection changes passed 959 unique host tests, including nine explicitly enabled TLS-provider cases. Two regression tests failed on the original transport code and passed with the repairs. The original incident's precise transient trigger could not be established from the retained release logs.

A local signed build 18 candidate is being prepared for in-place installation and idle/reconnection checks on AYN Thor, Retroid Pocket Flip 2 and Odin Lite. These build-specific hardware checks remain pending. Earlier device observations retain their original build attribution and do not qualify this candidate.

No publication, website update or release promotion is implied by these source notes.
