# GoldenAge Retro 1.33.0.0 · build 17

These notes describe the current source. The published download is still [build 14](v1.33.0.0.md); a source push does not replace its signed APK or checksum.

## Changes since build 14

- File sending and downloading show a progress bar and a short confirmation after the receiving device verifies and saves the file. Failures use concise messages. Connection limits, resume instructions and storage details are in the [BBS guide](../BBS.md) and the offline Manual.
- A previous file's success notice stays hidden while another transfer is being selected, prepared or sent. A new notice requires a new saved-file acknowledgement, including repeated filenames and bounded history.
- Public BBS file sends yield in small batches so the live call can continue servicing its control traffic and consent checks. The consent deadline, permission checks, verification and safe file publication remain in force.
- Android storage paths follow the active user profile, including emulator handoffs and duplicate-cleanup destinations.
- Development apps and test runners have purpose-first labels such as DEV, AUDIT and THEME TEST, keeping them distinguishable from the everyday release app.

About reads the version name and build number from generated build fields. It is not a separately maintained version label.

## Validation scope

The preceding signed build 16 completed two fresh 52,428,958-byte BBS uploads from Retroid Pocket Flip 2 to AYN Thor without reconnecting. A chat message was sent during the repeat and observed on the other handheld. Those observations belong to build 16; they are not a signed-build-17 qualification.

Build 17 adds the transfer presentation and documentation changes. Its signing and physical-device qualification must be completed before release. Host regression results and a source build do not replace that requirement. Earlier build 14 and build 12 device checks remain attributed to their actual builds in the published release notes.

The documentation check validates the declared source version, About wiring, published download references and checksum agreement. It does not certify every statement in the manual or prove that a release was deployed.
