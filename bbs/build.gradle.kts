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

// Goldenage Private BBS policy and behaviour (MPL-2.0; docs/critical/LICENSING.md): numbering, announcements, the first call, the
// SYSOP's desk and trust store. It builds on the Apache-2.0 peer core and adds no library (INV-225).
plugins { alias(libs.plugins.kotlin.jvm) }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":core:peer"))
    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":core:peer")))
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
        // Runs on Android 11 (API 30) as well: compile against its Java library (INV-248).
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
        freeCompilerArgs.add("-Xjdk-release=1.8")
    }
}
java { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
