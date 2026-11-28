# Security policy

Goldenage Retro is a free Android launcher that I maintain on my own. This page says which versions get fixes and how
to report a security problem to me privately.

## Supported versions

| Version | Fixes |
| --- | --- |
| The latest release | Yes |
| Any earlier release | No: update to the latest release |

Releases are numbered major.minor.patch.revision with the Android version code after a plus sign (1.33.0.0+8). The app runs on Android 11 (API 30) and later; support for each
new Android release is reviewed when that release comes out.

## Reporting a vulnerability

Please report security problems **privately** through GitHub's private vulnerability reporting: on this repository's
**Security** tab, choose **Report a vulnerability**. Do not open a public issue for a security problem.

Helpful details: the app version (Android's App info for Goldenage Retro shows it), the device and its Android version, what an attacker can do, and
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
