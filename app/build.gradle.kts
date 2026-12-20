/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Immutable generated defaults and SQL share one reviewed catalog; changed source chooses a fresh directory.
val genreInputs = listOf("config/genre-strings.json", "config/genre-string-reviews.json",
    "scripts/genre_strings.py", "scripts/genre_android.py").map { rootProject.file(it) }
val genreDigest = MessageDigest.getInstance("SHA-256")
genreInputs.forEach { genreDigest.update(MessageDigest.getInstance("SHA-256").digest(it.readBytes())) }
val genreSourceIdentity = genreDigest.digest().joinToString("") { "%02x".format(it) }
val genreOutput = layout.buildDirectory.dir("generated/genreStrings/$genreSourceIdentity")
val generateGenreStrings = tasks.register<Exec>("generateGenreStrings") {
    group = "build"
    description = "Generates reviewed SQL genre labels and complete Android English defaults."
    inputs.files(genreInputs)
    outputs.dir(genreOutput)
    // Verify content even when Gradle considers an existing directory current; damaged bytes cannot be reused.
    outputs.upToDateWhen { false }
    workingDir(rootProject.projectDir)
    commandLine(providers.gradleProperty("quality.python").getOrElse("python"), "-B", "-X", "utf8",
        "scripts/genre_android.py", "--catalog", genreInputs[0], "--reviews", genreInputs[1],
        "--compiler", genreInputs[2], "--output", genreOutput.get().asFile)
}
tasks.configureEach { if (name == "preBuild") dependsOn(generateGenreStrings) }

// Only the two reviewed local catalogue files become assets; no other project documentation is a build input.
val helpResourcesOutput = layout.buildDirectory.dir("generated/help-resources/assets")
val verifyHelpResources = tasks.register<Exec>("verifyHelpResources") {
    workingDir(rootProject.projectDir)
    inputs.files(rootProject.file("docs/help-resources/catalog.json"), rootProject.file("docs/help-resources/categories.json"),
        rootProject.file("scripts/check_help_resources.py"))
    commandLine(providers.gradleProperty("quality.python").getOrElse("python"), "-B", "-X", "utf8",
        "scripts/check_help_resources.py")
}
val archiveTitleFixture = layout.buildDirectory.file("verification/historical-game-titles.tsv")
val verifyHistoricalArchive = tasks.register<Exec>("verifyHistoricalArchive") {
    group = "verification"
    description = "Runs permanent deterministic accuracy checks across Games, Hardware, Print, Music, Movies, and TV."
    workingDir(rootProject.projectDir)
    inputs.files(
        file("src/main/assets/time-machine/historical_archive.db"),
        file("src/main/assets/time-machine/historical_archive_manifest.json"),
        rootProject.file("scripts/verify_historical_archive_accuracy.py"),
    )
    // Keep the full archive checks unconditional even when the test fixture already exists.
    outputs.file(archiveTitleFixture)
    outputs.upToDateWhen { false }
    commandLine(providers.gradleProperty("quality.python").getOrElse("python"), "-B", "-X", "utf8",
        "scripts/verify_historical_archive_accuracy.py", "--title-fixture", archiveTitleFixture.get().asFile)
}
tasks.withType<Test>().configureEach {
    dependsOn(verifyHistoricalArchive)
    val fixtureProvider = archiveTitleFixture
    jvmArgumentProviders.add(object : org.gradle.process.CommandLineArgumentProvider {
        @get:org.gradle.api.tasks.InputFile
        @get:org.gradle.api.tasks.PathSensitive(PathSensitivity.RELATIVE)
        val fixture = fixtureProvider

        override fun asArguments(): Iterable<String> =
            listOf("-Dhistorical.titleFixture=${fixture.get().asFile.absolutePath}")
    })
}
val bundleHelpResources = tasks.register<Sync>("bundleHelpResources") {
    dependsOn(verifyHelpResources)
    from(rootProject.file("docs/help-resources")) { include("catalog.json", "categories.json"); into("help-resources") }
    into(helpResourcesOutput)
    includeEmptyDirs = false
}
tasks.configureEach { if (name == "preBuild") dependsOn(bundleHelpResources) }
// ManualLibraryHelpCurrentTest reads the bundled strings as shipped source (baseline 553). A wording-only edit changes
// no compiled input, so the unit tests declare those files and are never skipped as up to date after one.
tasks.withType<Test>().configureEach {
    inputs.files(fileTree("src/main/res/values") { include("*.xml") }).withPropertyName("bundledStrings")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // EmulatorPackagesTest reads the bundled emulator list as text (baseline 615); without this an edit to it alone
    // left the tests up to date and a forced red never ran (October 14).
    inputs.files("src/main/assets/emulator-packages.txt").withPropertyName("emulatorList")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        "src/main/assets/time-machine/historical_archive.db",
        "src/main/assets/time-machine/historical_archive_manifest.json",
    ).withPropertyName("historicalArchiveAssets")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files("src/main/AndroidManifest.xml").withPropertyName("appManifestSource")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files("../NOTICE", "src/main/assets/platform-buttons/LICENSING.md")
        .withPropertyName("noticeAndSpriteLicensing")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("src/main/assets/licenses") { include("*") })
        .withPropertyName("bundledLicenseAssets")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("../bbs/android/src/main/res/values") { include("*.xml") }).withPropertyName("bbsStrings")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("../bbs/src/main/kotlin") { include("**/*.kt") }).withPropertyName("bbsKotlinSource")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("../bbs/android/src/main/kotlin") { include("**/*.kt") })
        .withPropertyName("bbsAndroidKotlinSource")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

