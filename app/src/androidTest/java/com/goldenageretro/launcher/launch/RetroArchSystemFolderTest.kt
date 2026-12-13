/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RetroArchSystemFolderTest {
    private val arm = "com.retroarch.aarch64"
    private val legacy = "com.retroarch.ra32"
    private val external = "com.android.externalstorage.documents"
    private val user = RetroArchCoreAccessContract.userOf(Process.myUid())
    private fun tree(id: String, authority: String = "$arm.documents"): Uri =
        DocumentsContract.buildTreeDocumentUri(authority, id)

    private fun withIsolatedOwners(test: (Context) -> Unit) {
        val real = InstrumentationRegistry.getInstrumentation().targetContext
        val owner = "grant-owners-${UUID.randomUUID()}"
        val files = mutableSetOf<String>()
        val isolated = object : ContextWrapper(real) {
            override fun getPackageName() = owner
            override fun getContentResolver(): ContentResolver = error("Unexpected grant or provider check")
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val file = "$owner-$name"
                files += file
                return real.getSharedPreferences(file, Context.MODE_PRIVATE)
            }
        }
        try {
            test(isolated)
        } finally {
            files.forEach { real.deleteSharedPreferences(it) }
        }
    }

    @Test fun systemFolderOwnershipUsesOnlyTheExactSavedTree() = withIsolatedOwners { context ->
        val prefs = context.getSharedPreferences("retroarch-system-folder", Context.MODE_PRIVATE)
        val uri = tree("primary:RetroArch/system", external)
        assertFalse(RetroArchSystemFolder.ownsReadGrant(context, uri))
        assertTrue(prefs.edit().putString("tree", uri.toString()).commit())
        assertTrue(RetroArchSystemFolder.ownsReadGrant(context, uri))
        for (unrelated in listOf(
            tree("primary:RetroArch", external), tree("primary:RetroArch/system/PSX", external),
            tree("primary:RetroArch/system", "another.documents"), tree("1234-ABCD:RetroArch/system", external),
            tree("primary:ROMs", external), tree("primary:Games/converted", external),
        )) assertFalse(RetroArchSystemFolder.ownsReadGrant(context, unrelated))
        assertEquals(uri.toString(), prefs.getString("tree", null))
    }

    @Test fun javaOwnershipRecognizesEitherEditionWithoutChangingItsActiveIndex() = withIsolatedOwners { context ->
        val roots = listOf("primary:J2ME-Loader/converted", "primary:JL-Mod/converted")
        val editions = ConvertedJavaGames.PACKAGES.toList()
        assertEquals(roots.size, editions.size)
        val stored = editions.zip(roots).map { (pkg, root) ->
            val uri = tree(root, external)
            val entry = ConvertedJavaGames.Entry("b".repeat(64), "$root/Native")
            val index = checkNotNull(ConvertedJavaGames.index(uri, listOf(entry)))
            assertFalse(ConvertedJavaGames.ownsReadGrant(context, uri))
            assertTrue(ConvertedJavaGames.save(context, pkg, index, "fixture") { "fixture" })
            pkg to index
        }
        stored.forEach { (pkg, index) ->
            assertTrue(ConvertedJavaGames.ownsReadGrant(context, index.tree))
            assertFalse(RetroArchSystemFolder.ownsReadGrant(context, index.tree))
            assertEquals(index.digest, ConvertedJavaGames.currentDigest(context, pkg))
        }
        assertFalse(ConvertedJavaGames.ownsReadGrant(context, tree("primary:ROMs/converted", external)))
        assertTrue(ConvertedJavaGames.forget(context, editions.first()))
        assertFalse(ConvertedJavaGames.ownsReadGrant(context, tree(roots.first(), external)))
        assertTrue(ConvertedJavaGames.ownsReadGrant(context, tree(roots.last(), external)))
        assertTrue(ConvertedJavaGames.forget(context, editions.last()))
    }

    @Test fun unreadableOwnerRecordsConservePlausibleGrants() = withIsolatedOwners { context ->
        val converted = tree("primary:J2ME-Loader/converted", external)
        val prefs = context.getSharedPreferences("retroarch-system-folder", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putInt("tree", 1).commit())
        assertTrue(RetroArchSystemFolder.ownsReadGrant(context, converted))
        assertTrue(prefs.edit().putString("tree", "broken").commit())
        assertTrue(RetroArchSystemFolder.ownsReadGrant(context, converted))
        val links = context.getSharedPreferences("converted-java-games", Context.MODE_PRIVATE)
        assertTrue(links.edit().putString(ConvertedJavaGames.PACKAGES.last(), "{").commit())
        assertTrue(ConvertedJavaGames.ownsReadGrant(context, converted))
        assertFalse(ConvertedJavaGames.ownsReadGrant(context, tree("primary:Games/PSP", external)))
    }

    @Test fun ordinaryGameFoldersNeverReadTheConvertedGameIndex() {
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                error("Non-converted game folders cannot own a converted game link")
        }
        for (uri in listOf(
            tree("primary:ROMs", external), tree("1234-ABCD:Roms/Nintendo 64", external),
            tree("primary:J2ME-Loader/converted/Native", external), tree("primary:Games/converted2", external),
            tree("primary:J2ME-Loader/converted", "another.documents"),
        )) assertFalse(ConvertedJavaGames.ownsReadGrant(context, uri))
    }

    @Test fun wrongPurposeOrMalformedSelectionCannotTouchGrantsOrTheExistingSystemFolder() {
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getContentResolver(): ContentResolver = error("Attempted to retain the wrong grant")
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                error("Attempted to replace a previously selected system folder")
        }
        val home = "/data/user/$user/$arm"
        val custom = tree("$home/custom")
        for (uri in listOf(
            tree(home), tree("$home/cores"), tree("$home/autoconfig/android"),
            tree("/mnt/expand/volume/user/$user/$legacy/cores", "$legacy.documents"),
            tree("/data/user/${user + 1}/$arm/custom"), tree("/data/user/$user/$legacy/custom"),
            tree("$home/custom/../cores"), tree("root", "org.dolphinemu.dolphinemu.user"),
            DocumentsContract.buildDocumentUriUsingTree(custom, "$home/custom"),
            custom.buildUpon().query("ignored").build(),
            custom.buildUpon().fragment("ignored").build(),
            Uri.parse("file:///tmp/system"),
        )) {
            assertFalse(uri.toString(), RetroArchSystemFolder.set(context, uri))
        }
    }

    @Test fun customSystemFoldersNeedNeitherTheDefaultNameNorTheDefaultProvider() {
        for (uri in listOf(
            tree("primary:RetroArch/system", "com.android.externalstorage.documents"),
            tree("external:Custom firmware/cores", "com.android.externalstorage.documents"),
            tree("root", "another.documents"),
            tree("/storage/emulated/$user/Custom"),
            tree("/data/user/$user/$arm/custom firmware"),
            tree("/mnt/expand/volume/user/$user/$legacy/cores2", "$legacy.documents"),
        )) {
            assertTrue(uri.toString(), RetroArchSystemFolder.accepts(uri))
        }
    }
}
