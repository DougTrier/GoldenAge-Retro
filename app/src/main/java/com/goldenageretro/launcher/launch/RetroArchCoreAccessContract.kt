/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.security.MessageDigest

/**
 * The decisions behind an explicit RetroArch core read grant (IMPLEMENTATION-BASELINE-281), kept free of Android services
 * so each refusal is tested directly. Nothing here grants, persists or reads anything: [RetroArchCoreAccess] observes
 * what Android actually reports and these functions decide what that observation is allowed to mean. A granted cores
 * directory is never core presence; only [RetroArchCoreInventory]'s actual byte read is (INV-13/377).
 */
internal object RetroArchCoreAccessContract {
    /**
     * A registered core name used only to derive the cores directory through [RetroArchCoreContract.coreDocumentId], so
     * the directory obeys exactly the same current-user/package path rules as every core document. It names no file
     * that is opened or assumed present.
     */
    private const val PROBE_CORE = "pcsx_rearmed"
    /** Android's per-user UID range: the user of a UID is UID / range. */
    private const val PER_USER_RANGE = 100_000
    private const val MAX_LABEL = 64

    /** The Android user that owns [uid]. */
    fun userOf(uid: Int): Int = uid / PER_USER_RANGE

    /**
     * The cores directory document ID for [packageName] at [dataDir] when [dataDir] is that package's own home for
     * [userId] (`/data/data/<pkg>` only for user 0, `/data/user/<userId>/<pkg>`, or the adopted-storage form); else null.
     * Another user's or package's home, a relative, trailing-slash or climbing path is refused, never normalised.
     */
    fun coresDirectory(dataDir: String, packageName: String, userId: Int): String? {
        if (userId < 0 || !currentUserHome(dataDir, packageName, userId)) return null
        return RetroArchCoreContract.coreDocumentId(dataDir, packageName, PROBE_CORE)?.substringBeforeLast('/')
    }

    private fun currentUserHome(dataDir: String, packageName: String, userId: Int): Boolean {
        if (!dataDir.startsWith("/")) return false
        val parts = dataDir.substring(1).split('/')
        if (parts.lastOrNull() != packageName) return false
        val user = userId.toString()
        return when (parts.size) {
            3 -> parts[0] == "data" && parts[1] == "data" && userId == 0
            4 -> parts[0] == "data" && parts[1] == "user" && parts[2] == user
            6 -> parts[0] == "mnt" && parts[1] == "expand" && parts[3] == "user" && parts[4] == user
            else -> false
        }
    }

    /** The provider document a picker may open first. It is a location hint only and grants nothing. */
    fun initialUri(authority: String, coresDir: String): Uri = DocumentsContract.buildDocumentUri(authority, coresDir)

