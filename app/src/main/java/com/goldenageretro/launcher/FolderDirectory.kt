/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.content.Context
import androidx.core.net.toUri
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File

/** Display only (baseline394). A directory label never grants access or replaces the saved root identity.
 * Only known filesystem adapters have volume-relative IDs; another provider's opaque ID remains a tree URI.
 * Android supplies the current profile's volume directories; no /sdcard alias, guessed mount, query or write.
 */
internal fun folderDirectory(context: Context, location: String): String? = try {
    val uri = location.toUri()
    if (location.length > 8192 || uri.scheme != "content" || uri.authority.isNullOrBlank() ||
        uri.userInfo != null || uri.query != null || uri.fragment != null || uri.pathSegments.size != 2 ||
        uri.pathSegments.first() != "tree") null
    else {
        val document = DocumentsContract.getTreeDocumentId(uri)
        val canonical = DocumentsContract.buildTreeDocumentUri(uri.authority, document).toString()
        val own = uri.authority == context.packageName + ".ownedfolders"
        val share = if (own) com.goldenageretro.persistence.NetworkShares.parse(document) else null
        // A network share's folder reads as the share does on a computer, \\server\share\folder (IMP-31.05).
        if (share != null) {
            com.goldenageretro.persistence.NetworkShares.backend?.label(share.first)
                ?.let { label -> if (share.second.isEmpty()) label else label + "\\" + share.second.replace('/', '\\') } ?: canonical
        }
        else if (uri.authority != "com.android.externalstorage.documents" && !own) canonical
        else {
            val volume = document.substringBefore(':', "")
            val relative = document.substringAfter(':', "")
            val valid = volume.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,127}")) && document.contains(':') &&
                !relative.startsWith('/') && !relative.contains('\\') && relative.split('/').all { it != "." && it != ".." } &&
                relative.none { Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() }
            val base = if (!valid) null else if (own && volume == "internal") File(context.filesDir, "games")
                else if (!own || volume.startsWith("shared-")) {
                    val id = if (own) volume.removePrefix("shared-") else volume
                    context.getSystemService(StorageManager::class.java)?.storageVolumes?.singleOrNull {
                        if (id == "primary") it.isPrimary else it.uuid == id
                    }?.directory
                } else null
            if (base == null) canonical else if (relative.isEmpty()) base.path else File(base, relative).path
        }
    }
} catch (_: RuntimeException) { null }