android {
    namespace = "com.goldenageretro.launcher"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.goldenageretro.launcher"
        minSdk = 30
        targetSdk = 37
        versionCode = 54
        versionName = "1.34.1.10"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // ScreenScraper's developer credentials (IMP-09.06, INV-199): read from the git-ignored local.properties, never
        // from source. Absent keys build an app whose ScreenScraper page says it is not in this build.
        val local = Properties().apply {
            rootProject.file("local.properties").takeIf { it.isFile }?.reader(Charsets.UTF_8)?.use { load(it) }
        }
        // Isolated builds can read the owner-provisioned developer inputs in place without copying local.properties.
        val scraperDeveloper = providers.gradleProperty("goldenage.screenScraperPropertiesFile").orNull?.let { path ->
            val input = File(path)
            require(input.isAbsolute && input.isFile) { "The ScreenScraper developer input must be an existing absolute file" }
            Properties().apply { input.reader(Charsets.UTF_8).use { load(it) } }
        } ?: local
        buildConfigField("byte[]", "SS_DEV_ID", masked(scraperDeveloper.getProperty("screenscraper.devId").orEmpty(), "id"))
        buildConfigField("byte[]", "SS_DEV_PASSWORD", masked(scraperDeveloper.getProperty("screenscraper.devPassword").orEmpty(), "password"))
        // Check for updates (IMP-17.04, IMPLEMENTATION-BASELINE-495): the release source, GitHub's latest-release address for
        // the project's repository, from the Gradle property or the git-ignored local.properties key `goldenage.updateFeed`.
        // Absent, the build has no update feature at all. A malformed value fails the build rather than shipping a wrong source.
        val updateFeed = (providers.gradleProperty("goldenage.updateFeed").orNull ?: local.getProperty("goldenage.updateFeed")).orEmpty().trim()
        val feedForm = Regex("https://api\\.github\\.com/repos/[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9._-]{1,100}/releases/latest")
        require(updateFeed.isEmpty() || feedForm.matches(updateFeed)) {
            "goldenage.updateFeed must be https://api.github.com/repos/<owner>/<repository>/releases/latest"
        }
        buildConfigField("String", "UPDATE_FEED", "\"$updateFeed\"")
    }
    // Put the purpose first: launchers may truncate the end of an app's name.
    // Every development identity stays distinguishable from the daily release app.
    val debugLabels = mapOf(
        ".debug" to "DEV - GoldenAge Retro",
        ".proof" to "AUDIT - GoldenAge Retro",
        ".themeproof" to "THEME TEST - GoldenAge Retro",
        ".odinprofile" to "PROFILE TEST - GoldenAge Retro",
    )
    val debugSuffix = providers.gradleProperty("goldenage.debugSuffix").orNull ?: ".debug"
    require(debugSuffix in debugLabels) {
        "goldenage.debugSuffix must be .debug, .proof, .themeproof or .odinprofile"
    }
    val debugPurpose = debugLabels.getValue(debugSuffix).substringBefore(" - ")
    buildTypes {
        debug {
            applicationIdSuffix = debugSuffix
            isPseudoLocalesEnabled = true
            resValue("string", "app_name", debugLabels.getValue(debugSuffix))
            manifestPlaceholders["goldenageTestLabel"] = "$debugPurpose RUNNER - GoldenAge Retro"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true; resValues = true }
    lint { abortOnError = true; warningsAsErrors = true }
    testOptions { animationsDisabled = true }
    // The peer core's and the BBS module's tests also run on the devices, against each phone's own crypto
    // (IMPLEMENTATION-BASELINE-57, -66).
    sourceSets.getByName("androidTest") {
        kotlin.directories.add("../core/peer/src/test/kotlin")
        kotlin.directories.add("../core/peer/src/testFixtures/kotlin")
        kotlin.directories.add("../bbs/src/test/kotlin")
        // The BBS checks that need Android itself (its encoder and Ogg writer; IMPLEMENTATION-BASELINE-71).
        kotlin.directories.add("../bbs/src/androidTest/kotlin")
        kotlin.directories.add("../bbs/android/src/androidTest/kotlin")
        resources.directories.add("../core/peer/src/test/resources")
    }
    sourceSets.getByName("main") {
        assets.directories.add(helpResourcesOutput.get().asFile.path)
        // AGP9 refuses Provider in legacy sourceSets. Paths are static for this source identity;
        // explicit preBuild dependency above owns generation before Android compilation/packaging.
        assets.directories.add(genreOutput.get().dir("published/assets").asFile.path)
        res.directories.add(genreOutput.get().dir("published/res").asFile.path)
        java.directories.add(genreOutput.get().dir("published/java").asFile.path)
    }
}

