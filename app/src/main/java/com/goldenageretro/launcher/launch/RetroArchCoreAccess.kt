/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Process
import android.os.UserHandle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.goldenageretro.launcher.launch.RetroArchCoreAccessContract.Admission
import com.goldenageretro.launcher.launch.RetroArchCoreAccessContract.Directory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.cancellation.CancellationException

/**
 * One prepared request to let the user pick RetroArch's own cores directory (IMPLEMENTATION-BASELINE-281). It names the
 * exact current-user package, its published provider authority and data directory, and the installation it was prepared
 * for. [initialUri] is only where a picker starts; holding a request grants nothing and qualifies no route or core.
 */
internal data class RetroArchCoreAccessRequest(
    val packageName: String,
    val label: String,
    val authority: String,
    val dataDir: String,
    val installationFingerprint: String,
    val initialUri: Uri,
)

/**
 * What retaining a selection established. [Granted] means Android reads back a persisted READ grant on exactly the cores
 * directory of the unchanged installation and currently allows reading it; it is still not core presence (INV-377).
 * [Rejected]: the selection is not that directory or carries no genuine grant. [Changed]: the installation is no longer
 * the prepared one. [Unknown]: the outcome could not be established; nothing is reported as success.
 */
internal enum class RetroArchCoreAccessResult { Granted, Rejected, Changed, Unknown }

/**
 * Prepares and retains an explicit, user-picked read grant on RetroArch's cores directory through RetroArch's own
 * published, permission-controlled documents provider (baseline 281; failure research: RetroArch 17433/19357, Android
 * persisted tree permissions). The existing [RetroArchCoreContract] supplies the supported packages, provider and
 * current-user path rules; [RetroArchCoreAccessContract] decides what each observation may mean.
 *
 * It never manufactures a grant: an existing grant counts only when Android's own persisted list holds exactly that
 * tree as readable and the permission check passes; a new grant needs the flags Android actually returned, actual read
 * access and a successful persisted READ readback. The installation and Android's access are observed again after the
 * directory query, immediately before anything is persisted, so a pre-query observation never authorizes the write.
 * Only READ is persisted; no write, broader tree, other provider, private path or configuration is requested, and no
 * pre-existing permission is released. It reads no core file, ROM, source folder, emulator preference or database,
 * launches nothing and chooses no route.
 *
 * Both calls run off the main thread with bounded provider reads; cancelling the caller cancels the read, a
 * cancellation is never reported as a result, and a cancellation before [retain] runs persists nothing.
 */
internal class RetroArchCoreAccess(private val context: Context) {
    /**
     * A request for [packageName] when it is a supported, enabled, current-user RetroArch installation whose published
     * provider is that package's permission-controlled RetroDocumentsProvider and resolves to it now; otherwise null.
     */
    suspend fun prepare(packageName: String): RetroArchCoreAccessRequest? = offMain<RetroArchCoreAccessRequest?>(null) { _, _ ->
        (current(packageName) as? Installation.Ready)?.request
    }

    /**
     * Retains the picker or folder-browser [result] for [request]. Granted only after Android reports a genuine persisted
     * and currently readable grant on exactly the prepared cores directory and the installation is unchanged at every
     * observation.
     */
    suspend fun retain(request: RetroArchCoreAccessRequest, result: Intent): RetroArchCoreAccessResult {
        // A caller cancelled before retention starts invokes no observation and no persistence.
        currentCoroutineContext().ensureActive()
        return offMain(RetroArchCoreAccessResult.Unknown) { signal, ensureActive -> admit(request, result, signal, ensureActive) }
    }

