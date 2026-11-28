/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserHandle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

/**
 * What the current device shows about one RetroArch core (IMPLEMENTATION-BASELINE-280, INV-377). Only [Verified] can
 * offer a core route; [Unknown] is never available.
 */
internal sealed interface CorePresence {
    /** The actual core file read now: its current-user path and the SHA-256 of its full bytes. */
    data class Verified(val path: String, val sha256: String) : CorePresence

    /** A complete listing of the granted cores directory does not contain the core. */
    data object Missing : CorePresence

    /** Presence cannot be established: unsupported provider, no or revoked grant, partial, failed or inconsistent read. */
    data object Unknown : CorePresence
}

/**
 * Finds an actual RetroArch core through RetroArch's own published, permission-controlled documents provider, using only a
 * read grant the user already gave Goldenage and Android persisted (baseline 280; RetroArch 1.22.2 manifest and
 * RetroDocumentsProvider). Nothing else counts as a core: not the provider being registered, a catalog name, a copied or
 * downloaded .so, ADB evidence or what the user says (failure research: RetroArch 19357, an absent core can black-screen).
 *
 * Read-only and bounded: one listing of the granted cores directory (row cap), one read of one core file (byte cap, small
 * fixed buffer), cancellable throughout. It never opens RetroArch's other files, parses its configuration, installs or
 * replaces a core (its CoreSideloadActivity overwrites cores and is excluded, INV-01/45), or changes a setting. The result
 * is presence, not cold/warm hand-off, core ABI or gameplay qualification (INV-178/183). Runs off the main thread;
 * cancelling the caller cancels the read, and a cancellation is never reported as a presence result.
 */
internal class RetroArchCoreInventory(private val context: Context) {
    suspend fun inspect(route: EmulatorRoute): CorePresence {
        val handoff = route.handoff as? Handoff.RetroArchCore ?: return CorePresence.Unknown
        val signal = CancellationSignal()
        return coroutineScope {
            val reading = async(Dispatchers.IO) {
                try {
                    read(route.packageName, handoff, signal) { ensureActive() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failed: Exception) {
                    // A provider, binder, I/O or security failure denies; if it came from cancelling, cancellation wins.
                    ensureActive()
                    CorePresence.Unknown
                }
            }
            try {
                reading.await()
            } catch (cancelled: CancellationException) {
                // The read may be blocked inside the provider; the signal ends it before this scope completes.
                signal.cancel()
                throw cancelled
            }
        }
    }

    private fun read(packageName: String, handoff: Handoff.RetroArchCore, signal: CancellationSignal,
        ensureActive: () -> Unit): CorePresence {
        val elf = RetroArchCoreContract.elfTarget(packageName) ?: return CorePresence.Unknown
        val packages = context.packageManager
        val info = packages.packageInfo(packageName)
        val application = info.applicationInfo ?: return CorePresence.Unknown
        if (info.packageName != packageName || application.packageName != packageName || !application.enabled ||
            UserHandle.getUserHandleForUid(application.uid) != Process.myUserHandle()) return CorePresence.Unknown
        val provider = info.providers?.filter { it.name == RetroArchCoreContract.PROVIDER_CLASS }?.singleOrNull()
            ?: return CorePresence.Unknown
        val authority = RetroArchCoreContract.providerAuthority(provider, packageName) ?: return CorePresence.Unknown
        // The authority must resolve, now and enabled, to that same package's provider class.
        val resolved = packages.provider(authority) ?: return CorePresence.Unknown
        if (RetroArchCoreContract.providerAuthority(resolved, packageName) != authority) return CorePresence.Unknown
        val dataDir = application.dataDir ?: return CorePresence.Unknown
        val coresDir = RetroArchCoreAccessContract.coresDirectory(dataDir, packageName,
            RetroArchCoreAccessContract.userOf(Process.myUid())) ?: return CorePresence.Unknown
        val coreId = RetroArchCoreContract.coreDocumentId(dataDir, packageName, handoff.core) ?: return CorePresence.Unknown
        // Only a grant Android persisted for Goldenage; the deepest (the cores directory itself) is preferred.
        val tree = context.contentResolver.persistedUriPermissions.asSequence()
            .filter { it.isReadPermission }
            .map { it.uri }
            .filter { RetroArchCoreContract.coversCores(it, authority, dataDir, coresDir) }
            .maxByOrNull { it.pathSegments[1].length } ?: return CorePresence.Unknown
        if (context.checkUriPermission(tree, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) !=
            PackageManager.PERMISSION_GRANTED) return CorePresence.Unknown
        ensureActive()
        val found = when (val located = list(tree, coresDir, coreId, signal, ensureActive)) {
            RetroArchCoreContract.Located.Absent -> return CorePresence.Missing
            RetroArchCoreContract.Located.Inconsistent -> return CorePresence.Unknown
            is RetroArchCoreContract.Located.Found -> located
        }
        ensureActive()
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, coreId)
        val descriptor = context.contentResolver.openFileDescriptor(document, "r", signal) ?: return CorePresence.Unknown
        val sha256 = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use {
            RetroArchCoreContract.digest(it, found.size, elf, RetroArchCoreContract.MAX_CORE_BYTES, ensureActive)
        } ?: return CorePresence.Unknown
        return CorePresence.Verified(coreId, sha256)
    }