dependencies {
    testImplementation(libs.junit)
    implementation(project(":core:theme"))
    implementation(project(":core:hardware"))
    implementation(project(":core:persistence"))
    // Same pinned engine already present through persistence; no framework/mixed SQLite copy.
    implementation(project(":core:sqlite"))
    // GoldenAge Vinyl Engine (The Hop): first-party native audio; reached only from the debug harness until Phase 2.
    implementation(project(":core:vinyl"))
    implementation(project(":core:security"))
    implementation(project(":core:peer"))
    implementation(project(":bbs"))
    implementation(project(":bbs:android"))
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.junit)
    androidTestImplementation(libs.espresso.core)
    // Genre editor fixtures share the production SQLite engine; mixed native SQLite copies cannot share lock state.
    androidTestImplementation(project(":core:sqlite"))
    debugImplementation(libs.compose.ui.test.manifest)
}

kotlin { compilerOptions { allWarningsAsErrors.set(true) } }

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.txt"))
}

// Shared peer/BBS tests keep their module-internal access in this instrumentation compilation (baseline 708).
// The actual Android compile classpath uses these producers' JARs, not their class directories.
val appKotlinCompilations = tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>()
listOf(project(":core:peer"), project(":bbs")).forEach { shared ->
    shared.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        val mainJar = shared.tasks.named<Jar>("jar")
        appKotlinCompilations.configureEach {
            if (name == "compileDebugAndroidTestKotlin") friendPaths.from(mainJar.flatMap { it.archiveFile })
        }
    }
}

/*
 * A value as a Java byte-array literal for BuildConfig, read back by the app's ScreenScraperCredentials; the two must
 * change together. Deterministic, so a clean build is reproducible (INV-52).
 */
fun masked(secret: String, label: String): String {
    val plain = secret.toByteArray(Charsets.UTF_8)
    val stream = keystream("goldenage.screenscraper.$label.${plain.size}.com.goldenageretro.launcher", plain.size)
    return plain.indices.joinToString(",", "new byte[]{", "}") { i -> "(byte)${(plain[i].toInt() xor stream[i].toInt()).toByte()}" }
}

fun keystream(seed: String, size: Int): ByteArray {
    val out = ByteArrayOutputStream()
    var block = 0
    while (out.size() < size) out.write(MessageDigest.getInstance("SHA-256").digest("$seed#${block++}".toByteArray(Charsets.UTF_8)))
    return out.toByteArray().copyOf(size)
}

/*
 * The real resolved release runtime inputs, for the SBOM.
 *
 * RELEASE-SECURITY.md requires one machine-readable SBOM over resolved runtime inputs with exact
 * versions and hashes, and requires the generator to be selected and pinned before its output is
 * relied on. Adding an SBOM plugin would answer that by widening the supply chain the SBOM exists
 * to describe, so this reads what Gradle actually resolved and hashes the artifact files
 * themselves. Dependency locking above makes that resolution reproducible.
 *
 * Only artifact file NAMES are written. Absolute paths would carry this machine's directory
 * layout and the owner's user name into an artifact intended for publication.
 */
