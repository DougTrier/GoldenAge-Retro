/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security


import android.content.ContextWrapper
import android.os.Process
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import org.junit.Assert.*

/** Isolated synthetic archive data; no key, ordinary database, user content or external path. */
internal class VaultArchiveFixture(session: UUID = UUID.randomUUID(), create: Boolean = true) : AutoCloseable {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    val sandbox = File(real.noBackupFilesDir, "vault-archive-test-$session")
    val context = object : ContextWrapper(real) { override fun getNoBackupFilesDir() = sandbox }
    val container = File(sandbox, "credential-vault/v2")
    val marker = File(sandbox, "nonsecret.marker")
    val retained = byteArrayOf(11, 37, 91)

    init {
        if (create) {
            mkdir(sandbox); mkdir(container.parentFile!!); mkdir(container)
            write(marker, retained)
        }
        check(sandbox.canonicalFile.parentFile == real.noBackupFilesDir.canonicalFile)
        val stat = Os.lstat(sandbox.path)
        check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
        assertArrayEquals(retained, marker.readBytes())
    }

    fun source(slot: VaultControlSlot, bytes: ByteArray? = retained): File {
        val entry = File(container, slot.fileName)
        if (slot.directory) { mkdir(entry); if (bytes != null) write(File(entry, "record.bin"), bytes) }
        else write(entry, checkNotNull(bytes))
        return entry
    }

    suspend fun observe(): VaultLayoutSnapshot = VaultJournalFixture.success(VaultJournal.inspectRecoveryLayout(context))
    suspend fun request(source: VaultControlSlot, archive: VaultControlSlot = VaultControlSlot.Retained0) =
        checkNotNull(VaultControlCapture.create(observe(), source, archive))

    override fun close() {
        VaultPreparationProbe.callback = null
        VaultPhaseProbe.callback = null
        VaultAllocationProbe.callback = null
        VaultPublicationProbe.callback = null
        VaultArchiveProbe.callback = null
        VaultObservationProbe.callback = null
        assertArrayEquals(retained, marker.readBytes())
        check(sandbox.canonicalFile.parentFile == real.noBackupFilesDir.canonicalFile)
        Files.walkFileTree(sandbox.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file); return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir); return FileVisitResult.CONTINUE
            }
        })
    }

    companion object {
        fun mkdir(file: File) { Os.mkdir(file.path, 448) }
        fun write(file: File, bytes: ByteArray) {
            FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
            Os.chmod(file.path, 384)
        }
    }
}
