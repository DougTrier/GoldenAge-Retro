/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "GoldenageRetro"
include(":app", ":core:theme", ":core:hardware", ":core:persistence", ":core:security", ":core:peer", ":bbs")
// One source-derived pinned SQLite provider, qualified separately on the resulting app artifacts.
include(":core:sqlite")
// GoldenAge Vinyl Engine (The Hop): first-party native audio on the platform's AAudio, built like :core:sqlite.
include(":core:vinyl")
// The Private BBS on Android: its foreground service and storage (MPL-2.0, like :bbs; BBS-SERVICE.md).
include(":bbs:android")

// An untrusted caller for SEC-05: a separate app, unrelated applicationId, no permissions.
// Never a dependency of :app, and it ships in nothing. It exists to be denied.
include(":tools:untrusted-probe")

// A faulty emulator for IMP-03.07 (INV-177): a separate test-only app the launcher hands games to, one fault per
// entry point. Never a dependency of :app; it has no release build and ships in nothing.
include(":tools:faulty-emulator")