val sbomInputs = tasks.register("sbomInputs") {
    group = "verification"
    description = "Writes the resolved release runtime inputs, with real artifact hashes."
    val output = layout.buildDirectory.file("sbom/release-runtime-inputs.tsv")
    outputs.file(output)
    outputs.upToDateWhen { false }
    val resolved = configurations.named("releaseRuntimeClasspath")
    doLast {
        val incoming = resolved.get().incoming
        // External modules are the supply chain and carry a hashable artifact. This project's own
        // modules are first-party source whose provenance is the repository, not a published jar,
        // and asking the raw configuration for their artifacts is ambiguous besides -- a project
        // publishes several variants and the request cannot choose between them.
        val external = incoming.artifactView {
            componentFilter { component -> component is ModuleComponentIdentifier }
        }
        val rows = external.artifacts.artifacts.map { artifact ->
            val file = artifact.file
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(file.readBytes())
                .joinToString("") { part: Byte -> "%02x".format(part) }
            listOf(
                "external",
                artifact.id.componentIdentifier.displayName,
                file.name,
                file.length().toString(),
                digest
            ).joinToString("\t")
        }.distinct().toMutableList()

        // Some resolved modules contribute constraints/variant metadata rather than a binary.
        // Include their actual verified POM bytes, explicitly distinguished from APK inputs.
        val binaryIds = external.artifacts.artifacts.map { it.id.componentIdentifier.displayName }.toSet()
        incoming.resolutionResult.allComponents.mapNotNull { it.id as? ModuleComponentIdentifier }
            .filter { it.displayName !in binaryIds }.distinctBy { it.displayName }.forEach { id ->
                val pom = dependencies.createArtifactResolutionQuery()
                    .forModule(id.group, id.module, id.version)
                    .withArtifacts(MavenModule::class, MavenPomArtifact::class).execute()
                    .resolvedComponents.flatMap { it.getArtifacts(MavenPomArtifact::class) }
                    .filterIsInstance<ResolvedArtifactResult>().singleOrNull()?.file
                    ?: throw GradleException("SBOM_MISSING_RESOLVED_POM")
                val digest = MessageDigest.getInstance("SHA-256").digest(pom.readBytes())
                    .joinToString("") { part: Byte -> "%02x".format(part) }
                rows += listOf("external-metadata", id.displayName, pom.name,
                    pom.length().toString(), digest).joinToString("\t")
            }

        incoming.resolutionResult.allComponents
            .map { component -> component.id }
            .filterIsInstance<ProjectComponentIdentifier>()
            .forEach { id ->
                rows += listOf("first-party", id.projectPath, "", "", "").joinToString("\t")
            }

        val target = output.get().asFile
        target.parentFile.mkdirs()
        target.writeText(rows.sorted().joinToString("\n", postfix = "\n"))
        logger.lifecycle("sbomInputs: ${rows.size} resolved runtime inputs -> ${target.name}")
    }
}

/*
 * The native libraries the resolved dependencies actually ship, with their upstream hashes.
 *
 * RELEASE-SECURITY.md requires the SBOM to include bundled native libraries rather than only
 * declared Gradle dependencies, and it is right to ask: nothing in this project's source mentions
 * a `.so`, yet four ABIs of two libraries are packaged into every release. They arrive inside
 * dependency AARs, so this opens each resolved AAR and records what it carries.
 *
 * The hash recorded here is the UPSTREAM byte, as published inside the dependency archive. It was
 * written expecting not to match the packaged byte, on the assumption that the Android plugin
 * strips native libraries on the way in. Measured, that is false here: all eight packaged files
 * are byte-identical to the published ones, which is also why `libsqliteJni.so` still carries a
 * `.symtab` -- upstream ships one and nothing removed it.
 *
 * That makes the pair stronger than intended. Because the bytes are identical, every native
 * library in the package can be tied to the exact resolved dependency that published it, and
 * `check_package_surface.py` requires that match -- so a `.so` entering the package from anywhere
 * other than a resolved dependency is a finding rather than an assumption.
 *
 * Archive entry names only. No paths.
 */
