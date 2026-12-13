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
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.goldenageretro.launcher.setup.hasPersistedControlsAccess
import com.goldenageretro.persistence.TreeGrantChanges
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

/** Read-only inspection snapshot of an emulator's controller file (INV-915). */
data class SafInspectResult(
    val primaryExists: Boolean,
    val origin: MappingOrigin,
    val classificationReason: String,
    val existingSizeBytes: Long,
    val existingSha256: String,
    val existingText: String?,
    val existingBytes: ByteArray? = null,
    internal val existingDocumentId: String? = null,
    internal val canMergeText: Boolean = false,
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

    fun persistAccess(context: Context, treeUri: Uri, spec: EmulatorMappingSpec, resultFlags: Int,
        beforeGrant: () -> Unit) {
        requireValidTarget(treeUri, spec)
        if (treeUri.pathSegments.size != 2 || treeUri.query != null || treeUri.fragment != null) {
            throw SecurityException("Expected the selected tree.")
        }
        val needed = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if ((resultFlags and needed) != needed) throw SecurityException("Read and write access are both required.")
        TreeGrantChanges.change(treeUri) {
            beforeGrant()
            context.contentResolver.takePersistableUriPermission(treeUri, needed)
            if (!context.hasPersistedControlsAccess(treeUri)) throw SecurityException("Folder access was not retained.")
        }
    }

    private val noCheckpoint: (String?, String) -> Unit = { _, _ -> }

    fun inspectReadOnly(context: Context, treeUri: Uri, spec: EmulatorMappingSpec): SafInspectResult =
        inspect(context, treeUri, spec, spec.primaryRelPath)

    /** The shared snapshot's primaryExists flag refers to the requested secondary file. */
    internal fun inspectSecondary(context: Context, treeUri: Uri, spec: EmulatorMappingSpec): SafInspectResult =
        inspect(context, treeUri, spec, spec.secondaryRelPath)

    private fun inspect(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        path: List<String>,
    ): SafInspectResult {
        requireValidTarget(treeUri, spec)
        val existingUri = findExistingFile(context, treeUri, path)
            ?: return SafInspectResult(false, MappingOrigin.ABSENT, "No mapping file exists yet", 0L, "", null)
        val bytes = readBounded(context, existingUri)
        val text = bytes.toString(Charsets.UTF_8)
        // Decoding can replace malformed bytes. UTF-16 without a BOM can also look like UTF-8 with NULs.
        val canMergeText = '\u0000' !in text && text.toByteArray(Charsets.UTF_8).contentEquals(bytes)
        val (origin, reason) = if (canMergeText) {
            EmulatorMappingProfiles.classifyConfigText(spec.id, text)
        } else {
            MappingOrigin.USER_CUSTOMIZED to "Unsupported controller file encoding"
        }
        return SafInspectResult(
            primaryExists = true,
            origin = origin,
            classificationReason = reason,
            existingSizeBytes = bytes.size.toLong(),
            existingSha256 = sha256Hex(bytes),
            existingText = text,
            existingBytes = bytes,
            existingDocumentId = DocumentsContract.getDocumentId(existingUri),
            canMergeText = canMergeText,
        )
    }

    private fun SafInspectResult.requireUnchanged(expected: String?) {
        if (expected != null && expected != existingSha256) {
            throw IOException("Controls changed since inspection. Please check them again.")
        }
    }

    /** A provider can expose the same document under several names, even in different folders. */
    private fun protectedBackups(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        primaryId: String?,
        secondaryId: String?,
    ): MutableSet<String> {
        if (primaryId != null && primaryId == secondaryId) throw IOException("Control files share a document.")
        val reserved = mutableSetOf<String>()
        val other = ControllerDestinations.otherPresetPath(spec)?.let { path ->
            findExistingFile(context, treeUri, path)?.let(DocumentsContract::getDocumentId)
        }
        if (other != null) {
            if (other == primaryId || other == secondaryId) throw IOException("RetroArch profiles share a document.")
            reserved.add(other)
        }
        val root = DocumentsContract.getTreeDocumentId(treeUri)
        val folder = findChildDocId(context, treeUri, root, BACKUP_DIR) ?: return reserved
        forEachChild(context, treeUri, folder) { id, _ ->
            if (id == other) throw IOException("A RetroArch profile shares a document with a backup.")
            reserved.add(id)
        }
        if (primaryId == folder || secondaryId == folder ||
            (primaryId != null && primaryId in reserved) || (secondaryId != null && secondaryId in reserved)
        ) {
            throw IOException("A control file shares a document with its backup.")
        }
        return reserved
    }

    private fun archive(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        fileName: String,
        snapshot: SafInspectResult,
        reserved: MutableSet<String>,
        otherId: String?,
        nowMs: Long,
        beforeWrite: (() -> Unit)?,
    ): String {
        val bytes = snapshot.existingBytes ?: throw IOException("Control file missing before backup.")
        val path = listOf(BACKUP_DIR, "${spec.id}-$nowMs-${snapshot.existingSha256}-$fileName.bak")
        val backup = writeAndVerify(
            context, treeUri, path, bytes, "application/octet-stream",
            expectedOriginal = "", protectedIds = reserved + listOfNotNull(snapshot.existingDocumentId, otherId),
            beforeWrite = beforeWrite,
        )
        reserved.add(backup.id)
        return path.joinToString("/")
    }

    /** Keep the user's secondary bytes before an explicitly confirmed replacement. */
    @Synchronized
    internal fun backupSecondary(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        inspectedSecondarySha256: String,
        beforeWrite: (() -> Unit)? = null,
    ): String {
        val secondary = inspectSecondary(context, treeUri, spec)
        secondary.requireUnchanged(inspectedSecondarySha256)
        val primaryId = findExistingFile(context, treeUri, spec.primaryRelPath)?.let(DocumentsContract::getDocumentId)
        val reserved = protectedBackups(context, treeUri, spec, primaryId, secondary.existingDocumentId)
        return archive(
            context, treeUri, spec, spec.secondaryRelPath.last(), secondary, reserved, primaryId,
            System.currentTimeMillis(), beforeWrite,
        )
    }

    /** Writes only the secondary profile and verifies that active controls stayed unchanged (INV-915). */
    @Synchronized
    fun applySecondaryProfile(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        profileContent: String,
        inspectedSecondarySha256: String? = null,
        beforeProfileWrite: (() -> Unit)? = null,
    ): SafWriteReceipt {
        requireWritablePreset(spec)
        val before = inspectReadOnly(context, treeUri, spec)
        val secondary = inspectSecondary(context, treeUri, spec)
        secondary.requireUnchanged(inspectedSecondarySha256)
        val reserved = protectedBackups(context, treeUri, spec, before.existingDocumentId, secondary.existingDocumentId)
        val written = writeAndVerify(
            context, treeUri, spec.secondaryRelPath, profileContent.toByteArray(Charsets.UTF_8), spec.mimeType,
            expectedOriginal = secondary.existingSha256,
            protectedIds = reserved + listOfNotNull(before.existingDocumentId),
            beforeWrite = beforeProfileWrite,
        )
        val after = inspectReadOnly(context, treeUri, spec)
        if (after.existingDocumentId == written.id || after.existingSha256 != before.existingSha256) {
            throw IOException("Active controls changed during setup. Review them before retrying.")
        }
        return SafWriteReceipt(
            writtenRelPath = spec.secondaryRelPath.joinToString("/"),
            writtenSha256 = written.digest,
            readbackVerified = true,
            backupRelPath = null,
            originalUntouched = true,
        )
    }

    /** Publish the verified backup location before either controller file can be truncated. */
    @Synchronized
    fun applyAndMakeDefaultWithBackup(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        secondaryContent: String,
        activeContent: String,
        nowMs: Long = System.currentTimeMillis(),
        inspectedSha256: String? = null,
        inspectedSecondarySha256: String? = null,
        beforeProfileWrite: (() -> Unit)? = null,
        beforePrimary: (backupRelPath: String?, activeSha256: String) -> Unit = noCheckpoint,
    ): SafWriteReceipt {
        requireWritablePreset(spec)
        val before = inspectReadOnly(context, treeUri, spec)
        before.requireUnchanged(inspectedSha256)
        val secondary = inspectSecondary(context, treeUri, spec)
        secondary.requireUnchanged(inspectedSecondarySha256)
        val reserved = protectedBackups(context, treeUri, spec, before.existingDocumentId, secondary.existingDocumentId)
        if (before.primaryExists && !before.canMergeText && spec.primaryRelPath.last().endsWith(".ini")) {
            throw IOException("Cannot safely merge the existing controller file encoding.")
        }
        val merged = EmulatorMappingProfiles.mergeIntoExistingConfig(spec.id, before.existingText, activeContent)
        val activeBytes = merged.toByteArray(Charsets.UTF_8)
        val secondaryBytes = secondaryContent.toByteArray(Charsets.UTF_8)
        requireBounded(activeBytes)
        requireBounded(secondaryBytes)
        val backupPath = if (before.primaryExists) {
            archive(
                context, treeUri, spec, spec.primaryRelPath.last(), before, reserved,
                secondary.existingDocumentId, nowMs, beforeProfileWrite,
            )
        } else {
            null
        }
        beforePrimary(backupPath, sha256Hex(activeBytes))
        inspectReadOnly(context, treeUri, spec).requireUnchanged(before.existingSha256)
        val preset = writeAndVerify(
            context, treeUri, spec.secondaryRelPath, secondaryBytes, spec.mimeType,
            expectedOriginal = secondary.existingSha256,
            protectedIds = reserved + listOfNotNull(before.existingDocumentId),
            beforeWrite = beforeProfileWrite,
        )
        val active = writeAndVerify(
            context, treeUri, spec.primaryRelPath, activeBytes, spec.mimeType,
            expectedOriginal = before.existingSha256, protectedIds = reserved + preset.id,
            beforeWrite = beforeProfileWrite,
        )
        inspectSecondary(context, treeUri, spec).requireUnchanged(preset.digest)
        return SafWriteReceipt(
            writtenRelPath = spec.primaryRelPath.joinToString("/"),
            writtenSha256 = active.digest,
            readbackVerified = true,
            backupRelPath = backupPath,
            originalUntouched = !before.primaryExists,
        )
    }

    private fun readVerifiedBackup(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        backupRelPath: String,
    ): Pair<Uri, ByteArray>? {
        requireValidTarget(treeUri, spec)
        val backupUri = findExistingFile(context, treeUri, backupRelPath.split('/')) ?: return null
        val backupBytes = readBounded(context, backupUri)
        if (!matchesBackup(spec, backupRelPath, backupBytes)) {
            throw IOException("The controls backup has changed or belongs to another emulator.")
        }
        return backupUri to backupBytes
    }

    /** Bind review to the actual bytes even for older backup names with no recorded digest. */
    @Synchronized
    internal fun backupDigest(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        backupRelPath: String,
    ): String? = readVerifiedBackup(context, treeUri, spec, backupRelPath)?.let { sha256Hex(it.second) }

    /** An inspected restore checkpoints the displaced primary before replacing it with the requested backup. */
    @Synchronized
    fun rollbackFromBackup(
        context: Context,
        treeUri: Uri,
        spec: EmulatorMappingSpec,
        backupRelPath: String,
        inspectedSha256: String? = null,
        beforeProfileWrite: (() -> Unit)? = null,
        beforePrimary: (backupRelPath: String?, activeSha256: String) -> Unit = noCheckpoint,
    ): Boolean {
        val (backupUri, backupBytes) = readVerifiedBackup(context, treeUri, spec, backupRelPath) ?: return false
        val before = inspectReadOnly(context, treeUri, spec)
        before.requireUnchanged(inspectedSha256)
        val secondaryId = findExistingFile(context, treeUri, spec.secondaryRelPath)
            ?.let(DocumentsContract::getDocumentId)
        val reserved = protectedBackups(context, treeUri, spec, before.existingDocumentId, secondaryId)
        val sourceId = DocumentsContract.getDocumentId(backupUri)
        if (sourceId !in reserved) throw IOException("The controls backup is no longer available.")
        val displaced = if (beforePrimary !== noCheckpoint && inspectedSha256 != null && before.primaryExists) {
            archive(
                context, treeUri, spec, spec.primaryRelPath.last(), before, reserved,
                secondaryId, System.currentTimeMillis(), beforeProfileWrite,
            )
        } else {
            null
        }
        beforePrimary(displaced, sha256Hex(backupBytes))
        writeAndVerify(
            context, treeUri, spec.primaryRelPath, backupBytes, spec.mimeType,
            expectedOriginal = before.existingSha256, protectedIds = reserved + listOfNotNull(secondaryId),
            beforeWrite = beforeProfileWrite,
        )
        return true
    }

    internal fun matchesBackup(spec: EmulatorMappingSpec, path: String, bytes: ByteArray): Boolean {
        val prefix = "$BACKUP_DIR/${spec.id}-"
        val suffix = "-${spec.primaryRelPath.last()}.bak"
        if (!path.startsWith(prefix) || !path.endsWith(suffix)) return false
        val stamp = path.removePrefix(prefix).removeSuffix(suffix)
        if (stamp.substringBefore('-').toLongOrNull() == null) return false
        // Original receipts used a timestamp alone. New receipts also bind the original bytes to the saved path.
        return '-' !in stamp || stamp.substringAfter('-') == sha256Hex(bytes)
    }

    private fun requireWritablePreset(spec: EmulatorMappingSpec) {
        if (ControllerDestinations.retroArch(spec) && ControllerDestinations.legacyLiveProfile(spec) == null) {
            throw SecurityException("The old live RetroArch profile is read-only.")
        }
    }

    private fun requireValidTarget(treeUri: Uri, spec: EmulatorMappingSpec) {
        if (!isBuiltInTarget(spec)) throw SecurityException("Unknown controller destination.")
        if (treeUri.scheme != "content" || !DocumentsContract.isTreeUri(treeUri) ||
            !isAuthorityAllowed(treeUri.authority, spec.providerAuthority)
        ) {
            throw SecurityException(
                "SAF authority mismatch: got=${treeUri.authority} expected=${spec.providerAuthority}"
            )
        }
        requireSafeSegments(spec.primaryRelPath)
        requireSafeSegments(spec.secondaryRelPath)
    }

    /** A caller may select the emulator, never arbitrary content beneath the granted tree. */
    internal fun isBuiltInTarget(spec: EmulatorMappingSpec): Boolean =
        ControllerDestinations.isKnown(spec)

    private fun requireSafeSegments(segments: List<String>) {
        if (segments.isEmpty() || segments.any { !isSafeSegment(it) }) {
            throw SecurityException("Unsafe relative path segment rejected: $segments")
        }
    }

    private data class VerifiedFile(val id: String, val digest: String)

    private fun writeAndVerify(
        context: Context,
        treeUri: Uri,
        relPath: List<String>,
        bytes: ByteArray,
        mimeType: String,
        expectedOriginal: String? = null,
        protectedIds: Set<String>,
        beforeWrite: (() -> Unit)? = null,
    ): VerifiedFile {
        requireSafeSegments(relPath)
        requireBounded(bytes)
        val parentDocId = ensureDirectories(context, treeUri, relPath.dropLast(1), protectedIds, beforeWrite)
        val fileName = relPath.last()
        val existingDocId = findChildDocId(context, treeUri, parentDocId, fileName)
        if (existingDocId != null && existingDocId in protectedIds) throw IOException("Aliased control file.")
        val existingUri = existingDocId?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it) }
        val original = existingUri?.let { readBounded(context, it) }
        if (expectedOriginal != null && expectedOriginal != original?.let(::sha256Hex).orEmpty()) {
            throw IOException("The file changed during setup. Check your controls and try again.")
        }
        val targetUri = existingUri ?: run {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            beforeWrite?.invoke()
            val created = DocumentsContract.createDocument(context.contentResolver, parentUri, mimeType, fileName)
                ?: throw IOException("DocumentsProvider refused creating $fileName")
            val createdId = verifiedCreation(context, treeUri, parentDocId, fileName, created)
            DocumentsContract.buildDocumentUriUsingTree(treeUri, createdId)
        }
        val id = DocumentsContract.getDocumentId(targetUri)
        if (id in protectedIds || id == parentDocId) throw IOException("Aliased control file.")
        val digest = replaceVerified(original, bytes, beforeWrite) { content ->
            context.contentResolver.openOutputStream(targetUri, "wt")?.use { out ->
                out.write(content)
                out.flush()
            } ?: throw IOException("Unable to open output stream for $fileName")
            readBounded(context, targetUri)
        }
        return VerifiedFile(id, digest)
    }

    private fun requireBounded(bytes: ByteArray) {
        if (bytes.size > MAX_CONFIG_READ_BYTES) throw IOException("Controller settings exceed the file size limit.")
    }

    /** SAF streams can truncate on open. Recover on write, flush, close and readback failures alike. */
    internal fun replaceVerified(
        original: ByteArray?,
        bytes: ByteArray,
        beforeWrite: (() -> Unit)? = null,
        writeAndRead: (ByteArray) -> ByteArray,
    ): String {
        requireBounded(bytes)
        val expected = sha256Hex(bytes)
        // Refusal must never open a stream, even to "restore" bytes we haven't changed. If the
        // actual write fails later, allow recovery of the original regardless of controller state.
        beforeWrite?.invoke()
        if (bytes.contentEquals(original)) return expected
        try {
            if (sha256Hex(writeAndRead(bytes)) != expected) throw IOException("Could not verify controller settings.")
            return expected
        } catch (failure: Exception) {
            if (original == null) throw failure
            try {
                if (!writeAndRead(original).contentEquals(original)) throw IOException("Recovery check failed.")
            } catch (recovery: Exception) {
                val error = IOException("Write and recovery failed. Check your controls and backups.", failure)
                error.addSuppressed(recovery)
                throw error
            }
            if (failure is CancellationException) throw failure
            throw IOException("Write failed. Previous controls restored.", failure)
        }
    }

    /** A shared-storage grant by itself is not evidence that the selected tree belongs to the emulator. */
    internal fun requireProfileFolder(context: Context, tree: Uri, spec: EmulatorMappingSpec) {
        requireValidTarget(tree, spec)
        if (!ControllerDestinations.acceptsRoot(spec, DocumentsContract.getTreeDocumentId(tree))) {
            throw MissingProfileFolder()
        }
        if (spec.tier == MappingDeliveryTier.TIER_2_SHARED_SAF) {
            val directory = spec.primaryRelPath.dropLast(1)
            if (findExistingFile(context, tree, directory) == null) throw MissingProfileFolder()
            // A generic SYSTEM folder is not enough. An initialized PSP tree can still be an old
            // copy. Only the native app can tell the player which Memory Stick is currently selected.
            if (EmulatorMappingProfiles.isPpsspp(spec.id) &&
                findExistingFile(context, tree, spec.primaryRelPath) == null &&
                findExistingFile(context, tree, directory + "ppsspp.ini") == null
            ) throw MissingProfileFolder()
            if (spec.id == "flycast" && findExistingFile(context, tree, listOf("emu.cfg")) == null &&
                findExistingFile(context, tree, spec.primaryRelPath) == null
            ) throw MissingProfileFolder()
        }
    }

    internal class MissingProfileFolder : IOException("Choose the emulator's existing data folder.")

    private fun findExistingFile(context: Context, treeUri: Uri, relPath: List<String>): Uri? {
        requireSafeSegments(relPath)
        var curDocId = DocumentsContract.getTreeDocumentId(treeUri)
        for (segment in relPath) {
            curDocId = findChildDocId(context, treeUri, curDocId, segment) ?: return null
        }
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, curDocId)
    }

    private fun verifiedCreation(
        context: Context, treeUri: Uri, parentId: String, name: String, created: Uri,
    ): String {
        if (created.scheme != "content" || created.authority != treeUri.authority ||
            (DocumentsContract.isTreeUri(created) &&
                DocumentsContract.getTreeDocumentId(created) != DocumentsContract.getTreeDocumentId(treeUri))
        ) throw IOException("The provider returned a different folder.")
        val id = DocumentsContract.getDocumentId(created)
        if (id.isNullOrBlank() || id == parentId ||
            findChildDocId(context, treeUri, parentId, name, exact = true) != id
        ) throw IOException("The provider did not create the requested control document.")
        return id
    }

    private fun ensureDirectories(
        context: Context, treeUri: Uri, dirs: List<String>, protectedIds: Set<String>,
        beforeWrite: (() -> Unit)?,
    ): String {
        val resolver = context.contentResolver
        var curDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val ancestors = mutableSetOf(curDocId)
        for (dir in dirs) {
            val existing = findChildDocId(context, treeUri, curDocId, dir)
            curDocId = if (existing != null) {
                existing
            } else {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, curDocId)
                beforeWrite?.invoke()
                val created = DocumentsContract.createDocument(resolver, parentUri, Document.MIME_TYPE_DIR, dir)
                    ?: throw IOException("Unable to create directory $dir")
                verifiedCreation(context, treeUri, curDocId, dir, created)
            }
            if (!ancestors.add(curDocId) || curDocId in protectedIds) throw IOException("Aliased control directory.")
        }
        return curDocId
    }

    private fun findChildDocId(
        context: Context, treeUri: Uri, parentDocId: String, name: String, exact: Boolean = false,
    ): String? {
        var match: String? = null
        forEachChild(context, treeUri, parentDocId) { id, display ->
            if (display.equals(name, ignoreCase = true)) {
                if (match != null || (exact && display != name)) throw IOException("Ambiguous control document name.")
                match = id
            }
        }
        return match
    }

    private fun forEachChild(
        context: Context, treeUri: Uri, parentDocId: String, visit: (String, String) -> Unit,
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)
        val children = context.contentResolver.query(childrenUri, projection, null, null, null)
            ?: throw IOException("Could not read the emulator folder.")
        children.use { cursor ->
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)
            ) {
                throw IOException("The emulator folder is unavailable. Try again.")
            }
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val display = cursor.getString(1)
                if (id.isNullOrBlank() || display.isNullOrBlank()) throw IOException("Incomplete control document.")
                visit(id, display)
            }
        }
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
