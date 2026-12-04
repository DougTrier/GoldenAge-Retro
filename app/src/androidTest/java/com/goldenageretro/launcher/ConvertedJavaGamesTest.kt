/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.ConvertedJavaGames
import com.goldenageretro.launcher.launch.EmulatorRoutes
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic metadata and owned provider bytes; never another app's protected data or actual native game state. */
class ConvertedJavaGamesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val pkg = "ru.woesss.j2meloader"
    private val rootId = "primary:JavaTest/converted"
    private val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", rootId)
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun failedAndCancelledLinksReleaseOnlyNewGrants() {
        for (existing in listOf(false, true)) {
            for (outcome in listOf("failed", "cancelled", "saved")) {
                val calls = mutableListOf<String>()
                val result = runCatching {
                    ConvertedJavaGames.commitWithReadGrant(existing, { calls += "acquire" }, { calls += "release" }) {
                        calls += "commit"
                        if (outcome == "cancelled") throw kotlinx.coroutines.CancellationException()
                        outcome == "saved"
                    }
                }
                if (outcome == "cancelled") assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
                else assertEquals(outcome == "saved", result.getOrThrow())
                val expected = buildList {
                    if (!existing) add("acquire")
                    add("commit")
                    if (!existing && outcome != "saved") add("release")
                }
                assertEquals(expected, calls)
            }
        }
    }

    @Test fun onlyAnExplicitSharedConvertedRootCanSupplyNativeDirectories() {
        assertEquals(rootId, ConvertedJavaGames.rootId(tree))
        assertTrue(ConvertedJavaGames.nativePath(tree, "$rootId/Game")!!.endsWith("/JavaTest/converted/Game"))
        for (id in listOf("primary:Other/Game", "$rootId/Game/nested", "${rootId}Other/Game", "$rootId/../Game")) {
            assertNull(ConvertedJavaGames.nativePath(tree, id))
        }
        for (id in listOf("primary:JavaTest", "primary:Android/data/app.name/converted",
            "primary:Android/obb/app.name/converted", "primary:JavaTest/../converted", "primary:JavaTest/converted/")) {
            val invalid = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
            assertNull(ConvertedJavaGames.rootId(invalid))
        }
        assertNull(ConvertedJavaGames.rootId(tree.buildUpon().authority("org.example.documents").build()))
        assertNull(ConvertedJavaGames.rootId(tree.buildUpon().appendQueryParameter("path", "converted").build()))
    }

    @Test fun aWholeLibraryUsesCompleteHashesAndNotDirectoryOrOriginalFileNames() = runBlocking {
        val dirs = (0 until 512).map { ConvertedJavaGames.Node("$rootId/native-$it", true) }
        val hashes = dirs.associate { it.id to hash(it.id.toByteArray()) }
        val scanned = ConvertedJavaGames.scan(tree, { _, parent, _ ->
            if (parent == rootId) dirs else listOf("res.jar", "converted.dex", "converted.dex.conf").map {
                ConvertedJavaGames.Node("$parent/$it", false) }
        }, { uri -> ConvertedJavaGames.FileHash(hashes.getValue(DocumentsContract.getDocumentId(uri)
            .removeSuffix("/res.jar")), 100) })
        val index = requireNotNull(scanned)
        assertEquals(512, index.entries.size)
        assertEquals("$rootId/native-507", index.entries.single { it.sha256 == hashes.getValue("$rootId/native-507") }
            .directoryId)
        assertEquals(index, ConvertedJavaGames.index(tree, index.entries.reversed()))
        assertNull(ConvertedJavaGames.index(tree, index.entries + index.entries.first()))
        assertNull(ConvertedJavaGames.index(tree, index.entries.take(2).map { it.copy(sha256 = "a".repeat(64)) }))
        assertNull(ConvertedJavaGames.index(tree, listOf(ConvertedJavaGames.Entry("bad", "$rootId/Game"))))
    }

    @Test fun scansRefuseEscapesDuplicatesAndBoundsWithoutRecursingIntoUnknownFolders() = runBlocking {
        var reads = 0
        val outside = ConvertedJavaGames.scan(tree, { _, _, _ ->
            listOf(ConvertedJavaGames.Node("primary:Other/Private", true)) }, { reads++; null })
        assertNull(outside); assertEquals(0, reads)
        assertNull(ConvertedJavaGames.scan(tree, { _, _, _ ->
            List(ConvertedJavaGames.MAX_GAMES + 1) { ConvertedJavaGames.Node("$rootId/$it", true) }
        }, { reads++; null }))
        assertEquals(0, reads)
        val dirs = (0 until 33).map { ConvertedJavaGames.Node("$rootId/$it", true) }
        val overBudget = ConvertedJavaGames.scan(tree, { _, parent, _ ->
            if (parent == rootId) dirs else listOf("res.jar", "converted.zip", "converted.dex.conf").map {
                ConvertedJavaGames.Node("$parent/$it", false) }
        }, { uri -> ConvertedJavaGames.FileHash(hash(uri.toString().toByteArray()), ConvertedJavaGames.MAX_JAR_BYTES) })
        assertNull(overBudget)
    }

    @Test fun anUnconvertedTemporaryFolderDoesNotBecomeALaunchableGame() = runBlocking {
        val scanned = ConvertedJavaGames.scan(tree, { _, parent, _ ->
            when (parent) {
                rootId -> listOf(ConvertedJavaGames.Node("$rootId/Ready", true),
                    ConvertedJavaGames.Node("$rootId/Incomplete", true))
                "$rootId/Ready" -> listOf("res.jar", "converted.zip", "converted.dex.conf").map {
                    ConvertedJavaGames.Node("$parent/$it", false) }
                else -> listOf(ConvertedJavaGames.Node("$parent/res.jar", false))
            }
        }, { ConvertedJavaGames.FileHash("a".repeat(64), 20) })
        assertEquals(listOf("$rootId/Ready"), requireNotNull(scanned).entries.map { it.directoryId })
    }

    @Test fun currentBytesAndInstallationAreRequiredAndForgettingPreservesNativeBytes() = runBlocking {
        check(context.packageName == "com.goldenageretro.launcher.proof")
        val prefs = context.getSharedPreferences("converted-java-games", Context.MODE_PRIVATE)
        val previous = prefs.getString(pkg, null)
        val folder = File(context.filesDir, "games/java-link-${UUID.randomUUID()}")
        assertTrue(folder.mkdirs())
        val original = File(folder, "Original.jar"); val native = File(folder, "Native-res.jar")
        val bytes = "Synthetic matching JAR bytes".toByteArray()
        original.writeBytes(bytes); native.writeBytes(bytes)
        val ownedTree = DocumentsContract.buildTreeDocumentUri("${context.packageName}.ownedfolders", "internal:")
        fun owned(file: File) = DocumentsContract.buildDocumentUriUsingTree(ownedTree,
            "internal:${folder.name}/${file.name}")
        val originalUri = owned(original)
        val resources = DocumentsContract.buildDocumentUriUsingTree(tree, "$rootId/Native/res.jar")
        val sha = hash(bytes)
        val index = requireNotNull(ConvertedJavaGames.index(tree,
            listOf(ConvertedJavaGames.Entry(sha, "$rootId/Native"))))
        val canRead: (Uri) -> Boolean = { it == tree }
        val bytesOf: suspend (Uri) -> ConvertedJavaGames.FileHash? = { uri ->
            when (uri) {
                originalUri -> ConvertedJavaGames.hash(context.contentResolver, originalUri)
                resources -> ConvertedJavaGames.hash(context.contentResolver, owned(native))
                else -> null
            }
        }
        try {
            assertTrue(ConvertedJavaGames.save(context, pkg, index, "fixture") { "fixture" })
            val record = prefs.getString(pkg, null)
            assertFalse(ConvertedJavaGames.save(context, pkg, index, "fixture") { "updated" })
            assertEquals(record, prefs.getString(pkg, null))
            assertNull(ConvertedJavaGames.read(context, pkg, "updated"))
            assertEquals(index, ConvertedJavaGames.read(context, pkg, "fixture"))
            assertNull(ConvertedJavaGames.resolve(context, pkg, "fixture", originalUri, { false }, bytesOf))
            val target = requireNotNull(ConvertedJavaGames.resolve(context, pkg, "fixture", originalUri,
                canRead, bytesOf))
            assertEquals("$rootId/Native", target.directoryId)
            assertTrue(ConvertedJavaGames.matches(context, target, canRead, bytesOf))
            native.writeText("Changed converted resources")
            assertFalse(ConvertedJavaGames.matches(context, target, canRead, bytesOf))
            assertNull(ConvertedJavaGames.resolve(context, pkg, "fixture", originalUri, canRead, bytesOf))
            assertTrue(ConvertedJavaGames.forget(context, pkg))
            assertNull(ConvertedJavaGames.currentDigest(context, pkg))
            assertTrue(native.exists()); assertTrue(original.readBytes().contentEquals(bytes))
        } finally {
            val edit = prefs.edit()
            if (previous == null) edit.remove(pkg) else edit.putString(pkg, previous)
            assertTrue(edit.commit())
            ConvertedJavaGames.read(context, pkg, "fixture")
            assertTrue(original.delete()); assertTrue(native.delete()); assertTrue(folder.delete())
        }
    }

    @Test fun hashingIsBoundedAndAnOversizedProviderFileCannotBeAccepted() = runBlocking {
        check(context.packageName == "com.goldenageretro.launcher.proof")
        val folder = File(context.filesDir, "games/java-bound-${UUID.randomUUID()}")
        assertTrue(folder.mkdirs())
        val file = File(folder, "Too-large.jar")
        val root = DocumentsContract.buildTreeDocumentUri("${context.packageName}.ownedfolders", "internal:")
        val uri = DocumentsContract.buildDocumentUriUsingTree(root, "internal:${folder.name}/${file.name}")
        try {
            RandomAccessFile(file, "rw").use { it.setLength(ConvertedJavaGames.MAX_JAR_BYTES + 1) }
            assertNull(ConvertedJavaGames.hash(context.contentResolver, uri))
        } finally { assertTrue(file.delete()); assertTrue(folder.delete()) }
    }

    @Test fun theTypedNativeRequestCannotRetargetAnotherSelectedJarOrEscapeTheGrantedRoot() {
        val sourceTree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Roms")
        val docId = "primary:Roms/Game.jar"
        val source = DocumentsContract.buildDocumentUriUsingTree(sourceTree, docId)
        for (routeId in listOf("j2me-loader.converted", "jl-mod.converted")) {
            val route = EmulatorRoutes.ALL.single { it.id == routeId }
            val target = ConvertedJavaGames.Target(route.packageName, tree, "$rootId/Native", source,
                "a".repeat(64), "b".repeat(64))
            fun intent(value: ConvertedJavaGames.Target?) = EmulatorRoutes.intent(route, sourceTree.toString(), docId,
                source, convertedJava = value, nativeGameName = "Displayed game title")
            val request = requireNotNull(intent(target))
            assertEquals("ru.playsoftware.j2meloader.config.ConfigActivity", request.component?.className)
            assertEquals(Intent.ACTION_VIEW, request.action)
            assertEquals(ConvertedJavaGames.nativePath(tree, target.directoryId), request.dataString)
            assertEquals("Displayed game title", request.getStringExtra("midletName"))
            assertTrue(request.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
            assertEquals(0, request.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            assertNull(request.clipData)
            assertNull(intent(null))
            assertNull(intent(target.copy(original = source.buildUpon().fragment("other").build())))
            assertNull(intent(target.copy(directoryId = "primary:Outside/Native")))
            assertNull(intent(target.copy(packageName = "org.example.app")))
        }
    }
}