    /**
     * Runs [work] on the IO dispatcher with a provider [CancellationSignal]. A provider, binder, I/O or security failure
     * gives [failed]; if it came from cancelling, cancellation wins and propagates.
     */
    private suspend fun <T> offMain(failed: T, work: (CancellationSignal, () -> Unit) -> T): T {
        val signal = CancellationSignal()
        return coroutineScope {
            val running = async(Dispatchers.IO) {
                try {
                    work(signal) { ensureActive() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    ensureActive()
                    failed
                }
            }
            try {
                running.await()
            } catch (cancelled: CancellationException) {
                // A provider read may be blocked; the signal ends it before this scope completes.
                signal.cancel()
                throw cancelled
            }
        }
    }

    private fun admit(request: RetroArchCoreAccessRequest, result: Intent, signal: CancellationSignal,
        ensureActive: () -> Unit): RetroArchCoreAccessResult {
        // A request whose data directory is not the current user's home for that package is stale identity.
        val coresDir = RetroArchCoreAccessContract.coresDirectory(request.dataDir, request.packageName,
            RetroArchCoreAccessContract.userOf(Process.myUid())) ?: return RetroArchCoreAccessResult.Changed
        val uri = result.data
        if (uri == null || !RetroArchCoreAccessContract.isSelectedCoresTree(uri, request.authority, coresDir)) {
            return RetroArchCoreAccessResult.Rejected
        }
        val flags = result.flags
        ensureActive()
        // Pre-query observations only decide whether the provider may be queried at all.
        RetroArchCoreAccessContract.beforeQuery(true, unchanged(request), persistedRead(uri), readAccess(uri), flags)
            ?.let { return it }
        ensureActive()
        val directory = directory(uri, coresDir, signal)
        ensureActive()
        // Fresh observations after the query: cached pre-query identity or access never authorizes the write below.
        val unchanged = unchanged(request)
        val persisted = persistedRead(uri)
        val access = readAccess(uri)
        // The last point at which cancelling persists nothing.
        ensureActive()
        when (val next = RetroArchCoreAccessContract.admission(true, unchanged, persisted, access, flags, directory)) {
            is Admission.Done -> return next.result
            Admission.Keep -> Unit
            Admission.Take -> try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (refused: SecurityException) {
                // Android did not persist it: uncertain, never retried blindly and never reported as success.
                return RetroArchCoreAccessResult.Unknown
            }
        }
        return RetroArchCoreAccessContract.readback(persistedRead(uri), readAccess(uri), unchanged(request))
    }

    /** True or false from the current installation; null when it could not be read. */
    private fun unchanged(request: RetroArchCoreAccessRequest): Boolean? = try {
        when (val now = current(request.packageName)) {
            is Installation.Ready -> RetroArchCoreAccessContract.sameInstallation(request, now.request)
            Installation.Absent -> false
        }
    } catch (failure: RuntimeException) {
        null
    }

    /** Android's own persisted list holds exactly [uri] as readable. */
    private fun persistedRead(uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    /** Android's permission check allows this process to read [uri] now. */
    private fun readAccess(uri: Uri): Boolean =
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED

    /** One bounded query of the selected tree's root document: exactly the cores directory, as a directory. */
    private fun directory(tree: Uri, coresDir: String, signal: CancellationSignal): Directory {
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, coresDir)
        val cursor = try {
            context.contentResolver.query(document, DIRECTORY_PROJECTION, null, null, null, signal)
        } catch (denied: SecurityException) {
            return Directory.Denied
        } ?: return Directory.Failed
        return cursor.use {
            val extras = it.extras
            if (extras != null && (extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                    extras.getString(DocumentsContract.EXTRA_ERROR) != null)) {
                return Directory.Failed
            }
            val idColumn = it.getColumnIndex(Document.COLUMN_DOCUMENT_ID)
            val mimeColumn = it.getColumnIndex(Document.COLUMN_MIME_TYPE)
            if (idColumn < 0 || mimeColumn < 0 || it.count != 1 || !it.moveToFirst()) return Directory.Failed
            if (it.getString(idColumn) != coresDir || it.getString(mimeColumn) != Document.MIME_TYPE_DIR) {
                Directory.NotDirectory
            } else Directory.Directory
        }
    }

    private sealed interface Installation {
        data class Ready(val request: RetroArchCoreAccessRequest) : Installation
        data object Absent : Installation
    }

    /**
     * The installation as Android reports it now. Absent when the package is unregistered, not installed for this
     * user, disabled, unsigned, or its provider is missing, duplicated, disabled, not
     * permission controlled or resolves elsewhere. Other read failures propagate to the caller's uncertain result.
     */
    private fun current(packageName: String): Installation {
        if (RetroArchCoreContract.elfTarget(packageName) == null) return Installation.Absent
        val packages = context.packageManager
        val info = try {
            packages.packageInfo(packageName)
        } catch (absent: PackageManager.NameNotFoundException) {
            return Installation.Absent
        }
        if (info.packageName != packageName) return Installation.Absent
        val application = info.applicationInfo ?: return Installation.Absent
        if (!application.enabled || application.packageName != packageName) return Installation.Absent
        if (UserHandle.getUserHandleForUid(application.uid) != Process.myUserHandle()) return Installation.Absent
        val userId = RetroArchCoreAccessContract.userOf(application.uid)
        if (userId != RetroArchCoreAccessContract.userOf(Process.myUid())) return Installation.Absent
        val provider = info.providers?.filter { it.name == RetroArchCoreContract.PROVIDER_CLASS }?.singleOrNull()
            ?: return Installation.Absent
        val authority = RetroArchCoreContract.providerAuthority(provider, packageName) ?: return Installation.Absent
        // The authority must resolve, now and enabled, to that same package's provider class.
        val resolved = packages.provider(authority) ?: return Installation.Absent
        if (RetroArchCoreContract.providerAuthority(resolved, packageName) != authority) return Installation.Absent
        val dataDir = application.dataDir ?: return Installation.Absent
        val coresDir = RetroArchCoreAccessContract.coresDirectory(dataDir, packageName, userId) ?: return Installation.Absent
        val fingerprint = RetroArchCoreAccessContract.installationFingerprint(packageName, application.uid,
            info.versionName, info.longVersionCode, info.firstInstallTime, info.lastUpdateTime, dataDir, authority,
            signers(info)) ?: return Installation.Absent
        val label = RetroArchCoreAccessContract.label(packages.getApplicationLabel(application), packageName)
        return Installation.Ready(RetroArchCoreAccessRequest(packageName, label, authority, dataDir, fingerprint,
            RetroArchCoreAccessContract.initialUri(authority, coresDir)))
    }

    /** SHA-256 of each signing certificate Android reports for the installed package. */
    private fun signers(info: PackageInfo): List<String> {
        val signing = info.signingInfo ?: return emptyList()
        val certificates = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        return certificates?.map { RetroArchCoreAccessContract.sha256(it.toByteArray()) }.orEmpty()
    }

    // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
    @Suppress("DEPRECATION")
    private fun PackageManager.packageInfo(name: String): PackageInfo {
        val flags = PackageManager.GET_PROVIDERS or PackageManager.GET_SIGNING_CERTIFICATES
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getPackageInfo(name, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else getPackageInfo(name, flags)
    }

    // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
    @Suppress("DEPRECATION")
    private fun PackageManager.provider(authority: String): ProviderInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            resolveContentProvider(authority, PackageManager.ComponentInfoFlags.of(0))
        } else resolveContentProvider(authority, 0)

    private companion object {
        val DIRECTORY_PROJECTION = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
    }
}
