/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import java.security.MessageDigest

/** The installed app, as Android reports it: what an update must match and exceed. */
internal data class InstalledApp(
    val packageName: String,
    val versionCode: Long,
    /** SHA-256 of each certificate that signs the installed APK's contents, lowercase hex. */
    val signers: List<String>,
    /** True in a release build, where a debug-signed or debuggable APK is never an update. */
    val releaseBuild: Boolean,
)

/** What kind of certificate signs an APK, read from the certificate itself. */
internal enum class SignerKind {
    ORDINARY,

    /** The Android Gradle plugin's generated debug key: `CN=Android Debug, O=Android, C=US`. */
    ANDROID_DEBUG,

    /** A certificate that could not be read as X.509. */
    UNREADABLE,
}

internal data class ApkSigner(val sha256: String, val kind: SignerKind)

/** What Android reports about a downloaded APK file ([ApkInspector]). Reading it is not verifying its signature. */
internal data class ApkFacts(
    val packageName: String,
    val versionCode: Long,
    val signers: List<ApkSigner>,
    val multipleSigners: Boolean,
    val debuggable: Boolean,
)

/** A staged download: its exact length and the SHA-256 of exactly those bytes. */
internal data class StagedApk(val bytes: Long, val sha256: String)

internal enum class UpdateRefusal {
    TOO_LARGE, INCOMPLETE, DIGEST_MISMATCH, NOT_AN_APP, WRONG_APP, VERSION_MISMATCH, NOT_NEWER,
    NO_SIGNER, SEVERAL_SIGNERS, WRONG_SIGNER, DEBUG_SIGNER, DEBUGGABLE,
}

internal sealed interface Admission {
    /** Every check passed; only these exact bytes may be handed to Android's installer. */
    data class Admitted(val versionCode: Long, val sha256: String, val bytes: Long) : Admission
    data class Refused(val reason: UpdateRefusal) : Admission
}

/**
 * Whether a downloaded APK may be offered to Android's installer (IMP-17.04, IMPLEMENTATION-BASELINE-495; INV-114,
 * INV-138, INV-139). Pure: every input is a fact read elsewhere. The procedure is three independent gates, none of
 * which stands in for another:
 *
 * 1. the bytes are exactly the published size and hash to the published SHA-256 (integrity of the download);
 * 2. Android reads the file as this app, at the release's version code and strictly newer than the installed one,
 *    signed by exactly one certificate equal to the installed app's own (pin = self, INV-114);
 * 3. Android's own installer verifies the APK signature again at install and asks the user to confirm (INV-138).
 *
 * Equal or lower versions are refused: going back is a deliberate re-release under a higher version code (INV-139).
 */
internal object UpdateAdmission {
    /** Whether [offered] is worth downloading at all: strictly newer than what is installed. */
    fun newer(installed: InstalledApp, offered: ReleaseFeed.Version): Boolean = offered.code > installed.versionCode

    fun admit(installed: InstalledApp, release: ReleaseFeed.Release, publishedSha256: String, staged: StagedApk,
        apk: ApkFacts?): Admission {
        if (staged.bytes > ReleaseFeed.MAX_APK_BYTES) return refuse(UpdateRefusal.TOO_LARGE)
        if (staged.bytes != release.apk.size) return refuse(UpdateRefusal.INCOMPLETE)
        val published = hex(publishedSha256) ?: return refuse(UpdateRefusal.DIGEST_MISMATCH)
        val actual = hex(staged.sha256) ?: return refuse(UpdateRefusal.DIGEST_MISMATCH)
        if (!MessageDigest.isEqual(published, actual)) return refuse(UpdateRefusal.DIGEST_MISMATCH)
        if (apk == null) return refuse(UpdateRefusal.NOT_AN_APP)
        if (apk.packageName != installed.packageName) return refuse(UpdateRefusal.WRONG_APP)
        if (apk.versionCode != release.version.code) return refuse(UpdateRefusal.VERSION_MISMATCH)
        if (apk.versionCode <= installed.versionCode) return refuse(UpdateRefusal.NOT_NEWER)
        signedLikeThisCopy(installed, apk)?.let { return refuse(it) }
        return Admission.Admitted(apk.versionCode, staged.sha256, staged.bytes)
    }

    /**
     * An update a friend sent (IMP-32.17, baseline 1071, INV-680): no release feed vouches for it, so the staged bytes'
     * own SHA-256 is what Android's installer must receive, and every check the feed does not supply is the same as for
     * a release: within the cap, this app, strictly newer, exactly this copy's one signer, no test build into a release.
     */
    fun admitFile(installed: InstalledApp, staged: StagedApk, apk: ApkFacts?): Admission {
        if (staged.bytes !in 1..ReleaseFeed.MAX_APK_BYTES) return refuse(UpdateRefusal.TOO_LARGE)
        if (hex(staged.sha256) == null) return refuse(UpdateRefusal.DIGEST_MISMATCH)
        if (apk == null) return refuse(UpdateRefusal.NOT_AN_APP)
        if (apk.packageName != installed.packageName) return refuse(UpdateRefusal.WRONG_APP)
        if (apk.versionCode <= installed.versionCode) return refuse(UpdateRefusal.NOT_NEWER)
        signedLikeThisCopy(installed, apk)?.let { return refuse(it) }
        return Admission.Admitted(apk.versionCode, staged.sha256, staged.bytes)
    }

    /** Pin = self (INV-114): exactly one signer, equal to this copy's own; in a release, no test build. */
    private fun signedLikeThisCopy(installed: InstalledApp, apk: ApkFacts): UpdateRefusal? {
        if (apk.signers.isEmpty()) return UpdateRefusal.NO_SIGNER
        if (apk.multipleSigners || apk.signers.size != 1) return UpdateRefusal.SEVERAL_SIGNERS
        val signer = apk.signers.single()
        val own = installed.signers.singleOrNull() ?: return UpdateRefusal.WRONG_SIGNER
        if (signer.kind == SignerKind.UNREADABLE) return UpdateRefusal.WRONG_SIGNER
        val expected = hex(own) ?: return UpdateRefusal.WRONG_SIGNER
        val presented = hex(signer.sha256) ?: return UpdateRefusal.WRONG_SIGNER
        if (!MessageDigest.isEqual(expected, presented)) return UpdateRefusal.WRONG_SIGNER
        if (installed.releaseBuild && signer.kind == SignerKind.ANDROID_DEBUG) return UpdateRefusal.DEBUG_SIGNER
        if (installed.releaseBuild && apk.debuggable) return UpdateRefusal.DEBUGGABLE
        return null
    }

    private fun refuse(reason: UpdateRefusal) = Admission.Refused(reason)

    /** 32 bytes from 64 lowercase hex digits, or null. */
    internal fun hex(text: String): ByteArray? {
        if (text.length != 64 || text.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        return ByteArray(32) { index -> text.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    internal fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            append(DIGITS[value shr 4]); append(DIGITS[value and 0x0f])
        }
    }

    private const val DIGITS = "0123456789abcdef"
}