    /** One complete, bounded listing of the cores directory, or [RetroArchCoreContract.Located.Inconsistent]. */
    private fun list(tree: Uri, coresDir: String, coreId: String, signal: CancellationSignal,
        ensureActive: () -> Unit): RetroArchCoreContract.Located {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, coresDir)
        val cursor = context.contentResolver.query(children, PROJECTION, null, null, null, signal)
            ?: return RetroArchCoreContract.Located.Inconsistent
        return cursor.use {
            val extras = it.extras
            if (extras != null && (extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                    extras.getString(DocumentsContract.EXTRA_ERROR) != null)) {
                return RetroArchCoreContract.Located.Inconsistent
            }
            val count = it.count
            if (count < 0 || count > RetroArchCoreContract.MAX_ROWS) return RetroArchCoreContract.Located.Inconsistent
            val idColumn = it.getColumnIndex(Document.COLUMN_DOCUMENT_ID)
            val mimeColumn = it.getColumnIndex(Document.COLUMN_MIME_TYPE)
            val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
            if (idColumn < 0 || mimeColumn < 0) return RetroArchCoreContract.Located.Inconsistent
            val rows = ArrayList<RetroArchCoreContract.Row>(count)
            while (it.moveToNext()) {
                if (rows.size % CANCEL_CHECK_ROWS == 0) ensureActive()
                if (rows.size >= RetroArchCoreContract.MAX_ROWS) return RetroArchCoreContract.Located.Inconsistent
                val id = it.getString(idColumn) ?: return RetroArchCoreContract.Located.Inconsistent
                val size = if (sizeColumn >= 0 && !it.isNull(sizeColumn)) it.getLong(sizeColumn) else null
                rows += RetroArchCoreContract.Row(id, it.getString(mimeColumn), size)
            }
            if (rows.size != count) RetroArchCoreContract.Located.Inconsistent
            else RetroArchCoreContract.locate(coresDir, coreId, rows)
        }
    }

    // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
    @Suppress("DEPRECATION")
    private fun PackageManager.packageInfo(name: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getPackageInfo(name, PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()))
        } else getPackageInfo(name, PackageManager.GET_PROVIDERS)

    // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
    @Suppress("DEPRECATION")
    private fun PackageManager.provider(authority: String): ProviderInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            resolveContentProvider(authority, PackageManager.ComponentInfoFlags.of(0))
        } else resolveContentProvider(authority, 0)

    private companion object {
        val PROJECTION = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        const val CANCEL_CHECK_ROWS = 64
    }
}

/**
 * The supported RetroArch provider contract and the decisions made from what it returns, kept free of Android services so
 * each refusal is tested directly (baseline 280).
 */
internal object RetroArchCoreContract {
    const val PROVIDER_CLASS = "com.retroarch.browser.provider.RetroDocumentsProvider"
    const val MAX_ROWS = 4096
    const val MAX_CORE_BYTES = 192L * 1024 * 1024
    private const val BUFFER_BYTES = 64 * 1024
    private const val MAX_ID_LENGTH = 4096

    /** The ELF form a package's cores must have: 64-bit ARM for the aarch64 build, 32-bit ARM for ra32. */
    data class ElfTarget(val elfClass: Int, val machine: Int)

    private val ELF_TARGETS = mapOf(
        "com.retroarch.aarch64" to ElfTarget(elfClass = 2, machine = 183),
        "com.retroarch.ra32" to ElfTarget(elfClass = 1, machine = 40),
    )

    fun elfTarget(packageName: String): ElfTarget? = ELF_TARGETS[packageName]

    /**
     * The published provider identity and permission contract are checked on every read. Play appends a build date to
     * the version name, and an update may keep this contract. A change to the provider, grant or core still fails closed.
     */
    fun providerAuthority(provider: ProviderInfo, packageName: String): String? {
        if (packageName !in ELF_TARGETS || provider.packageName != packageName || provider.name != PROVIDER_CLASS) {
            return null
        }
        if (!provider.enabled || !provider.exported || !provider.grantUriPermissions) return null
        if (provider.readPermission != Manifest.permission.MANAGE_DOCUMENTS) return null
        val authority = "$packageName.documents"
        return authority.takeIf { it == provider.authority }
    }

