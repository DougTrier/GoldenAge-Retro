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
    namespace = "com.goldenageretro.persistence"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "com.goldenageretro.persistence.PersistenceTestRunner"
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
// ScanSourceReadOnlyBoundaryTest reads the app's and this module's shipping source as text (INV-01). A change to the app's
// source alone changes no compiled input of these tests, so the guard could stay up to date over a new writer; the
// sources are declared so it always runs again (found October 14 with a test reading an asset).
tasks.withType<Test>().configureEach {
    inputs.files(fileTree(rootProject.file("app/src/main/java")), fileTree("src/main/java"))
        .withPropertyName("shippingSource").withPathSensitivity(PathSensitivity.RELATIVE)
    // The owner's own disc files a few tests read are named only outside Git (PrivateDiscs; Doug, 2026-11-26: "Hide the
    // paths"); where the file is missing those tests are skipped.
    val privateDiscs = rootProject.file("test-fixtures-private/private-discs.properties")
    inputs.files(privateDiscs).withPropertyName("privateDiscs").optional()
    systemProperty("goldenage.privateDiscs", privateDiscs.absolutePath)
}
dependencies {
    implementation(libs.room.runtime)
    implementation(project(":core:sqlite"))
    ksp(libs.room.compiler)
    testImplementation(libs.junit)
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.junit)
}

kotlin { compilerOptions { allWarningsAsErrors.set(true) } }
