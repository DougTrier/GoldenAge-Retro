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
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.goldenageretro.launcher.BuildConfig
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.security.auth.x500.X500Principal

/**
 * What Android reports about this app and about a downloaded APK (IMPLEMENTATION-BASELINE-495).
 *
 * `getPackageArchiveInfo(path, GET_SIGNING_CERTIFICATES)` is metadata parsing. It is not, on its own, a claim that the
 * APK's signature was verified (RELEASE-SECURITY.md). It supplies the package, version code and signer facts that
 * [UpdateAdmission] compares; the bytes were already matched to the published SHA-256, and Android's installer verifies
 * the signature again, against the installed app's, when the user confirms.
 */
internal object ApkInspector {
    // In the certificate's own order: X500Principal equality compares the name's RDN sequence, and the Android debug
    // certificate reads C=US, O=Android, CN=Android Debug (apksigner, 2026-10-10). The reversed spelling never matched.
    private val ANDROID_DEBUG = X500Principal("C=US, O=Android, CN=Android Debug")

    /** This app as installed, or null when Android does not report its own signer. */
    fun installed(context: Context): InstalledApp? {
        val info = try {
            context.packageManager.info(context.packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        val signing = info.signingInfo ?: return null
        val signers = signing.apkContentsSigners?.map { sha256(it.toByteArray()) }.orEmpty()
        if (signers.isEmpty()) return null
        return InstalledApp(context.packageName, info.longVersionCode, signers, releaseBuild = !BuildConfig.DEBUG)
    }

    /** The facts Android reads from [apk], or null when it cannot read the file as an app. */
    @Suppress("DEPRECATION")
    fun inspect(context: Context, apk: File): ApkFacts? {
        val info = context.packageManager.archive(apk.path) ?: return null
        val signing = info.signingInfo
        val modernSigners = signing?.apkContentsSigners?.map { signer(it.toByteArray()) }.orEmpty()
        // Early Android 13 (TP1A) builds (e.g., Anbernic RG556) return null/empty signingInfo from
        // PackageInfoFlags-based getPackageArchiveInfo(GET_SIGNING_CERTIFICATES). Retry with legacy
        // GET_SIGNATURES only when modern signingInfo is absent so pin-to-self verification still works.
        val legacyInfo = if (modernSigners.isEmpty()) context.packageManager.archiveLegacy(apk.path) else null
        val legacySigning = legacyInfo?.signingInfo
        val legacyModern = legacySigning?.apkContentsSigners?.map { signer(it.toByteArray()) }.orEmpty()
        val legacyRaw = if (legacyModern.isEmpty()) legacyInfo?.signatures?.map { signer(it.toByteArray()) }.orEmpty()
            else emptyList()
        val signers = when {
            modernSigners.isNotEmpty() -> modernSigners
            legacyModern.isNotEmpty() -> legacyModern
            else -> legacyRaw
        }
        val multiple = signing?.hasMultipleSigners() == true || legacySigning?.hasMultipleSigners() == true ||
            signers.size > 1
        val debuggable = ((info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return ApkFacts(info.packageName, info.longVersionCode, signers,
            multipleSigners = multiple, debuggable = debuggable)
    }

    /** A certificate's SHA-256 and whether it is the Android Gradle plugin's generated debug certificate. */
    internal fun signer(certificate: ByteArray): ApkSigner {
        val kind = try {
            val parsed = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certificate)) as X509Certificate
            if (parsed.subjectX500Principal == ANDROID_DEBUG) SignerKind.ANDROID_DEBUG else SignerKind.ORDINARY
        } catch (_: CertificateException) {
            SignerKind.UNREADABLE
        } catch (_: ClassCastException) {
            SignerKind.UNREADABLE
        }
        return ApkSigner(sha256(certificate), kind)
    }

    private fun sha256(bytes: ByteArray): String = UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
    @Suppress("DEPRECATION")
    private fun PackageManager.info(name: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getPackageInfo(name, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)

    // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
    @Suppress("DEPRECATION")
    private fun PackageManager.archive(path: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)

    // Early Android 13 (TP1A) returns empty signingInfo with PackageInfoFlags; legacy int-flags fallback reads signers.
    @Suppress("DEPRECATION")
    private fun PackageManager.archiveLegacy(path: String): PackageInfo? =
        getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES)
}
