/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import androidx.annotation.StringRes
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.withResumed
import com.goldenageretro.launcher.R
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.Failure
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Foreground-observed Android PackageInstaller callback state for official emulator sessions (INV-916). */
internal sealed interface EmulatorInstallEvent {
    val entryId: String
    val sessionId: Int
    val label: String

    data class Confirming(
        override val entryId: String,
        override val sessionId: Int,
        override val label: String,
        val prompt: Intent?,
        val retryRequired: Boolean = false,
    ) : EmulatorInstallEvent

    data class Installed(
        override val entryId: String,
        override val sessionId: Int,
        override val label: String,
    ) : EmulatorInstallEvent

    data class Failed(
        override val entryId: String,
        override val sessionId: Int,
        override val label: String,
        @StringRes val reason: Int,
    ) : EmulatorInstallEvent
}

/** Live foreground download & signature-verification progress for an emulator APK transfer (INV-916). */
internal enum class EmulatorDownloadPhase(@StringRes val text: Int) {
    CONNECTING(R.string.emu_install_connecting),
    DOWNLOADING(R.string.emu_install_downloading),
    VERIFYING(R.string.emu_install_verifying),
}

internal data class EmulatorDownloadProgress(
    val entryId: String,
    val label: String,
    val phase: EmulatorDownloadPhase,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
) {
    val fraction: Float?
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null

    val percent: Int?
        get() = if (totalBytes > 0L) (bytesDownloaded.coerceIn(0L, totalBytes) * 100.0 / totalBytes).toInt() else null
}

/**
 * Hardened Android PackageInstaller bridge for official, cert-pinned emulator APKs (INV-916).
 *
 * Mirrors [UpdateInstaller] & [UpdateAdmission]: enforces strict HTTPS host allowlist and manual
 * redirect checks, bounds download size, verifies APK Signing Block v2/v3 + X.509 cert pinning
 * + manifest packageName/non-debuggable/anti-downgrade, abandons stale sessions, hashes streamed
 * bytes on-the-fly, and ALWAYS enforces `USER_ACTION_REQUIRED` via [UpdateInstaller.commitSessionSender]
 * (INV-387: single reviewed mutable PendingIntent).
 */
internal object EmulatorPackageInstaller {
    private const val MIN_HEADROOM_BYTES = 250L * 1024L * 1024L
    internal const val MAX_APK_BYTES = 256L * 1024L * 1024L
    private const val MAX_MIB = MAX_APK_BYTES / (1024 * 1024)
    private const val MAX_REDIRECTS = 5
    private const val HTTPS_PORT = 443
    private const val HTTP_OK = 200
    private const val CHUNK_BYTES = 16 * 1024
    private val https = BoundedHttps()

    private val downloadInFlight = AtomicBoolean(false)
    private val mutableEvents = MutableStateFlow<EmulatorInstallEvent?>(null)
    val events: StateFlow<EmulatorInstallEvent?> = mutableEvents.asStateFlow()

    private val mutableProgress = MutableStateFlow<EmulatorDownloadProgress?>(null)
    val progress: StateFlow<EmulatorDownloadProgress?> = mutableProgress.asStateFlow()

