/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One audio file in the crate, as the folder listing names it. */
internal class HopTrack(val uri: Uri, val fileName: String)

/** What the file says about itself. [art] is the file's own embedded picture, when it has one. */
internal class HopRecordInfo(val title: String, val artist: String, val art: ImageBitmap?)

/**
 * The crate: the audio files of one folder the listener picked, in name order.
 *
 * Nothing is copied or indexed. The folder is read through Android's document picker grant, which is kept
 * so the same crate is there next time, and each file's tags are read only when its record is pulled.
 */
internal object HopCrate {
    private const val PREFS = "goldenage-hop"
    private const val KEY_FOLDER = "crate-folder"
    private const val MAX_ART_PIXELS = 512
    private val EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav")

    fun savedFolder(context: Context): Uri? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_FOLDER, null)?.let(Uri::parse)

    /** Where the folder picker opens: the crate already chosen, or the device's Music folder the first time. */
    fun pickerStart(context: Context): Uri = savedFolder(context)
        ?: DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Music")

    /** Keeps read access to [folder] across restarts and lets go of the folder it replaces. */
    fun remember(context: Context, folder: Uri) {
        val resolver = context.contentResolver
        val previous = savedFolder(context)
        runCatching { resolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        if (previous != null && previous != folder) {
            runCatching { resolver.releasePersistableUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY_FOLDER, folder.toString()) }
    }

    /** The audio files directly inside [folder], or null when the folder can no longer be read. */
    suspend fun list(context: Context, folder: Uri): List<HopTrack>? = withContext(Dispatchers.IO) {
        runCatching {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
            val found = ArrayList<HopTrack>()
            context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1).orEmpty()
                    if (isAudio(name, cursor.getString(2))) {
                        found.add(HopTrack(DocumentsContract.buildDocumentUriUsingTree(folder, cursor.getString(0)), name))
                    }
                }
            }
            found.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.fileName })
        }.getOrNull()
    }

    fun isAudio(fileName: String, mime: String?): Boolean =
        mime?.startsWith("audio/") == true || fileName.substringAfterLast('.', "").lowercase() in EXTENSIONS

    /** The file's own title, artist and picture. A file with no tags is known by its name. */
    suspend fun describe(context: Context, track: HopTrack): HopRecordInfo = withContext(Dispatchers.IO) {
        val fallback = track.fileName.substringBeforeLast('.')
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, track.uri)
            val title = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim().orEmpty()
            val artist = (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST))?.trim().orEmpty()
            HopRecordInfo(title.ifEmpty { fallback }, artist, reader.embeddedPicture?.let(::decodeArt))
        } catch (_: RuntimeException) {
            HopRecordInfo(fallback, "", null)
        } finally {
            runCatching { reader.release() }
        }
    }

    private fun decodeArt(bytes: ByteArray): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_ART_PIXELS * 2) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    }
}
