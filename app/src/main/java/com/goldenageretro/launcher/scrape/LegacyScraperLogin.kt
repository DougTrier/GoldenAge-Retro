/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.KeyStore
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Read-only migration source; never creates an alias or writes login material. */
internal class LegacyScraperLogin(context: Context, private val alias: String) {
    private val directory = context.noBackupFilesDir
    private val file = File(directory, FILE)
    private val next = File(directory, "$FILE.next")

    class Source(val sealed: ByteArray, val plain: ByteArray) : AutoCloseable {
        val operation: UUID = UUID.nameUUIDFromBytes(MessageDigest.getInstance("SHA-256").digest(sealed))
        override fun close() { plain.fill(0); sealed.fill(0) }
        override fun toString() = "LegacyCredentialSource"
    }

    fun read(): CredentialResult<Source> = try { readOwned() }
        catch (_: GeneralSecurityException) { CredentialResult.Failure(CredentialFailure.ReauthenticationRequired) }
        catch (_: IOException) { CredentialResult.Failure(CredentialFailure.OutcomeUnknown) }
        catch (_: ErrnoException) { CredentialResult.Failure(CredentialFailure.OutcomeUnknown) }
        catch (_: SecurityException) { CredentialResult.Failure(CredentialFailure.TemporarilyUnavailable) }

    private fun readOwned(): CredentialResult<Source> {
        val bytes = raw() ?: return if (exists(next)) CredentialResult.Failure(CredentialFailure.RecoveryRequired)
            else CredentialResult.Absent
        try {
            val key = keys().getKey(alias, null) as? SecretKey
                ?: return CredentialResult.Failure(CredentialFailure.ReauthenticationRequired)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV))
            val plain = cipher.doFinal(bytes, IV, bytes.size - IV)
            if (LoginPayload.decode(plain) == null) {
                plain.fill(0)
                return CredentialResult.Failure(CredentialFailure.ReauthenticationRequired)
            }
            return CredentialResult.Success(Source(bytes.copyOf(), plain))
        } finally { bytes.fill(0) }
    }

    private fun raw(): ByteArray? {
        val descriptor = try { Os.open(file.path,
            OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK, 0) }
        catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return null
            throw IOException("Legacy credential unavailable")
        }
        return try { FileInputStream(descriptor).use { stream ->
            val stat = Os.fstat(descriptor)
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size !in (IV + 16 + 3).toLong()..(LoginPayload.MAX + IV + 16).toLong()) {
                throw IOException("Legacy credential invalid")
            }
            val bytes = ByteArray(stat.st_size.toInt())
            try {
                var offset = 0
                while (offset < bytes.size) {
                    val count = stream.read(bytes, offset, bytes.size - offset)
                    if (count <= 0) throw IOException("Legacy credential incomplete")
                    offset += count
                }
                if (stream.read() != -1) throw IOException("Legacy credential changed")
                bytes
            } catch (error: IOException) { bytes.fill(0); throw error }
        } } finally { Os.close(descriptor) }
    }

    /** Only after vault verification or durable Forget history. No alias/file sweeping. */
    fun cleanupNeeded(): Boolean = exists(file) || exists(next) || keys().containsAlias(alias)

    /** Deletes only the fixed owned legacy artifacts, never an unexpected directory/link. */
    fun remove(expected: ByteArray? = null) {
        if (expected != null) {
            val actual = raw() ?: throw IOException("Legacy credential changed")
            try {
                if (!MessageDigest.isEqual(expected, actual)) throw IOException("Legacy credential changed")
            } finally { actual.fill(0) }
        }
        removeFile(file); removeFile(next)
        val descriptor = Os.open(directory.path,
            OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK, 0)
        try {
            if (!OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) throw IOException("Legacy directory invalid")
            Os.fsync(descriptor)
        } finally { Os.close(descriptor) }
        keys().deleteEntry(alias)
        if (keys().containsAlias(alias)) throw IOException("Legacy key cleanup incomplete")
    }
    private fun removeFile(target: File) {
        if (!exists(target)) return
        if (!OsConstants.S_ISREG(Os.lstat(target.path).st_mode)) throw IOException("Legacy credential invalid")
        Os.remove(target.path)
    }
    private fun exists(target: File): Boolean = try { Os.lstat(target.path); true }
        catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) false else throw IOException("Legacy credential unavailable")
        }
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    companion object {
        const val FILE = "screenscraper.login"
        const val ALIAS = "goldenage.screenscraper.login"
        private const val IV = 12
    }
}
