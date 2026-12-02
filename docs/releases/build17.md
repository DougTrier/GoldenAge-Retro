# GoldenAge Retro 1.33.0.0 · build 17

The archived [build 17 release](https://github.com/DougTrier/GoldenAge-Retro/releases/tag/v1.33.0.0%2B17) identifies its signed APK and checksum. See the [current release](v1.33.0.0.md) for the latest download. [Build 14 notes](build14.md) remain available for the preceding release.

## Changes since build 14

- File sending and downloading show a progress bar and a short confirmation after the receiving device verifies and saves the file. Failures use concise messages. Connection limits, resume instructions and storage details are in the [BBS guide](../BBS.md) and the offline Manual.
- A previous file's success notice stays hidden while another transfer is being selected, prepared or sent. A new notice requires a new saved-file acknowledgement, including repeated filenames and bounded history.
- Public BBS file sends yield in small batches so the live call can continue servicing its control traffic and consent checks. The consent deadline, permission checks, verification and safe file publication remain in force.
- Android storage paths follow the active user profile, including emulator handoffs and duplicate-cleanup destinations.
- Development apps and test runners have purpose-first labels such as DEV, AUDIT and THEME TEST, keeping them distinguishable from the everyday release app.

About reads the version name and build number from generated build fields. It is not a separately maintained version label.

## Validation scope

The production-signed build 17 APK was installed over build 16 on AYN Thor and Retroid Pocket Flip 2. Installed APK hashes matched the signed artifact, the original installation timestamps remained unchanged, About showed build 17, and both existing Library counts were preserved.

A 52,428,958-byte upload from Flip 2 to Thor completed without reconnecting. A separately offered file of the same size downloaded from Thor to Flip 2. Both showed progress and verified-save confirmations. A controlled test revoked only the test area's upload permission while the file picker was open; the caller showed one concise refusal and stayed connected. The upload permission was restored afterward. The incoming-call prompt was observed over Thor's Library. These observations do not certify a three-ring pickup time or independently read the private receiving inbox.

Host validation collected 3,579 test methods: 3,547 passed, 32 platform or fixture assumptions were skipped, and none failed or errored. Debug and release lint, assembly, release-surface checks, source headers, secrets, privacy and build-documentation checks passed. Packaged Android instrumentation was built; it was not installed or run on the production handhelds. Hardware checks above used the signed production app directly.

Earlier build 14 DS/3DS touch and controller checks and build 12 nine-device installation checks remain attributed to those builds. Emulator gameplay performance belongs to the emulator.

The documentation check validates the declared source version, About wiring, published download references and checksum agreement. It does not certify every statement in the manual or prove that a release was deployed.
