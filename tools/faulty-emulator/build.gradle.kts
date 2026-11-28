/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * A faulty emulator, for IMP-03.07 (INV-177; IMPLEMENTATION-BASELINE-529).
 *
 * INV-177 asks what an emulator's own faults can do to the launcher: one that exits at once, crashes, hangs, is
 * force-stopped or refuses the hand-off. A recorder standing in for startActivity answers only what the launcher would
 * have sent. This module is a real, separate application under its own UID and process, so the launcher's tests hand
 * it a game through the product's real route and Android's real start, and each fault is a real one.
 *
 * Which fault happens is chosen by which of its activities a route names, never by anything the launcher sends, so the
 * request it receives is exactly the one an emulator route builds.
 *
 * It is never a dependency of :app and ships in nothing. It has no release build at all, and its manifest marks it
 * test-only, so Android installs it only when asked to with `-t`. It is installed beside the launcher on a test device
 * for the run and removed afterwards.
 */
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.faulty.emulator"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.faulty.emulator"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "fault529"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        abortOnError = true
        warningsAsErrors = true
    }
}

// Only a debug build exists: there is no release variant of this fixture to package, sign or ship.
androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enable = false }
}

kotlin { compilerOptions { allWarningsAsErrors.set(true) } }
