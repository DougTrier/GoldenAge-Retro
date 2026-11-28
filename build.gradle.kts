/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

plugins {
    base
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

val verifySource = tasks.register<Exec>("verifySource") {
    group = "verification"
    description = "Read-only first-party header, upstream notice and source provenance checks."
    workingDir(rootDir)
    commandLine(providers.gradleProperty("quality.python").getOrElse("python"), "scripts/verify_source.py")
}
/*
 * The secret scan runs on every `check`, unlike the built-artifact checks.
 *
 * It needs no build output, it reads only what Git tracks, and the cost of missing what it looks
 * for is permanent: a credential committed today is a credential in the history on the day this
 * repository is published, and rewriting history afterwards is the expensive way to learn that.
 * INV-115 names SBOM, dependency and secret checks together; the other two are release-gated
 * because they need artifacts, and this one has no reason to wait for them.
 */
val verifySecrets = tasks.register<Exec>("verifySecrets") {
    group = "verification"
    description = "Refuses credential material in anything Git tracks."
    workingDir(rootDir)
    commandLine(providers.gradleProperty("quality.python").getOrElse("python"),
        "scripts/check_secrets.py")
}
tasks.named("check") { dependsOn(verifySource, verifySecrets) }
subprojects {
    tasks.matching { it.name == "check" }.configureEach {
        dependsOn(rootProject.tasks.named("verifySource"), rootProject.tasks.named("verifySecrets"))
    }
}

allprojects {
    dependencyLocking { lockAllConfigurations() }
    // Locks provide reproducible resolution. Gradle forbids failOnDynamicVersions with locking.
}
