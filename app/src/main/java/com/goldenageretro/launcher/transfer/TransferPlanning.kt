/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import org.json.JSONArray
import org.json.JSONObject

/** Existing bounded plan response, with an explicit declared-folder context and unchanged legacy file fields. */
internal class TransferPlanning1200(private val store: TransferStore, private val onActivity: () -> Unit) {
    fun receive(request: Request): Response {
        val body = request.json()
        val files = body?.optJSONArray("files")
        val intent = body?.opt("intent") as? String
        return when {
            body == null || files == null -> Response.text(BAD_REQUEST, "Bad request")
            body.has("intent") && intent == null -> Response.text(BAD_REQUEST, "Bad declaration")
            else -> plan(files, intent)
        }
    }

    private fun plan(files: JSONArray, intent: String?): Response {
        val out = JSONArray()
        for (i in 0 until minOf(files.length(), PLAN_PAGE)) {
            val f = files.optJSONObject(i) ?: continue
            val source = transferSource1200(f)
            val (item, refusal) = if (intent == null) {
                store.plan(f.optString("path"), f.optLong("size", -1), f.optLong("modified"),
                    f.optString("sha256"), onActivity)
            } else if (source == null) null to ItemRefusal.InvalidIntent
            else store.planDeclared(intent, source, onActivity)
            out.put(JSONObject().put("path", f.optString("path")).put("id", item?.id ?: JSONObject.NULL)
                .put("offset", item?.offset ?: 0).put("state", item?.state?.name ?: "Refused")
                .put("refusal", refusal?.name ?: JSONObject.NULL).put("reason", item?.reason ?: JSONObject.NULL))
        }
        return Response.json(JSONObject().put("files", out).put("free", store.free()))
    }

    companion object {
        private const val PLAN_PAGE = 2_000
        private const val BAD_REQUEST = 400
    }
}
