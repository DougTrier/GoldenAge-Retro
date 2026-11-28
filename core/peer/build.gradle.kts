/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

// The shared peer connection core (IMP-16; BBS-DEPENDENCY-REVIEW.md): Kotlin plus the Java crypto APIs Android also
// provides, and nothing else (INV-225).
// Test fixtures: a software identity and a small real relay, shared with the BBS module's tests and the device tests.
plugins { alias(libs.plugins.kotlin.jvm); `java-test-fixtures` }
kotlin { jvmToolchain(17) }
dependencies { testImplementation(libs.junit) }

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
        // This code runs on Android 11 (API 30), whose Java library is roughly Java 8's: compile against exactly that API so
        // a newer call fails here, not on a device (BigInteger.TWO crashed on the Odin and the emulator, 2026-09-28).
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
        freeCompilerArgs.add("-Xjdk-release=1.8")
    }
}
java { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
