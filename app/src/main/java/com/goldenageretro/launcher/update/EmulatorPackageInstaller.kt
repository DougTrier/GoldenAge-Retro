/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
import java.net.URL
import java.security.MessageDigest

/** Foreground-observed Android PackageInstaller callback state for official emulator sessions (INV-916). */
internal sealed interface EmulatorInstallEvent {
    data class Confirming(val sessionId: Int, val label: String, val prompt: Intent?) : EmulatorInstallEvent
    data class Installed(val sessionId: Int, val label: String) : EmulatorInstallEvent
    data class Failed(val sessionId: Int, val label: String, val reason: String) : EmulatorInstallEvent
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
 * Mirrors [UpdateInstaller]: verifies APK Signing Block v2/v3 via [ApkSigningBlockVerifier],
 * rejects cross-signed updates against Play-signed installs, checks free storage space, hashes
 * streamed bytes on-the-fly, and ALWAYS enforces `USER_ACTION_REQUIRED` per PRIVACY.md and
 * config/manifest-surface.json (zero silent installs, zero ADB).
 */
internal object EmulatorPackageInstaller {
    private const val CHUNK_BYTES = 64 * 1024
    private const val MIN_HEADROOM_BYTES = 250L * 1024L * 1024L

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
                else EmulatorInstallEvent.Failed(session, current.label, "Android did not provide an install prompt.")
            PackageInstaller.STATUS_SUCCESS ->
                EmulatorInstallEvent.Installed(session, current.label)
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                EmulatorInstallEvent.Failed(session, current.label, "${current.label} install cancelled.")
            else ->
                EmulatorInstallEvent.Failed(session, current.label, "${current.label} install did not complete.")
        }
        mutableEvents.compareAndSet(current, next)
    }

    fun promptShown(prompt: Intent) {
        val current = mutableEvents.value as? EmulatorInstallEvent.Confirming ?: return
        if (current.prompt === prompt) mutableEvents.compareAndSet(current, current.copy(prompt = null))
    }

    fun clearEvent() {
        mutableEvents.value = null
    }

    sealed interface Result {
        data class Committed(val sessionId: Int) : Result
        data class Blocked(val reason: String) : Result
    }

    fun hasEnoughStorage(directory: File, apkBytes: Long): Boolean = try {
        val stat = StatFs(directory.absolutePath)
        stat.availableBytes >= (apkBytes * 2L + MIN_HEADROOM_BYTES)
    } catch (_: Exception) {
        false
    }

    fun installedCertSha256(context: Context, packageName: String): String? {
        val info = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                )
            } else {
                // Deprecated flag fallback for API 30-32 where PackageInfoFlags is unavailable.
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val bytes = info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray() ?: return null
        return sha256Hex(bytes)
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
        if (!hasEnoughStorage(context.cacheDir, apkSize)) {
            return Result.Blocked("Not enough free storage space for safe installation")
        }

        val certs = ApkSigningBlockVerifier.verifiedCertificates(apkFile)
        val candidateCert = certs.firstOrNull()?.let(::sha256Hex)
            ?: return Result.Blocked("APK failed cryptographic signing block verification")

        val installedCert = installedCertSha256(context, entry.packageName)
        val decision = EmulatorUpdateCatalog.evaluateAdmission(
            entry = entry,
            deviceAbis = Build.SUPPORTED_ABIS.toSet(),
            installedCertSha256 = installedCert,
            candidateCertSha256 = candidateCert,
        )
        if (decision !is EmulatorUpdateDecision.AllowDirectInstall) {
            return Result.Blocked("Install blocked by policy: $decision")
        }

        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(entry.packageName)
            setSize(apkSize)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Always require Android's confirmation per PRIVACY.md & manifest-surface.json.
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
                val streamedSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!streamedSha.equals(expectedFileSha256, ignoreCase = true)) {
                    return Result.Blocked("APK SHA-256 changed while streaming; session aborted")
                }
                val callbackIntent = Intent(UpdateInstaller.ACTION)
                    .setClass(context, UpdateResultReceiver::class.java)
                    .setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val sender = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags).intentSender
                mutableEvents.value = EmulatorInstallEvent.Confirming(sessionId, entry.label, prompt = null)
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

    /** Downloads an official HTTPS APK, hashes it, verifies its signature, and launches Android's installer prompt. */
    fun downloadAndInstallVerified(
        context: Context,
        entry: EmulatorReleaseEntry,
        downloadUrl: String,
    ): String {
        if (!downloadUrl.startsWith("https://")) return "Refused non-HTTPS download URL."
        val tempFile = File(context.cacheDir, "emu_install_${entry.id}.apk")
        val conn = (URL(downloadUrl).openConnection() as? HttpURLConnection)
            ?: return "Unable to open download connection."
        return try {
            mutableProgress.value = EmulatorDownloadProgress(entry.id, entry.label, "Connecting to")
            conn.connectTimeout = 10_000
            conn.readTimeout = 25_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "GoldenageRetro-VerifiedInstall")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return "Download failed (HTTP ${conn.responseCode})."
            val totalBytes = conn.contentLengthLong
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
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        downloaded += n
                        if (downloaded - lastReported >= 131_072L || (totalBytes > 0L && downloaded >= totalBytes)) {
                            lastReported = downloaded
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
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            when (val res = startVerifiedInstall(context, entry, tempFile, sha)) {
                is Result.Committed -> "${entry.label} verified! Confirm Android's install prompt."
                is Result.Blocked -> res.reason
            }
        } catch (e: Exception) {
            "Install failed for ${entry.label}: ${e.message ?: "network error"}"
        } finally {
            mutableProgress.value = null
            conn.disconnect()
            tempFile.delete()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
