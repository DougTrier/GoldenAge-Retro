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
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files

internal data class ImageKeptObservation1029(val name: String, val choice: ImageKeptChoice1029?)
internal data class ImageKeptReview1029(val location: ImageKeptLocation1029, val window: ImageKeptWindow1029,
    val entries: List<ImageKeptObservation1029>, val page: Int = 0, val pages: Int = 1, val failed: Boolean = false)

/** Independent cancellable reader; only eight displayed files are fingerprinted per page. */
internal class ImageKeptRead1029(private val context: Context, private val checkpoint: () -> Unit = {}) {
    private val parent = context.noBackupFilesDir
    var peakRetained = 0
        private set

    fun read(location: ImageKeptLocation1029, request: ImageKeptRequest1029 = ImageKeptRequest1029(),
        page: Int = 0, frozen: ImageKeptReview1029? = null): ImageKeptReview1029 = ImageHistoryLane1022.run {
        require(frozen == null || (frozen.location == location && !frozen.failed && frozen.window.request == request))
        checkpoint()
        peakRetained = 0
        location.held(parent) { directory, lineage ->
            val authority = imageKeptAuthority1029(parent, directory, location, lineage)
            val window = frozen?.window ?: scan(directory, request)
            require(window.names.size <= WINDOW1029)
            val last = (window.names.size - 1).coerceAtLeast(0) / DETAIL1029
            val selected = page.coerceIn(0, last)
            val entries = window.names.drop(selected * DETAIL1029).take(DETAIL1029).map { name ->
                checkpoint()
                val choice = imageGuard1014<ImageKeptChoice1029?>(null) {
                    ImageKeptChoice1029(location, authority,
                        imageKeptFile1029(directory, name, authority, context.packageName, checkpoint))
                }
                ImageKeptObservation1029(name, choice)
            }
            checkpoint()
            require(imageKeptAuthority1029(parent, directory, location, lineage) == authority)
            ImageKeptReview1029(location, window, entries, selected, last + 1)
        }
    }

    private fun scan(directory: File, request: ImageKeptRequest1029): ImageKeptWindow1029 {
        val bounds = ImageKeptBounds1029(request)
        try {
            Files.newDirectoryStream(directory.toPath()).use { stream ->
                for (entry in stream) {
                    checkpoint()
                    bounds.offer(entry.fileName.toString())
                    peakRetained = maxOf(peakRetained, bounds.size)
                }
            }
        } catch (error: DirectoryIteratorException) { throw IOException("Private copy listing unavailable", error) }
        return bounds.finish()
    }

    companion object {
        private const val WINDOW1029 = 128
        private const val DETAIL1029 = 8
    }
}

internal fun imageKeptHint1029(context: Context, location: ImageKeptLocation1029): Boolean = imageGuard1014(false) {
    location.held(context.noBackupFilesDir) { directory, lineage ->
        imageKeptAuthority1029(context.noBackupFilesDir, directory, location, lineage)
        true
    }
}