val sbomNativeLibraries = tasks.register("sbomNativeLibraries") {
    group = "verification"
    description = "Writes the native libraries bundled inside resolved dependency archives."
    val output = layout.buildDirectory.file("sbom/release-native-libraries.tsv")
    outputs.file(output)
    outputs.upToDateWhen { false }
    dependsOn(":core:sqlite:assembleRelease", ":core:vinyl:assembleRelease")
    val resolved = configurations.named("releaseRuntimeClasspath")
    // The two locally built native modules, each through the one configuration that publishes its release AAR.
    val sourceArchives = listOf(":core:sqlite" to "sqliteSourceArchive", ":core:vinyl" to "vinylSourceArchive")
        .map { (path, configuration) ->
            path to configurations.detachedConfiguration(dependencies.project(
                mapOf("path" to path, "configuration" to configuration)))
        }
    doLast {
        val external = resolved.get().incoming.artifactView {
            componentFilter { component -> component is ModuleComponentIdentifier }
        }
        val runtimeProjects = resolved.get().incoming.resolutionResult.allComponents
            .mapNotNull { (it.id as? ProjectComponentIdentifier)?.projectPath }.toSet()
        val records = mutableListOf<String>()
        val localArtifacts = sourceArchives.flatMap { (path, archive) ->
            val artifacts = archive.incoming.artifacts.artifacts
            if (path !in runtimeProjects || artifacts.size != 1 || !artifacts.single().file.name.endsWith(".aar")) {
                throw GradleException("SBOM_MISSING_LOCAL_NATIVE_AAR " + path)
            }
            val localFile = artifacts.single().file
            val localDigest = MessageDigest.getInstance("SHA-256").digest(localFile.readBytes())
                .joinToString("") { part: Byte -> "%02x".format(part) }
            records += listOf(path, localFile.name, localFile.length().toString(), localDigest).joinToString("\t")
            artifacts
        }
        val provenance = layout.buildDirectory.file("sbom/source-native-artifacts.tsv").get().asFile
        provenance.parentFile.mkdirs()
        provenance.writeText(records.joinToString("\n", postfix = "\n"))
        val rows = mutableListOf<String>()
        for (artifact in external.artifacts.artifacts + localArtifacts) {
            val file = artifact.file
            if (!file.name.endsWith(".aar") && !file.name.endsWith(".jar")) continue
            ZipFile(file).use { archive ->
                for (entry in archive.entries()) {
                    val name = entry.name
                    if (!name.endsWith(".so")) continue
                    val bytes = archive.getInputStream(entry).use { it.readBytes() }
                    val digest = MessageDigest.getInstance("SHA-256")
                        .digest(bytes)
                        .joinToString("") { part: Byte -> "%02x".format(part) }
                    val parts = name.split("/")
                    rows += listOf(
                        (artifact.id.componentIdentifier as? ProjectComponentIdentifier)?.projectPath
                            ?: artifact.id.componentIdentifier.displayName,
                        if (parts.size >= 2) parts[parts.size - 2] else "",
                        parts.last(),
                        bytes.size.toString(),
                        digest
                    ).joinToString("\t")
                }
            }
        }
        val target = output.get().asFile
        target.parentFile.mkdirs()
        target.writeText(rows.sorted().joinToString("\n", postfix = "\n"))
        logger.lifecycle("sbomNativeLibraries: ${rows.size} bundled -> ${target.name}")
    }
}

/*
 * The licences of the resolved dependencies, read out of their own POM metadata.
 *
 * RELEASE-SECURITY.md requires transitive licences in the SBOM. There is exactly one honest
 * source for them: the POM each publisher shipped alongside the artifact. Nothing here maps a
 * group name to a licence anyone assumes it uses, and a module whose POM declares nothing is
 * written out as declaring nothing rather than being quietly filled in.
 *
 * Maven licences are frequently inherited rather than declared, so a POM without a <licenses>
 * block is not a module without a licence -- the parent usually carries it. This follows the
 * parent chain and records which POM the answer actually came from, so a reader can tell a
 * declared licence from an inherited one.
 */
/** Bounded data-only POM reader; unsupported security settings fail the build. */
fun publishedPomRoot(file: File): Element {
    val limit = 256 * 1024
    val bytes = file.inputStream().use { it.readNBytes(limit + 1) }
    require(bytes.isNotEmpty() && bytes.size <= limit) { "POM_BYTE_LIMIT" }
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isXIncludeAware = false
        isExpandEntityReferences = false
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        setAttribute("jdk.xml.maxElementDepth", "128")
    }
    val builder = factory.newDocumentBuilder().apply {
        setErrorHandler(object : org.xml.sax.helpers.DefaultHandler() {
            override fun error(error: org.xml.sax.SAXParseException) { throw error }
            override fun fatalError(error: org.xml.sax.SAXParseException) { throw error }
        })
    }
    val root = builder.parse(ByteArrayInputStream(bytes)).documentElement
    require(root.localName == "project" && root.namespaceURI.orEmpty() in
        setOf("", "http://maven.apache.org/POM/4.0.0")) { "POM_ROOT_INVALID" }
    require(root.getElementsByTagNameNS("http://www.w3.org/2001/XInclude", "*").length == 0) {
        "POM_INCLUDE_REFUSED"
    }
    return root
}

/** POM scope is its own direct children, never nested plugin/dependency declarations. */
fun publishedPomChildren(parent: Element, tag: String): List<Element> {
    val selected = mutableListOf<Element>()
    val children = parent.childNodes
    for (index in 0 until children.length) {
        val child = children.item(index) as? Element ?: continue
        if (child.localName == tag && child.namespaceURI.orEmpty() == parent.namespaceURI.orEmpty()) {
            selected += child
            require(selected.size <= 16) { "POM_FIELD_COUNT" }
        }
    }
    return selected
}

fun publishedPomElement(parent: Element, tag: String): Element? {
    val nodes = publishedPomChildren(parent, tag)
    require(nodes.size <= 1) { "POM_DUPLICATE_FIELD" }
    return nodes.singleOrNull()
}

