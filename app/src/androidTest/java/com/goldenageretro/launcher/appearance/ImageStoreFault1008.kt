/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

/** Injected provider outcomes only; this is not real MediaStore evidence. */
internal class ImageStoreFault1008 : ImagePublicStore1008 {
    override val owner = "com.goldenageretro.launcher.proof"
    val rows = linkedMapOf<String, ImagePublicRow1008>()
    val bytes = linkedMapOf<String, ByteArray>()
    val published = mutableListOf<String>()
    var afterInsert: ((String) -> Unit)? = null
    var beforePublish: ((String) -> Unit)? = null
    var failImagePublication = false
    var denyWrite = false
    var dishonestPublish = false
    var insertResult: String? = null
    var partialWrite = false
    var writes = 0
    var beforeRemove1011: ((String) -> Unit)? = null
    val removed1011 = mutableListOf<String>()

    override fun find(name: String) = rows.values.filter { it.name == name }
    override fun insert(artifact: ImageJournalArtifact1007): String {
        val uri = "content://media/external_primary/downloads/" + (rows.size + 1)
        rows[uri] = ImagePublicRow1008(uri, artifact.name, artifact.mime, IMAGE_FOLDER1008, owner, true)
        bytes[uri] = ByteArray(0)
        afterInsert?.invoke(uri)
        return insertResult ?: uri
    }
    override fun row(uri: String) = rows[uri]
    override fun write(uri: String, artifact: ImageJournalArtifact1007, blob: ImageBlob1006) {
        if (denyWrite) throw IOException("Injected denied provider write")
        writes++
        val body = ByteArrayOutputStream().also(blob::copyVerifiedTo).toByteArray()
        bytes[uri] = if (partialWrite) body.copyOf(body.size / 2) else body
    }
    override fun verified(uri: String, artifact: ImageJournalArtifact1007): Boolean {
        val body = bytes[uri] ?: return false
        return body.size.toLong() == artifact.bytes &&
            imageHex1006(MessageDigest.getInstance("SHA-256").digest(body)) == artifact.sha256
    }
    override fun publish(uri: String, artifact: ImageJournalArtifact1007): Boolean {
        beforePublish?.invoke(uri)
        if (failImagePublication && artifact.mime.startsWith("image/")) return false
        if (!dishonestPublish) rows[uri] = checkNotNull(rows[uri]).copy(pending = false)
        published += uri
        return true
    }

    override fun removePending1011(uri: String, artifact: ImageJournalArtifact1007): Boolean {
        beforeRemove1011?.invoke(uri)
        val current = row(uri) ?: return true
        return if (!imageOwned1008(current, artifact, owner) || !current.pending) false else {
            rows.remove(uri)
            bytes.remove(uri)
            removed1011 += uri
            true
        }
    }
}
