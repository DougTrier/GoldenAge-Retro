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
import java.util.concurrent.Semaphore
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
    private val opGate = Semaphore(1)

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
                    .put("truncated", rp?.truncated == true || r.lastScanTruncated)
                    .put(
                        "scanMessage",
                        rp?.message?.ifEmpty {
                            if (r.lastScanTruncated) "Partial scan: ${r.lastScanTruncatedReason}" else ""
                        } ?: if (r.lastScanTruncated) "Partial scan: ${r.lastScanTruncatedReason}" else "",
                    ),
            )
        }
        return Response.json(JSONObject().put("profiles", profilesArr).put("roots", rootsArr))
    }

    /** Dispatches an authenticated Hop Network Library mutation or browse command from the PC webpage. */
    fun handle(body: JSONObject?): Response {
        if (body == null) return Response.json(JSONObject().put("error", "request"), status = 400)
        val action = optStrictString(body, "action", 64)?.trim()
            ?: return Response.json(JSONObject().put("error", "request"), status = 400)
        if (!opGate.tryAcquire()) {
            return Response.json(
                JSONObject().put("error", "busy").put("message", "Another network library operation is in progress."),
                status = 429,
            )
        }
        // TransferServer runs each paired request on its own bounded worker pool thread, never a coroutine.
        return try {
            runBlocking { dispatchAction(action, body) }
        } finally {
            opGate.release()
        }
    }

    private suspend fun dispatchAction(action: String, body: JSONObject): Response {
        fun str(key: String, maxLen: Int = MAX_FIELD_LEN): String? = optStrictString(body, key, maxLen)
        fun badReq(): Response = Response.json(JSONObject().put("error", "entry").put("message", "Invalid request field."), status = 400)
        return when (action) {
            "test" -> {
                val host = str("host") ?: return badReq()
                val share = str("share") ?: return badReq()
                val sub = str("subfolder") ?: return badReq()
                val user = str("user", 256) ?: return badReq()
                val domain = str("domain", 256) ?: return badReq()
                val secret = str("secret") ?: return badReq()
                toResponse(manager.testConnection(host, share, sub, user, domain, secret)) { folders ->
                    JSONObject().put("ok", true).put("count", folders.size)
                }
            }

            "browse" -> {
                val profileId = (str("profileId", 120) ?: return badReq()).trim()
                val res = if (profileId.isNotEmpty()) {
                    val share = str("share") ?: return badReq()
                    val sub = str("subfolder") ?: return badReq()
                    manager.browseProfile(profileId = profileId, share = share, relativeSubfolder = sub)
                } else {
                    val host = str("host") ?: return badReq()
                    val path = str("path") ?: return badReq()
                    val user = str("user", 256) ?: return badReq()
                    val domain = str("domain", 256) ?: return badReq()
                    val secret = str("secret") ?: return badReq()
                    manager.browseUnregistered(host, path, user, domain, secret)
                }
                toResponse(res) { folders -> JSONObject().put("folders", JSONArray(folders)) }
            }

            "save_profile" -> {
                val displayName = str("displayName", 120) ?: return badReq()
                val host = str("host") ?: return badReq()
                val share = str("share") ?: return badReq()
                val sub = str("subfolder") ?: return badReq()
                val user = str("user", 256) ?: return badReq()
                val domain = str("domain", 256) ?: return badReq()
                val secret = str("secret") ?: return badReq()
                val kindRaw = (str("sourceKind", 32) ?: return badReq()).ifEmpty { "NAS" }
                val existingId = (str("profileId", 120) ?: return badReq()).takeIf { it.isNotEmpty() }
                val addInitial = optStrictBoolean(body, "addInitialRoot", default = true) ?: return badReq()
                toResponse(
                    manager.saveProfile(
                        displayName = displayName,
                        hostInput = host,
                        shareInput = share,
                        subfolderInput = sub,
                        user = user,
                        domain = domain,
                        password = secret,
                        sourceKind = HopSourceKind.parse(kindRaw),
                        existingProfileId = existingId,
                        addInitialRoot = addInitial,
                        triggerScan = true,
                    ),
                ) { (prof, root) ->
                    buildSaveProfileResponse(profileId = prof.id, rootId = root?.id, scanStarted = root != null)
                }
            }

            "update_profile" -> {
                val profId = str("profileId", 120) ?: return badReq()
                val enableArg = if (body.has("enabled") && !body.isNull("enabled")) {
                    optStrictBoolean(body, "enabled", null) ?: return badReq()
                } else null
                val nameArg = if (body.has("displayName") && !body.isNull("displayName")) {
                    str("displayName", 120) ?: return badReq()
                } else null
                val kindArg = if (body.has("sourceKind") && !body.isNull("sourceKind")) {
                    HopSourceKind.parse(str("sourceKind", 32) ?: return badReq())
                } else null
                val res = manager.updateProfile(profileId = profId, displayName = nameArg, sourceKind = kindArg, enabled = enableArg)
                if (enableArg == true && res is HopNetworkOpResult.Ok) manager.checkProfileReachable(profId)
                toResponse(res) { prof -> JSONObject().put("ok", true).put("profileId", prof.id) }
            }

            "remove_profile" -> {
                val profId = str("profileId", 120) ?: return badReq()
                val forget = optStrictBoolean(body, "forgetCredentials", default = true) ?: return badReq()
                toResponse(manager.removeProfile(profileId = profId, forgetCredentials = forget)) { JSONObject().put("ok", true) }
            }

            "add_root" -> {
                val profId = str("profileId", 120) ?: return badReq()
                val share = str("share") ?: return badReq()
                val sub = str("subfolder") ?: return badReq()
                val displayName = str("displayName", 120) ?: return badReq()
                val recursive = optStrictBoolean(body, "recursive", default = true) ?: return badReq()
                toResponse(manager.addFolderRoot(profId, share, sub, displayName, recursive, triggerScan = true)) { root ->
                    JSONObject().put("ok", true).put("rootId", root.id)
                }
            }

            "update_root" -> {
                val rootId = str("rootId", 120) ?: return badReq()
                val nameArg = if (body.has("displayName") && !body.isNull("displayName")) {
                    str("displayName", 120) ?: return badReq()
                } else null
                val enabledArg = if (body.has("enabled") && !body.isNull("enabled")) {
                    optStrictBoolean(body, "enabled", null) ?: return badReq()
                } else null
                val recArg = if (body.has("recursive") && !body.isNull("recursive")) {
                    optStrictBoolean(body, "recursive", null) ?: return badReq()
                } else null
                toResponse(manager.updateFolderRoot(rootId, nameArg, enabledArg, recArg)) { root ->
                    JSONObject().put("ok", true).put("rootId", root.id)
                }
            }

            "remove_root" -> {
                val rootId = str("rootId", 120) ?: return badReq()
                toResponse(manager.removeFolderRoot(rootId)) { JSONObject().put("ok", true) }
            }

            "rescan_root" -> {
                val rootId = str("rootId", 120) ?: return badReq()
                if (manager.findRoot(rootId) == null) {
                    Response.json(JSONObject().put("error", "not_found"), status = 404)
                } else {
                    manager.startRescanRoot(rootId)
                    Response.json(JSONObject().put("ok", true))
                }
            }

            "cancel_scan" -> {
                val rootId = str("rootId", 120) ?: return badReq()
                manager.cancelScan(rootId)
                Response.json(JSONObject().put("ok", true))
            }

            else -> Response.json(JSONObject().put("error", "unknown_action"), status = 400)
        }
    }

    private fun optStrictString(body: JSONObject, key: String, maxLen: Int): String? {
        if (!body.has(key) || body.isNull(key)) return ""
        val v = body.opt(key) as? String ?: return null
        if (v.length > maxLen) return null
        if (v.any { it.isISOControl() || it == '\u0000' }) return null
        return v
    }

    private fun optStrictBoolean(body: JSONObject, key: String, default: Boolean?): Boolean? {
        if (!body.has(key) || body.isNull(key)) return default
        return body.opt(key) as? Boolean
    }

    private fun <T> toResponse(res: HopNetworkOpResult<T>, onOk: (T) -> JSONObject): Response = when (res) {
        is HopNetworkOpResult.Ok -> Response.json(onOk(res.value))
        is HopNetworkOpResult.Failed -> Response.json(
            JSONObject().put("error", res.code).put("message", res.message),
            status = 422,
        )
    }

    companion object {
        const val MAX_REQUEST_BYTES = 16 * 1024
        private const val MAX_FIELD_LEN = 512

        internal data class SaveProfileReply(
            val ok: Boolean,
            val profileId: String,
            val rootId: String?,
            val scanStarted: Boolean,
            val message: String,
        )

        /** Pure-Kotlin builder distinguishing server-only saves (`rootId == null`) from active scans (R09). */
        internal fun buildSaveProfileSummary(
            profileId: String,
            rootId: String?,
            scanStarted: Boolean,
        ): SaveProfileReply {
            val activeScan = rootId != null && scanStarted
            val message = when {
                activeScan -> "Saved! Scanning network music folder..."
                rootId != null -> "Saved! Folder added."
                else -> "Server profile saved. Select + Add Folder below to choose a music folder and start scanning."
            }
            return SaveProfileReply(
                ok = true,
                profileId = profileId,
                rootId = rootId,
                scanStarted = activeScan,
                message = message,
            )
        }

        /** Builds honest save_profile JSON distinguishing server-only saves (`rootId == null`) from active scans (R09). */
        internal fun buildSaveProfileResponse(
            profileId: String,
            rootId: String?,
            scanStarted: Boolean,
        ): JSONObject {
            val reply = buildSaveProfileSummary(profileId, rootId, scanStarted)
            return JSONObject()
                .put("ok", reply.ok)
                .put("profileId", reply.profileId)
                .put("rootId", reply.rootId ?: JSONObject.NULL)
                .put("scanStarted", reply.scanStarted)
                .put("message", reply.message)
        }
    }
}
