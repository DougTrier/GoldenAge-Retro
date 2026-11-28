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

/** Backward-compatible item record plus paired, validated destination-generation fields. */
internal object TransferJournalItem1200 {
    private val CHECKSUM = Regex("[0-9a-fA-F]{64}")
    private val ID = Regex("[0-9a-f]{32}")
    private val DESTINATION = Regex("folder-[0-9a-f]{32}")

    fun line(item: TransferItem): String = JSONObject().put("id", item.id).put("path", item.path).put("size", item.size)
        .put("modified", item.modified).put("uri", item.uri ?: JSONObject.NULL).put("offset", item.offset)
        .put("state", item.state.name).put("reason", item.reason ?: JSONObject.NULL)
        .put("sourceSha256", item.sourceSha256 ?: JSONObject.NULL)
        .put("prefixSha256", item.prefixSha256 ?: JSONObject.NULL)
        .put("folderId", item.folderId ?: JSONObject.NULL)
        .put("destination", item.destination ?: JSONObject.NULL).toString()

    fun read(o: JSONObject): TransferItem? {
        val state = ItemState.entries.firstOrNull { it.name == o.optString("state") } ?: return null
        val folder = o.optString("folderId").takeIf { ID.matches(it) }
        val destination = o.optString("destination").takeIf { DESTINATION.matches(it) }
        val invalidId = o.has("folderId") && !o.isNull("folderId") && folder == null
        val invalidDestination = o.has("destination") && !o.isNull("destination") && destination == null
        val invalid = invalidId || invalidDestination || (folder == null) != (destination == null)
        return if (invalid) null else TransferItem(o.getString("id"), o.getString("path"), o.getLong("size"),
            o.getLong("modified"), if (o.isNull("uri")) null else o.getString("uri"), o.getLong("offset"), state,
            if (o.isNull("reason")) null else o.getString("reason"),
            o.optString("sourceSha256").takeIf { CHECKSUM.matches(it) }?.lowercase(),
            o.optString("prefixSha256").takeIf { CHECKSUM.matches(it) }?.lowercase(), folder, destination)
    }
}
