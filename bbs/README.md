# Goldenage Private BBS

A Trier OS Technology · Copyright © 2026 Doug Trier

**Licence: Mozilla Public License 2.0 (MPL-2.0 only).** The source in this directory is MPL-2.0, unlike the Apache
2.0 licence used by the rest of Goldenage Retro, and is never dual-licensed. See [LICENSES/MPL-2.0.txt](../LICENSES/MPL-2.0.txt).

The Private BBS lets you run a small bulletin board on your handheld for friends you approve: chat, message boards,
file areas and voice mail, encrypted end to end, with no server of its own.

For the handheld workflow, see [sending and receiving BBS files](../docs/BBS.md). Transport and resume details belong in that guide and the offline Manual; the transfer screen shows progress and a concise result.

## The two modules

- **`:bbs`** (plain Kotlin): the BBS number and its signed announcements, the call protocol, the SYSOP's approval
  desk and trust store, the caller and the host (friends, chat, boards, file areas and transfers) and voice mail.
- **`:bbs:android`**: the foreground services that keep the BBS and a call running, notifications, voice recording and
  playback, the BBS's storage folder, and its screens.

Both build on the Apache-2.0 peer transport in `core/peer` (handshake, relays, sealed messages, connection set-up).

## How it stays private

- Nobody is admitted by knowing the BBS number: the SYSOP approves each caller.
- Nothing is shared until the SYSOP chooses to share it.
- Traffic is encrypted end to end with Android's own cryptography; relays only help two devices find each other or
  carry encrypted bytes when a direct connection fails.

See [docs/PRIVACY.md](../docs/PRIVACY.md) for which public relays are used.
