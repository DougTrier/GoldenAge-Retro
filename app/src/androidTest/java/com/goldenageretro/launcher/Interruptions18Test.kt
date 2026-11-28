/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.keys.SteamGame
import com.goldenageretro.launcher.keys.SteamGamesCache
import com.goldenageretro.launcher.storage.OwnedDownloads
import com.goldenageretro.launcher.transfer.SharePendingLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Codex release re-audit 18, on the device: a new file in shared storage is kept once visible and removed only while
 * still pending (18-06); a pending recording row a stopped start never recorded carries Android's own expiry (18-08);
 * and a Steam games list is read only for the account it belongs to (18-07). The proof app's own rows and files, each
 * removed afterwards.
 */
@RunWith(AndroidJUnit4::class)
class Interruptions18Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver

    private fun pendingDownload(name: String) = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Goldenage/Interruptions18")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))

    /**
     * 18-06: after an uncertain publication (Android threw), a file whose row cannot be read is never deleted: its
     * cleanup stays recorded for a later sweep. A provider that answers no query, the proof app's ledger restored.
     */
    @Test fun anUncertainPublicationWithAnUnreadableRowIsKeptAndRecorded() {
        val own = Uri.parse("content://goldenage.proof.interruptions18/owned/${UUID.randomUUID()}")
        val backing = File(context.cacheDir, "interruptions18-" + UUID.randomUUID())
        var deletes = 0
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "text/plain"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
            override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor {
                check(uri == own && mode == "w")
                return android.os.ParcelFileDescriptor.open(backing, android.os.ParcelFileDescriptor.parseMode(mode))
            }
            override fun insert(uri: Uri, values: ContentValues?): Uri = own
            override fun update(uri: Uri, values: ContentValues?, selection: String?,
                selectionArgs: Array<out String>?): Int =
                if (values?.containsKey(MediaStore.MediaColumns.DISPLAY_NAME) == true) 1
                else throw IllegalStateException("acknowledgment lost18")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
                deletes++
                return 1
            }
        }
        provider.attachInfo(context, android.content.pm.ProviderInfo().apply { authority = own.authority })
        val wrapped = ContentResolver.wrap(provider)
        val fixture = object : ContextWrapper(context) {
            override fun getContentResolver(): ContentResolver = wrapped
            override fun getApplicationContext(): Context = this
        }
        val ledger = File(context.filesDir, "owned-downloads-pending.tsv")
        try {
            assertEquals(own, OwnedDownloads.insert(fixture, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "receipt.txt")
            }))
            assertFalse("not known to be published", OwnedDownloads.publish(fixture, own))
            assertEquals(OwnedDownloads.State.UNKNOWN, OwnedDownloads.settle(fixture, own))
            assertEquals("never deleted while its row cannot be read", 0, deletes)
            assertTrue("its cleanup stays recorded", ledger.readText().contains(own.toString()))
        } finally {
            backing.delete()
            SharePendingLedger.forContext(context, "owned-downloads-pending.tsv").finish(own.toString())
        }
    }

    /** 18-06: a pending file is ours to remove; a visible one is kept, never deleted by a cleanup after a failure. */
    @Test fun aVisibleFileIsKeptAndAPendingOneRemoved() {
        val pending = pendingDownload("pending-${UUID.randomUUID()}.txt")
        assertEquals(OwnedDownloads.State.PENDING, OwnedDownloads.state(resolver, pending))
        assertEquals(OwnedDownloads.State.ABSENT, OwnedDownloads.settle(resolver, pending))
        val shown = pendingDownload("shown-${UUID.randomUUID()}.txt")
        try {
            checkNotNull(resolver.openOutputStream(shown, "w")).use { it.write("whole".toByteArray()) }
            assertTrue(OwnedDownloads.publish(resolver, shown))
            assertEquals("a published file is never removed by a cleanup", OwnedDownloads.State.VISIBLE,
                OwnedDownloads.settle(resolver, shown))
            assertTrue("it is still there", OwnedDownloads.publish(resolver, shown))
        } finally {
            resolver.delete(shown, null, null)
        }
    }

    /** 18-08: a pending recording row nobody recorded is removed by Android itself: it carries an expiry. */
    @Test fun aPendingRecordingRowCarriesAndroidsExpiry() {
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val row = checkNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Interruptions18 ${UUID.randomUUID()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Goldenage/")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        try {
            val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
            val expires = checkNotNull(resolver.query(row, arrayOf(MediaStore.MediaColumns.DATE_EXPIRES), args, null))
                .use { cursor -> check(cursor.moveToFirst()); if (cursor.isNull(0)) null else cursor.getLong(0) }
            assertNotNull("Android gives a pending row an expiry", expires)
            val now = System.currentTimeMillis() / 1000
            assertTrue("it expires later, within about a week", expires!! > now && expires <= now + 8L * 24 * 3600)
        } finally {
            resolver.delete(row, null, null)
        }
    }

    @Test fun aNamedDownloadPublishesWithItsRequestedNameAndOriginalBytes() {
        val name = "Goldenage-Proof-" + UUID.randomUUID() + ".png"
        val uri = checkNotNull(OwnedDownloads.insert(context, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Goldenage/Interruptions18")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        try {
            val bytes = byteArrayOf(11, 28, 20, 26)
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
            assertTrue(OwnedDownloads.publish(context, uri))
            val columns = arrayOf(MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.IS_PENDING)
            checkNotNull(resolver.query(uri, columns, null, null, null)).use {
                assertTrue(it.moveToFirst())
                assertEquals(name, it.getString(0))
                assertEquals(0, it.getInt(1))
            }
            checkNotNull(resolver.openInputStream(uri)).use { assertTrue(bytes.contentEquals(it.readBytes())) }
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun aReservedPendingNameCanBeRecoveredBeforeItsUriWasRecorded() {
        val marker = "goldenage-pending-" + UUID.randomUUID()
        val file = File(context.cacheDir, "download-ledger-" + UUID.randomUUID())
        val first = SharePendingLedger(file) { 1L }
        assertTrue(first.begin(marker))
        val row = pendingDownload(marker)
        try {
            val restarted = SharePendingLedger(file) { 1L + SharePendingLedger.STALE_AFTER_MS }
            assertEquals(1, OwnedDownloads.sweep(context, restarted))
            assertEquals(OwnedDownloads.State.ABSENT, OwnedDownloads.state(resolver, row))
            assertFalse(file.exists())
        } finally {
            resolver.delete(row, null, null)
            file.delete()
        }
    }

    @Test fun aRefusedSignOutRecoversOnlyItsOwnUnreplacedList() {
        val root = File(context.cacheDir, "steam-signout-" + UUID.randomUUID()).apply { check(mkdir()) }
        val cache = SteamGamesCache(object : ContextWrapper(context) { override fun getFilesDir() = root })
        val old = listOf(SteamGame(181, "First", 1))
        val next = listOf(SteamGame(182, "Second", 2))
        try {
            assertTrue(cache.save(old, "first"))
            val previous = checkNotNull(cache.clearForSignOut("first"))
            assertTrue(cache.read("first").isEmpty())
            cache.restoreAfterRefusal(previous, "first")
            assertEquals(old, cache.read("first"))
            assertTrue(cache.save(next, "second"))
            cache.clearForSignOut("first")
            cache.restoreAfterRefusal(previous, "first")
            assertEquals(next, cache.read("second"))
        } finally { root.deleteRecursively() }
    }

    /** 18-07: one account's list is never read for another or for none; one kept with no account reads as before. */
    @Test fun aSteamListIsReadOnlyForItsAccount() {
        val root = File(context.cacheDir, "interruptions18-${UUID.randomUUID()}").apply { check(mkdirs()) }
        try {
            val cache = SteamGamesCache(object : ContextWrapper(context) { override fun getFilesDir(): File = root })
            val first = listOf(SteamGame(181, "First account's game", 1))
            assertTrue(cache.save(first, "76561190000000001"))
            assertEquals(first, cache.read("76561190000000001"))
            assertTrue("another account's", cache.read("76561190000000002").isEmpty())
            assertTrue("no account's", cache.read(null).isEmpty())
            assertTrue(cache.save(emptyList(), "76561190000000002"))
            assertTrue("a private second account replaces it", cache.read("76561190000000001").isEmpty())
            assertTrue(cache.save(first))
            assertEquals("a list kept with no account reads as before", first, cache.read("76561190000000002"))
            // A list from before lists named their account may be another account's: shown to none until a Refresh.
            File(root, "steam-owned.json").writeText(
                "[{\"appid\":181,\"name\":\"First account's game\",\"playtime_forever\":1}]")
            assertTrue("a list with no account named", cache.read("76561190000000002").isEmpty())
            assertTrue("a list with no account named, none signed in", cache.read(null).isEmpty())
            assertEquals("still there to be replaced", first, cache.readKept().games)
        } finally {
            root.deleteRecursively()
        }
    }
}
