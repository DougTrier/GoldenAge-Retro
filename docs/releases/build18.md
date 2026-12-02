# GoldenAge Retro 1.33.0.0 · build 18

Historical local candidate; this build was not published separately. The [current release](v1.33.0.0.md) identifies today’s download. References below to build 17 describe the published version at the time of this candidate’s review.
Local connection-recovery candidate. The [published release page](v1.33.0.0.md) continues to identify build 17 until a new release is verified and published.

## Changes since build 17

- Lost idle keep-alive probes are retried through the existing retransmission timeout and backoff. A brief network interruption no longer has to end an otherwise working call merely because its first idle probes were lost. The 30-second authenticated-receive consent limit remains unchanged.
- A temporary server error ending an active relay subscription triggers the existing reconnect and subscription-restoration path, even when the WebSocket itself remains open. Malformed or unrelated subscription identifiers and permanent subscription refusals do not trigger reconnect churn.
- About uses the generated version name and build number and will identify this candidate as version 1.33.0.0, build 18.

## Validation scope

The connection changes passed 959 unique host tests, including nine explicitly enabled TLS-provider cases. Two regression tests failed on the original transport code and passed with the repairs. The original incident's precise transient trigger could not be established from the retained release logs.

A production-signed local build 18 candidate was installed in place on AYN Thor, Retroid Pocket Flip 2 and Odin Lite. The installed APK matched the signed artifact on every device; About identified build 18, original installation timestamps were retained, and the saved Library totals were preserved. Debug/release lint, the release-surface checks and 2,604 Android/core host cases passed; 23 environment-dependent cases were skipped and are not counted as passes.

Hardware qualification failed on December 1, 2026. Initial three-way chat passed, but Odin's idle call ended within the first two minutes of the planned 45-minute interval, with about 55 minutes of permission remaining and its app still running in the foreground. Flip 2 subsequently ended its idle call as well. Both callers could redial the saved Thor entry without restarting an app, and fresh three-way messages were verified. The precise transport failure remains unresolved; these observations do not establish that either repaired defect caused the original incident. This candidate is not qualified for release, and the full idle interval and post-idle delivery check have not passed.

No publication, website update or release promotion is implied by these source notes.
