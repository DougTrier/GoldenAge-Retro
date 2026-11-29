# Security policy

Goldenage Retro is a free Android launcher that I maintain on my own. This page says which versions get fixes and how
to report a security problem to me privately.

## Supported versions

| Version | Fixes |
| --- | --- |
| The latest release | Yes |
| Any earlier release | No: update to the latest release |

Release tags use four version numbers followed by the Android build number, for example `v1.33.0.0+12`.
The app runs on Android 11 (API 30) and later. Support for each new Android release is reviewed when it comes out.

## Reporting a vulnerability

Use GitHub’s [private vulnerability report form](https://github.com/DougTrier/GoldenAge-Retro/security/advisories/new).
You can also email the maintainer at **goldenageretro99 at gmail dot com**.

Helpful details include the version and build from **Settings › About** in GoldenAge Retro, the device and its Android version, what an attacker can do, and
the steps that show it. Please do not send your ROMs, saves, keys, passwords or your library database; a description
or a small synthetic example is enough.

What to expect:

- An acknowledgement within 7 days.
- A critical problem is fixed in the next patch release. Other findings are fixed as I can, and I will tell you the plan
  in my reply.
- When a fix ships, its release notes describe the affected and fixed versions, without your private details.

There is no bug bounty, and no service is monitored around the clock.

## Scope

In scope: the Goldenage Retro app and the files in this repository. Out of scope: emulators and other apps
Goldenage starts, Android itself, and third-party services you choose to connect with your own keys (report those to
their makers).

Published updates must retain the supported signing identity. Android and Goldenage's update checks refuse an
incompatible signer. Releases are signed with the production certificate (APK Signature Scheme v3, certificate SHA-256
`c4905224c0b72a50115e230cec2761b593f6f0bc06c1358535fda2918d3a3570`). Recovery qualification is not claimed.

The release APK carries Goldenage's ScreenScraper developer identity, which ScreenScraper asks every client app to
send. It identifies the app, not a person, and is not a user secret: anyone holding the APK can recover it, and it
can be rotated by the maintainer. Your own ScreenScraper account is entered in the app and kept in Android's
Keystore-protected storage on your device. Builds from source without the identity simply leave ScreenScraper off.
