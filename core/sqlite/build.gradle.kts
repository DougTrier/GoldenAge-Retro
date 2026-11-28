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

/** Public source pins and generated Android-only wrappers; raw upstream ownership is retained. */
abstract class PrepareSqliteSources : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputsFiles: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val buildScript: RegularFileProperty
    @get:Internal abstract val outputDirectory: DirectoryProperty
    @get:OutputDirectory abstract val kotlinDirectory: DirectoryProperty
    @get:OutputDirectory abstract val nativeDirectory: DirectoryProperty
    /** The Python the build runs: `-Pquality.python`, else `python` on PATH, as every other build task (INV-890). */
    @get:Input abstract val python: Property<String>
    @get:Inject abstract val execution: ExecOperations

    @TaskAction fun generate() {
        execution.exec {
            commandLine(python.get(), "-B", "-X", "utf8", buildScript.get().asFile,
                "prepare", "--output", outputDirectory.get().asFile)
        }.assertNormalExitValue()
    }
}

/** Direct pinned NDK compilation publishes only the stripped distributable copies. */
abstract class BuildSqliteNative : DefaultTask() {
    @get:Input abstract val mode: Property<String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputsFiles: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val buildScript: RegularFileProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val ndkDirectory: DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    /** The Python the build runs, as [PrepareSqliteSources.python] (INV-890). */
    @get:Input abstract val python: Property<String>
    @get:Inject abstract val execution: ExecOperations

    @TaskAction fun compile() {
        execution.exec {
            commandLine(python.get(), "-B", "-X", "utf8", buildScript.get().asFile,
                mode.get(), "--output", outputDirectory.get().asFile, "--ndk", ndkDirectory.get().asFile)
        }.assertNormalExitValue()
    }
}

android {
    namespace = "com.goldenageretro.sqlite"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    ndkVersion = "30.0.16248370"
    defaultConfig {
        minSdk = 30
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("upstream/androidx/rules.keep")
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
    api(libs.sqlite.api)
    constraints {
        // Preserve the stock driver's published SQLite-family alignment and existing verified Room graph.
        api(libs.sqlite.framework) { because("SQLite interfaces and Room framework remain on reviewed 2.7.1") }
    }
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.junit)
}
kotlin { compilerOptions { allWarningsAsErrors.set(true) } }

// The SQLite tasks run the Python the rest of the build runs: -Pquality.python, else python on PATH (INV-890).
val pythonCommand = providers.gradleProperty("quality.python").orElse("python")
tasks.withType<PrepareSqliteSources>().configureEach { python.set(pythonCommand) }
tasks.withType<BuildSqliteNative>().configureEach { python.set(pythonCommand) }

val prepareSources = tasks.register<PrepareSqliteSources>("prepareSqliteSources") {
    inputsFiles.from(fileTree("upstream"), file("source-pins.json"))
    buildScript.set(rootProject.layout.projectDirectory.file("scripts/sqlite_native_build.py"))
    outputDirectory.set(layout.buildDirectory.dir("generated/sqlite-sources"))
    kotlinDirectory.set(outputDirectory.dir("kotlin"))
    nativeDirectory.set(outputDirectory.dir("jni"))
}
val buildNative = tasks.register<BuildSqliteNative>("buildSqliteNative") {
    mode.set("build")
    dependsOn(prepareSources)
    inputsFiles.from(fileTree("upstream"), file("source-pins.json"),
        prepareSources.flatMap { it.kotlinDirectory }, prepareSources.flatMap { it.nativeDirectory })
    buildScript.set(rootProject.layout.projectDirectory.file("scripts/sqlite_native_build.py"))
    ndkDirectory.set(androidComponents.sdkComponents.ndkDirectory)
    outputDirectory.set(layout.buildDirectory.dir("generated/sqlite-jni"))
}
val buildTestObserver = tasks.register<BuildSqliteNative>("buildSqliteTestObserver") {
    mode.set("test-observer")
    dependsOn(buildNative)
    inputsFiles.from(fileTree("upstream"), file("source-pins.json"), file("src/androidTest/cpp/allocation_observer.cpp"),
        prepareSources.flatMap { it.kotlinDirectory }, prepareSources.flatMap { it.nativeDirectory },
        buildNative.flatMap { it.outputDirectory })
    buildScript.set(rootProject.layout.projectDirectory.file("scripts/sqlite_native_build.py"))
    ndkDirectory.set(androidComponents.sdkComponents.ndkDirectory)
    outputDirectory.set(layout.buildDirectory.dir("generated/sqlite-test-jni"))
}
val sourceArchive = configurations.create("sqliteSourceArchive") {
    isCanBeConsumed = true
    isCanBeResolved = false
    description = "Explicit source-derived release AAR for native provenance; never a remote publication."
}
androidComponents.onVariants { variant ->
    if (variant.name == "release") {
        sourceArchive.outgoing.artifact(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.AAR))
    }
    variant.sources.kotlin?.addGeneratedSourceDirectory(prepareSources) { it.kotlinDirectory }
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildNative) { it.outputDirectory }
    variant.deviceTests.values.forEach { test ->
        test.sources.jniLibs?.addGeneratedSourceDirectory(buildTestObserver) { it.outputDirectory }
    }
}
