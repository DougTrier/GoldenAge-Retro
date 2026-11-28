/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import com.goldenageretro.persistence.KeptAtomicFile

/** Positive empty evidence and a serialized rollback permit; absence/corruption never proves footage empty. */
internal object CaptureEmpty {
    private const val SEAL = "empty"
    private const val PERMIT = "empty-retiring"
    private const val MAGIC = 0x47434531
    private val sessionFiles = setOf("owner", "owner.new", "owner.bak", "empty", "empty.new", "empty.bak", "journal")
    private val journalFiles = setOf("samples", "committed", "committed.new", "committed.bak")
    /** What a recording stopped before its owner record was finished can hold. */
    private val startFiles = setOf("owner.new", "empty.new")
    private data class Permit(val session: File, val owner: CaptureMediaOwner)

    private fun exists(file: File): Boolean = try {
        Os.lstat(file.path)
        true
    } catch (error: ErrnoException) {
        if (error.errno != OsConstants.ENOENT) throw error
        false
    }

    private fun receipts(file: File) = listOf(file, File(file.path + ".new"), File(file.path + ".bak"))
        .filter { exists(it) }.onEach { check(OsConstants.S_ISREG(Os.lstat(it.path).st_mode)) }

    fun seal(session: File, owner: CaptureMediaOwner) = owner.saveOwnerFile(File(session, SEAL))

    /** The first encoded append cannot begin until its old empty authorization is durably revoked. */
    fun beforeSample(session: File, target: String) {
        val seal = File(session, SEAL)
        if (receipts(seal).isEmpty()) return
        check(session.parentFile?.name == "capture-recovery")
        check(OsConstants.S_ISDIR(Os.lstat(session.path).st_mode))
        check(CaptureMediaOwner.readOwnerFile(seal).uri.toString() == target)
        eraseReceipt(seal)
    }

    private fun eraseReceipt(file: File) {
        receipts(file)
        KeptAtomicFile(file).delete()
        check(receipts(file).isEmpty())
        CaptureRecoveryFiles.syncDirectory(checkNotNull(file.parentFile))
    }

    private val Context.emptyPermit: File get() = File(CaptureRecoveryFiles.root(this), PERMIT)

    private fun readPermit(context: Context): Permit? {
        val file = context.emptyPermit
        if (receipts(file).isEmpty()) return null
        receipts(file)
        return CaptureRecoveryFiles.read(file) {
            require(it.readInt() == MAGIC)
            val session = File(CaptureRecoveryFiles.root(context), it.readUTF())
            CaptureRecoveryFiles.verifySession(context, session, allowMissing = true)
            Permit(session, CaptureMediaOwner.readCaptureOwner(it))
        }
    }

    fun pendingSession(context: Context): File? = readPermit(context)?.session

    private fun preflight(session: File, owner: CaptureMediaOwner): Boolean {
        if (!exists(session)) return true
        val allowed = checkNotNull(session.list()).all { it in sessionFiles }
        if (allowed) {
            for (file in checkNotNull(session.listFiles())) {
                if (file.name == "journal") {
                    check(OsConstants.S_ISDIR(Os.lstat(file.path).st_mode))
                    check(checkNotNull(file.list()).all { it in journalFiles })
                    check(checkNotNull(file.listFiles()).all { OsConstants.S_ISREG(Os.lstat(it.path).st_mode) })
                } else check(OsConstants.S_ISREG(Os.lstat(file.path).st_mode))
            }
            val ownerFile = File(session, "owner")
            check(!exists(ownerFile) || CaptureMediaOwner.readOwnerFile(ownerFile) == owner)
        }
        val data = File(session, "journal/samples")
        return allowed && (!exists(data) || data.length() == 0L)
    }

    private fun positiveEmpty(session: File, owner: CaptureMediaOwner): Boolean {
        val seal = File(session, SEAL)
        val sealed = receipts(seal).isNotEmpty()
        check(!sealed || CaptureMediaOwner.readOwnerFile(seal) == owner)
        var empty = sealed
        val journal = File(session, "journal")
        val receipt = File(journal, "committed")
        if (exists(journal) && receipts(receipt).isNotEmpty()) {
            val checkpoint = CaptureJournal.inspect(journal)
            empty = checkpoint.target == owner.uri.toString() && checkpoint.bytes == 0L && checkpoint.samples == 0L &&
                checkpoint.firstVideoUs == -1L && checkpoint.lastVideoUs == -1L
        }
        return empty
    }

    /**
     * A recording stopped while it was being started, before its media row was recorded (the inventory sweep after
     * Codex's seventeenth re-audit): nothing in its folder but an owner record never finished. Nothing was encoded and
     * no row is named, so nothing is removed but the folder; a row it may have made stays pending until Android removes
     * it. The session is retired, so it never fails every later start. A session with an owner record, sealed or not,
     * is never this: an owner without positive proof of emptiness is preserved, as before. Whether [session] was such
     * a start, now retired.
     */
    private fun unstarted(context: Context, session: File, checkActive: () -> Unit): Boolean {
        if (!exists(session)) return false
        // Only an unfinished owner record (and a seal never finished), every one a plain file, checked before retiring.
        val names = checkNotNull(session.list())
        val plain = names.all { OsConstants.S_ISREG(Os.lstat(File(session, it).path).st_mode) }
        if (names.any { it !in startFiles } || !plain) return false
        checkActive()
        CaptureRecoveryFiles.retire(context, session)
        return true
    }

    /** Complete only a positively empty attempt; ordinary remux handles all other recordings. */
    fun finish(context: Context, session: File, failed: Boolean, checkActive: () -> Unit): Boolean {
        val pending = readPermit(context)
        if (pending != null && pending.session != session) return false
        CaptureRecoveryFiles.verifySession(context, session, allowMissing = pending != null)
        if (pending == null && unstarted(context, session, checkActive)) return true
        val owner = pending?.owner ?: CaptureMediaOwner.read(session)
        val empty = preflight(session, owner) && (pending != null || positiveEmpty(session, owner))
        if (empty) {
            val present = owner.emptyTargetPresent(context)
            if (present) owner.requireEmptyPending(context) else check(pending != null)
            checkActive()
            if (pending == null) CaptureRecoveryFiles.write(context.emptyPermit) {
                it.writeInt(MAGIC)
                it.writeUTF(session.name)
                owner.writeCaptureOwner(it)
            }
            CaptureRecovery.remember(context, false, empty = !failed)
            checkActive()
            check(preflight(session, owner))
            if (present) {
                owner.requireEmptyPending(context)
                check(context.contentResolver.delete(owner.uri, null, null) == 1)
            }
            if (exists(session)) CaptureRecoveryFiles.retire(context, session)
            eraseReceipt(context.emptyPermit)
        }
        return empty
    }
}