    /** Called by [UpdateResultReceiver]; never launches UI from the receiver, only publishes for foreground dialogs. */
    @Synchronized
    internal fun installerAnswered(session: Int, status: Int, confirmation: Intent?) {
        val current = mutableEvents.value as? EmulatorInstallEvent.Confirming ?: return
        if (current.sessionId != session) return
        val next = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                if (confirmation != null) current.copy(prompt = confirmation, retryRequired = false)
                else EmulatorInstallEvent.Failed(
                    current.entryId, session, current.label, R.string.emu_install_prompt,
                )
            PackageInstaller.STATUS_SUCCESS ->
                EmulatorInstallEvent.Installed(current.entryId, session, current.label)
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                EmulatorInstallEvent.Failed(current.entryId, session, current.label, R.string.emu_install_cancelled)
            else ->
                EmulatorInstallEvent.Failed(current.entryId, session, current.label, R.string.emu_install_incomplete)
        }
        mutableEvents.compareAndSet(current, next)
    }

    /** Only one foreground observer can consume a prompt. Stale screens cannot clear a newer session. */
    @Synchronized
    fun takePrompt(event: EmulatorInstallEvent.Confirming): Boolean =
        event.prompt != null && !event.retryRequired && mutableEvents.compareAndSet(event, event.copy(prompt = null))

    /** Wait for a visible owner. Keep a refused launch attached to the exact committed session. */
    internal suspend fun showPrompt(
        lifecycle: Lifecycle,
        offered: EmulatorInstallEvent.Confirming,
        launch: (Intent) -> Unit,
    ) {
        val prompt = offered.prompt ?: return
        if (offered.retryRequired) return
        lifecycle.withResumed {
            if (!takePrompt(offered)) return@withResumed
            try {
                launch(Intent(prompt))
            } catch (failure: RuntimeException) {
                // The installer may already have delivered a replacement prompt or a terminal result.
                mutableEvents.compareAndSet(offered.copy(prompt = null), offered.copy(retryRequired = true))
                if (failure is CancellationException) throw failure
            }
        }
    }

    /** Only another explicit request for this entry may retry. A stale observer cannot claim the fresh copy. */
    internal fun retryPrompt(pending: EmulatorInstallEvent.Confirming, requestedEntry: String): Boolean {
        val prompt = pending.prompt ?: return false
        return pending.retryRequired && pending.entryId == requestedEntry &&
            mutableEvents.compareAndSet(pending, pending.copy(prompt = Intent(prompt), retryRequired = false))
    }

    @Synchronized
    fun clearEvent(event: EmulatorInstallEvent) {
        mutableEvents.compareAndSet(event, null)
    }

    @Synchronized
    internal fun claimSession(next: EmulatorInstallEvent.Confirming): Boolean {
        if (mutableEvents.value is EmulatorInstallEvent.Confirming) return false
        mutableEvents.value = next
        return true
    }

    /** The prior result might have been lost while no foreground dialog was attached. */
    private suspend fun pendingInstall(context: Context, requestedEntry: String): String? {
        val pending = mutableEvents.value as? EmulatorInstallEvent.Confirming ?: return null
        val installer = context.packageManager.packageInstaller
        if (installer.getSessionInfo(pending.sessionId) == null) {
            clearEvent(pending)
            return null
        }
        currentCoroutineContext().ensureActive()
        if (retryPrompt(pending, requestedEntry)) return context.getString(R.string.emu_install_ready, pending.label)
        return context.getString(R.string.emu_install_pending, pending.label)
    }

    /** Vetted official upstream emulator CDN hosts paired with mandatory SHA-256 cert pinning (INV-916, INV-ONB-19). */
    internal val OFFICIAL_EMULATOR_DOWNLOAD_HOSTS = setOf(
        "buildbot.libretro.com",
        "dl.dolphin-emu.org",
        "www.ppsspp.org",
    )

    /** True only for vetted GitHub or official emulator CDN HTTPS hosts on port 443 with no userinfo/fragment. */
    internal fun isAllowedDownloadUrl(url: String): Boolean {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.rawUserInfo != null || uri.rawFragment != null) return false
        if (uri.port != -1 && uri.port != HTTPS_PORT) return false
        val target = HttpsTarget.parse(url) ?: return false
        if (target.port != HTTPS_PORT) return false
        val host = target.host.lowercase()
        return host == ReleaseFeed.DOWNLOAD_HOST ||
            host == ReleaseFeed.API_HOST ||
            host in ReleaseFeed.ASSET_HOSTS ||
            host in OFFICIAL_EMULATOR_DOWNLOAD_HOSTS
    }

    sealed interface Result {
        data class Committed(val sessionId: Int) : Result
        data class Blocked(val reason: String) : Result
    }

    fun hasEnoughStorage(directory: File, apkBytes: Long): Boolean = try {
        val stat = StatFs(directory.absolutePath)
        apkBytes in 1L..MAX_APK_BYTES && stat.availableBytes >= (apkBytes * 2L + MIN_HEADROOM_BYTES)
    } catch (_: Exception) {
        false
    }

    /** Streaming storage floor: retains [MIN_HEADROOM_BYTES] plus space for PackageInstaller staging copy (DEF-19c). */
    private fun hasStreamingHeadroom(directory: File, downloadedSoFar: Long): Boolean = try {
        val stat = StatFs(directory.absolutePath)
        stat.availableBytes >= (downloadedSoFar + MIN_HEADROOM_BYTES)
    } catch (_: Exception) {
        false
    }

    fun installedCertSha256(context: Context, packageName: String): String? {
        val info = installedPackageInfo(context, packageName, PackageManager.GET_SIGNING_CERTIFICATES) ?: return null
        val bytes = info.signingInfo?.apkContentsSigners?.singleOrNull()?.toByteArray() ?: return null
        return sha256Hex(bytes)
    }

    private fun installedLongVersionCode(context: Context, packageName: String): Long? =
        installedPackageInfo(context, packageName, 0)?.longVersionCode

    private fun installedPackageInfo(context: Context, packageName: String, flags: Int) = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, flags)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** One official signer must agree across the verified signing block and Android's archive metadata. */
    internal fun candidateSigner(verified: List<ApkSigner>, facts: ApkFacts): ApkSigner? {
        if (facts.multipleSigners) return null
        val signer = verified.singleOrNull() ?: return null
        return signer.takeIf { it.kind == SignerKind.ORDINARY && it == facts.signers.singleOrNull() }
    }

    private suspend fun startVerifiedInstall(
        context: Context,
        entry: EmulatorReleaseEntry,
        apkFile: File,
        expectedFileSha256: String,
    ): Result {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (!apkFile.isFile || !apkFile.canRead()) {
            return Result.Blocked(context.getString(R.string.emu_install_missing))
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            return Result.Blocked(context.getString(R.string.emulator_catalog_permission))
        }
        val apkSize = apkFile.length()
        if (apkSize !in 1L..MAX_APK_BYTES) {
            return Result.Blocked(context.getString(R.string.emu_install_limit, MAX_MIB))
        }
        if (!hasEnoughStorage(context.cacheDir, apkSize)) {
            return Result.Blocked(context.getString(R.string.emu_install_storage))
        }

        // 1. Cryptographic APK Signature Scheme v2/v3 block verification.
        val verifiedCerts = ApkSigningBlockVerifier.verifiedCertificates(apkFile)
        if (verifiedCerts.isEmpty()) {
            return Result.Blocked(context.getString(R.string.emu_install_verify))
        }
        val signers = verifiedCerts.map(ApkInspector::signer)

        // 2. Android manifest & anti-downgrade verification (mirrors UpdateAdmission).
        val apkFacts = ApkInspector.inspect(context, apkFile)
            ?: return Result.Blocked(context.getString(R.string.emu_install_invalid))
        if (apkFacts.packageName != entry.packageName) {
            return Result.Blocked(context.getString(R.string.emu_install_mismatch, entry.label))
        }
        if (apkFacts.debuggable) {
            return Result.Blocked(context.getString(R.string.emu_install_debug))
        }
        val matchedSigner = candidateSigner(signers, apkFacts)
            ?: return Result.Blocked(context.getString(R.string.emu_install_verify))
        val installedCode = installedLongVersionCode(context, entry.packageName)
        if (installedCode != null && apkFacts.versionCode <= installedCode) {
            return Result.Blocked(context.getString(R.string.emu_install_old))
        }

        // 3. Policy admission gate (fail-closed cert pin + cross-sign check).
        val installedCert = installedCertSha256(context, entry.packageName)
        if (installedCode != null && installedCert == null) {
            return Result.Blocked(context.getString(R.string.emu_install_current_signer))
        }
        val decision = EmulatorUpdateCatalog.evaluateAdmission(
            entry = entry,
            deviceAbis = Build.SUPPORTED_ABIS.toSet(),
            installedCertSha256 = installedCert,
            candidateCertSha256 = matchedSigner.sha256,
        )
        if (decision !is EmulatorUpdateDecision.AllowDirectInstall) {
            val message = when (decision) {
                is EmulatorUpdateDecision.ManagedByGooglePlay -> R.string.emu_install_store
                is EmulatorUpdateDecision.UnsupportedAbi -> R.string.emu_install_abi
                else -> R.string.emu_install_verify
            }
            return Result.Blocked(context.getString(message))
        }

        val installer = context.packageManager.packageInstaller
        caller.ensureActive()
        UpdateInstaller.abandonStaleSessions(installer, entry.packageName)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(entry.packageName)
            setSize(apkSize)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
            }
        }

        val sessionId = try {
            installer.createSession(params)
        } catch (_: IOException) {
            return Result.Blocked(context.getString(R.string.emu_install_session))
        } catch (_: SecurityException) {
            return Result.Blocked(context.getString(R.string.emu_install_denied))
        }

        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                FileInputStream(apkFile).use { input ->
                    session.openWrite("base.apk", 0, apkSize).use { out ->
                        val buf = ByteArray(CHUNK_BYTES)
                        while (true) {
                            caller.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > apkSize) {
                                return Result.Blocked(context.getString(R.string.emu_install_changed))
                            }
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                        session.fsync(out)
                    }
                }
                val streamedSha = UpdateAdmission.hex(digest.digest())
                if (total != apkSize || !streamedSha.equals(expectedFileSha256, ignoreCase = true)) {
                    return Result.Blocked(context.getString(R.string.emu_install_changed))
                }
                val sender = UpdateInstaller.commitSessionSender(context, sessionId)
                val pending = EmulatorInstallEvent.Confirming(entry.id, sessionId, entry.label, prompt = null)
                if (!claimSession(pending)) {
                    return Result.Blocked(context.getString(R.string.emu_install_confirming))
                }
                caller.ensureActive()
                session.commit(sender)
                committed = true
            }
            return Result.Committed(sessionId)
        } catch (_: IOException) {
            return Result.Blocked(context.getString(R.string.emu_install_write))
        } finally {
            if (!committed) {
                val current = mutableEvents.value
                if (current is EmulatorInstallEvent.Confirming && current.sessionId == sessionId) {
                    mutableEvents.compareAndSet(current, null)
                }
                try {
                    installer.abandonSession(sessionId)
                } catch (_: Exception) {
                }
            }
        }
    }

    /** Downloads an official HTTPS APK, hashes it, verifies its signature & manifest, and prompts Android's installer. */
    suspend fun downloadAndInstallVerified(
        context: Context,
        entry: EmulatorReleaseEntry,
        downloadUrl: String,
    ): String {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (entry.directCertSha256Allowlist.isEmpty()) {
            return context.getString(R.string.emu_install_official, entry.label)
        }
        if (!isAllowedDownloadUrl(downloadUrl)) {
            return context.getString(R.string.emu_install_source, entry.label)
        }
        if (!downloadInFlight.compareAndSet(false, true)) return context.getString(R.string.emu_install_busy)
        // Own the gate through cache allocation and cleanup, even when Android refuses a cache path.
        return try {
            // An already verified session can be retried without allocating another download.
            pendingInstall(context, entry.id)?.let { return it }
            caller.ensureActive()
            val tempFile = try {
                File.createTempFile("emu_install_${entry.id}_", ".apk", context.cacheDir)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                caller.ensureActive()
                return context.getString(R.string.emu_install_temp)
            }
            try {
                transfer(context, entry, downloadUrl, tempFile)
            } finally {
                try { tempFile.delete() } catch (_: SecurityException) { /* Cache eviction can retry. */ }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            caller.ensureActive()
            context.getString(R.string.emulator_catalog_request_failed, entry.label)
        } finally {
            mutableProgress.value = null
            downloadInFlight.set(false)
        }
    }

    private suspend fun transfer(
        context: Context,
        entry: EmulatorReleaseEntry,
        downloadUrl: String,
        tempFile: File,
    ): String {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (!hasEnoughStorage(context.cacheDir, 1L)) return context.getString(R.string.emu_install_storage)
        mutableProgress.value = EmulatorDownloadProgress(entry.id, entry.label, EmulatorDownloadPhase.CONNECTING)
        val digest = MessageDigest.getInstance("SHA-256")
        var currentUrl = downloadUrl
        var downloaded = 0L
        var lastReported = 0L
        var storageAborted = false
        var limitAborted = false
        val downloading = EmulatorDownloadProgress(entry.id, entry.label, EmulatorDownloadPhase.DOWNLOADING, 0L, -1L)
        repeat(MAX_REDIRECTS + 1) {
            caller.ensureActive()
            if (!isAllowedDownloadUrl(currentUrl)) return context.getString(R.string.emu_install_link)
            val target = HttpsTarget.parse(currentUrl) ?: return context.getString(R.string.emu_install_link)
            val request = HttpsRequest(target, BodyRole.Package, "GoldenageRetro-VerifiedInstall")
            downloaded = 0L
            lastReported = 0L
            storageAborted = false
            limitAborted = false
            digest.reset()
            val outcome = FileOutputStream(tempFile).use { out ->
                https.download(request, MAX_APK_BYTES) { chunk, count ->
                    caller.ensureActive()
                    if (storageAborted || limitAborted) throw IOException("Transfer aborted")
                    if (downloaded == 0L) mutableProgress.value = downloading
                    downloaded += count
                    if (downloaded > MAX_APK_BYTES) {
                        limitAborted = true
                        throw IOException("Package exceeds size limit")
                    }
                    digest.update(chunk, 0, count)
                    out.write(chunk, 0, count)
                    if (downloaded - lastReported >= 131_072L) {
                        lastReported = downloaded
                        if (!hasStreamingHeadroom(context.cacheDir, downloaded)) {
                            storageAborted = true
                            throw IOException("Insufficient storage headroom")
                        }
                        mutableProgress.value = downloading.copy(bytesDownloaded = downloaded)
                    }
                }
            }
            if (storageAborted) return context.getString(R.string.emu_install_storage)
            if (limitAborted) return context.getString(R.string.emu_install_limit, MAX_MIB)
            when (outcome) {
                is HttpsResult.Redirected -> {
                    val resolved = try { URI(currentUrl).resolve(outcome.location).toString() } catch (_: Exception) { null }
                    if (resolved.isNullOrBlank() || !isAllowedDownloadUrl(resolved)) {
                        return context.getString(R.string.emu_install_link)
                    }
                    currentUrl = resolved
                }
                is HttpsResult.Answered -> {
                    if (outcome.status != HTTP_OK) return context.getString(R.string.emu_install_http, outcome.status)
                    caller.ensureActive()
                    if (downloaded <= 0L) return context.getString(R.string.emu_install_changed)
                    mutableProgress.value = downloading.copy(
                        phase = EmulatorDownloadPhase.VERIFYING, bytesDownloaded = downloaded, totalBytes = downloaded,
                    )
                    val sha = UpdateAdmission.hex(digest.digest())
                    return when (val res = startVerifiedInstall(context, entry, tempFile, sha)) {
                        is Result.Committed -> context.getString(R.string.emu_install_ready, entry.label)
                        is Result.Blocked -> res.reason
                    }
                }
                is HttpsResult.Throttled -> return context.getString(R.string.emu_install_http, outcome.status)
                is HttpsResult.Paused -> return context.getString(R.string.emu_install_http, 429)
                is HttpsResult.Refused -> return context.getString(R.string.emu_install_link)
                is HttpsResult.Failed -> return when (outcome.failure) {
                    Failure.TooLarge -> context.getString(R.string.emu_install_limit, MAX_MIB)
                    else -> context.getString(R.string.emu_install_link)
                }
            }
        }
        return context.getString(R.string.emu_install_link)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
