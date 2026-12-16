/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * IMP-06.06 T01, the source half (baseline 513): shipping code has no path that could write a game source. Instrumented
 * tests hash real files before and after scans; this pins the boundary they rely on, so a later change that adds a write
 * fails here on the host before any device run. Observational: it reads source files and changes nothing.
 *
 * A reviewed future exception (for example File Transfer's scoped new-file creation) must be named in [ALLOWED] with
 * its file and exact text; it never widens to a whole module.
 */
class ScanSourceReadOnlyBoundaryTest {
    private val root: File? = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "settings.gradle.kts").exists() }

    private fun shipping(): List<File> = SHIPPING.flatMap { module ->
        File(requireNotNull(root), module).walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
    }

    private fun offendersInText(name: String, text: String, rule: Regex): List<String> {
        val lines = text.lines()
        val approved = ALLOWED.filter { it.first == name }.map { it.second }.toMutableList()
        return rule.findAll(text).mapNotNull { match ->
            val startLine = text.substring(0, match.range.first).count { it == '\n' }
            val endLine = text.substring(0, match.range.last + 1).count { it == '\n' }
            val span = lines.subList(startLine, (endLine + 1).coerceAtMost(lines.size)).joinToString("\n")
            // Each document writer is pinned to one full statement in one file, never a substring or wildcard.
            val allowed = if (rule == DOCUMENT_WRITE) approved.remove(span.trim()) else approved.any { it in span }
            if (!allowed) "$name:${startLine + 1}: ${lines[startLine].trim()}" else null
        }.toList()
    }

    private fun offenders(files: List<File>, rule: Regex): List<String> = files.flatMap { file ->
        val name = file.relativeTo(requireNotNull(root)).invariantSeparatorsPath
        offendersInText(name, file.readText(), rule)
    }

    /** Regression: multiline and parenthesized-arg openFileDescriptor(..., "w") calls cannot bypass WRITE_MODE. */
    @Test fun multilineWriteModeIsDetected() {
        val sample = """
            val pfd = resolver.openFileDescriptor(
                uri.toUri(),
                "w",
            )
            val pfd2 = resolver.openFileDescriptor(DocumentsContract.buildDocumentUriUsingTree(tree, id), "rw")
        """.trimIndent()
        val found = offendersInText("synthetic/Sample.kt", sample, WRITE_MODE)
        assertTrue(
            "multiline and parenthesized write-mode calls must both be flagged: $found",
            found.size == 2 && "synthetic/Sample.kt:1:" in found[0] && "synthetic/Sample.kt:5:" in found[1],
        )
    }

    @Test fun approvedWriteIsLimitedToOneExactCallInItsReviewedFile() {
        val name = "app/src/main/java/com/goldenageretro/launcher/appearance/AppearancePicturesAndPackages.kt"
        val line = "resolver.openOutputStream(uri, \"w\")?.use {"
        assertTrue(offendersInText(name, line, DOCUMENT_WRITE).isEmpty())
        val extraWrite = "$line resolver.openOutputStream(other)"
        assertTrue(offendersInText(name, extraWrite, DOCUMENT_WRITE).isNotEmpty())
        assertTrue(offendersInText(name, "$line\n$line", DOCUMENT_WRITE).size == 1)
        assertTrue(offendersInText(name, line.replace("uri", "source"), DOCUMENT_WRITE).size == 1)
        assertTrue(offendersInText(SOURCE_READERS.first(), line, DOCUMENT_WRITE).size == 1)
    }

    /** INV-01 (T01): no shipping code calls an unreviewed document write API. */
    @Test fun shippingCodeHasNoDocumentWriteCall() {
        assumeTrue("no source tree on this machine", root != null)
        val found = offenders(shipping(), DOCUMENT_WRITE)
        assertTrue("document write calls in shipping code: $found", found.isEmpty())
    }

    /** INV-01 (T01): every file or descriptor opened by shipping code is opened with a read-only mode literal. */
    @Test fun shippingCodeOpensNothingInAWriteMode() {
        assumeTrue("no source tree on this machine", root != null)
        val found = offenders(shipping(), WRITE_MODE)
        assertTrue("write-mode opens in shipping code: $found", found.isEmpty())
    }

    /** INV-01, INV-09 (T01, T09): the files that read game sources hold no file-system write, rename, delete or creation. */
    @Test fun sourceReadingFilesHoldNoFileSystemWrite() {
        assumeTrue("no source tree on this machine", root != null)
        val files = SOURCE_READERS.map { File(requireNotNull(root), it) }
        val missing = files.filterNot { it.isFile }.map { it.path }
        assertTrue("a listed source reader moved or was renamed; review the list: $missing", missing.isEmpty())
        val found = offenders(files, FILE_WRITE)
        assertTrue("file-system writes in source-reading code: $found", found.isEmpty())
    }

    private companion object {
        val SHIPPING = listOf(
            "core/persistence/src/main",
            "core/security/src/main",
            "core/hardware/src/main",
            "bbs/android/src/main",
            "app/src/main",
        )

        /** The scanner's provider, folder and document readers: everything that touches a game source's bytes or name. */
        val SOURCE_READERS = listOf("SafChildReader.kt", "OwnedGameDocumentsProvider.kt", "OwnedGameStorage.kt",
            "SharedStorageAccess.kt", "StorageFolderBrowser.kt", "DescriptorReaderAndroidAuthority.kt", "FormatEvidenceWork.kt",
            "SteamExportSource.kt", "SafRootAccess.kt", "RootScopeAndroidAuthority.kt", "LibraryFolderScope.kt")
            .map { "core/persistence/src/main/java/com/goldenageretro/persistence/$it" }

        /** Reviewed exceptions: (file, exact text). The app's own `filesDir/games` folder is created, never a source. */
        val ALLOWED = listOf(
            "core/persistence/src/main/java/com/goldenageretro/persistence/OwnedGameStorage.kt" to "internal.mkdir()",
            // Device Setup only creates missing, built-in platform directories under an explicitly picked tree.
            "app/src/main/java/com/goldenageretro/launcher/setup/DeviceFolderScaffolder.kt" to
                "DocumentsContract.createDocument(resolver, parentUri, Document.MIME_TYPE_DIR, folder)",
            // Only built-in emulator control profiles and their backups under a separate user grant (INV-914/915).
            // Replacements are bounded, checked for changes, read back, and rolled back on a failed write.
            "app/src/main/java/com/goldenageretro/launcher/controls/EmulatorSafVault.kt" to
                "val created = DocumentsContract.createDocument(resolver, parentUri, Document.MIME_TYPE_DIR, dir)",
            "app/src/main/java/com/goldenageretro/launcher/controls/EmulatorSafVault.kt" to
                "val created = DocumentsContract.createDocument(context.contentResolver, parentUri, " +
                    "mimeType, fileName)",
            "app/src/main/java/com/goldenageretro/launcher/controls/EmulatorSafVault.kt" to
                "context.contentResolver.openOutputStream(targetUri, \"wt\")?.use { out ->",
            // Obtainium export writes only the new pending Downloads row returned by this export's insert.
            "app/src/main/java/com/goldenageretro/launcher/update/ObtainiumPackExporter.kt" to
                "val stream = resolver.openOutputStream(uri) ?: throw IOException(\"Could not write Downloads file.\")",
            // This URI comes directly from inserting a new pending Downloads row and recording its ownership.
            "app/src/main/java/com/goldenageretro/launcher/storage/OwnedDownloads.kt" to
                "resolver.openOutputStream(uri, \"w\")?.close() ?: return null",
            // Each writes only the new MediaStore Downloads entry it inserted itself a moment before, under
            // Download/Goldenage, never a game source or any existing file (INV-158; baselines 591, 596, 597).
            "app/src/main/java/com/goldenageretro/launcher/controls/ControlsGuidance.kt" to
                "resolver.openOutputStream(uri, \"w\")?.use { it.write(bytes) } ?: throw IOException(\"no stream\")",
            "app/src/main/java/com/goldenageretro/launcher/appearance/AppearancePicturesAndPackages.kt" to
                "resolver.openOutputStream(uri, \"w\")?.use {",
            // A platform's own apps and cores shared as a file (baseline 1090): its own new Download/Goldenage/Platforms row.
            "app/src/main/java/com/goldenageretro/launcher/launch/CustomRoutes1090.kt" to
                "resolver.openOutputStream(uri, \"w\")?.use { it.write(json.toString().toByteArray(Charsets.UTF_8))" +
                    " } ?: throw IOException(\"no stream\")",
            // Backup export writes only its new pending Downloads row and syncs it before publication.
            "app/src/main/java/com/goldenageretro/launcher/backup/Backup.kt" to
                "val descriptor = resolver.openFileDescriptor(uri, \"w\") ?: throw IOException(\"no backup descriptor\")",
            // Its pre-restore copy (audit A-11, INV-597) syncs its own newly inserted Goldenage/Backups row.
            "app/src/main/java/com/goldenageretro/launcher/backup/Backup.kt" to
                "val descriptor = resolver.openFileDescriptor(uri, \"w\") ?: throw IOException(\"no recovery descriptor\")",
            // The recording's own pending Movies/Goldenage entry, inserted a moment before (baseline 601).
            "app/src/main/java/com/goldenageretro/launcher/capture/CaptureService.kt" to
                "contentResolver.openFileDescriptor(checkNotNull(clip), \"rw\")",
            // Reviewed capture recovery extractions: only their own verified pending recording row (779/781/783).
            "app/src/main/java/com/goldenageretro/launcher/capture/CaptureMediaOwner.kt" to
                "checkNotNull(context.contentResolver.openFileDescriptor(uri, \"rw\")).use { descriptor ->",
            "app/src/main/java/com/goldenageretro/launcher/capture/CaptureRemux.kt" to
                "checkNotNull(context.contentResolver.openFileDescriptor(owner.uri, \"rwt\")).use { descriptor ->",
            // A confirmed image export's own pending MediaStore row, written only after imageOwned1008 proves
            // this app inserted it and it is still pending (baselines 1007-1008); never a game source.
            "app/src/main/java/com/goldenageretro/launcher/appearance/ImageMediaStore1008.kt" to
                "resolver.openFileDescriptor(uri.toUri(), \"rwt\")?.use { descriptor ->",
            // File Transfer's own pending Download/Goldenage/Received entries (baseline 604), the reviewed exception
            // this guard's documentation names: scoped new-file creation, never a game source.
            "app/src/main/java/com/goldenageretro/launcher/transfer/TransferStore.kt" to
                "resolver.openFileDescriptor(uri, \"rw\")",
            // Zero-byte receiving materialization (1200): only the IS_PENDING row returned by this method's
            // immediately preceding Downloads insert. Exact owner and sync statement; no existing game source.
            "app/src/main/java/com/goldenageretro/launcher/transfer/TransferMedia.kt" to
                "resolver.openFileDescriptor(uri, \"rw\")?.use { it.fileDescriptor.sync(); true } == true",
            "app/src/main/java/com/goldenageretro/launcher/transfer/ShareReceive.kt" to
                "resolver.openOutputStream(target, \"w\")?.use { output ->",
            // Save a copy of Goldenage's own app file (baseline 1062, INV-661): a new Download/Goldenage entry it
            // inserted itself a moment before, as Backup's; never a game source or any existing file.
            "app/src/main/java/com/goldenageretro/launcher/share/AppPackage.kt" to
                "resolver.openOutputStream(uri, \"w\")?.use { out -> FileInputStream(facts.file).use { it.copyTo(out, BUFFER) } }",
            // Copies of network games (baseline 613, INV-531): only inside the person's chosen copies folder on this
            // device, under a game's own folder; deletes are refused outside it. A game source is only ever read. The
            // part's name carries its run's mark since baseline 1176 (INV-895); the same creation, reviewed again.
            "app/src/main/java/com/goldenageretro/launcher/storage/GameCopies.kt" to
                "val part = DocumentsContract.createDocument(resolver, parent, OCTET, " +
                    "source.details.name + run + PART)",
            "app/src/main/java/com/goldenageretro/launcher/storage/GameCopies.kt" to
                "?: DocumentsContract.createDocument(context.contentResolver, root, Document.MIME_TYPE_DIR, gameId)",
            "app/src/main/java/com/goldenageretro/launcher/storage/GameCopies.kt" to
                "val descriptor = resolver.openFileDescriptor(part, \"w\") ?: return null",
            "app/src/main/java/com/goldenageretro/launcher/storage/GameCopies.kt" to
                "DocumentsContract.renameDocument(context.contentResolver, doc, name)",
            "app/src/main/java/com/goldenageretro/launcher/storage/GameCopies.kt" to
                "else DocumentsContract.deleteDocument(context.contentResolver, uri)",
            // Reviewed BBS picked-inbox folder writes (INV-143, INV-263, INV-596): writes only inside the user's
            // chosen BBS received-files folder, never a game source.
            "bbs/android/src/main/kotlin/com/goldenageretro/bbs/android/DocumentFolder.kt" to
                "override fun output(): OutputStream = requireNotNull(resolver.openOutputStream(uri, \"w\"))",
            "bbs/android/src/main/kotlin/com/goldenageretro/bbs/android/DocumentFolder.kt" to
                "override fun delete() { try { DocumentsContract.deleteDocument(resolver, uri) } " +
                    "catch (_: Exception) { } }",
            "bbs/android/src/main/kotlin/com/goldenageretro/bbs/android/DocumentFolder.kt" to
                "val descriptor = resolver.openFileDescriptor(uri, \"rw\") ?: throw IOException(\"no file to sync\")",
            "bbs/android/src/main/kotlin/com/goldenageretro/bbs/android/DocumentFolder.kt" to
                "DocumentsContract.createDocument(resolver, folder, Document.MIME_TYPE_DIR, clean)?.let { " +
                    "DocumentsContract.getDocumentId(it) }",
            "bbs/android/src/main/kotlin/com/goldenageretro/bbs/android/DocumentFolder.kt" to
                "DocumentsContract.createDocument(resolver, folder, \"application/octet-stream\", name)",
            "bbs/android/src/main/kotlin/com/goldenageretro/bbs/android/DocumentFolder.kt" to
                "val moved = try { DocumentsContract.renameDocument(resolver, from, name) } catch (_: Exception) { " +
                    "null } ?: return null",
            // Reviewed Hop explicit network-to-local music downloads (INV-HOP-DL-001..005, INV-HOP-NET-007):
            // writes only inside the user's explicitly authorized local Music SAF folder, staging to `.hoppart`
            // files and promoting without overwriting existing files; never touches game sources or network shares.
            "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkDownloader.kt" to
                "val created = DocumentsContract.createDocument(app.contentResolver, parentUri, " +
                    "DocumentsContract.Document.MIME_TYPE_DIR, seg)",
            "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkDownloader.kt" to
                "val created = DocumentsContract.createDocument(app.contentResolver, parentUri, mime, fileName)",
            "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkDownloader.kt" to
                "val outStream = app.contentResolver.openOutputStream(created, \"w\")",
            "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkDownloader.kt" to
                "runCatching { DocumentsContract.deleteDocument(app.contentResolver, created) }",
            "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkDownloader.kt" to
                "val created = DocumentsContract.createDocument(app.contentResolver, parentUri, STAGING_MIME, stagingName)",
            "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkDownloader.kt" to
                "app.contentResolver.openOutputStream(uri, \"w\")",
            "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkDownloader.kt" to
                "val renamed = DocumentsContract.renameDocument(app.contentResolver, uri, finalName) ?: return null",
            "app/src/main/java/com/goldenageretro/launcher/hop/HopNetworkDownloader.kt" to
                "DocumentsContract.deleteDocument(app.contentResolver, uri)",
        )

        val DOCUMENT_WRITE = Regex("\\bopenOutputStream\\s*\\(|\\bDocumentsContract\\s*\\.\\s*" +
            "(?:createDocument|deleteDocument|renameDocument|moveDocument|removeDocument|copyDocument)\\s*\\(")

        val WRITE_MODE = Regex(
            "\\b(?:openFileDescriptor|openAssetFileDescriptor|openTypedAssetFileDescriptor|openFile|parseMode)" +
                "\\s*\\((?:[^()]|\\([^()]*\\)){0,240}\"(?:w|wa|wt|rw|rwt)\"" +
                "|ParcelFileDescriptor\\s*\\.\\s*MODE_(?:WRITE_ONLY|READ_WRITE|TRUNCATE|APPEND|CREATE)",
        )

        val FILE_WRITE = Regex("\\b(?:FileOutputStream|FileWriter|RandomAccessFile|PrintWriter)\\b|\\bFiles\\s*\\.\\s*" +
            "(?:write|writeString|newOutputStream|newBufferedWriter|delete|deleteIfExists|move|copy|createFile|createDirector(?:y|ies)|" +
            "createLink|createSymbolicLink|setLastModifiedTime|setAttribute)\\s*\\(|\\.(?:writeBytes|writeText|appendText|appendBytes|" +
            "renameTo|delete|deleteRecursively|createNewFile|setLastModified|setWritable|setReadOnly|mkdirs|mkdir)\\s*\\(")
    }
}
