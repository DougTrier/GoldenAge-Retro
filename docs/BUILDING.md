# Building Goldenage Retro

## What you need

| Tool | Version |
| --- | --- |
| JDK | 17; set `JAVA_HOME` to the compatible installed JDK. The maintainer's recorded builds use a pinned JBR17, not an unspecified Android Studio bundle. |
| Android SDK | Platform 37 (Android Studio installs it) |
| Android NDK | 30.0.16248370, for the SQLite native build in `core/sqlite` |
| Python | 3.11 or later, on `PATH` as `python` (the build generates its genre strings and the native SQLite build with it, and runs the header and secret checks) |
| Git | Any recent version |

Gradle 9.6.0 comes with the wrapper (`gradlew`), and every dependency is pinned and checksum-verified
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

On Windows use `gradlew.bat`. The debug package differs from the release package; it can still replace an existing
copy with that same debug suffix. Maintainers use admitted disposable profiles and scoped device procedures, never
assume an attached device is authorized, and preserve existing app data and signing identity.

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
  separate copy the device tests install). The `.debug` build is labelled "Goldenage Retro DEV" through a generated
  resource value (`resValue`) in `app/build.gradle.kts`, so it is never mistaken for the release app.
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
`config/native-source-components.json` and generated SBOM inputs. A successful offline source build is not a
blanket binary-reproducibility certificate.

## Checks before you send a change

```
python scripts/verify_source.py --include-untracked   # every source file carries its licence header
python scripts/check_secrets.py                      # no keys, passwords or private files
python scripts/check_personal_info.py --tree --drive-paths   # no personal information (paths, addresses, device IDs)
```

See [CONTRIBUTING.md](../CONTRIBUTING.md) for the rest.

The additional bounded debug suffix .themeproof isolates the live theme editor qualification app from both the daily .debug app and an existing .proof app. Select it with -Pgoldenage.debugSuffix=.themeproof. Its launcher label is GoldenAge Retro Theme Test. This changes only the isolated debug package and launcher label; release identity, normal branding and signing are unchanged. Its static debug-only resource overlay keeps the release manifest free of custom placeholders. `.odinprofile` is also accepted: it installs a separate debug package (`com.goldenageretro.launcher.odinprofile`) with the normal app label and resources, and nothing else in the repository selects it. Other arbitrary suffixes remain refused.

For maintainer acceptance in a new owned checkout, use the admitted build environment and
`:app:verifyReleaseSurface` (which assembles the release and checks its manifest/package/SBOM) before the complete host gate. The packaged-native comparison requires both the release APK and `app/build/sbom/release-native-libraries.tsv`; a skipped prerequisite blocks acceptance. Keep all generated packages and provenance outside Git.
