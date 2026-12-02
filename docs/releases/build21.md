# GoldenAge Retro 1.33.0.0 · build 21

Historical local candidate; this build was not published separately. The [current release](v1.33.0.0.md) identifies today’s download. References below to build 17 describe the published version at the time of this candidate’s review.
Local BBS layout development. The [published release](v1.33.0.0.md) remains build 17. Build 20 passed its scoped local idle and reconnect qualification; that result does not qualify altered build 21 source.

## Changes

- Expand the BBS content area beneath the existing application header, preserving Android safe insets.
- Use a side rail on sufficiently large windows and a Menu control on compact windows. Controls use the theme’s regular interface font; BBS content retains its terminal font and white or green terminal colors.
- Separate shared-area creation, file browsing and receiving-folder selection. Keep file-picker ownership bound to the area originally selected.
- Group BBS management into name and welcome, files and storage, look/sound/startup, and connection settings. Keep the existing asynchronous save and explicit relay-permission behavior.
- Expand a trusted device’s controls on demand. Keep all existing approval, expiry and transfer permissions.
- Show the existing neon question-mark gem without the visible unknown-genre caption on the slot machine. Screen readers can still identify an unknown genre.

- Add a small red Update available control below Settings. Metadata checks run on launch and hourly while GoldenAge is active; returning after an overdue hour checks then, regardless of whether an emulator process remains alive. Dismiss hides that build, Don’t notify again disables automatic checks, and Settings → Updates can re-enable them. Download and installation remain explicit choices.
- Add a controlled four-client 50 MiB download regression with independent receiver hashes and chat delivery. This host fixture does not qualify handheld Wi-Fi or relay performance, and changes no transfer speed limits.

## Qualification

Local automated checks passed: 1,188 application tests (11 environmental skips), 72 BBS Android host tests and 627 BBS backend tests, plus app/BBS lint, debug and unsigned release builds, and the release-surface checks. On an isolated Android emulator, all 18 selected native UI checks passed at a compact window size; five layout checks also passed at a wider size. These include green terminal text, file navigation, pending-name persistence, incoming-call controller focus and update-notice foreground behavior. Injected controller events do not qualify physical handheld buttons.

Signed build 21 was installed in place and its About label verified on six handhelds. Thor served the same 50 MiB ZIP to five callers simultaneously; all five reported verified completion, and fresh messages reached all six devices afterward. Three saved files were independently hashed; two protected internal files were checked by the app's completion pipeline. Mixed connection routes were used, so this does not establish maximum LAN throughput.

Real-device preparation found a clipped saved-contact action in the compact Connect view and a native folder choice unsuitable for relay receiving. Build 21 was not promoted. [Build 22](build22.md) addresses those findings and requires its own qualification. No public download or website was changed for build 21.
