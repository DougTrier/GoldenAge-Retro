/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ContentValues
import android.content.ContextWrapper
import androidx.core.net.toUri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream

/** Actual provider evidence, only exact generated nonce/owner/folder rows are collected or removed. */
@RunWith(AndroidJUnit4::class)
class ImageMedia1008Test {
    private lateinit var scene: ImageScene1008
    private lateinit var store: ImageMediaStore1008
    private val expected = mutableListOf<ImageJournalArtifact1007>()

    @Before fun ownMedia1008() { scene = ImageScene1008(); store = ImageMediaStore1008(scene.context) }
    @After fun releaseMedia1008() {
        if (!::scene.isInitialized) return
        try {
            for (artifact in expected) {
                for (row in store.find(artifact.name)) {
                    assertTrue(imageOwned1008(row, artifact, store.owner))
                    assertEquals(1, scene.context.contentResolver.delete(row.uri.toUri(), null, null))
                }
                assertTrue(store.find(artifact.name).isEmpty())
            }
        } finally { scene.close() }
    }

    @Test fun actualImageAndProtectedCreditsArePublishedWithExactBytes1008() {
        val prepared = scene.ready()
        val planned = imageRecord1008(prepared)
        expected += listOf(planned.plan.image, planned.plan.credits)
        assertTrue(expected.all { store.find(it.name).isEmpty() })
        val trace = ImageMediaTrace1008(store)
        val outcome = ImagePublisher1008(scene.context, trace).confirm(prepared)
        val detail = "Actual publisher needs Saved: " + outcome + "; imageRows=" + store.find(planned.plan.image.name) +
            "; creditRows=" + store.find(planned.plan.credits.name) + "; verifyTrace=" + trace.events
        assertTrue(detail, outcome is ImageSaved1008)
        val saved = outcome as ImageSaved1008
        assertEquals(ImageJournalPhase1007.Completed, saved.record.phase)
        val image = checkNotNull(saved.record.imageUri)
        val credits = checkNotNull(saved.record.creditsUri)
        assertFalse(checkNotNull(store.row(image)).pending)
        assertFalse(checkNotNull(store.row(credits)).pending)
        assertArrayEquals(scene.source, read1008(image))
        val creditBytes = ByteArrayOutputStream().also(prepared.credits::copyVerifiedTo).toByteArray()
        assertArrayEquals(creditBytes, read1008(credits))
        assertTrue(store.verified(image, saved.record.plan.image))
        assertTrue(store.verified(credits, saved.record.plan.credits))
        assertEquals(ImageSaved1008(saved.record),
            ImagePublisher1008(scene.context, store).continueConfirmed(saved.record))
        assertTrue(expected.all { store.find(it.name).size == 1 })
    }

    @Test fun pendingRemovalRechecksMetadataAndPreservesPublishedFiles1011() {
        val empty = imageRecord1008(scene.ready()).plan.image
        expected += empty
        val emptyUri = checkNotNull(store.insert(empty))
        assertTrue(store.removePending1011(emptyUri, empty))
        assertEquals(null, store.row(emptyUri))
        val prepared = scene.ready()
        val image = imageRecord1008(prepared).plan.image
        expected += image
        val uri = checkNotNull(store.insert(image))
        store.write(uri, image, prepared.output.blob)
        val original = read1008(uri)
        try {
            assertEquals(1, scene.context.contentResolver.update(uri.toUri(), ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, image.name + ".changed")
            }, null, null))
            assertFalse(store.removePending1011(uri, image))
            assertArrayEquals(original, read1008(uri))
            assertEquals(1, scene.context.contentResolver.update(uri.toUri(), ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, image.name)
                put(MediaStore.Downloads.MIME_TYPE, image.mime)
            }, null, null))
            val race = ImageDeleteRace1011(scene.context.contentResolver, uri.toUri()) {
                assertEquals(1, scene.context.contentResolver.update(uri.toUri(), ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, image.name + ".raced")
                }, null, null))
            }
            val racedContext = object : ContextWrapper(scene.context) {
                override fun getContentResolver() = race.resolver
            }
            assertFalse(ImageMediaStore1008(racedContext).removePending1011(uri, image))
            assertEquals(1, race.calls)
            assertArrayEquals(original, read1008(uri))
        } finally {
            if (store.row(uri) != null) {
                assertEquals(1, scene.context.contentResolver.update(uri.toUri(), ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, image.name)
                    put(MediaStore.Downloads.MIME_TYPE, image.mime)
                }, null, null))
            }
        }
        assertTrue(store.removePending1011(uri, image))
        assertEquals(null, store.row(uri))
        val published = scene.ready()
        val artifact = imageRecord1008(published).plan.image
        expected += artifact
        val publicUri = checkNotNull(store.insert(artifact))
        store.write(publicUri, artifact, published.output.blob)
        assertTrue(store.publish(publicUri, artifact))
        val publicBytes = read1008(publicUri)
        assertFalse(store.removePending1011(publicUri, artifact))
        assertArrayEquals(publicBytes, read1008(publicUri))
        assertFalse(checkNotNull(store.row(publicUri)).pending)
    }

    @Test fun shorterPendingWriteTruncatesOnlyItsExactNewRow1008() {
        val prepared = scene.ready(ImageMode1006.PngCopy)
        val artifact = imageRecord1008(prepared).plan.image
        expected += artifact
        val uri = checkNotNull(store.insert(artifact))
        val resolver = scene.context.contentResolver
        resolver.openFileDescriptor(uri.toUri(), "w")!!.use { handle ->
            ParcelFileDescriptor.AutoCloseOutputStream(handle).use { it.write(ByteArray(4_096) { 42 }) }
        }
        assertEquals(4_096, read1008(uri).size)
        store.write(uri, artifact, prepared.output.blob)
        val bytes = ByteArrayOutputStream().also(prepared.output.blob::copyVerifiedTo).toByteArray()
        assertArrayEquals(bytes, read1008(uri))
        assertTrue(store.verified(uri, artifact))
        assertTrue(checkNotNull(store.row(uri)).pending)
        val foreignMetadata = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, artifact.name + ".changed")
        }
        assertEquals(1, resolver.update(uri.toUri(), foreignMetadata, null, null))
        try {
            assertFalse(store.publish(uri, artifact))
            assertArrayEquals(bytes, read1008(uri))
        } finally {
            assertEquals(1, resolver.update(uri.toUri(), ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, artifact.name)
                put(MediaStore.Downloads.MIME_TYPE, artifact.mime)
            }, null, null))
        }
    }

    private fun read1008(uri: String): ByteArray = scene.context.contentResolver.openInputStream(uri.toUri())!!
        .use { it.readBytes() }
}
