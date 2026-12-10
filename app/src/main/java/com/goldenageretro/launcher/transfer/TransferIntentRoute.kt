/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import org.json.JSONObject

private const val BAD_DECLARATION1200 = 400

/** Called only behind the existing receiving-session Host/Origin/CSRF admission. */
internal class TransferIntentRoute1200(private val folders: TransferFolderAccess1200, private val owner: String,
    private val activity: () -> Unit) {
    fun receive(request: Request): Response {
        val body = request.json()
        val nonce = body?.opt("nonce") as? String
        return if (body == null || nonce == null) Response.text(BAD_DECLARATION1200, "Bad declaration") else {
            val reply = if (body.opt("cancel") == true) folders.abandon(owner, nonce)
            else if (body.opt("seal") == true) seal(body, nonce) else page(body, nonce)
            reply?.let(::response) ?: Response.text(BAD_DECLARATION1200, "Bad declaration")
        }
    }

    private fun seal(body: JSONObject, nonce: String): FolderIntentReply1200? {
        val separate = body.opt("separate")
        val continuation = body.opt("continueIntent")
        val invalid = (body.has("separate") && separate !is Boolean) ||
            (body.has("continueIntent") && continuation !is String) ||
            (separate == true && continuation != null)
        return if (invalid) null else folders.seal(owner, nonce, separate == true, continuation as? String)
    }

    private fun page(body: JSONObject, nonce: String): FolderIntentReply1200? {
        val count = exactTransferLong1200(body, "count")
        val offset = exactTransferLong1200(body, "offset")
        val files = body.optJSONArray("files")
        val validCount = count != null && count in 1..TransferStore.MAX_ITEMS
        val validOffset = offset != null && offset in 0..TransferStore.MAX_ITEMS
        val validPage = files != null && files.length() in 1..TransferIntentPreparation1200.PAGE_ROWS
        return if (!validCount || !validOffset || !validPage) {
            null
        } else {
            val sources = ArrayList<TransferSource1200>()
            val page = checkNotNull(files)
            for (index in 0 until page.length()) {
                val value = page.optJSONObject(index)?.let(::transferSource1200) ?: return null
                sources += value
            }
            folders.page(owner, nonce, checkNotNull(count).toInt(), checkNotNull(offset).toInt(), sources, activity)
        }
    }

    private fun response(reply: FolderIntentReply1200): Response = Response.json(JSONObject()
        .put("prepared", reply.prepared).put("sealed", reply.declared != null)
        .put("intent", reply.declared?.intentId ?: JSONObject.NULL)
        .put("destination", reply.declared?.folder?.destination?.let { "${TransferFolderFiles1200.BASE}/$it" }
            ?: JSONObject.NULL).put("refusal", reply.refusal?.name ?: JSONObject.NULL))
}

internal fun exactTransferLong1200(body: JSONObject, key: String): Long? {
    val value = body.opt(key)
    return if (value is Int) value.toLong() else if (value is Long) value else null
}

internal fun transferSource1200(body: JSONObject): TransferSource1200? {
    val path = body.opt("path") as? String
    val size = exactTransferLong1200(body, "size")
    val modified = exactTransferLong1200(body, "modified")
    val sha = body.opt("sha256") as? String
    return if (path != null && sha != null) {
        if (size != null && modified != null) TransferSource1200(path, size, modified, sha) else null
    } else null
}
