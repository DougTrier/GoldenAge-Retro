/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.security.MessageDigest

/** Read-only inspection snapshot of an emulator's controller file (INV-915). */
data class SafInspectResult(
    val primaryExists: Boolean,
    val origin: MappingOrigin,
    val classificationReason: String,
    val existingSizeBytes: Long,
    val existingSha256: String,
    val existingText: String?,
    val existingBytes: ByteArray? = null,
)

/** Cryptographic write receipt produced after readback SHA-256 verification (INV-915). */
data class SafWriteReceipt(
    val writtenRelPath: String,
    val writtenSha256: String,
    val readbackVerified: Boolean,
    val backupRelPath: String?,
    val originalUntouched: Boolean,
)

/**
 * Hardened Android Storage Access Framework vault for explicit user-consented controller delivery.
 *
 * Enforces:
 *  - INV-914: treeUri authority validation and strict path-segment traversal protection before any I/O.
 *  - INV-915: Stock vs custom classification, Ask-First non-destructive writes, SHA-256 backup & exact rollback.
 *  - Design Rule #15 & #16: bounded reads, standard Android MessageDigest("SHA-256"), zero ADB.
 */
internal object EmulatorSafVault {
    private const val BACKUP_DIR = "GoldenAge_Backups"
    private const val MAX_CONFIG_READ_BYTES = 512 * 1024
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    /** Rejects any path segment that could escape the granted SAF tree (INV-914). */
    fun isSafeSegment(segment: String): Boolean =
        segment.isNotBlank() &&
            segment != "." &&
            segment != ".." &&
            !segment.contains('/') &&
            !segment.contains('\\') &&
            !segment.contains('\u0000') &&
            !segment.contains("..")

