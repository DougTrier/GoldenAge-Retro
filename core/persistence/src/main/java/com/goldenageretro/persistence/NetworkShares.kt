/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.CancellationSignal
import android.os.ParcelFileDescriptor

/**
 * Network shares inside the owned folders provider (IMP-31.05, INV-824): a share's folders and files have document IDs
 * "smb-<share>:<path>", read through the app's own SMB client. The provider, the scanner, game copies and the folder
 * browser then treat a share's folder like any other owned folder; only the [backend] reaches the network, and every
 * read is read-only.
 */
interface NetworkShareBackend {
    /** One file or folder of a share. */
    class Entry(val name: String, val directory: Boolean, val size: Long, val modifiedMillis: Long)

    /** Whether [share] is a share the person added and has not forgotten. */
    fun known(share: String): Boolean

    /** The share's name to show, such as "\\NAS\Games"; null when unknown. */
    fun label(share: String): String?

    fun stat(share: String, path: String): Entry

    /** The folder's entries; any failure throws, so a listing is never partial. */
    fun list(share: String, path: String, signal: CancellationSignal?): List<Entry>

    /** A read-only, seekable descriptor for one file. */
    fun open(share: String, path: String): ParcelFileDescriptor
}

/** A backend that can also say which shares exist, for the folder browser: each share's ID and label. */
interface NetworkShareListing {
    fun shares(): List<Pair<String, String>>
}

/** Network shares as Library folders: their IDs, and the backend that reads them. */
object NetworkShares {
    const val PREFIX = "smb-"
    private val SHARE_ID = Regex("[0-9a-f]{8}")

    /** Set once by the app as its process starts; null until then, and then every share call is refused. */
    @Volatile var backend: NetworkShareBackend? = null

    fun isShare(documentId: String): Boolean = documentId.startsWith(PREFIX)

    /** The share and the "/"-separated path of [documentId], or null when it is not a well-formed share ID. */
    fun parse(documentId: String): Pair<String, String>? {
        if (!isShare(documentId) || documentId.length > 4096) return null
        val split = documentId.indexOf(':')
        if (split < 0) return null
        val share = documentId.substring(PREFIX.length, split)
        val path = documentId.substring(split + 1)
        if (!SHARE_ID.matches(share)) return null
        if (path.isNotEmpty() && path.split('/').any { it.isEmpty() || it == "." || it == ".." || it.contains('\\') ||
                it.any { c -> c.code < 0x20 } }) return null
        return share to path
    }

    fun rootId(share: String): String = "$PREFIX$share:"

    /** The ID of [name] inside the folder [parentId]. */
    fun childId(parentId: String, name: String): String = if (parentId.endsWith(':')) parentId + name else "$parentId/$name"

    /** Whether [child] is [parent] or inside it, on the same share, compared name by name. */
    fun contains(parent: String, child: String): Boolean {
        val (ps, pp) = parse(parent) ?: return false
        val (cs, cp) = parse(child) ?: return false
        return ps == cs && (pp.isEmpty() || cp == pp || cp.startsWith("$pp/"))
    }
}
