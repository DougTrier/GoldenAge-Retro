/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins { alias(libs.plugins.android.library) }

/** Direct pinned NDK compilation of the first-party engine; only the stripped copies are published. */
abstract class BuildVinylNative : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val buildScript: RegularFileProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val ndkDirectory: DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    /** The Python the build runs: `-Pquality.python`, else `python` on PATH, as every other build task (INV-890). */
    @get:Input abstract val python: Property<String>
    @get:Inject abstract val execution: ExecOperations

    @TaskAction fun compile() {
        execution.exec {
            commandLine(python.get(), "-B", "-X", "utf8", buildScript.get().asFile,
                "build", "--output", outputDirectory.get().asFile, "--ndk", ndkDirectory.get().asFile)
        }.assertNormalExitValue()
    }
}

android {
    namespace = "com.goldenageretro.vinyl"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    ndkVersion = "30.0.16248370"
    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    testImplementation(libs.junit)
    constraints {
        // Align the test runner's older transitive annotation with the already verified 1.9.1, as :core:security does.
        androidTestImplementation("androidx.annotation:annotation:1.9.1")
    }
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.junit)
}
kotlin { compilerOptions { allWarningsAsErrors.set(true) } }

val buildNative = tasks.register<BuildVinylNative>("buildVinylNative") {
    python.set(providers.gradleProperty("quality.python").orElse("python"))
    sources.from(fileTree("src/main/cpp"))
    buildScript.set(rootProject.layout.projectDirectory.file("scripts/vinyl_native_build.py"))
    ndkDirectory.set(androidComponents.sdkComponents.ndkDirectory)
    outputDirectory.set(layout.buildDirectory.dir("generated/vinyl-jni"))
}
val sourceArchive = configurations.create("vinylSourceArchive") {
    isCanBeConsumed = true
    isCanBeResolved = false
    description = "Explicit first-party release AAR for native provenance; never a remote publication."
}
androidComponents.onVariants { variant ->
    if (variant.name == "release") {
        sourceArchive.outgoing.artifact(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.AAR))
    }
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildNative) { it.outputDirectory }
    // Deterministic waveforms are shared by the host tests and the on-device engine tests.
    variant.hostTests.values.forEach { it.sources.kotlin?.addStaticSourceDirectory("src/sharedTest/kotlin") }
    variant.deviceTests.values.forEach { it.sources.kotlin?.addStaticSourceDirectory("src/sharedTest/kotlin") }
}
