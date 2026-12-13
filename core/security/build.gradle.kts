/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.goldenageretro.security"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "com.goldenageretro.security.SecurityTestRunner"
    }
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
    implementation(project(":core:persistence"))
    implementation(libs.room.runtime)
    implementation(project(":core:sqlite"))
    ksp(libs.room.compiler)
    testImplementation(libs.junit)
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.junit)
    constraints {
        // Align the test runner's older transitive annotation with the already verified
        // app/persistence version. No production dependency or new artifact is introduced.
        androidTestImplementation("androidx.annotation:annotation:1.9.1")
    }
}
androidComponents.onVariants { variant ->
    variant.deviceTests.values.forEach { test -> test.sources.assets?.addStaticSourceDirectory("schemas") }
}
ksp { arg("room.schemaLocation", file("schemas").path) }

// Lint can read generated Room sources from the other variant while KSP rewrites them.
// Order tasks only when both variants are requested. A debug-only check stays debug-only.
tasks.configureEach {
    if (name.startsWith("lintAnalyzeDebug")) mustRunAfter("kspReleaseKotlin")
    if (name.startsWith("lintVitalAnalyzeRelease")) mustRunAfter("kspDebugKotlin")
}
kotlin { compilerOptions { allWarningsAsErrors.set(true) } }