    /**
     * True only when [uri] is exactly the canonical tree URI of [coresDir] on [authority]: no other user's authority
     * form, no parent home, sibling, child, single document, query, fragment or alternative encoding.
     */
    fun isSelectedCoresTree(uri: Uri?, authority: String, coresDir: String): Boolean {
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != authority) return false
        if (uri.query != null || uri.fragment != null) return false
        val segments = uri.pathSegments
        if (segments.size != 2 || segments[0] != "tree" || segments[1] != coresDir) return false
        return uri == DocumentsContract.buildTreeDocumentUri(authority, coresDir)
    }

    /** Android returned a read grant it allows to be persisted. Write is never required, requested or persisted. */
    fun persistableRead(flags: Int): Boolean {
        val required = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        return (flags and required) == required
    }

    /** A short display name for the package, never blank and never longer than the chooser can present. */
    fun label(raw: CharSequence?, packageName: String): String =
        raw?.toString()?.filterNot { it.isISOControl() }?.trim()?.take(MAX_LABEL)?.takeIf { it.isNotEmpty() } ?: packageName

    /**
     * One SHA-256 over every identity fact that must not change between preparation and retention: package, UID (and
     * so user), version name and code, install and update times, data directory, provider authority and the SHA-256
     * of each signing certificate. Fields are length-prefixed so no two different identities encode alike. Null when
     * no signer is known: an unsigned or unreadable identity is never request authority.
     */
    fun installationFingerprint(packageName: String, uid: Int, versionName: String?, versionCode: Long, firstInstall: Long,
        lastUpdate: Long, dataDir: String, authority: String, signerSha256: List<String>): String? {
        if (signerSha256.isEmpty() || signerSha256.any { it.isEmpty() }) return null
        val sha = MessageDigest.getInstance("SHA-256")
        fun field(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            sha.update("${bytes.size}:".toByteArray(Charsets.UTF_8)); sha.update(bytes)
        }
        listOf(packageName, uid.toString(), versionName ?: "\u0000", versionCode.toString(), firstInstall.toString(),
            lastUpdate.toString(), dataDir, authority, signerSha256.size.toString()).forEach(::field)
        signerSha256.forEach(::field)
        return hex(sha.digest())
    }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    /**
     * The same installation as [prepared]: package, provider authority, data directory, location hint and installation
     * fingerprint all unchanged. The label is presentation only and may follow the locale.
     */
    fun sameInstallation(prepared: RetroArchCoreAccessRequest, current: RetroArchCoreAccessRequest): Boolean =
        prepared.packageName == current.packageName && prepared.authority == current.authority &&
            prepared.dataDir == current.dataDir && prepared.initialUri == current.initialUri &&
            prepared.installationFingerprint == current.installationFingerprint

    /** What a query of the selected tree's root document showed. */
    enum class Directory { Directory, NotDirectory, Denied, Failed }

    /** The next step once a selection has been observed. */
    sealed interface Admission {
        /** Android already holds a genuine persisted read grant for exactly this tree: nothing is taken again. */
        data object Keep : Admission
        /** Android returned a genuine persistable read grant for exactly this tree: persist READ only. */
        data object Take : Admission
        data class Done(val result: RetroArchCoreAccessResult) : Admission
    }

    /**
     * The refusal, if any, before the selected tree is queried, from observations only; null means the query may be
     * made. It authorizes only the query, never a later write. [unchanged] null means the installation could not be
     * re-read. [persistedRead] is Android's own persisted list containing exactly this tree as readable; [readAccess] is
     * Android's permission check now; [returnedFlags] are the flags the result actually carried. Flags alone never
     * grant: without actual read access the selection is refused, and a listed grant that no longer reads is uncertain,
     * not success.
     */
    fun beforeQuery(selected: Boolean, unchanged: Boolean?, persistedRead: Boolean, readAccess: Boolean,
        returnedFlags: Int): RetroArchCoreAccessResult? {
        if (!selected) return RetroArchCoreAccessResult.Rejected
        when (unchanged) {
            null -> return RetroArchCoreAccessResult.Unknown
            false -> return RetroArchCoreAccessResult.Changed
            true -> Unit
        }
        if (!readAccess) return if (persistedRead) RetroArchCoreAccessResult.Unknown else RetroArchCoreAccessResult.Rejected
        if (!persistedRead && !persistableRead(returnedFlags)) return RetroArchCoreAccessResult.Rejected
        return null
    }

    /**
     * The decision immediately before anything is persisted. [unchanged], [persistedRead] and [readAccess] must be fresh
     * observations made after the directory query; a pre-query observation never authorizes [Admission.Take]. Gives
     * [beforeQuery]'s refusal for those fresh facts, else what the query of the selected tree's root showed.
     * [directory] null (no query result) is uncertain. Only an actual directory proceeds.
     */
    fun admission(selected: Boolean, unchanged: Boolean?, persistedRead: Boolean, readAccess: Boolean, returnedFlags: Int,
        directory: Directory?): Admission {
        beforeQuery(selected, unchanged, persistedRead, readAccess, returnedFlags)?.let { return Admission.Done(it) }
        return when (directory) {
            null, Directory.Failed -> Admission.Done(RetroArchCoreAccessResult.Unknown)
            Directory.NotDirectory, Directory.Denied -> Admission.Done(RetroArchCoreAccessResult.Rejected)
            Directory.Directory -> if (persistedRead) Admission.Keep else Admission.Take
        }
    }

    /**
     * The result after [Admission.Keep] or [Admission.Take]: Granted only when Android's persisted list now reads back
     * exactly this tree as readable, Android's permission check currently allows reading it, and the installation is
     * still the prepared one. A missing readback, a failed current check or an unreadable installation is Unknown;
     * nothing is retried, released or reported as success.
     */
    fun readback(persistedRead: Boolean, readAccess: Boolean, unchanged: Boolean?): RetroArchCoreAccessResult = when {
        !persistedRead || !readAccess -> RetroArchCoreAccessResult.Unknown
        unchanged == null -> RetroArchCoreAccessResult.Unknown
        !unchanged -> RetroArchCoreAccessResult.Changed
        else -> RetroArchCoreAccessResult.Granted
    }
}
