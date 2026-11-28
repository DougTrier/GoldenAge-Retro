/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

// The Private BBS on Android (MPL-2.0; docs/critical/LICENSING.md, BBS-SERVICE.md): the foreground service that runs the engine
// while the SYSOP has the BBS on, its notification, its durable storage folder and its screens (baseline 100).
// UI uses the launcher's existing pinned Compose stack; the connection stack adds no library (INV-225).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.goldenageretro.bbs.android"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        abortOnError = true
        warningsAsErrors = true
        lintConfig = rootProject.file("app/lint.xml")
    }
}
dependencies {
    api(project(":bbs"))
    implementation(project(":core:peer"))
    api(project(":core:theme"))
    implementation(project(":core:persistence"))
    implementation(platform(libs.compose.bom))
    api(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    testImplementation(libs.junit)
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.junit)
    // Reuse the peer module's existing compiled fixtures; no duplicate source or production edge.
    androidTestImplementation(testFixtures(project(":core:peer")))
}
kotlin { compilerOptions { allWarningsAsErrors.set(true) } }
