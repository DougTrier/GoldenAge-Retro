/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import com.goldenageretro.launcher.storage.OwnedDownloads

/** This copy of Goldenage as installed: the one file passed on to another device (IMP-32.17, baseline 1062). */
internal data class AppPackageFacts(
    val file: File,
    val bytes: Long,
    val versionName: String,
    val versionCode: Long,
    /** Installed as a base and split parts (from a store bundle): it cannot be passed on as one file. */
    val split: Boolean,
    /** SHA-256 of each certificate signing this copy, lowercase hex. */
    val signers: List<String>,
)

/**
 * Passing Goldenage on to another Android device without the internet (IMP-32.17, baseline 1062, INV-661). Only this
 * app's own installed file is ever offered: no copy, no other file, nothing the person keeps (INV-662).
 */
internal object AppPackage {
    const val MIME = "application/vnd.android.package-archive"

    fun authority(context: Context): String = context.packageName + ".apppackage"

    /** The one address [AppPackageProvider] answers; its path is a name for the receiver, never read back. */
    fun uri(context: Context, facts: AppPackageFacts): Uri =
        Uri.Builder().scheme("content").authority(authority(context)).appendPath(fileName(facts.versionName)).build()

    /** "Goldenage-Retro-1.0.0.apk": letters, digits, single dots and dashes only; a name for the receiver, never a path. */
    fun fileName(versionName: String): String =
        "Goldenage-Retro-" + versionName.filter { it.isLetterOrDigit() || it == '.' || it == '-' }
            .replace(Regex("[.]{2,}"), ".").trim('.').take(40).ifEmpty { "app" } + ".apk"

    /** Only reading is ever granted: any other mode ("w", "rw", "wt", "wa") is refused (INV-662). */
    fun admitsMode(mode: String): Boolean = mode == "r"

    /** A copy installed in parts cannot be installed from its base file alone (INSTALL_FAILED_MISSING_SPLIT). */
    fun whole(splitSourceDirs: Array<String>?): Boolean = splitSourceDirs.isNullOrEmpty()

    /** This copy's facts, or null when Android does not report them. */
    fun facts(context: Context): AppPackageFacts? {
        val app = context.applicationInfo
        val file = File(app.sourceDir ?: return null)
        if (!file.isFile) return null
        val info = try {
            // Below Android 13 only the int-flags form exists; the branch uses the newer form from 13 on.
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                context.packageManager.getPackageInfo(context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
            else context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: PackageManager.NameNotFoundException) { return null }
        // Read here, not through the updater: only Settings' Updates may reach the update feature.
        val signers = info.signingInfo?.apkContentsSigners?.map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }
        return AppPackageFacts(file, file.length(), info.versionName.orEmpty(), info.longVersionCode,
            split = !whole(app.splitSourceDirs), signers = signers.orEmpty())
    }

    /** The file's SHA-256, lowercase hex; streamed, so a large file is never held in memory. Blocking. */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return hex(digest.digest())
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /**
     * Save a copy: a new file in Download/Goldenage, published only once whole; a failed copy is removed (INV-661).
     * Android names a collision anew, so nothing existing is ever written (INV-158, as Backup). Blocking. The new
     * entry's address, or null when nothing was saved.
     */
    fun saveCopy(context: Context, facts: AppPackageFacts): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName(facts.versionName))
            put(MediaStore.Downloads.MIME_TYPE, MIME)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Goldenage")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = OwnedDownloads.insert(context, values)
            ?: return null
        return try {
            resolver.openOutputStream(uri, "w")?.use { out -> FileInputStream(facts.file).use { it.copyTo(out, BUFFER) } }
                ?: throw IOException("no stream")
            check(OwnedDownloads.publish(context, uri)) { "the copy's publication was not acknowledged" }
            uri
        } catch (_: Exception) {
            // A half-written copy is our own new entry and is removed while still pending; one already published
            // whole is kept (18-06's pattern). Nothing of the person's is touched.
            uri.takeIf { OwnedDownloads.settle(context, uri) == OwnedDownloads.State.VISIBLE }
        }
    }

    /** A fingerprint in groups of four, easier to compare by eye on two screens. */
    fun grouped(hex: String): String = hex.chunked(4).joinToString(" ")

    private const val BUFFER = 64 * 1024
}