    /** Verifies a user-selected SAF tree authority matches the expected DocumentsProvider (INV-914). */
    fun isAuthorityAllowed(treeAuthority: String?, expectedAuthority: String?): Boolean {
        if (expectedAuthority == null) return treeAuthority == EXTERNAL_STORAGE_AUTHORITY
        return treeAuthority == expectedAuthority
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun inspectReadOnly(context: Context, treeUri: Uri, spec: EmulatorMappingSpec): SafInspectResult {
        requireValidTarget(treeUri, spec)
        val existingUri = findExistingFile(context, treeUri, spec.primaryRelPath)
        if (existingUri == null) {
            return SafInspectResult(false, MappingOrigin.ABSENT, "No mapping file exists yet", 0L, "", null)
        }
        val bytes = readBounded(context, existingUri)
        val text = bytes.toString(Charsets.UTF_8)
        val (origin, reason) = EmulatorMappingProfiles.classifyConfigText(spec.id, text)
        return SafInspectResult(
            primaryExists = true,
            origin = origin,
            classificationReason = reason,
            existingSizeBytes = bytes.size.toLong(),
            existingSha256 = sha256Hex(bytes),
            existingText = text,
            existingBytes = bytes,
        )
    }

    /** Writes ONLY a secondary profile file; original active user config is 0-bytes untouched (INV-915). */
    fun applySecondaryProfile(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        profileContent: String,
    ): SafWriteReceipt {
        requireValidTarget(treeUri, spec)
        val before = inspectReadOnly(context, treeUri, spec)
        val targetBytes = profileContent.toByteArray(Charsets.UTF_8)
        val written = writeAndVerify(context, treeUri, spec.secondaryRelPath, targetBytes, spec.mimeType)
        val after = inspectReadOnly(context, treeUri, spec)
        val untouched = !before.primaryExists ||
            (after.primaryExists && after.existingSha256 == before.existingSha256)
        return SafWriteReceipt(
            writtenRelPath = spec.secondaryRelPath.joinToString("/"),
            writtenSha256 = written.first,
            readbackVerified = written.second,
            backupRelPath = null,
            originalUntouched = untouched,
        )
    }

    /**
     * Archives any existing primary config as a timestamped SHA-256 backup in `GoldenAge_Backups/` (INV-158)
     * AND writes the GoldenAge profile as secondary + active default, verifying readback SHA-256 (INV-915).
     */
    fun applyAndMakeDefaultWithBackup(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        secondaryContent: String,
        activeContent: String,
        nowMs: Long = System.currentTimeMillis(),
    ): SafWriteReceipt {
        requireValidTarget(treeUri, spec)
        val before = inspectReadOnly(context, treeUri, spec)
        var backupPath: String? = null
        if (before.primaryExists) {
            val origBytes = before.existingBytes
                ?: before.existingText?.toByteArray(Charsets.UTF_8)
                ?: throw IOException("Unable to read original config bytes for backup")
            val baseName = spec.primaryRelPath.last()
            val backupSegs = listOf(BACKUP_DIR, "${spec.id}-$nowMs-$baseName.bak")
            val (_, backupVerified) = writeAndVerify(context, treeUri, backupSegs, origBytes, "application/octet-stream")
            if (!backupVerified) {
                throw IOException("Backup SHA-256 verification failed; aborting write to protect user file")
            }
            backupPath = backupSegs.joinToString("/")
        }
        val (_, secondaryVerified) = writeAndVerify(
            context, treeUri, spec.secondaryRelPath,
            secondaryContent.toByteArray(Charsets.UTF_8), spec.mimeType,
        )
        if (!secondaryVerified) {
            throw IOException("Secondary profile SHA-256 readback verification failed")
        }
        val mergedActive = EmulatorMappingProfiles.mergeIntoExistingConfig(spec.id, before.existingText, activeContent)
        val (sha, verified) = writeAndVerify(
            context, treeUri, spec.primaryRelPath, mergedActive.toByteArray(Charsets.UTF_8), spec.mimeType
        )
        if (!verified) {
            backupPath?.let { runCatching { rollbackFromBackup(context, treeUri, spec, it) } }
            throw IOException("Primary profile SHA-256 readback verification failed; restored backup")
        }
        return SafWriteReceipt(
            writtenRelPath = spec.primaryRelPath.joinToString("/"),
            writtenSha256 = sha,
            readbackVerified = true,
            backupRelPath = backupPath,
            originalUntouched = !before.primaryExists,
        )
    }

    /** Restores the exact pre-change user config from its SHA-256 backup file (INV-915). */
    fun rollbackFromBackup(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        backupRelPath: String,
    ): Boolean {
        requireValidTarget(treeUri, spec)
        val backupSegs = backupRelPath.split('/').filter { it.isNotEmpty() }
        requireSafeSegments(backupSegs)
        val backupUri = findExistingFile(context, treeUri, backupSegs) ?: return false
        val backupBytes = readBounded(context, backupUri)
        val (_, verified) = writeAndVerify(context, treeUri, spec.primaryRelPath, backupBytes, spec.mimeType)
        return verified
    }

    private fun requireValidTarget(treeUri: Uri, spec: EmulatorMappingSpec) {
        if (!isAuthorityAllowed(treeUri.authority, spec.providerAuthority)) {
            throw SecurityException(
                "SAF authority mismatch: got=${treeUri.authority} expected=${spec.providerAuthority}"
            )
        }
        requireSafeSegments(spec.primaryRelPath)
        requireSafeSegments(spec.secondaryRelPath)
    }

    private fun requireSafeSegments(segments: List<String>) {
        if (segments.isEmpty() || segments.any { !isSafeSegment(it) }) {
            throw SecurityException("Unsafe relative path segment rejected: $segments")
        }
    }

    private fun writeAndVerify(
        context: Context,
        treeUri: Uri,
        relPath: List<String>,
        bytes: ByteArray,
        mimeType: String,
    ): Pair<String, Boolean> {
        requireSafeSegments(relPath)
        val expectedSha = sha256Hex(bytes)
        val parentDocId = ensureDirectories(context, treeUri, relPath.dropLast(1))
        val fileName = relPath.last()
        val existingDocId = findChildDocId(context, treeUri, parentDocId, fileName)
        val targetUri = if (existingDocId != null) {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, existingDocId)
        } else {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            DocumentsContract.createDocument(context.contentResolver, parentUri, mimeType, fileName)
                ?: throw IOException("DocumentsProvider refused creating $fileName")
        }
        context.contentResolver.openOutputStream(targetUri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw IOException("Unable to open output stream for $fileName")
        val readback = readBounded(context, targetUri)
        return expectedSha to (sha256Hex(readback) == expectedSha)
    }

    private fun findExistingFile(context: Context, treeUri: Uri, relPath: List<String>): Uri? {
        requireSafeSegments(relPath)
        var curDocId = DocumentsContract.getTreeDocumentId(treeUri)
        for (segment in relPath) {
            curDocId = findChildDocId(context, treeUri, curDocId, segment) ?: return null
        }
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, curDocId)
    }

    private fun ensureDirectories(context: Context, treeUri: Uri, dirs: List<String>): String {
        var curDocId = DocumentsContract.getTreeDocumentId(treeUri)
        for (dir in dirs) {
            val existing = findChildDocId(context, treeUri, curDocId, dir)
            curDocId = if (existing != null) {
                existing
            } else {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, curDocId)
                val created = DocumentsContract.createDocument(
                    context.contentResolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, dir
                ) ?: throw IOException("Unable to create directory $dir")
                DocumentsContract.getDocumentId(created)
            }
        }
        return curDocId
    }

    private fun findChildDocId(context: Context, treeUri: Uri, parentDocId: String, name: String): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        var caseInsensitiveMatch: String? = null
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val displayName = cursor.getString(1) ?: continue
                if (displayName == name) return cursor.getString(0)
                if (caseInsensitiveMatch == null && displayName.equals(name, ignoreCase = true)) {
                    caseInsensitiveMatch = cursor.getString(0)
                }
            }
        }
        return caseInsensitiveMatch
    }

    private fun readBounded(context: Context, uri: Uri): ByteArray {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open input stream for $uri")
        return stream.use { input ->
            val buf = ByteArray(8192)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_CONFIG_READ_BYTES) {
                    throw IOException("Emulator config exceeded bounded size limit ($MAX_CONFIG_READ_BYTES bytes)")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }
}
