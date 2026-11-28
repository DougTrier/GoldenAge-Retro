/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageOwner1013Test {
    private lateinit var scene: ImageScene1008
    private val created = mutableListOf<ImagePrepared1006>()

    @Before fun ownOwner1013() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-owner1013-mode"))
        scene = ImageScene1008()
    }
    @After fun releaseOwner1013() {
        try { created.forEach { it.discard() } }
        finally { if (::scene.isInitialized) scene.close() }
    }

    @Test fun openingFreezesMutableLookAndDoesNotStartPreparationOrPublication1013() {
        val backgrounds = scene.look.backdrops.toMutableMap()
        val properties = mutableMapOf("color.text" to "#EEF4FF")
        val input = input1013().copy(look = scene.look.copy(backdrops = backgrounds, overrides = properties))
        val owner = ImageOwner1013()
        val ticket = checkNotNull(owner.open(input))
        backgrounds.clear()
        properties.clear()
        assertEquals(scene.look.backdrops, ticket.input.look.backdrops)
        assertEquals("#EEF4FF", ticket.input.look.overrides["color.text"])
        assertTrue(owner.view is ImageInspecting1013)
        assertNull(owner.open(input))
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
        assertNull(owner.close())
    }

    @Test fun modalBackAllowsNewOccurrenceAndRejectsLateOldPreparation1013() {
        val owner = ImageOwner1013()
        val old = checkNotNull(owner.open(input1013()))
        assertTrue(owner.inspected(old, ImageOwnerSnapshot1013(ImageJournalMissing1007)))
        assertNull(owner.dismiss())
        val newer = checkNotNull(owner.open(input1013().copy(name = "Newer1013")))
        assertTrue(owner.inspected(newer, ImageOwnerSnapshot1013(ImageJournalMissing1007)))
        val late = ready1013(old)
        assertFalse(owner.prepared(old, ImageReady1006(late)))
        late.discard()
        assertSame(newer, (owner.view as ImagePreparing1013).ticket)
        assertTrue(owner.prepared(newer, ImageReady1006(ready1013(newer))))
        assertNotNull(owner.close())
    }

    @Test fun modeChangeTransfersOnlyOldCacheAndInvalidatesItsActions1013() {
        val owner = ImageOwner1013()
        val first = review1013(owner)
        assertNull(owner.mode(first, ImageMode1006.Original))
        val changed = checkNotNull(owner.mode(first, ImageMode1006.PngCopy))
        assertSame(first.prepared, changed.released)
        changed.released.discard()
        val copy = ready1013(changed.ticket)
        assertTrue(owner.prepared(changed.ticket, ImageReady1006(copy)))
        assertNull(owner.confirm(first))
        assertFalse(owner.prepared(first.ticket, ImageReady1006(first.prepared)))
        assertSame(copy, (owner.view as ImageReview1013).prepared)
        assertSame(copy, owner.close())
    }

    @Test fun confirmationIsSingleUseAndCloseCannotReleaseItsJobCache1013() {
        val owner = ImageOwner1013()
        val review = review1013(owner)
        val work = checkNotNull(owner.confirm(review))
        assertNull(owner.confirm(review))
        assertNull(owner.mode(review, ImageMode1006.PngCopy))
        assertNull(owner.close())
        assertArrayEquals(scene.source, bytes1013(checkNotNull(work.prepared)))
        assertNull(owner.open(input1013()))
        val saved = completed1013(checkNotNull(work.prepared))
        assertFalse(owner.finished(work, ImageSaved1008(saved), ImageOwnerSnapshot1013(ImageJournalLoaded1007(saved))))
        assertSame(ImageClosed1013, owner.view)
        checkNotNull(work.prepared).discard()
    }

    @Test fun closeBeforeConfirmationReturnsExactlyItsOwnReviewCache1013() {
        val owner = ImageOwner1013()
        val review = review1013(owner)
        assertSame(review.prepared, owner.close())
        assertNull(owner.close())
        assertNull(owner.confirm(review))
        review.prepared.discard()
    }

    @Test fun wrongModeOrSourceNeverBecomesTheReviewedImage1013() {
        for (wrongMode in listOf(true, false)) {
            val owner = ImageOwner1013()
            val ticket = checkNotNull(owner.open(input1013()))
            assertTrue(owner.inspected(ticket, ImageOwnerSnapshot1013(ImageJournalMissing1007)))
            val prepared = ready1013(if (wrongMode) ImageTicket1013(ticket.input.copy(mode = ImageMode1006.PngCopy))
                else ticket)
            val wrong = if (wrongMode) prepared else prepared.copy(source = prepared.source.copy(hash = "0".repeat(64)))
            assertFalse(owner.prepared(ticket, ImageReady1006(wrong)))
            assertTrue(owner.view is ImageRefusal1013)
            wrong.discard()
            assertNull(owner.close())
        }
    }

    @Test fun anotherOperationsSavedResultCannotAcknowledgeThisConfirmation1013() {
        val owner = ImageOwner1013()
        val work = checkNotNull(owner.confirm(review1013(owner)))
        val invalid = completed1013(checkNotNull(work.prepared)).copy(phase = ImageJournalPhase1007.Confirmed,
            imageUri = null, creditsUri = null)
        assertFalse(imageSavedMatches1013(work, invalid))
        val other = scene.ready()
        val foreign = completed1013(other)
        assertTrue(owner.finished(work, ImageSaved1008(foreign),
            ImageOwnerSnapshot1013(ImageJournalLoaded1007(foreign))))
        val status = owner.view as ImageStatus1013
        assertEquals(ImageFailed1008, status.outcome)
        assertEquals(ImageJournalBlocked1007, status.snapshot.read)
        assertArrayEquals(scene.source, bytes1013(other))
        checkNotNull(work.prepared).discard()
        owner.dismiss()
        val live = checkNotNull(owner.confirm(review1013(owner)))
        val provider = ImageStoreFault1008()
        val publisher = ImagePublisher1008(scene.context, provider)
        val actual = publisher.confirm(checkNotNull(live.prepared)) as ImageSaved1008
        assertTrue(owner.finished(live, actual, ImageOwnerSnapshot1013(ImageJournalLoaded1007(foreign))))
        val acknowledged = owner.view as ImageStatus1013
        assertEquals(actual, acknowledged.outcome)
        assertEquals(ImageJournalLoaded1007(actual.record), acknowledged.snapshot.read)
        checkNotNull(live.prepared).discard()
        val continuation = checkNotNull(owner.operate(acknowledged, ImageOperation1013.Continue))
        assertFalse(imageSavedMatches1013(continuation,
            actual.record.copy(imageUri = "content://media/external_primary/downloads/5015")))
        val continued = publisher.continueConfirmed(actual.record)
        assertEquals(actual, continued)
        assertTrue(owner.finished(continuation, continued,
            ImageOwnerSnapshot1013(ImageJournal1007(scene.context).read())))
        assertEquals(actual, (owner.view as ImageStatus1013).outcome)
        assertEquals(2, provider.rows.size)
        owner.close()
    }

    @Test fun discardFenceSeparatesRemovalFromPublicationAndCompletedRetirement1013() {
        val record = imageRecord1008(scene.ready())
        val snapshot = ImageOwnerSnapshot1013(ImageJournalBlocked1007,
            ImageRecoveryView1009("fenced1013", emptyList(), true), discardFence = true, discardRecord = record)
        val owner = ImageOwner1013()
        val ticket = checkNotNull(owner.open(input1013(), inspectOnly = true))
        assertFalse(owner.inspected(ticket, snapshot))
        val status = owner.view as ImageStatus1013
        assertNull(owner.operate(status, ImageOperation1013.Continue))
        assertNull(owner.operate(status, ImageOperation1013.Remove))
        assertNotNull(owner.operate(status, ImageOperation1013.ResumeRemoval))
        assertNull(owner.operate(status, ImageOperation1013.ResumeRemoval))
        val completed = completed1013(scene.ready())
        val done = ImageOwnerSnapshot1013(ImageJournalLoaded1007(completed))
        assertFalse(done.permits(ImageOperation1013.Remove))
        assertTrue(done.permits(ImageOperation1013.Retire))
        assertFalse(done.copy(discardFence = true, discardRecord = completed).permits(ImageOperation1013.ResumeRemoval))
        owner.close()
    }

    @Test fun historyAndRecreationOnlyInspectAndNeverQueueAnotherAction1013() {
        val owner = ImageOwner1013()
        val ticket = checkNotNull(owner.open(input1013(), inspectOnly = true))
        assertFalse(owner.inspected(ticket, ImageOwnerSnapshot1013(ImageJournalMissing1007)))
        val old = owner.view as ImageStatus1013
        assertNull(owner.dismiss())
        val newer = checkNotNull(owner.open(input1013()))
        assertFalse(owner.inspected(newer, ImageOwnerSnapshot1013(ImageJournalBlocked1007)))
        assertNull(owner.operate(old, ImageOperation1013.Refresh))
        assertTrue(owner.view is ImageStatus1013)
        assertEquals(ImageJournalMissing1007, ImageJournal1007(scene.context).read())
        owner.close()
    }

    @Test fun acceptedJobDrainsThroughPublisherAndFinallyAfterOwnerDisposal1013() = runBlocking {
        val owner = ImageOwner1013()
        val work = checkNotNull(owner.confirm(review1013(owner)))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        lateinit var tasks: ImageOwnerTasks1013
        var acknowledged = true
        main1013 {
            tasks = ImageOwnerTasks1013()
            assertTrue(tasks.launch {
                try {
                    entered.complete(Unit)
                    release.await()
                    val result = withContext(Dispatchers.IO) {
                        ImagePublisher1008(scene.context, ImageStoreFault1008()).confirm(checkNotNull(work.prepared))
                    }
                    assertTrue(result is ImageSaved1008)
                    acknowledged = owner.finished(work, result,
                        ImageOwnerSnapshot1013(ImageJournal1007(scene.context).read()))
                } finally {
                    withContext(Dispatchers.IO) { checkNotNull(work.prepared).discard() }
                    finished.complete(Unit)
                }
            })
        }
        try {
            withTimeout(5_000) { entered.await() }
            main1013 {
                assertNull(owner.close())
                tasks.stopAfterAcceptedJobs()
                assertTrue(tasks.active)
                assertFalse(tasks.launch { error("late1013") })
            }
            assertArrayEquals(scene.source, bytes1013(checkNotNull(work.prepared)))
        } finally {
            release.complete(Unit)
            withTimeout(10_000) { finished.await() }
            main1013 { assertFalse(tasks.active) }
        }
        assertFalse(acknowledged)
        assertSame(ImageClosed1013, owner.view)
        assertEquals(ImageJournalPhase1007.Completed,
            (ImageJournal1007(scene.context).read() as ImageJournalLoaded1007).record.phase)
    }

    private fun input1013() = ImageInput1006("Owner1013", "Exporter1008", "Notes1008", scene.look,
        LookScope955(setOf("backdrop.BOTH")))
    private fun ready1013(ticket: ImageTicket1013): ImagePrepared1006 =
        ((prepareImage1006(scene.context, ticket.input) as ImageReady1006).prepared).also { created += it }
    private fun review1013(owner: ImageOwner1013): ImageReview1013 {
        val ticket = checkNotNull(owner.open(input1013()))
        assertTrue(owner.inspected(ticket, ImageOwnerSnapshot1013(ImageJournalMissing1007)))
        assertTrue(owner.prepared(ticket, ImageReady1006(ready1013(ticket))))
        return owner.view as ImageReview1013
    }
    private fun completed1013(prepared: ImagePrepared1006) = imageRecord1008(prepared).copy(
        phase = ImageJournalPhase1007.Completed, imageUri = "content://media/external_primary/downloads/5013",
        creditsUri = "content://media/external_primary/downloads/5014")
    private fun bytes1013(prepared: ImagePrepared1006) =
        ByteArrayOutputStream().also(prepared.output.blob::copyVerifiedTo).toByteArray()
    private fun main1013(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
}
