/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DurableFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var namespace: String
    private lateinit var root: File
    private lateinit var files: DurableFiles
    private val bytes = ByteArray(150_003) { (it % 251).toByte() }

    @Before fun setup() = runBlocking {
        namespace = "file-test-${UUID.randomUUID()}"
        root = File(context.noBackupFilesDir, namespace)
        files = DurableFiles.open(context, namespace)
    }

    @After fun cleanup() {
        check(requireNotNull(root.parentFile).canonicalFile == context.noBackupFilesDir.canonicalFile)
        check(root.name.startsWith("file-test-"))
        // Files.walk does not follow symbolic links. Only this synthetic test's root is removed.
        Files.walk(root.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
    }

    private suspend inline fun <reified T : Throwable> fails(block: () -> Unit) {
        try { block(); fail("Expected ${T::class.java.simpleName}") } catch (error: Throwable) {
            if (error !is T) throw error
        }
    }

    private fun hash(value: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(value)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun publishesExactBytesAndVerifiesAfterReopen() = runBlocking {
        val original = bytes.copyOf()
        val staged = files.stage(UUID.randomUUID(), ByteArrayInputStream(bytes), bytes.size.toLong())
        val published = files.publish(staged)
        assertEquals(ContentIdentity(hash(bytes), bytes.size.toLong()), published.content)
        assertArrayEquals(original, bytes)
        val reopened = DurableFiles.open(context, namespace)
        assertEquals(published, reopened.verifyPublished(published.content))
        assertArrayEquals(original, File(root, "objects/${published.content.sha256}/original.blob").readBytes())
        assertEquals(0, File(root, "staging").list()!!.size)
    }

    @Test fun identicalImportsReuseAnImmutableObjectWithoutReplacement() = runBlocking {
        val first = files.publish(files.stage(UUID.randomUUID(), ByteArrayInputStream(bytes), bytes.size.toLong()))
        val destination = File(root, "objects/${first.content.sha256}/original.blob")
        val inode = Os.lstat(destination.path).st_ino
        val second = files.publish(files.stage(UUID.randomUUID(), ByteArrayInputStream(bytes), bytes.size.toLong()))
        assertEquals(first, second)
        assertEquals(inode, Os.lstat(destination.path).st_ino)
        assertEquals(1, File(root, "objects").list()!!.size)
    }

    @Test fun mismatchedExistingObjectIsNotOverwritten() = runBlocking {
        val staged = files.stage(UUID.randomUUID(), ByteArrayInputStream(bytes), bytes.size.toLong())
        val directory = File(root, "objects/${staged.content.sha256}").also { check(it.mkdir()) }
        val destination = File(directory, "original.blob")
        val corrupt = ByteArray(bytes.size) { 7 }
        destination.writeBytes(corrupt)
        fails<FileIdentityMismatch> { files.publish(staged) }
        assertArrayEquals(corrupt, destination.readBytes())
        assertTrue(File(root, "staging/${staged.operationId}.bundle/original.blob").exists())
    }

    @Test fun streamFailureLeavesOnlyRecoverablePrivateStaging() = runBlocking {
        val operation = UUID.randomUUID()
        val broken = object : InputStream() {
            private var reads = 0
            override fun read(): Int = if (++reads <= 80_000) 9 else throw IOException("Synthetic input failure")
        }
        fails<IOException> { files.stage(operation, broken, 100_000) }
        assertEquals(0, File(root, "objects").list()!!.size)
        assertTrue(File(root, "staging/$operation.part").exists())
        files.discardStage(operation)
        assertFalse(File(root, "staging/$operation.part").exists())
    }

    @Test fun byteLimitRejectsBeforePublicationAndPreservesPriorObject() = runBlocking {
        val previous = files.publish(files.stage(UUID.randomUUID(), ByteArrayInputStream(bytes), bytes.size.toLong()))
        fails<FileLimitExceeded> { files.stage(UUID.randomUUID(), ByteArrayInputStream(bytes), 40) }
        assertEquals(previous, files.verifyPublished(previous.content))
        assertEquals(1, File(root, "objects").list()!!.size)
    }

    @Test fun abandonedStagesConsumeTheBoundedCapacityUntilExplicitlyDiscarded() = runBlocking {
        val operations = (1..4).map { UUID.randomUUID() }
        operations.forEach { files.stage(it, ByteArrayInputStream(byteArrayOf(1)), 1) }
        fails<FileWorkBusy> { files.stage(UUID.randomUUID(), ByteArrayInputStream(byteArrayOf(2)), 1) }
        files.discardStage(operations.first())
        val recovered = files.stage(UUID.randomUUID(), ByteArrayInputStream(byteArrayOf(3)), 1)
        assertEquals(1L, recovered.content.bytes)
    }

    @Test fun cancelledImportDoesNotPublishAndReleasesStreamSlot() = runBlocking {
        val operation = UUID.randomUUID()
        val cancelled = async {
            val taskContext = coroutineContext
            val source = object : InputStream() {
                override fun read(): Int { taskContext.cancel(); return 1 }
            }
            files.stage(operation, source, 100_000)
        }
        try { cancelled.await(); fail("Expected cancellation") } catch (_: CancellationException) { }
        assertEquals(0, File(root, "objects").list()!!.size)
        files.discardStage(operation)
        assertEquals(1L, files.stage(UUID.randomUUID(), ByteArrayInputStream(byteArrayOf(3)), 1).content.bytes)
    }

    @Test fun traversalAndSymlinkDestinationsAreRejectedWithoutTouchingTarget() = runBlocking {
        fails<IllegalArgumentException> { DurableFiles.open(context, "../escape") }
        val outside = File(root, "target.txt").also { it.writeText("preserve") }
        val staged = files.stage(UUID.randomUUID(), ByteArrayInputStream(bytes), bytes.size.toLong())
        Os.symlink(outside.path, File(root, "objects/${staged.content.sha256}").path)
        fails<android.system.ErrnoException> { files.publish(staged) }
        val record = UUID.randomUUID()
        Os.symlink(outside.path, File(root, "journals/$record.record").path)
        fails<IllegalStateException> { files.writeJournal(record, byteArrayOf(9)) }
        assertEquals("preserve", outside.readText())
    }

    @Test fun reopenedStagingRequiresExpectedContentBeforePublication() = runBlocking {
        val operation = UUID.randomUUID()
        val staged = files.stage(operation, ByteArrayInputStream(bytes), bytes.size.toLong())
        val reopened = DurableFiles.open(context, namespace)
        fails<FileIdentityMismatch> { reopened.resumeStage(operation, staged.content.copy(bytes = 3)) }
        val resumed = reopened.resumeStage(operation, staged.content)
        assertEquals(PublishedBlob(staged.content), reopened.publish(resumed))
    }

    @Test fun journalIsAtomicAndUnpublishedTemporaryFileNeverBecomesCurrent() = runBlocking {
        val operation = UUID.randomUUID()
        assertNull(files.readJournal(operation))
        files.writeJournal(operation, "previous".toByteArray())
        File(root, "journals/${UUID.randomUUID()}.tmp").writeText("interrupted replacement")
        val reopened = DurableFiles.open(context, namespace)
        assertEquals("previous", String(reopened.readJournal(operation)!!))
        fails<IllegalArgumentException> { reopened.writeJournal(operation, ByteArray(16 * 1024 + 1)) }
        assertEquals("previous", String(reopened.readJournal(operation)!!))
        reopened.writeJournal(operation, "next".toByteArray())
        assertEquals("next", String(reopened.readJournal(operation)!!))
    }

    @Test fun publishedBytesRecoverEvenIfJournalStillDescribesReadyStage() = runBlocking {
        val operation = UUID.randomUUID()
        val staged = files.stage(operation, ByteArrayInputStream(bytes), bytes.size.toLong())
        val pending = "ready:${staged.content.sha256}:${staged.content.bytes}".toByteArray()
        files.writeJournal(operation, pending)
        files.publish(staged) // Simulated interruption before the future database reference transaction.
        val reopened = DurableFiles.open(context, namespace)
        assertArrayEquals(pending, reopened.readJournal(operation))
        assertEquals(PublishedBlob(staged.content), reopened.verifyPublished(staged.content))
        // Verifying bytes does not select artwork or remove any prior user setting.
    }

    @Test fun interruptedDirectoryAssemblyCanResumeWithoutReplacingAnObject() = runBlocking {
        val operation = UUID.randomUUID()
        val staged = files.stage(operation, ByteArrayInputStream(bytes), bytes.size.toLong())
        check(File(root, "staging/$operation.bundle").mkdir()) // Cut between mkdir and move.
        val reopened = DurableFiles.open(context, namespace)
        val recovered = reopened.resumeStage(operation, staged.content)
        assertEquals(PublishedBlob(staged.content), reopened.publish(recovered))
    }

    @Test fun journalPressureCannotEvictExistingRecoveryRecords() = runBlocking {
        val previous = UUID.randomUUID()
        files.writeJournal(previous, "preserve".toByteArray())
        repeat(63) { files.writeJournal(UUID.randomUUID(), byteArrayOf(1)) }
        fails<FileWorkBusy> { files.writeJournal(UUID.randomUUID(), byteArrayOf(2)) }
        assertEquals("preserve", String(files.readJournal(previous)!!))
        files.writeJournal(previous, "recovered".toByteArray())
        assertEquals("recovered", String(files.readJournal(previous)!!))
        assertEquals(64, File(root, "journals").list()!!.size)
    }

    @Test fun discardCannotRemoveAnActivelyWritingStage() = runBlocking {
        val operation = UUID.randomUUID()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val source = object : InputStream() {
            private var first = true
            override fun read(): Int {
                if (!first) return -1
                first = false
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return 4
            }
        }
        val writer = async(Dispatchers.IO) { files.stage(operation, source, 1) }
        try {
            withContext(Dispatchers.IO) { check(entered.await(5, TimeUnit.SECONDS)) }
            fails<FileWorkBusy> { files.discardStage(operation) }
        } finally { release.countDown() }
        assertEquals(1L, files.publish(writer.await()).content.bytes)
    }
}
