/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.BbsHost
import com.goldenageretro.bbs.DirectoryFolder
import com.goldenageretro.bbs.FileAreas
import com.goldenageretro.bbs.FileInbox
import com.goldenageretro.bbs.InboxFolder
import com.goldenageretro.bbs.PickedUpload
import com.goldenageretro.bbs.Received
import com.goldenageretro.bbs.SafeName
import com.goldenageretro.bbs.SteadyClock
import com.goldenageretro.peer.net.DirectConnection
import com.goldenageretro.persistence.KeptAtomicFile
import java.io.File
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.security.MessageDigest

/**
 * Storage, SAF folder validation, file hashing, upload preparation, fsync, and STUN candidate helpers
 * extracted from [AndroidBbs].
 */
internal object AndroidBbsStorage {
    val STUN: List<Pair<String, Int>> = listOf("stun.l.google.com" to 19302, "stun.cloudflare.com" to 3478)
    private const val STUN_WAIT_MS = 1_500

    fun hashSource(source: UriSource): ByteArray? {
        val size = source.size.takeIf { it >= 0 } ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        var offset = 0L
        while (offset < size) {
            val n = source.read(offset, buffer, minOf(buffer.size.toLong(), size - offset).toInt())
            if (n <= 0) return null
            digest.update(buffer, 0, n)
            offset += n
        }
        return digest.digest()
    }

