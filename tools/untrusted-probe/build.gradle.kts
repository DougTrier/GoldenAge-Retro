/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * An untrusted caller, for SEC-05.
 *
 * SEC-05 asks what an untrusted app can reach. Every attempt made from `adb shell` answers a
 * different question: shell is privileged and holds DUMP, which is the very permission guarding
 * the one injected receiver, so a shell broadcast proves nothing about an ordinary app.
 *
 * This module is a separate application with an unrelated applicationId and no declared
 * permissions at all. Its instrumented tests run in its own process under its own UID, so the
 * intents they send are sent as this app -- which is the caller SEC-05 names.
 *
 * It is never a dependency of :app and ships in nothing. It exists to be installed beside the
 * launcher on a test device and denied.
 */
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.untrusted.probe"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.untrusted.probe"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "probe"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        abortOnError = true
        warningsAsErrors = true
        // This module pins a transitive version to whatever dependency verification already
        // trusts, so "a newer version is available" is the intended state rather than a finding.
        // Disabled only here: the shipping app keeps the check, which is why the pin lives in
        // this file instead of the shared version catalog where :app's lint would read it.
        disable += "GradleDependency"
    }
    testOptions { animationsDisabled = true }
}

dependencies {
    // The Compose BOM is how :app lifts its transitive androidx versions, and mirroring that
    // mechanism keeps this module on artifacts the project has already verified. Pinning a
    // version here instead would add a catalog entry that ages into a lint error, and bumping it
    // to silence that would resolve a jar dependency verification has no checksum for -- which
    // is how a supply-chain control quietly becomes decoration.
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.junit)
    constraints {
        // Without the Compose BOM's transitive graph that lifts it in :app, this module resolves
        // an older annotation artifact whose jar the project has never verified. Aligning to the
        // version already in verification-metadata.xml keeps supply-chain trust unchanged.
        // Bumping it to silence a lint upgrade notice would resolve a jar with no checksum,
        // which is how a supply-chain control quietly becomes decoration.
        androidTestImplementation("androidx.annotation:annotation-jvm:1.9.1")
    }
}

kotlin { compilerOptions { allWarningsAsErrors.set(true) } }
