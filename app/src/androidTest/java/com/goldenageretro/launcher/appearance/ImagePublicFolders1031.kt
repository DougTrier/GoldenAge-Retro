/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.storage.StorageManager
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.provider.MediaStore
import java.io.File

/** Captures existing directories and removes only verified new empty fixture destinations. */
internal class ImagePublicFolders1031(context: Context, privateVolume: File? = null) {
    init { require(context.packageName == "com.goldenageretro.launcher.proof") }

    private val primary = imageFolderPrimary1031(context, privateVolume)
    private val downloads = File(primary, "Download")
    private val folders = listOf(File(downloads, "Goldenage"), File(downloads, "Goldenage/Images"))
    private val downloadIdentity = checkNotNull(observe(downloads))
    private val before = folders.associateWith(::observe)
    private var published: Map<File, ImageFolderIdentity1031>? = null
    private val mediaCreator1031 by lazy { imageMediaCreatorUid1031(context) }

    /** The scene calls this only after independently verifying its completed pair. */
    fun observePublished1031() {
        check(observe(downloads) == downloadIdentity)
        val current = folders.associateWith { checkNotNull(observe(it)) }
        for ((file, initial) in before) {
            if (initial == null) check(knownCreator1031(current.getValue(file).owner))
            else check(current[file] == initial)
        }
        val old = published
        if (old == null) published = current else check(old == current)
    }

    fun cleanupCreated1031() {
        for (file in folders.asReversed()) {
            if (before[file] == null) removeNew(file)
            else check(observe(file) == before[file])
        }
    }

    private fun removeNew(file: File) {
        val current = observe(file) ?: return
        val expected = checkNotNull(published?.get(file))
        check(current == expected && knownCreator1031(current.owner))
        ancestry(file)
        removeEmptyImageFolder1031(file) {
            ancestry(file)
            check(observe(file) == expected)
        }
        check(observe(file) == null)
    }

    private fun ancestry(file: File) {
        check(observe(downloads) == downloadIdentity)
        if (file.parentFile != downloads) {
            val parent = file.parentFile
            check(observe(checkNotNull(parent)) == (before[parent] ?: published?.get(parent)))
        }
    }

    private fun knownCreator1031(uid: Int): Boolean = uid == Process.myUid() || uid == mediaCreator1031

    fun assertRestored() {
        check(observe(downloads) == downloadIdentity) { "Image1031 Downloads ancestry changed" }
        for ((file, initial) in before) {
            val current = observe(file)
            check(current == initial) {
                "Image1031 destination directory not restored: " + file.name +
                    "; before=" + initial + "; after=" + current
            }
        }
    }

    private fun observe(file: File): ImageFolderIdentity1031? = try {
        val stat = Os.lstat(file.path)
        require(OsConstants.S_ISDIR(stat.st_mode))
        ImageFolderIdentity1031(stat.st_dev, stat.st_ino, stat.st_uid)
    } catch (error: ErrnoException) {
        if (error.errno != OsConstants.ENOENT) throw error
        null
    }
}

private data class ImageFolderIdentity1031(val device: Long, val inode: Long, val owner: Int)

private fun imageMediaCreatorUid1031(context: Context): Int {
    val info = checkNotNull(context.packageManager.resolveContentProvider(MediaStore.AUTHORITY, 0))
    check(info.authority.split(';').contains(MediaStore.AUTHORITY))
    val app = checkNotNull(info.applicationInfo)
    check(app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)
    return app.uid
}

private fun imageFolderPrimary1031(context: Context, privateVolume: File?): File {
    if (privateVolume == null) return checkNotNull(context.getSystemService(StorageManager::class.java)
        .primaryStorageVolume.directory).canonicalFile
    val stat = Os.lstat(privateVolume.path)
    require(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
    require(privateVolume.canonicalFile.parentFile == context.cacheDir.canonicalFile)
    require(privateVolume.name.matches(Regex("image-folder1031-[0-9a-f-]{36}")))
    return privateVolume.canonicalFile
}
