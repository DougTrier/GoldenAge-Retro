/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import android.os.Build
import android.system.Os
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** No public provider or user data: every path is inside this proof-owned UUID/canary tree. */
@RunWith(AndroidJUnit4::class)
class ImageJournal1007Test {
    private lateinit var root: File
    private lateinit var context: Context
    private val canary = byteArrayOf(10, 7, 20, 26)
    private val directory get() = File(root, "image-exports")
    private val base get() = File(directory, "active.json")
    private fun journal() = ImageJournal1007(context)

    @Before fun ownJournal1007() {
        val real = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-journal1007-mode"))
        root = File(real.cacheDir, "image-journal1007-" + UUID.randomUUID())
        check(root.mkdir())
        File(root, "canary").writeBytes(canary)
        context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = root
        }
    }

    @After fun releaseJournal1007() {
        if (!::root.isInitialized) return
        assertTrue(root.name.startsWith("image-journal1007-"))
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
        assertArrayEquals(canary, File(root, "canary").readBytes())
        check(root.deleteRecursively())
    }

    @Test fun confirmedReceiptReopensThroughEveryPhase1007() {
        assertEquals(ImageJournalMissing1007, journal().read())
        assertFalse(directory.exists())
        var record = record1007()
        assertTrue(journal().create(record))
        for (phase in ImageJournalPhase1007.entries.drop(1)) {
            val next = record.copy(phase = phase,
                imageUri = if (phase >= ImageJournalPhase1007.ImageInserted) item1007(1) else null,
                creditsUri = if (phase >= ImageJournalPhase1007.CreditsInserted) item1007(2) else null)
            assertTrue(journal().advance(record, next))
            assertEquals(ImageJournalLoaded1007(next), journal().read())
            assertTrue(journal().advance(next, next))
            record = next
        }
    }

    @Test fun duplicateOrUnconfirmedCreatePreservesReceipt1007() {
        val first = record1007()
        assertFalse(journal().create(first.copy(phase = ImageJournalPhase1007.Staged)))
        assertFalse(directory.exists())
        assertTrue(journal().create(first))
        val bytes = base.readBytes()
        assertFalse(journal().create(record1007()))
        assertArrayEquals(bytes, base.readBytes())
    }

    @Test fun staleExpectedAndChangedPlanCannotAdvance1007() {
        val first = record1007()
        assertTrue(journal().create(first))
        val staged = first.copy(phase = ImageJournalPhase1007.Staged)
        assertTrue(journal().advance(first, staged))
        val bytes = base.readBytes()
        assertFalse(journal().advance(first, staged))
        assertFalse(journal().advance(staged, staged.copy(plan = record1007().plan)))
        assertFalse(journal().advance(staged, staged.copy(phase = ImageJournalPhase1007.Completed)))
        assertArrayEquals(bytes, base.readBytes())
    }

    @Test fun itemBindingsAreFixedPrimaryOwnedItemSyntax1007() {
        val first = record1007()
        assertTrue(journal().create(first))
        val staged = first.copy(phase = ImageJournalPhase1007.Staged)
        assertTrue(journal().advance(first, staged))
        for (uri in listOf("content://media/external_primary/downloads", item1007(0),
            "content://foreign/external_primary/downloads/1", item1007(1) + "?x=1",
            "content://media/external_primary/downloads/9999999999999999999")) {
            assertFalse(journal().advance(staged,
                staged.copy(phase = ImageJournalPhase1007.ImageInserted, imageUri = uri)))
        }
        val image = staged.copy(phase = ImageJournalPhase1007.ImageInserted, imageUri = item1007(1))
        assertTrue(journal().advance(staged, image))
        assertFalse(journal().advance(image, image.copy(phase = ImageJournalPhase1007.CreditsInserted,
            imageUri = item1007(3), creditsUri = item1007(2))))
        assertFalse(journal().advance(image,
            image.copy(phase = ImageJournalPhase1007.CreditsInserted, creditsUri = item1007(1))))
        assertEquals(ImageJournalLoaded1007(image), journal().read())
    }

    @Test fun malformedUnknownDuplicateAndCoercedRecordsStayBlocked1007() {
        check(directory.mkdir())
        val valid = String(ImageJournalCodec1007.encode(record1007()), Charsets.UTF_8)
        val variants = listOf("{}", valid.replace("\"imageExportJournalVersion\":1", "\"imageExportJournalVersion\":2"),
            valid.replace("\"imageExportJournalVersion\":1", "\"imageExportJournalVersion\":\"1\""),
            valid.dropLast(1) + ",\"extra\":true}", valid.dropLast(1) + ",\"phase\":\"Confirmed\"}")
        for (text in variants) blockedBytes1007(text.toByteArray(Charsets.UTF_8))
        blockedBytes1007(byteArrayOf(0xc3.toByte(), 0x28))
        blockedBytes1007(ByteArray(IMAGE_JOURNAL_BYTES1007 + 1) { 32 })
        check(base.delete() && directory.delete())
        directory.writeBytes(canary)
        assertEquals(ImageJournalBlocked1007, journal().read())
        assertFalse(journal().create(record1007()))
        assertArrayEquals(canary, directory.readBytes())
    }

    @Test fun protectedCreditBytesCannotChangeOrLoseAssociation1007() {
        val first = record1007()
        val plan = first.plan
        val wrongBytes = plan.copy(creditBase64 = Base64.encodeToString("{}".toByteArray(), Base64.NO_WRAP))
        val wrongImage = plan.copy(image = plan.image.copy(sha256 = "c".repeat(64)))
        val wrongSource = plan.copy(sourceHash = "d".repeat(64))
        for (changed in listOf(wrongBytes, wrongImage, wrongSource))
            assertFalse(journal().create(first.copy(plan = changed)))
        assertFalse(directory.exists())
        assertTrue(journal().create(first))
    }

    @Test fun symbolicAndHardLinkedReceiptIsPreserved1007() {
        check(directory.mkdir())
        val target = File(root, "target").apply { writeBytes(ImageJournalCodec1007.encode(record1007())) }
        val bytes = target.readBytes()
        Os.symlink(target.path, base.path)
        assertEquals(ImageJournalBlocked1007, journal().read())
        assertFalse(journal().create(record1007()))
        assertArrayEquals(bytes, target.readBytes())
        check(base.delete())
        imageJournalHostLink1007(root, target, base)
        assertEquals(ImageJournalBlocked1007, journal().read())
        assertFalse(journal().create(record1007()))
        assertEquals(2L, Os.lstat(target.path).st_nlink)
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun symbolicReceiptCannotReadOrChangeTarget1007() {
        check(directory.mkdir())
        val target = File(root, "target").apply { writeBytes(ImageJournalCodec1007.encode(record1007())) }
        val bytes = target.readBytes()
        Os.symlink(target.path, base.path)
        assertEquals(ImageJournalBlocked1007, journal().read())
        assertFalse(journal().create(record1007()))
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun unfinishedSidecarsAreNeverRecoveredOrOverwrittenImplicitly1007() {
        val first = record1007()
        assertTrue(journal().create(first))
        val original = base.readBytes()
        for (suffix in listOf(".new", ".bak")) {
            val sidecar = File(base.path + suffix).apply { writeBytes(canary) }
            assertEquals(ImageJournalBlocked1007, journal().read())
            assertFalse(journal().advance(first, first.copy(phase = ImageJournalPhase1007.Staged)))
            assertArrayEquals(canary, sidecar.readBytes())
            assertArrayEquals(original, base.readBytes())
            check(sidecar.delete())
        }
    }

    @Test fun lateRenameFailureNeverAcknowledges1007() {
        val files = ImageJournalFiles1007(root) {
            check(base.mkdir())
            File(base, "retained").writeBytes(canary)
        }
        files.createDirectory()
        assertFalse(files.write(ImageJournalCodec1007.encode(record1007())))
        assertArrayEquals(canary, File(base, "retained").readBytes())
        assertEquals(ImageJournalBlocked1007, journal().read())
    }

    @Test fun concurrentJournalInstancesAdmitExactlyOneConfirmation1007() {
        val start = CountDownLatch(1)
        val wins = AtomicInteger()
        val failures = AtomicInteger()
        val threads = List(2) { Thread {
            try { start.await(); if (journal().create(record1007())) wins.incrementAndGet() }
            catch (_: Exception) { failures.incrementAndGet() }
        }.apply { start() } }
        start.countDown()
        threads.forEach { it.join(5_000); assertFalse(it.isAlive) }
        assertEquals(0, failures.get())
        assertEquals(1, wins.get())
        assertTrue(journal().read() is ImageJournalLoaded1007)
    }

    private fun blockedBytes1007(bytes: ByteArray) {
        base.writeBytes(bytes)
        assertEquals(ImageJournalBlocked1007, journal().read())
        assertFalse(journal().create(record1007()))
        assertArrayEquals(bytes, base.readBytes())
    }

    private fun record1007(): ImageJournalRecord1007 {
        val id = UUID.randomUUID().toString().replace("-", "")
        val imageHash = "a".repeat(64)
        val sourceHash = "b".repeat(64)
        val credit = JSONObject().put("artifactType", "goldenage-image-credits").put("imageCreditsVersion", 1)
            .put("name", "Generated1007").put("element", "backdrop.BOTH").put("mode", "Original")
            .put("mimeType", "image/png").put("width", 8).put("height", 4).put("imageSha256", imageHash)
            .put("sourceSha256", sourceHash)
            .put("attribution", LookCredits897("Synthetic1007", "Protected1007").toJson())
            .toString().toByteArray(Charsets.UTF_8)
        val creditHash = imageHex1006(java.security.MessageDigest.getInstance("SHA-256").digest(credit))
        val plan = ImageJournalPlan1007(id, id, "backdrop.BOTH", sourceHash, ImageMode1006.Original,
            ImageJournalArtifact1007("Generated1007-$id.png", "image/png", 123, imageHash),
            ImageJournalArtifact1007("Generated1007-$id.credits.json", "application/json",
                credit.size.toLong(), creditHash),
            Base64.encodeToString(credit, Base64.NO_WRAP))
        return ImageJournalRecord1007(plan)
    }
    private fun item1007(id: Long) = "content://media/external_primary/downloads/$id"
}

/** Only the disposable emulator's host seeds this otherwise sandbox-forbidden fixture. Reader stays app UID. */
private fun imageJournalHostLink1007(root: File, target: File, linked: File) {
    val real = InstrumentationRegistry.getInstrumentation().targetContext
    assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-journal1007-link-host"))
    assertTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
    val marker = File(real.cacheDir, "image-journal1007-link-request.json")
    check(!marker.exists())
    val hash = imageHex1006(java.security.MessageDigest.getInstance("SHA-256").digest(target.readBytes()))
    marker.writeText(JSONObject().put("root", root.name).put("targetSha256", hash).toString())
    try {
        val deadline = android.os.SystemClock.elapsedRealtime() + JOURNAL_LINK_WAIT1007
        while (!linked.exists() && android.os.SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(JOURNAL_LINK_POLL1007)
        assertTrue("Host must seed the exact owned hard link", linked.exists())
        assertEquals(Os.stat(target.path).st_ino, Os.stat(linked.path).st_ino)
        assertEquals(Os.stat(target.path).st_dev, Os.stat(linked.path).st_dev)
        assertEquals(Process.myUid(), Os.stat(linked.path).st_uid)
    } finally { check(marker.delete()) }
}

private const val JOURNAL_LINK_WAIT1007 = 30_000L
private const val JOURNAL_LINK_POLL1007 = 25L
