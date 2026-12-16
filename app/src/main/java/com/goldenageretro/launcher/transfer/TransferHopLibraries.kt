/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Context
import com.goldenageretro.launcher.hop.HopNetworkLibraryManager
import com.goldenageretro.launcher.hop.HopNetworkOpResult
import com.goldenageretro.launcher.hop.HopSourceKind
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Authenticated Local Hub PC Webpage routes for managing The Hop Network Music Libraries
 * (`INV-HOP-NET-001`, `INV-HOP-NET-002`, `INV-HOP-NET-008`, `INV-HOP-NET-011`).
 *
 * Strictly reachable ONLY through [TransferServer.authorized] (paired TLS 1.2/1.3 HTTPS session,
 * Host + Origin validation, HttpOnly/Secure/SameSite=Strict cookie, and CSRF header).
 * Shares the exact same [HopNetworkLibraryManager] and Vault credential store as Settings and The Hop.
 * Never returns passwords or acts as an unrestricted file proxy.
 */
internal class TransferHopLibraries(context: Context) {
    private val manager = HopNetworkLibraryManager.shared(context.applicationContext)

    /** Returns non-secret metadata for all saved profiles, folder roots, reachability, and scan progress. */
    fun list(): Response {
        val avail = manager.availabilityFlow.value
        val prog = manager.scanProgressFlow.value
        val profilesArr = JSONArray()
        for (p in manager.profiles()) {
            profilesArr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("displayName", p.displayName)
                    .put("host", p.host)
                    .put("port", p.port)
                    .put("boundShare", p.boundShare)
                    .put("domain", p.domain)
                    .put("user", p.user)
                    .put("sourceKind", p.sourceKind.name)
                    .put("enabled", p.enabled)
                    .put("availability", (avail[p.id]?.name ?: "UNKNOWN")),
            )
        }
        val rootsArr = JSONArray()
        for (r in manager.roots()) {
            val rp = prog[r.id]
            rootsArr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("profileId", r.profileId)
                    .put("displayName", r.displayName)
                    .put("share", r.share)
                    .put("subfolder", r.subfolder)
                    .put("enabled", r.enabled)
                    .put("recursive", r.recursive)
                    .put("trackCount", r.trackCount)
                    .put("albumCount", r.albumCount)
                    .put("scanning", rp?.running == true)
                    .put("scanMessage", rp?.message.orEmpty()),
            )
        }
        return Response.json(JSONObject().put("profiles", profilesArr).put("roots", rootsArr))
    }

    /** Dispatches an authenticated Hop Network Library mutation or browse command from the PC webpage. */
    fun handle(body: JSONObject?): Response {
        if (body == null) return Response.json(JSONObject().put("error", "request"), status = 400)
        val action = body.optString("action", "").trim()
        // TransferServer runs each paired request on its own bounded worker pool thread, never a coroutine.
        return runBlocking {
            when (action) {
                "test" -> toResponse(
                    manager.testConnection(
                        hostInput = body.optString("host", ""),
                        shareInput = body.optString("share", ""),
                        subfolderInput = body.optString("subfolder", ""),
                        user = body.optString("user", ""),
                        domain = body.optString("domain", ""),
                        password = body.optString("secret", ""),
                    ),
                ) { folders -> JSONObject().put("ok", true).put("count", folders.size) }

                "browse" -> {
                    val profileId = body.optString("profileId", "").trim()
                    val res = if (profileId.isNotEmpty()) {
                        manager.browseProfile(
                            profileId = profileId,
                            share = body.optString("share", ""),
                            relativeSubfolder = body.optString("subfolder", ""),
                        )
                    } else {
                        manager.browseUnregistered(
                            hostInput = body.optString("host", ""),
                            pathInput = body.optString("path", ""),
                            user = body.optString("user", ""),
                            domain = body.optString("domain", ""),
                            password = body.optString("secret", ""),
                        )
                    }
                    toResponse(res) { folders -> JSONObject().put("folders", JSONArray(folders)) }
                }

                "save_profile" -> toResponse(
                    manager.saveProfile(
                        displayName = optCleanString(body, "displayName"),
                        hostInput = optCleanString(body, "host"),
                        shareInput = optCleanString(body, "share"),
                        subfolderInput = optCleanString(body, "subfolder"),
                        user = optCleanString(body, "user"),
                        domain = optCleanString(body, "domain"),
                        password = optCleanString(body, "secret"),
                        sourceKind = HopSourceKind.parse(optCleanString(body, "sourceKind", "NAS")),
                        existingProfileId = optCleanString(body, "profileId").takeIf { it.isNotEmpty() },
                        addInitialRoot = body.optBoolean("addInitialRoot", true),
                        triggerScan = true,
                    ),
                ) { (prof, root) ->
                    JSONObject()
                        .put("ok", true)
                        .put("profileId", prof.id)
                        .put("rootId", root?.id ?: JSONObject.NULL)
                }

                "update_profile" -> {
                    val profId = optCleanString(body, "profileId")
                    val enableArg = if (body.has("enabled") && !body.isNull("enabled")) body.optBoolean("enabled") else null
                    val res = manager.updateProfile(
                        profileId = profId,
                        displayName = if (body.has("displayName") && !body.isNull("displayName")) optCleanString(body, "displayName") else null,
                        sourceKind = if (body.has("sourceKind") && !body.isNull("sourceKind")) HopSourceKind.parse(optCleanString(body, "sourceKind")) else null,
                        enabled = enableArg,
                    )
                    if (enableArg == true && res is HopNetworkOpResult.Ok) {
                        manager.checkProfileReachable(profId)
                    }
                    toResponse(res) { prof -> JSONObject().put("ok", true).put("profileId", prof.id) }
                }

                "remove_profile" -> toResponse(
                    manager.removeProfile(
                        profileId = optCleanString(body, "profileId"),
                        forgetCredentials = body.optBoolean("forgetCredentials", true),
                    ),
                ) { JSONObject().put("ok", true) }

                "add_root" -> toResponse(
                    manager.addFolderRoot(
                        profileId = optCleanString(body, "profileId"),
                        share = optCleanString(body, "share"),
                        subfolder = optCleanString(body, "subfolder"),
                        displayName = optCleanString(body, "displayName"),
                        recursive = body.optBoolean("recursive", true),
                        triggerScan = true,
                    ),
                ) { root -> JSONObject().put("ok", true).put("rootId", root.id) }

                "update_root" -> toResponse(
                    manager.updateFolderRoot(
                        rootId = optCleanString(body, "rootId"),
                        displayName = if (body.has("displayName") && !body.isNull("displayName")) optCleanString(body, "displayName") else null,
                        enabled = if (body.has("enabled") && !body.isNull("enabled")) body.optBoolean("enabled") else null,
                        recursive = if (body.has("recursive") && !body.isNull("recursive")) body.optBoolean("recursive") else null,
                    ),
                ) { root -> JSONObject().put("ok", true).put("rootId", root.id) }

                "remove_root" -> toResponse(
                    manager.removeFolderRoot(body.optString("rootId", "")),
                ) { JSONObject().put("ok", true) }

                "rescan_root" -> {
                    val rootId = body.optString("rootId", "")
                    if (manager.findRoot(rootId) == null) {
                        Response.json(JSONObject().put("error", "not_found"), status = 404)
                    } else {
                        manager.startRescanRoot(rootId)
                        Response.json(JSONObject().put("ok", true))
                    }
                }

                "cancel_scan" -> {
                    manager.cancelScan(body.optString("rootId", ""))
                    Response.json(JSONObject().put("ok", true))
                }

                else -> Response.json(JSONObject().put("error", "unknown_action"), status = 400)
            }
        }
    }

    private fun optCleanString(body: JSONObject, key: String, fallback: String = ""): String =
        if (body.isNull(key)) fallback else body.optString(key, fallback)

    private fun <T> toResponse(res: HopNetworkOpResult<T>, onOk: (T) -> JSONObject): Response = when (res) {
        is HopNetworkOpResult.Ok -> Response.json(onOk(res.value))
        is HopNetworkOpResult.Failed -> Response.json(
            JSONObject().put("error", res.code).put("message", res.message),
            status = 422,
        )
    }
}