    fun usableFolder(context: Context, saved: String?): Uri? {
        if (saved == null) return null
        val uri = saved.toUri()
        if (OwnedBbsStorage.isOwned(uri)) return uri.takeIf { OwnedBbsStorage.directory(context, it) != null }
        val allowed = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        if (!allowed) return null
        val there = runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)
                ?.use { c -> c.moveToFirst() && c.getString(0) == DocumentsContract.Document.MIME_TYPE_DIR } == true
        }.getOrDefault(false)
        return uri.takeIf { there }
    }

    fun folderName(context: Context, uri: Uri): String = runCatching {
        if (OwnedBbsStorage.isOwned(uri)) return@runCatching OwnedBbsStorage.directory(context, uri)?.name
        val doc = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty()

    fun downloads(context: Context, tree: Uri?, steady: SteadyClock): FileInbox? = tree?.let {
        val owned = OwnedBbsStorage.directory(context, it)
        if (OwnedBbsStorage.isOwned(it)) owned?.let { dir ->
            FileInbox(DirectoryFolder(dir), clock = steady)
        } else FileInbox(DocumentFolder(context.contentResolver, it), clock = steady)
    }

    fun directDownloads(context: Context, root: String?, steady: SteadyClock): FileInbox? {
        if (root == null) return null
        val app = context.applicationContext
        val folder = object : InboxFolder {
            private val fixed: InboxFolder? by lazy(LazyThreadSafetyMode.NONE) {
                usableFolder(app, root)?.let { uri ->
                    if (OwnedBbsStorage.isOwned(uri)) OwnedBbsStorage.directory(app, uri)?.let { DirectoryFolder(it) }
                    else DocumentFolder(app.contentResolver, uri)
                }
            }
            override fun names(): Set<String> = fixed?.names().orEmpty()
            override fun partials(): List<InboxFolder.Partial> = fixed?.partials().orEmpty()
            override fun freeBytes(): Long = fixed?.freeBytes() ?: -1L
            override fun createPartial(name: String): InboxFolder.Partial? = fixed?.createPartial(name)
            override fun publish(partial: InboxFolder.Partial, name: String): Received? = fixed?.publish(partial, name)
        }
        return FileInbox(folder, clock = steady)
    }

    fun ownedUploadFolder(context: Context, root: Uri, area: String, uploadsFolder: String): InboxFolder? {
        val selected = OwnedBbsStorage.directory(context, root) ?: return null
        val name = SafeName.of(area) ?: return null
        var current = selected
        for (part in listOf(uploadsFolder, name)) {
            val child = File(current, part)
            if (child.absoluteFile != child.canonicalFile || child.canonicalFile.parentFile != current.canonicalFile) {
                return null
            }
            if (!child.isDirectory && !child.mkdir()) return null
            if (!child.canRead() || !child.canWrite()) return null
            current = child
        }
        return DirectoryFolder(current)
    }

    fun readKeptOn(file: KeptAtomicFile): Boolean = try {
        String(file.readFully(), Charsets.UTF_8).trim() == "on"
    } catch (_: IOException) { false }

    fun writeKeptOn(file: KeptAtomicFile, on: Boolean): Boolean {
        file.baseFile.parentFile?.mkdirs()
        val stream = try { file.startWrite() } catch (_: IOException) { return false }
        return try {
            stream.write((if (on) "on" else "off").toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
            true
        } catch (_: IOException) {
            file.failWrite(stream)
            false
        }
    }

    fun syncFolder(dir: File) {
        try {
            val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                try { Os.close(fd) } catch (_: ErrnoException) { /* fsync outcome stands */ }
            }
        } catch (e: ErrnoException) {
            throw IOException("BBS folder flush failed", e)
        }
    }

    fun candidates(socket: DatagramSocket, localAllowed: Boolean, elapsed: () -> Long): List<InetSocketAddress> {
        val host = if (!localAllowed) emptyList() else {
            try { DirectConnection.hostCandidates(socket) } catch (_: SocketException) { emptyList() }
        }
        val public = STUN.asSequence().mapNotNull { (name, port) ->
            try { DirectConnection.reflexiveCandidate(socket, InetSocketAddress(name, port), STUN_WAIT_MS, elapsed) }
            catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
        }.firstOrNull()
        return host + listOfNotNull(public)
    }

    fun shareUris(
        context: Context,
        areaId: String,
        uris: List<Uri>,
        publish: ((BbsHost) -> Unit, (FileAreas) -> Unit) -> Unit,
        currentRefs: () -> Set<String>,
        release: (Context, Set<String>) -> Unit,
    ): List<AndroidBbs.ShareResult> = uris.map { uri ->
        val resolver = context.contentResolver
        val display = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "file"
        val uriText = uri.toString()
        val alreadyHeld = uriText in currentRefs()
        val kept = runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess
        val source = UriSource(resolver, uri)
        val sha = hashSource(source) ?: return@map AndroidBbs.ShareResult.NotShared(
            display, AndroidBbs.Reason.UNREADABLE,
        ).also { if (kept && !alreadyHeld && uriText !in currentRefs()) release(context, setOf(uriText)) }
        try {
            publish(
                { it.share(areaId, display, source, sha, uriText) },
                { it.publish(areaId, display, source, sha, uriText) },
            )
            AndroidBbs.ShareResult.Shared(SafeName.of(display) ?: display)
        } catch (e: Exception) {
            if (kept && !alreadyHeld && uriText !in currentRefs()) release(context, setOf(uriText))
            val message = (e.cause ?: e).message.orEmpty()
            AndroidBbs.ShareResult.NotShared(
                display,
                when {
                    "already shared" in message -> AndroidBbs.Reason.ALREADY_SHARED
                    "shared files" in message -> AndroidBbs.Reason.FULL
                    else -> AndroidBbs.Reason.BAD_NAME
                },
            )
        }
    }

    fun uploadPicked(
        context: Context,
        expectedCall: BbsDialer,
        area: String,
        uri: Uri,
        isCurrentCall: () -> Boolean,
    ): AndroidBbs.PickedUploadResult {
        if (!isCurrentCall()) return AndroidBbs.PickedUploadResult.Refused("call-changed")
        val resolver = context.contentResolver
        val name = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null } ?: uri.lastPathSegment ?: "file"
        if (!isCurrentCall()) return AndroidBbs.PickedUploadResult.Refused("call-changed")
        val source = UriSource(resolver, uri)
        val size = source.freshSize()
        if (!isCurrentCall()) return AndroidBbs.PickedUploadResult.Refused("call-changed")
        return when (val checked = expectedCall.checkPickedUpload(area, name, size)) {
            BbsDialer.PickedUploadCheck.Direct -> {
                val sha = hashSource(source) ?: return AndroidBbs.PickedUploadResult.Refused("unreadable")
                if (!isCurrentCall()) return AndroidBbs.PickedUploadResult.Refused("call-changed")
                expectedCall.upload(area, name, source, sha)
                AndroidBbs.PickedUploadResult.Submitted
            }
            is BbsDialer.PickedUploadCheck.Refused -> AndroidBbs.PickedUploadResult.Refused(checked.reason)
            is BbsDialer.PickedUploadCheck.Selected -> {
                val ticket = checked.ticket
                val prepared = PickedUpload.hash(
                    source, size, source::freshSize,
                    { isCurrentCall() && expectedCall.checkPickedUploadCurrent(ticket) },
                    checked.maxFileBytes,
                )
                when (prepared) {
                    is PickedUpload.Result.Refused -> AndroidBbs.PickedUploadResult.Refused(prepared.reason)
                    is PickedUpload.Result.Hashed -> {
                        if (!isCurrentCall() || !expectedCall.checkPickedUploadCurrent(ticket)) {
                            return AndroidBbs.PickedUploadResult.Refused("call-changed")
                        }
                        val finalSize = source.freshSize()
                        if (finalSize < 0) return AndroidBbs.PickedUploadResult.Refused("unreadable")
                        if (finalSize != size) return AndroidBbs.PickedUploadResult.Refused("source-changed")
                        if (!isCurrentCall()) return AndroidBbs.PickedUploadResult.Refused("call-changed")
                        if (expectedCall.submitPickedUpload(
                                ticket, PickedUpload.bounded(source, size, checked.maxFileBytes), prepared.sha256,
                            )
                        ) AndroidBbs.PickedUploadResult.Submitted
                        else AndroidBbs.PickedUploadResult.Refused("call-changed")
                    }
                }
            }
        }
    }
}
