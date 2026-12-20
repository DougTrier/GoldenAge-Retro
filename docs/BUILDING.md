# Building Goldenage Retro

**Source version: Version 1.34.1.10 · build 54.** This is the version compiled from the current local development source. The [README](../README.md#install) identifies the separately published download; building newer source does not publish an APK. See the [source notes](releases/build54.md).

## What you need

| Tool | Version |
| --- | --- |
| JDK | 17; set `JAVA_HOME` to the compatible installed JDK. The maintainer's recorded builds use a pinned JBR17, not an unspecified Android Studio bundle. |
| Android SDK | Platform 37 (Android Studio installs it) |
| Android NDK | 30.0.16248370, for the SQLite native build in `core/sqlite` |
| Python | 3.11 or later, on `PATH` as `python` (the build generates its genre strings and the native SQLite build with it, and runs the header and secret checks) |
| Git | Any recent version |

Gradle 9.9.4 comes with the wrapper (`gradlew`), and every dependency is pinned and checksum-verified
(`gradle/libs.versions.toml`, `gradle/verification-metadata.xml`). Android Gradle Plugin 9.4.0, Kotlin 2.4.10.

## Local settings

Create `local.properties` in the project root (it is Git-ignored, so it never leaves your machine):

```
sdk.dir=<absolute path to your Android SDK>
```

Optional keys:

- `screenscraper.devId` and `screenscraper.devPassword`: ScreenScraper developer credentials, which are not part of
  the source. Without them the app builds normally and its ScreenScraper page says the source is not in this build.
- The `goldenage.screenScraperPropertiesFile` Gradle property lets an isolated build read the owner-provisioned ScreenScraper developer keys from an existing file specified by absolute path. The file stays outside Git.
- `goldenage.updateFeed`: the GitHub "latest release" API address for the repository your build should check for
  updates. The project's `gradle.properties` sets it to the project's own releases, and a Gradle property wins over
  `local.properties`; to point a build elsewhere, or leave the update feature out (an empty value), pass
  `-Pgoldenage.updateFeed=...` on the command line.

For setup diagnostics run `python -B scripts/check_secret_absent.py --configuration`. It reports only whether the
SDK setting and ScreenScraper developer pair are present. Do not print `local.properties` in logs, tool sessions,
or evidence. The player's ScreenScraper account belongs in the app's ScreenScraper settings.

On the command line, `-Pquality.python=PATH` names the Python the build runs when it is not `python` on `PATH`.

## Build

The commands below name the Gradle tasks; they are not final acceptance evidence. The maintainer builds and tests
in a dedicated data location kept apart from the operating-system drive; the maintainer's separate engineering record
defines retention and build admission and is not part of the public source. Contributors are responsible for relevant checks they can
run and honest limitations; maintainers provide comprehensive qualification under [CONTRIBUTING.md](../CONTRIBUTING.md).

```
./gradlew assembleDebug          # a debuggable app, package com.goldenageretro.launcher.debug
./gradlew assembleRelease        # an unsigned release APK in app/build/outputs/apk/release/
./gradlew test                   # every module's JVM tests
./gradlew lintDebug              # Android Lint; warnings fail the build
./gradlew connectedDebugAndroidTest   # Android tests; only on deliberately authorized test targets
```

### Clean release build procedure and toolchain cache isolation

Local development enables Gradle's local build cache in `gradle.properties` (`org.gradle.caching=true`). Official release artifacts must NOT reuse pre-existing or shared build caches: build from a clean, private checkout on a trusted workstation with Gradle caching explicitly disabled:

```
./gradlew :bbs:test :bbs:android:testDebugUnitTest :core:persistence:testDebugUnitTest :app:testDebugUnitTest :app:lintRelease :app:verifyReleaseSurface :app:assembleRelease --no-build-cache
```

Note on Kotlin `2.4.10` (`CVE-2026-53914`, fixed in Kotlin `2.4.20+`): this build-toolchain advisory affects Kotlin compiler Gradle build-cache handling on the build host (including local caches on multi-user/shared workstations; the compiled Android APK does not ship the Kotlin compiler). Running release builds on a private, clean checkout with `--no-build-cache` mitigates cached-entry reuse as an operational control; residual host-trust risk remains until Kotlin is upgraded to `2.4.20+` with full dependency-verification refresh.

On Windows use `gradlew.bat`. The debug package differs from the release package; it can still replace an existing
copy with that same debug suffix. Maintainers use admitted disposable profiles and scoped device procedures, never
assume an attached device is authorized, and preserve existing app data and signing identity.

Dependency upgrades go through review and qualification. `app/lint.xml` excludes only the reviewed Compose BOM (`2026.09.00`) and `androidx.activity:activity-compose` (`1.13.0`) update-availability messages; other dependency findings and lint errors remain enforced. An update notice alone does not change the qualified libraries or require a new signed APK.

## Sign your own release

The release build is unsigned. Sign it with your own key:

```
zipalign -P 16 -f 4 app-release-unsigned.apk app-release-aligned.apk
zipalign -c -P 16 4 app-release-aligned.apk
apksigner sign --ks your-key.jks --out goldenage-retro.apk app-release-aligned.apk
apksigner verify --print-certs goldenage-retro.apk
```

An app signed with your key cannot update a copy signed with another key; that is Android's rule and the app's
update check enforces it too.

## Reproducibility

A reproducible-build comparison must bind the actual inputs, variant and tools. Match at least:

- **The commit.**
- **The variant.** `assembleDebug` and `assembleRelease` build different apps.
- **The debug suffix**, for a debug build: `.debug` unless `-Pgoldenage.debugSuffix=.proof` is given (`.proof` is the
  separate copy the device tests install). Generated resource values (`resValue`) in `app/build.gradle.kts`
  distinguish every development copy: `DEV - GoldenAge Retro`, `AUDIT - GoldenAge Retro`,
  `THEME TEST - GoldenAge Retro`, and `PROFILE TEST - GoldenAge Retro`. The purpose comes first so it remains
  visible when a launcher shortens the name. Instrumentation APKs identify the runner before the brand,
  for example `AUDIT RUNNER - GoldenAge Retro`.
- **The update feed.** `goldenage.updateFeed` is compiled into the app: the project's own releases from
  `gradle.properties` unless a command-line `-P` value replaces it; an empty value leaves the update feature out.
- **The optional keys** under [Local settings](#local-settings): present or absent alike, with the same values.
- **The tools.** Record the actual JDK used; match Android build tools 36.0.0 and NDK 30.0.16248370, which the build files name. Gradle, the
  Android Gradle Plugin, Kotlin and every dependency are pinned by the wrapper and the version catalog.

- **Signing inputs**, when comparing signed artifacts. Keep signing material outside Git; never include it in a report.

`META-INF/version-control-info.textproto` records version-control provenance and must be interpreted at its exact
commit scope. Matching the listed conditions is not itself proof that every APK entry is identical. Release
qualification still requires a measured comparison of the frozen candidate and explicit disposition of every
difference. Native provenance uses the tracked `core/sqlite/source-pins.json`,
`config/native-source-components.json` and generated SBOM inputs. The first-party `:core:vinyl` library has no
upstream: `config/native-first-party-components.json` binds it to its own source files under
`core/vinyl/src/main/cpp`, `scripts/vinyl_native_build.py`, the pinned compiler and its release AAR. A successful
offline source build is not a blanket binary-reproducibility certificate.

The native module uses the [SQLite 3.55.0 amalgamation](https://www.sqlite.org/2026/sqlite-amalgamation-3550000.zip)
released on December 7, 2026. The [publisher's download page](https://www.sqlite.org/download.html) listed the
archive SHA3-256 as `d1ae05ff834bde94ce8d795034d3727ea12fae09711b96703539ba580b824214`. The repository keeps
`sqlite3.c`, `sqlite3.h` and `sqlite3ext.h` byte-for-byte, including LF line endings on Windows.
The [SQLite release history](https://www.sqlite.org/changes.html#version_3_55_0) provides a second check
for the `sqlite3.c` SHA3-256 and the source ID. The build checks the C source digest and all three file
pins. Run `SQLiteRuntimeIdentityTest` and `NativeDriverTest` on Android to verify the engine actually loaded.

The pinned Android Gradle Plugin produced `NO_VALID_GIT_FOUND` instead of a revision when the build 25 candidate
was assembled in a linked Git worktree. Building the same frozen commit in a normal Git checkout with its own
`.git` directory produced the correct revision. For release qualification, inspect this entry in the actual APK
and require its revision to match the recorded source commit. If provenance is missing or reports an error,
build from a normal checkout and repeat the affected artifact checks; do not edit the packaged metadata by hand.
Debug APKs can omit this entry and are not evidence of a release APK's provenance. In the measured candidate
comparison, this metadata was the only differing release entry; that result applies to those two artifacts,
not every worktree or future build.

## Checks before you send a change

```
python scripts/verify_source.py --include-untracked   # every source file carries its licence header
python scripts/check_secrets.py                      # no keys, passwords or private files
python scripts/check_build_docs.py                   # source and published-download version claims agree
python scripts/check_personal_info.py --tree --drive-paths   # no personal information (paths, addresses, device IDs)
```

See [CONTRIBUTING.md](../CONTRIBUTING.md) for the rest.

The bounded debug suffix `.themeproof` isolates the live theme editor qualification app from both the daily `.debug`
app and an existing `.proof` app. Select it with `-Pgoldenage.debugSuffix=.themeproof`.
`.odinprofile` is also accepted for the separate profile-test package (`com.goldenageretro.launcher.odinprofile`).
These choices affect only development identities and labels. The release identity, label and signing stay unchanged;
the test-runner label placeholder is used only by the instrumentation manifest. Other arbitrary suffixes remain refused.

For maintainer acceptance in a new owned checkout, use the admitted build environment and
`:app:verifyReleaseSurface` (which assembles the release and checks its manifest/package/SBOM) before the complete host gate. The packaged-native comparison requires both the release APK and `app/build/sbom/release-native-libraries.tsv`; a skipped prerequisite blocks acceptance. Keep all generated packages and provenance outside Git.

## Named-document adapter qualification

The build 25 candidate's named-file bridge has an additional cross-UID check. This is a maintainer test, not a user
setup step. Use the isolated `.proof` app and its test runner plus `tools:untrusted-probe` and its test runner in the
same disposable Android user. The probe declares no Android permissions. Its package query is debug-only and does
not enter the release manifest. No original games, BIOS files or emulator settings are needed for these fixtures.

`NamedGameDocumentsTest` checks source bytes, read-only opens, malformed aliases and exact grant policy. A real
ordinary-caller read is a separate procedure; a grant-predicate check alone does not prove it:

1. Run `NamedGameDocumentsTest#aGrantIsExactAndRevocable` with instrumentation argument
   `named_fixture_phase=plan`. It creates two generated files and the app-private `cache/named-document-fixture.json`.
   Read that file from the debug proof app's own UID. Its fields are `uri`, `sibling`, `original`, `expectedHex`,
   `ownerUid` and `callerUid`; the two UIDs must differ and belong to the same Android user.
2. Start the separate probe runner's `UntrustedCallerTest#namedDocumentAccessMatchesOnlyAnExplicitGrant` with
   `probe_target=com.goldenageretro.launcher.proof`, `named_read_uri=uri`, `named_sibling_uri=sibling`,
   `named_original_uri=original` and `named_expected_hex=expectedHex`, using the values from that fixture. The caller
   waits up to 30 seconds for its exact read grant. Starting instrumentation force-stops its own recipient process,
   so the grant must follow this start.
3. While that caller waits, run the proof fixture method with `named_fixture_phase=grant`. The fixture verifies
   read access for exactly one URI and denies write, sibling and original-provider access. Its three-second hold is
   a test window, not a product initialization delay. Require the caller's `OK (1 test)` and
   `NAMED_SINGLE_FILE_READ_CONFIRMED`; it must actually read the expected bytes and reject the other operations.
4. Run the proof fixture method with `named_fixture_phase=revoke`. It revokes the read grant, checks the original
   generated bytes and removes only its own unchanged fixture files and state.
5. Run the probe method with `probe_target` as above and `named_revoked_uri=uri`. Require `OK (1 test)` and
   `NAMED_READ_REVOKED`. Also run `UntrustedCallerTest#theInternalProvidersRefuseQueryOpenAndCall`; the new bridge
   must deny an ungranted caller just like the other reviewed internal providers.

Instrumentation arguments use Android's `-e name value` form. Run both packages with the same explicit `--user`
value, and record the exact APK digests and all phase outputs privately. Always run the revoke phase after a failed
caller phase. Never report an absent fixture, missing marker, timeout, skipped phase or different APK as a pass.
These IPC checks do not establish a real emulator's cold/warm launch, gameplay, controller return or final signed
release qualification; those still require the affected hardware checks.
