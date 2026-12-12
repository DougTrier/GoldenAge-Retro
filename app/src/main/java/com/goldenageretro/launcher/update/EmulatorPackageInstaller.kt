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
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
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
        val reason: String,
    ) : EmulatorInstallEvent
}

/** Live foreground download & signature-verification progress for an emulator APK transfer (INV-916). */
internal data class EmulatorDownloadProgress(
    val entryId: String,
    val label: String,
    val phase: String,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
) {
    val fraction: Float?
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null

    fun summaryText(): String {
        val dlMb = bytesDownloaded / (1024.0 * 1024.0)
        return when {
            totalBytes > 0L && bytesDownloaded > 0L -> {
                val totalMb = totalBytes / (1024.0 * 1024.0)
                val pct = ((bytesDownloaded * 100L) / totalBytes).coerceIn(0L, 100L)
                "$phase $label · %.1f / %.1f MB (%d%%)".format(dlMb, totalMb, pct)
            }
            bytesDownloaded > 0L -> "$phase $label · %.1f MB".format(dlMb)
            else -> "$phase $label..."
        }
    }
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
    private const val CHUNK_BYTES = 64 * 1024
    private const val MIN_HEADROOM_BYTES = 250L * 1024L * 1024L
    internal const val MAX_APK_BYTES = 256L * 1024L * 1024L
    private const val MAX_REDIRECTS = 5

    private val downloadInFlight = AtomicBoolean(false)
    private val mutableEvents = MutableStateFlow<EmulatorInstallEvent?>(null)
    val events: StateFlow<EmulatorInstallEvent?> = mutableEvents.asStateFlow()

    private val mutableProgress = MutableStateFlow<EmulatorDownloadProgress?>(null)
    val progress: StateFlow<EmulatorDownloadProgress?> = mutableProgress.asStateFlow()

    /** Called by [UpdateResultReceiver]; never launches UI from the receiver, only publishes for foreground dialogs. */
    internal fun installerAnswered(session: Int, status: Int, confirmation: Intent?) {
        val current = mutableEvents.value as? EmulatorInstallEvent.Confirming ?: return
        if (current.sessionId != session) return
        val next = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                if (confirmation != null) current.copy(prompt = confirmation)
                else EmulatorInstallEvent.Failed(
                    current.entryId, session, current.label, "Android did not provide an install prompt.",
                )
            PackageInstaller.STATUS_SUCCESS ->
                EmulatorInstallEvent.Installed(current.entryId, session, current.label)
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                EmulatorInstallEvent.Failed(current.entryId, session, current.label, "${current.label} install cancelled.")
            else ->
                EmulatorInstallEvent.Failed(current.entryId, session, current.label, "${current.label} install did not complete.")
        }
        mutableEvents.compareAndSet(current, next)
    }

    fun promptShown(prompt: Intent) {
        val current = mutableEvents.value as? EmulatorInstallEvent.Confirming ?: return
        if (current.prompt === prompt) mutableEvents.compareAndSet(current, current.copy(prompt = null))
    }

    fun clearEvent(entryId: String? = null) {
        val current = mutableEvents.value ?: return
        if (entryId == null || current.entryId == entryId) {
            mutableEvents.compareAndSet(current, null)
        }
    }

    /** True only for vetted GitHub release/asset HTTPS hosts (no arbitrary third-party redirects). */
    internal fun isAllowedDownloadUrl(url: String): Boolean {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase() ?: return false
        return host == "github.com" ||
            host == "api.github.com" ||
            host.endsWith(".githubusercontent.com")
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

    fun installedCertSha256(context: Context, packageName: String): String? {
        val info = installedPackageInfo(context, packageName, PackageManager.GET_SIGNING_CERTIFICATES) ?: return null
        val bytes = info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray() ?: return null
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

    fun startVerifiedInstall(
        context: Context,
        entry: EmulatorReleaseEntry,
        apkFile: File,
        expectedFileSha256: String,
    ): Result {
        if (!apkFile.isFile || !apkFile.canRead()) {
            return Result.Blocked("Downloaded APK is missing or unreadable")
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            return Result.Blocked("Allow 'Install unknown apps' for Goldenage Retro first")
        }
        val apkSize = apkFile.length()
        if (apkSize !in 1L..MAX_APK_BYTES) {
            return Result.Blocked("APK size is outside the allowed limit")
        }
        if (!hasEnoughStorage(context.cacheDir, apkSize)) {
            return Result.Blocked("Not enough free storage space for safe installation")
        }

        // 1. Cryptographic APK Signature Scheme v2/v3 block verification.
        val verifiedCerts = ApkSigningBlockVerifier.verifiedCertificates(apkFile)
        if (verifiedCerts.isEmpty()) {
            return Result.Blocked("APK failed cryptographic signing block verification")
        }
        val signers = verifiedCerts.map(ApkInspector::signer)
        if (signers.any { it.kind != SignerKind.ORDINARY }) {
            return Result.Blocked("Rejected debug-signed or unreadable APK certificate")
        }
        val pinnedSet = entry.directCertSha256Allowlist.map { it.lowercase() }.toSet()
        val matchedSigner = signers.firstOrNull { it.sha256.lowercase() in pinnedSet }
            ?: return Result.Blocked("APK signer is not in the pinned certificate allowlist for ${entry.label}")

        // 2. Android manifest & anti-downgrade verification (mirrors UpdateAdmission).
        val apkFacts = ApkInspector.inspect(context, apkFile)
            ?: return Result.Blocked("Downloaded file is not a valid Android APK")
        if (apkFacts.packageName != entry.packageName) {
            return Result.Blocked("APK package (${apkFacts.packageName}) does not match ${entry.packageName}")
        }
        if (apkFacts.debuggable) {
            return Result.Blocked("Rejected debuggable APK build")
        }
        if (apkFacts.multipleSigners && matchedSigner.sha256.lowercase() !in pinnedSet) {
            return Result.Blocked("Rejected multi-signer APK")
        }
        val installedCode = installedLongVersionCode(context, entry.packageName)
        if (installedCode != null && apkFacts.versionCode <= installedCode) {
            return Result.Blocked("Downloaded APK is not newer than the installed version (anti-downgrade)")
        }

        // 3. Policy admission gate (fail-closed cert pin + cross-sign check).
        val installedCert = installedCertSha256(context, entry.packageName)
        val decision = EmulatorUpdateCatalog.evaluateAdmission(
            entry = entry,
            deviceAbis = Build.SUPPORTED_ABIS.toSet(),
            installedCertSha256 = installedCert,
            candidateCertSha256 = matchedSigner.sha256,
        )
        if (decision !is EmulatorUpdateDecision.AllowDirectInstall) {
            return Result.Blocked("Install blocked by security policy: $decision")
        }

        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { stale ->
            try {
                installer.abandonSession(stale.sessionId)
            } catch (_: SecurityException) {
            }
        }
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
        } catch (e: IOException) {
            return Result.Blocked("Unable to allocate installer session: ${e.message}")
        } catch (e: SecurityException) {
            return Result.Blocked("Installer permission refused: ${e.message}")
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
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > apkSize) {
                                return Result.Blocked("APK size changed while streaming")
                            }
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                        session.fsync(out)
                    }
                }
                val streamedSha = UpdateAdmission.hex(digest.digest())
                if (!streamedSha.equals(expectedFileSha256, ignoreCase = true)) {
                    return Result.Blocked("APK SHA-256 changed while streaming; session aborted")
                }
                val sender = UpdateInstaller.commitSessionSender(context, sessionId)
                mutableEvents.value = EmulatorInstallEvent.Confirming(entry.id, sessionId, entry.label, prompt = null)
                session.commit(sender)
                committed = true
            }
            return Result.Committed(sessionId)
        } catch (e: IOException) {
            return Result.Blocked("Failed writing APK to installer session: ${e.message}")
        } finally {
            if (!committed) {
                try {
                    installer.abandonSession(sessionId)
                } catch (_: Exception) {
                }
            }
        }
    }

    /** Downloads an official HTTPS APK, hashes it, verifies its signature & manifest, and prompts Android's installer. */
    fun downloadAndInstallVerified(
        context: Context,
        entry: EmulatorReleaseEntry,
        downloadUrl: String,
    ): String {
        if (entry.directCertSha256Allowlist.isEmpty()) {
            return "${entry.label} does not have a pinned signing certificate; install from its official page."
        }
        if (!isAllowedDownloadUrl(downloadUrl)) {
            return "Refused untrusted download host for ${entry.label}."
        }
        if (!downloadInFlight.compareAndSet(false, true)) {
            return "Another download is already in progress. Wait for it to finish."
        }
        val tempFile = try {
            File.createTempFile("emu_install_${entry.id}_", ".apk", context.cacheDir)
        } catch (_: IOException) {
            downloadInFlight.set(false)
            return "Unable to prepare temporary download file."
        }
        var conn: HttpURLConnection? = null
        return try {
            mutableProgress.value = EmulatorDownloadProgress(entry.id, entry.label, "Connecting to")
            conn = openValidatedHttpsConnection(downloadUrl)
                ?: return "Download blocked: untrusted redirect or network error."
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) return "Download failed (HTTP $code)."
            val totalBytes = conn.contentLengthLong
            if (totalBytes > MAX_APK_BYTES) {
                return "Download refused: APK exceeds ${MAX_APK_BYTES / (1024 * 1024)} MB safety limit."
            }
            val expectedBytes = if (totalBytes > 0L) totalBytes else 1L
            if (!hasEnoughStorage(context.cacheDir, expectedBytes)) {
                return "Not enough free storage space to download ${entry.label}."
            }
            mutableProgress.value = EmulatorDownloadProgress(entry.id, entry.label, "Downloading", 0L, totalBytes)
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastReported = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tempFile).use { out ->
                    val buf = ByteArray(CHUNK_BYTES)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        downloaded += n
                        if (downloaded > MAX_APK_BYTES) {
                            return "Download aborted: exceeded ${MAX_APK_BYTES / (1024 * 1024)} MB limit."
                        }
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        if (downloaded - lastReported >= 131_072L || (totalBytes > 0L && downloaded >= totalBytes)) {
                            lastReported = downloaded
                            if (!hasEnoughStorage(context.cacheDir, downloaded)) {
                                return "Download aborted: low free storage space."
                            }
                            mutableProgress.value = EmulatorDownloadProgress(
                                entry.id, entry.label, "Downloading", downloaded, totalBytes,
                            )
                        }
                    }
                }
            }
            mutableProgress.value = EmulatorDownloadProgress(
                entry.id, entry.label, "Verifying", downloaded, if (totalBytes > 0L) totalBytes else downloaded,
            )
            val sha = UpdateAdmission.hex(digest.digest())
            when (val res = startVerifiedInstall(context, entry, tempFile, sha)) {
                is Result.Committed -> "${entry.label} verified! Confirm Android's install prompt."
                is Result.Blocked -> res.reason
            }
        } catch (e: Exception) {
            "Install failed for ${entry.label}: ${e.message ?: "network error"}"
        } finally {
            mutableProgress.value = null
            conn?.disconnect()
            tempFile.delete()
            downloadInFlight.set(false)
        }
    }

    /** Manually follows HTTPS-only redirects across vetted GitHub asset hosts (max [MAX_REDIRECTS] hops). */
    private fun openValidatedHttpsConnection(initialUrl: String): HttpURLConnection? {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) {
            if (!isAllowedDownloadUrl(currentUrl)) return null
            val connection = (URL(currentUrl).openConnection() as? HttpURLConnection) ?: return null
            connection.connectTimeout = 10_000
            connection.readTimeout = 25_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "GoldenageRetro-VerifiedInstall")
            val code = connection.responseCode
            if (code in 301..308 && code != 304) {
                val loc = connection.getHeaderField("Location")
                connection.disconnect()
                if (loc.isNullOrBlank()) return null
                currentUrl = try {
                    URI(currentUrl).resolve(loc).toString()
                } catch (_: Exception) {
                    return null
                }
            } else {
                return connection
            }
        }
        return null
    }

    private fun sha256Hex(bytes: ByteArray): String =
        UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
