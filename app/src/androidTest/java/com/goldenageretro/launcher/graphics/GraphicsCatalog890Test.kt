/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Observed
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

/** Exact typed catalog evidence; synthetic data only, with no launch or device mutation. */
@RunWith(AndroidJUnit4::class)
class GraphicsCatalog890Test {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private val created = mutableListOf<Pair<File, String>>()
    private val shell get() = File(real.filesDir, "catalog890-shell.apk")
    private var shellBefore: String? = null
    private val route = "graphics890-route"
    private val gpu = "Owned GPU890"
    private val build = EmulatorBuild("owned.graphics890", "Owned890", "1", 100, emptyList())

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("graphics890-mode"))
        root = File(real.cacheDir, "graphics890-" + UUID.randomUUID()).apply { check(mkdir()) }
        if (shell.exists()) {
            shellBefore = sha(shell)
            assertEquals(InstrumentationRegistry.getArguments().getString("graphics890-shell-sha256"), shellBefore)
        }
    }

    @After fun preserve() {
        if (shellBefore != null) assertEquals(shellBefore, sha(shell))
        if (::root.isInitialized) {
            assertEquals(created.map { it.first.name }.toSet(), root.list()!!.toSet())
            created.forEach { (file, digest) -> assertEquals(digest, sha(file)); check(file.delete()) }
            check(root.delete())
        }
    }

    private fun sha(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun catalog(code: Long = 100, renderer: String = gpu, pkg: String = build.packageName,
        from: Long = code, to: Long = code, pause: Boolean = true): String =
        """{"schema":1,"revision":1,"observations":[{"route":"$route","package":"$pkg",
            "versionCodeFrom":$from,"versionCodeTo":$to,"renderer":${JSONObject.quote(renderer)},
            "summary":"Synthetic890",
            "pausesPlay":$pause,"source":"owned890"}]}"""

    @Test fun coercedCatalogFieldsCannotBecomeMatchingEvidence() {
        val malformed = catalog().replace("\"pausesPlay\":true", "\"pausesPlay\":\"true\"")
        val read = GraphicsCatalog.parse(malformed)
        assertNull("a string Boolean must not create a pausing observation",
            GraphicsCatalog.pausing(read, route, build, gpu))
        assertEquals(GraphicsCatalogRead.Unreadable, read)
    }

    @Test fun exactTypesKeepFullLongVersionsAndTwoThousandEntries() {
        val code = 9_007_199_254_740_993L
        val read = GraphicsCatalog.parse(catalog(code = code)) as GraphicsCatalogRead.Read
        assertEquals(code, read.observations.single().versionCodeFrom)
        assertEquals(code, read.observations.single().versionCodeTo)
        assertNotNull(GraphicsCatalog.pausing(read, route, build.copy(versionCode = code), gpu))
        val one = catalog().substringAfter("\"observations\":[").substringBeforeLast("]}")
        val many = "{\"schema\":1,\"revision\":1,\"observations\":[" + List(2000) { one }.joinToString(",") + "]}"
        assertEquals(2000, (GraphicsCatalog.parse(many) as GraphicsCatalogRead.Read).observations.size)
        assertEquals(0, (GraphicsCatalog.parse("{\"schema\":1,\"revision\":0,\"observations\":[]}")
            as GraphicsCatalogRead.Read).observations.size)
    }

    @Test fun malformedTypedFieldsRangesAndDeepCatalogsAreUnreadable() {
        val good = catalog()
        val replacements = listOf(
            "\"schema\":1" to "\"schema\":\"1\"", "\"schema\":1" to "\"schema\":1.5",
            "\"revision\":1" to "\"revision\":-1", "\"revision\":1" to "\"revision\":2147483648",
            "\"revision\":1" to "\"revision\":\"1\"", "\"versionCodeFrom\":100" to "\"versionCodeFrom\":99.5",
            "\"versionCodeFrom\":100" to "\"versionCodeFrom\":\"100\"",
            "\"versionCodeFrom\":100" to "\"versionCodeFrom\":-1",
            "\"versionCodeTo\":100" to "\"versionCodeTo\":99",
            "\"versionCodeTo\":100" to "\"versionCodeTo\":9223372036854775808",
            "\"pausesPlay\":true" to "\"pausesPlay\":\"true\"",
            "\"route\":\"$route\"" to "\"route\":false", "\"source\":\"owned890\"" to "\"source\":null")
        for ((from, to) in replacements) {
            assertTrue(good.contains(from))
            assertEquals(to, GraphicsCatalogRead.Unreadable, GraphicsCatalog.parse(good.replace(from, to)))
        }
        val deep = good.dropLast(1) + ",\"unused\":" + "[".repeat(96) + "0" + "]".repeat(96) + "}"
        assertEquals(GraphicsCatalogRead.Unreadable, GraphicsCatalog.parse(deep))
    }

    /** Public archive-resource reading only: no installation, code loader or mutation of installed identity. */
    private fun withCatalog(raw: String?): Context {
        assertNotNull("exact owned resource-shell prerequisite", shellBefore)
        val file = File(root, "catalog-${created.size}.apk")
        ZipFile(shell).use { source ->
            assertFalse(source.entries().asSequence().any { it.name.endsWith(".dex") || it.name.endsWith(".so") })
            val output = file.outputStream()
            ZipOutputStream(output).use { target ->
                for (name in listOf("AndroidManifest.xml", "resources.arsc")) {
                    val entry = source.getEntry(name) ?: continue
                    val bytes = source.getInputStream(entry).use { it.readBytes() }
                    val stored = ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(bytes) }.value
                        // Android 11+ requires an uncompressed, four-byte-aligned resource table.
                        val padding = ((4 - (output.channel.position() + 30 + name.length + 4) % 4) % 4).toInt()
                        extra = ByteArray(4 + padding).also {
                            it[0] = 0xfe.toByte(); it[1] = 0xca.toByte(); it[2] = padding.toByte()
                        }
                    }
                    target.putNextEntry(stored)
                    target.write(bytes); target.closeEntry()
                }
                if (raw != null) {
                    target.putNextEntry(ZipEntry("assets/graphics-catalog.json"))
                    target.write(raw.toByteArray(Charsets.UTF_8)); target.closeEntry()
                }
            }
        }
        created += file to sha(file)
        val info = checkNotNull(real.packageManager.getPackageArchiveInfo(file.path, 0)).applicationInfo
        checkNotNull(info)
        assertEquals(0, info.flags and ApplicationInfo.FLAG_HAS_CODE)
        info.sourceDir = file.path; info.publicSourceDir = file.path; info.uid = -1
        val archiveResources = real.packageManager.getResourcesForApplication(info)
        return object : ContextWrapper(real) {
            override fun getAssets(): AssetManager = archiveResources.assets
        }
    }

    @Test fun actualReadCheckUsesCurrentBuildGpuAndRoute() = runBlocking {
        val own = checkNotNull(EmulatorBuilds.read(real, real.packageName))
        val renderer = (AndroidGpuReader.read(real).glRenderer as? Observed.Known)?.value
        assertNotNull("own-process GPU prerequisite", renderer)
        val exact = catalog(own.versionCode, checkNotNull(renderer), own.packageName)
        val context = withCatalog(exact)
        assertTrue(GraphicsCatalog.read(context) is GraphicsCatalogRead.Read)
        assertTrue(GraphicsCheck.pauses(context, route, own.packageName))
        assertFalse(GraphicsCheck.pauses(context, "other890-route", own.packageName))
        assertFalse(GraphicsCheck.pauses(context, route, "owned.graphics890.absent"))
        for (text in listOf(
            catalog(own.versionCode, renderer, "other890.package"),
            catalog(own.versionCode + 1, renderer, own.packageName),
            catalog(own.versionCode, "Other GPU890", own.packageName),
            catalog(own.versionCode, renderer, own.packageName, pause = false))) {
            assertFalse(GraphicsCheck.pauses(withCatalog(text), route, own.packageName))
        }
    }

    @Test fun actualAssetFailureAndReplacementNeverReuseAPause() = runBlocking {
        val own = checkNotNull(EmulatorBuilds.read(real, real.packageName))
        val renderer = (AndroidGpuReader.read(real).glRenderer as? Observed.Known)?.value
        assertNotNull("own-process GPU prerequisite", renderer)
        val exact = catalog(own.versionCode, checkNotNull(renderer), own.packageName)
        assertTrue(GraphicsCheck.pauses(withCatalog(exact), route, own.packageName))
        for (raw in listOf(null, "{invalid890", " ".repeat(256 * 1024 + 1),
            exact.replace("\"pausesPlay\":true", "\"pausesPlay\":\"true\""))) {
            val context = withCatalog(raw)
            assertEquals(GraphicsCatalogRead.Unreadable, GraphicsCatalog.read(context))
            assertFalse(GraphicsCheck.pauses(context, route, own.packageName))
        }
        assertFalse(GraphicsCheck.pauses(withCatalog("{\"schema\":1,\"revision\":1,\"observations\":[]}"),
            route, own.packageName))
        assertTrue(GraphicsCheck.pauses(withCatalog(exact), route, own.packageName))
    }
}