fun publishedPomText(parent: Element, tag: String): String {
    val field = publishedPomElement(parent, tag) ?: return ""
    require((0 until field.childNodes.length).none { field.childNodes.item(it) is Element }) {
        "POM_TEXT_INVALID"
    }
    val text = field.textContent.trim().replace(Regex("[\\t\\r\\n ]+"), " ")
    require(text.length <= 2_048 && text.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) {
        "POM_TEXT_LIMIT"
    }
    return text
}

fun publishedPomLicences(root: Element): List<Pair<String, String>> {
    val container = publishedPomElement(root, "licenses") ?: return emptyList()
    return publishedPomChildren(container, "license").map { node ->
        publishedPomText(node, "name") to publishedPomText(node, "url")
    }
}

/** Literal bounded parent coordinates only; POM data cannot request dynamic trust. */
fun publishedPomParent(root: Element): Triple<String, String, String>? {
    val parent = publishedPomElement(root, "parent") ?: return null
    val group = publishedPomText(parent, "groupId")
    val name = publishedPomText(parent, "artifactId")
    val version = publishedPomText(parent, "version")
    val literal = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,199}")
    require(listOf(group, name, version).all { literal.matches(it) } &&
        version !in setOf("LATEST", "RELEASE") && !version.endsWith("-SNAPSHOT")) { "POM_PARENT_INVALID" }
    return Triple(group, name, version)
}

/** Actual parent traversal; a missing/cyclic/excess chain remains incomplete, never guessed. */
fun publishedPomResolvedLicences(
    group: String, name: String, version: String,
    pomFile: (String, String, String) -> File?
): Pair<List<Pair<String, String>>, String> {
    var coordinate = Triple(group, name, version)
    val seen = mutableSetOf<Triple<String, String, String>>()
    repeat(4) { depth ->
        if (!seen.add(coordinate)) return emptyList<Pair<String, String>>() to "none"
        val file = pomFile(coordinate.first, coordinate.second, coordinate.third)
            ?: return emptyList<Pair<String, String>>() to "none"
        val root = publishedPomRoot(file)
        val licences = publishedPomLicences(root)
        if (licences.isNotEmpty()) {
            val source = if (depth == 0) "own" else "parent:${coordinate.first}:${coordinate.second}:${coordinate.third}"
            return licences to source
        }
        coordinate = publishedPomParent(root) ?: return emptyList<Pair<String, String>>() to "none"
    }
    return emptyList<Pair<String, String>>() to "none"
}