    /** The core's document ID: the current user's [dataDir] for that package, cores, the registered file name. */
    fun coreDocumentId(dataDir: String, packageName: String, core: String): String? {
        val id = "$dataDir/cores/${Handoff.RetroArchCore(core).fileName}"
        return id.takeIf { EmulatorRoutes.isRetroArchCorePath(it, packageName, core) }
    }

    /**
     * True when [uri] is a plain tree grant on [authority] rooted exactly at the package home [dataDir] or at its
     * [coresDir]: the only roots that contain the cores directory without reaching outside the package's own data.
     * Compared as whole document IDs, never by prefix (a "cores2" or another package is not covered).
     */
    fun coversCores(uri: Uri, authority: String, dataDir: String, coresDir: String): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != authority) return false
        if (uri.query != null || uri.fragment != null) return false
        val segments = uri.pathSegments
        if (segments.size != 2 || segments[0] != "tree") return false
        val root = segments[1]
        return root == dataDir || root == coresDir
    }

    /** One listed child of the cores directory. */
    data class Row(val documentId: String, val mimeType: String?, val size: Long?)

    sealed interface Located {
        data class Found(val size: Long?) : Located
        data object Absent : Located
        data object Inconsistent : Located
    }

    /**
     * Where the core is in a complete listing of [coresDir]. Absent only when every row is a direct, plainly named child
     * of the cores directory, none repeats, the listing is within bounds and none is the core. Anything else is
     * Inconsistent and never treated as either presence or absence.
     */
    fun locate(coresDir: String, coreId: String, rows: List<Row>): Located {
        if (rows.size > MAX_ROWS) return Located.Inconsistent
        val seen = HashSet<String>(rows.size * 2)
        var core: Row? = null
        for (row in rows) {
            val id = row.documentId
            if (id.length > MAX_ID_LENGTH || !seen.add(id) || !id.startsWith("$coresDir/")) return Located.Inconsistent
            if (!plainName(id.substring(coresDir.length + 1))) return Located.Inconsistent
            if (id == coreId) core = row
        }
        val found = core ?: return Located.Absent
        if (found.mimeType == Document.MIME_TYPE_DIR) return Located.Inconsistent
        return Located.Found(found.size)
    }

    private fun plainName(name: String): Boolean = name.isNotEmpty() && name.length <= 255 && name != "." &&
        name != ".." && name.none { it == '/' || it == '\\' || it.isISOControl() }

    /**
     * The SHA-256 of every byte of [input], read in a small fixed buffer, or null when the bytes are not a whole core: empty,
     * over [maxBytes], a different length than the listing declared (changed while read), or not a little-endian shared
     * ELF object of [elf]'s class and machine. [ensureActive] is called before each read and its cancellation propagates.
     */
    fun digest(input: InputStream, declaredSize: Long?, elf: ElfTarget, maxBytes: Long, ensureActive: () -> Unit): String? {
        val sha = MessageDigest.getInstance("SHA-256")
        val header = ByteArray(ELF_HEADER_BYTES)
        var headerFilled = 0
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            if (headerFilled < header.size) {
                val copied = minOf(read, header.size - headerFilled)
                System.arraycopy(buffer, 0, header, headerFilled, copied)
                headerFilled += copied
            }
            sha.update(buffer, 0, read)
        }
        if (headerFilled < header.size || !isSharedElf(header, elf)) return null
        if (declaredSize != null && declaredSize != total) return null
        return sha.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    /** ELF magic, class, little-endian data, current version, shared-object type and machine. */
    private fun isSharedElf(header: ByteArray, elf: ElfTarget): Boolean {
        fun at(index: Int) = header[index].toInt() and 0xff
        fun half(index: Int) = at(index) or (at(index + 1) shl 8)
        return at(0) == 0x7f && at(1) == 'E'.code && at(2) == 'L'.code && at(3) == 'F'.code &&
            at(4) == elf.elfClass && at(5) == ELF_DATA_LSB && at(6) == ELF_VERSION_CURRENT &&
            half(16) == ELF_TYPE_SHARED && half(18) == elf.machine
    }

    private const val ELF_HEADER_BYTES = 20
    private const val ELF_DATA_LSB = 1
    private const val ELF_VERSION_CURRENT = 1
    private const val ELF_TYPE_SHARED = 3
}