val pomXmlSelfTest = tasks.register("pomXmlSelfTest") {
    group = "verification"
    description = "Exercises the actual published-POM reader with bounded synthetic inputs."
    doLast {
        val fixture = layout.buildDirectory.dir("sbom-parser-tests").get().asFile
        check(fixture.mkdirs() || fixture.isDirectory)
        val canary = File(fixture, "synthetic-canary.txt").apply { writeText("synthetic-pom-canary") }
        var executed = 0
        var failures = 0
        fun case(name: String, action: () -> Unit) {
            executed += 1
            try {
                action()
                logger.lifecycle("POM_TEST_PASS: $name")
            } catch (error: Exception) {
                failures += 1
                // Test diagnostics never include XML, external targets or exception messages.
                logger.lifecycle("POM_TEST_FAIL: $name (${error.javaClass.simpleName})")
            }
        }
        fun input(name: String, content: String) = File(fixture, "$name.pom").apply { writeText(content) }
        fun refused(file: File) {
            var denied = false
            try { publishedPomRoot(file) }
            catch (_: org.xml.sax.SAXException) { denied = true }
            catch (_: IllegalArgumentException) { denied = true }
            check(denied) { "POM input was accepted" }
        }
        case("namespaced-project") {
            check(publishedPomRoot(input("namespaced", "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"/>"))
                .localName == "project")
        }
        case("plain-project") {
            check(publishedPomRoot(input("plain", "<project/>" )).tagName == "project")
        }
        case("external-file-refused") {
            refused(input("external", """<!DOCTYPE project [<!ENTITY canary SYSTEM "${canary.toURI()}">]>
                <project><licenses><license><name>&canary;</name></license></licenses></project>"""))
            check(canary.readText() == "synthetic-pom-canary")
        }
        case("internal-doctype-refused") {
            refused(input("internal", "<!DOCTYPE project [<!ENTITY a 'synthetic'>]><project>&a;</project>"))
        }
        case("oversized-input-refused") {
            refused(input("large", "<project><!--" + "x".repeat(256 * 1024) + "--></project>"))
        }
        case("malformed-input-refused") { refused(input("malformed", "<project>")) }
        case("xinclude-refused") {
            refused(input("include", """<project xmlns:xi="http://www.w3.org/2001/XInclude">
                <xi:include href="${canary.toURI()}" parse="text"/></project>"""))
            check(canary.readText() == "synthetic-pom-canary")
        }
        case("excess-depth-refused") {
            refused(input("depth", "<project>" + "<nested>".repeat(129) + "</nested>".repeat(129) + "</project>"))
        }
        case("external-request-refused") {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
                listener.soTimeout = 250
                val contacted = AtomicBoolean(false)
                val serverError = AtomicReference<Exception?>(null)
                val server = Thread {
                    try {
                        listener.accept().use { socket ->
                            contacted.set(true)
                            val body = "<!ELEMENT project ANY>".toByteArray()
                            socket.getOutputStream().apply {
                                write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray())
                                write(body)
                                flush()
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        // No request is the expected result; this is a real loopback-only probe.
                    } catch (error: Exception) { serverError.set(error) }
                }
                server.start()
                try {
                    refused(input("request", "<!DOCTYPE project SYSTEM \"http://127.0.0.1:${listener.localPort}/synthetic.dtd\"><project/>"))
                } finally { server.join(1_000) }
                check(!server.isAlive && serverError.get() == null && !contacted.get())
            }
        }
        case("own-licence-and-url") {
            val root = publishedPomRoot(input("own", """<project xmlns="http://maven.apache.org/POM/4.0.0">
                <licenses><license><name>synthetic-own</name><url>https://example.test/own</url></license></licenses></project>"""))
            check(publishedPomLicences(root) == listOf("synthetic-own" to "https://example.test/own"))
        }
        case("nested-licence-not-owned") {
            val root = publishedPomRoot(input("nested", """<project><build><plugins><plugin>
                <licenses><license><name>synthetic-nested</name></license></licenses>
                </plugin></plugins></build></project>"""))
            check(publishedPomLicences(root).isEmpty())
        }
        case("all-licences-preserved") {
            val root = publishedPomRoot(input("multiple", """<project><licenses>
                <license><name>synthetic-a</name><url>https://example.test/a</url></license>
                <license><name>synthetic-b</name><url>https://example.test/b</url></license>
                </licenses></project>"""))
            check(publishedPomLicences(root) == listOf("synthetic-a" to "https://example.test/a",
                "synthetic-b" to "https://example.test/b"))
        }
        case("literal-parent-provenance") {
            val root = publishedPomRoot(input("parent", """<project><parent><groupId>synthetic.group</groupId>
                <artifactId>synthetic-parent</artifactId><version>1.0</version></parent></project>"""))
            check(publishedPomParent(root) == Triple("synthetic.group", "synthetic-parent", "1.0"))
        }
        case("nested-parent-not-owned") {
            val root = publishedPomRoot(input("nested-parent", """<project><profile><parent>
                <groupId>synthetic.group</groupId><artifactId>synthetic-parent</artifactId><version>1.0</version>
                </parent></profile></project>"""))
            check(publishedPomParent(root) == null)
        }
        case("dynamic-parent-refused") {
            val root = publishedPomRoot(input("dynamic-parent", """<project><parent><groupId>synthetic.group</groupId>
                <artifactId>synthetic-parent</artifactId><version>1.+</version></parent></project>"""))
            var denied = false
            try { publishedPomParent(root) } catch (_: IllegalArgumentException) { denied = true }
            check(denied)
        }
        case("duplicate-licence-container-refused") {
            val root = publishedPomRoot(input("duplicate", "<project><licenses/><licenses/></project>"))
            var denied = false
            try { publishedPomLicences(root) } catch (_: IllegalArgumentException) { denied = true }
            check(denied)
        }
        case("foreign-namespace-not-owned") {
            val root = publishedPomRoot(input("foreign", """<project><licenses xmlns="https://example.test/foreign">
                <license><name>synthetic-foreign</name></license></licenses></project>"""))
            check(publishedPomLicences(root).isEmpty())
        }
        case("resolved-parent-provenance") {
            val own = input("resolved-own", "<project><parent><groupId>g</groupId><artifactId>p</artifactId><version>2.0</version></parent></project>")
            val parent = input("resolved-parent", "<project><licenses><license><name>Synthetic parent</name></license></licenses></project>")
            val result = publishedPomResolvedLicences("g", "n", "1.0") { _, name, _ -> if (name == "n") own else parent }
            check(result == (listOf("Synthetic parent" to "") to "parent:g:p:2.0"))
        }
        case("parent-cycle-incomplete") {
            val own = input("cycle-own", "<project><parent><groupId>g</groupId><artifactId>n</artifactId><version>1.0</version></parent></project>")
            var queries = 0
            val result = publishedPomResolvedLicences("g", "n", "1.0") { _, _, _ -> queries++; check(queries <= 4); own }
            check(result == (emptyList<Pair<String, String>>() to "none") && queries == 1)
        }
        case("parent-depth-incomplete") {
            val final = input("chain-final", "<project><licenses><license><name>Synthetic too deep</name></license></licenses></project>")
            val links = (0..3).map { i -> input("chain-$i", "<project><parent><groupId>g</groupId><artifactId>p${i + 1}</artifactId><version>1.0</version></parent></project>") }
            var queries = 0
            val result = publishedPomResolvedLicences("g", "p0", "1.0") { _, name, _ ->
                queries++; check(queries <= 5); links.getOrNull(name.removePrefix("p").toInt()) ?: final
            }
            check(result == (emptyList<Pair<String, String>>() to "none") && queries == 4)
        }
        case("missing-parent-incomplete") {
            val own = input("missing-parent", "<project><parent><groupId>g</groupId><artifactId>p</artifactId><version>1.0</version></parent></project>")
            val result = publishedPomResolvedLicences("g", "n", "1.0") { _, name, _ -> if (name == "n") own else null }
            check(result == (emptyList<Pair<String, String>>() to "none"))
        }
        logger.lifecycle("POM_TEST_RESULT: executed=$executed failures=$failures errors=0 skipped=0")
        check(executed == 21)
        if (failures != 0) throw GradleException("POM reader self-test failed ($failures of $executed)")
    }
}

val sbomLicences = tasks.register("sbomLicences") {
    group = "verification"
    description = "Writes each resolved dependency's licence, read from its published POM."
    val output = layout.buildDirectory.file("sbom/release-runtime-licences.tsv")
    outputs.file(output)
    outputs.upToDateWhen { false }
    val resolved = configurations.named("releaseRuntimeClasspath")
    val queries = dependencies
    doLast {
        fun pomFile(group: String, name: String, version: String): File? =
            queries.createArtifactResolutionQuery()
                .forModule(group, name, version)
                .withArtifacts(MavenModule::class, MavenPomArtifact::class)
                .execute()
                .resolvedComponents
                .flatMap { component -> component.getArtifacts(MavenPomArtifact::class) }
                .filterIsInstance<ResolvedArtifactResult>()
                .map { artifact -> artifact.file }
                .firstOrNull()

        val rows = mutableListOf<String>()
        val external = resolved.get().incoming.resolutionResult.allComponents
            .mapNotNull { component -> component.id as? ModuleComponentIdentifier }
            .distinctBy { id -> id.displayName }
            .sortedBy { id -> id.displayName }

        for (id in external) {
            val (licences, declaredIn) = publishedPomResolvedLicences(id.group, id.module, id.version, ::pomFile)
            // One row per publisher entry; multiple declarations never become an invented SPDX expression.
            for ((licence, url) in licences.ifEmpty { listOf("" to "") }) {
                rows += listOf(id.displayName, licence, url,
                    if (licence.isEmpty()) "none" else declaredIn).joinToString("\t")
            }
        }

        val target = output.get().asFile
        target.parentFile.mkdirs()
        target.writeText(rows.joinToString("\n", postfix = "\n"))
        val named = rows.filter { row -> row.split("\t")[1].isNotEmpty() }.map { it.substringBefore('\t') }.distinct().size
        logger.lifecycle("sbomLicences: $named of ${external.size} components declare licences (${rows.size} entries) -> ${target.name}")
    }
}

/*
 * One command that builds the release artifacts and checks every property that only exists once
 * they are built.
 *
 * Three checks read built artifacts rather than source: the merged manifest's exported surface
 * and permissions, the SBOM against resolved inputs, and the package's symbol artifacts and
 * native libraries. Each was written and forced red individually, and each was then run by hand.
 * That is the state in which a check quietly stops being run at all -- and these are precisely
 * the checks nothing else would notice the absence of, because the properties they hold are
 * invisible in source.
 *
 * Deliberately NOT wired into `check`. Every one of them BLOCKS rather than passes when its
 * artifact is missing, which is correct for a release gate and wrong for an ordinary build: it
 * would make `check` demand a full release assembly of anyone running the unit tests.
 */
val releaseSurfaceChecks = listOf(
    "scripts/check_manifest_surface.py",
    "scripts/check_sbom.py",
    "scripts/check_package_surface.py"
).map { script ->
    tasks.register<Exec>("verify" + script.substringAfterLast('/').removeSuffix(".py")
        .split('_').joinToString("") { part -> part.replaceFirstChar { it.uppercase() } }) {
        group = "verification"
        description = "Runs $script against the built release artifacts."
        workingDir(rootDir)
        commandLine(
            providers.gradleProperty("quality.python").getOrElse("python"),
            script
        )
        dependsOn("assembleRelease", sbomInputs, sbomNativeLibraries, sbomLicences)
    }
}

tasks.register("verifyReleaseSurface") {
    group = "verification"
    description = "Builds the release artifacts and checks the surface only they can reveal."
    dependsOn(releaseSurfaceChecks, verifyHistoricalArchive)
}
