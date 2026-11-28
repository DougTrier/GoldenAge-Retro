/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.ThemeColorCommand
import com.goldenageretro.launcher.appearance.ThemeColorState
import com.goldenageretro.launcher.appearance.ThemeWorkspaceCatalog
import com.goldenageretro.launcher.appearance.ThemeWorkspaceCommand
import com.goldenageretro.launcher.appearance.ThemeLookOffers
import org.json.JSONObject
import java.net.HttpURLConnection

/** A live capability created only by the device's explicit editor page, never by a paired browser. */
internal class ThemeColorSession(context: android.content.Context? = null,
    viewSources: com.goldenageretro.launcher.appearance.ThemeViewRegistry =
        com.goldenageretro.launcher.appearance.ThemeViewSources.registry,
    contexts: com.goldenageretro.launcher.appearance.ThemeContextRegistry =
        com.goldenageretro.launcher.appearance.ThemeContexts.registry) {
    private val context = context?.applicationContext
    private val generation = Appearance.colorGeneration()
    private val trialOwner = com.goldenageretro.launcher.appearance.ThemeTrialOwner()
    private val looks = ThemeLookOffers()
    private val pictures = this.context?.let {
        ThemePictureUpload(it, generation, { state, device ->
            ThemeWorkspaceCatalog.json(context, state, device).put("looks", looks.json(context, state))
        }) { Appearance.workspaceState(generation, trialOwner) }
    }
    private val views = ThemeViewReadout(generation, viewSources) { Appearance.workspaceState(generation, trialOwner) }
    private val navigation = ThemeContextReadout(contexts)
    private val companion = ThemeCompanionReadout(contexts)
    private val element = ThemeElementReadout(contexts)
    private val details = ThemeDetailsReadout(contexts)
    private var peerTurn = 0L
    private var open = true
    private var peer: String? = null

    /** Pair replacement and command admission share this lock, fencing already-admitted old requests. */
    @Synchronized fun claim(token: String) {
        if (open && peer != token) {
            Appearance.cancelWorkspaceTrial(trialOwner)
            peerTurn++; pictures?.clear(); looks.clear(); peer = token
        }
    }

    @Synchronized fun forPeer(token: String, action: () -> Response): Response {
        if (!open || peer != token) return Response.text(HttpURLConnection.HTTP_FORBIDDEN, "Editing session changed")
        Appearance.workspaceState(generation, trialOwner, heartbeat = true)
        return action()
    }

    @Synchronized fun close() {
        Appearance.cancelWorkspaceTrial(trialOwner)
        peerTurn++; open = false; peer = null; pictures?.clear(); looks.clear()
    }

    /** A larger body is admitted only for this live peer's exact chunk route, before allocating its bytes. */
    @Synchronized fun bodyLimit(token: String?, method: String, target: String, sameOrigin: Boolean): Int {
        val owner = open && token != null && peer == token
        val chunk = method == "PUT" && target == "/theme/picture/chunk"
        val allowed = owner && chunk && sameOrigin
        return if (allowed && pictures != null && Appearance.workspaceState(generation) != null)
            ThemePictureStaging.MAX_CHUNK else ThemeColorCommand.MAX_BYTES
    }

    @Synchronized fun state(device: String = ""): Response {
        if (!open) return Response.text(HttpURLConnection.HTTP_FORBIDDEN, "Editing stopped")
        return Appearance.colorState(generation)?.let { Response.json(themeColorJson(it).put("device", device)) }
            ?: Response.text(HttpURLConnection.HTTP_CONFLICT, "Appearance unavailable")
    }

    @Synchronized fun change(body: JSONObject?): Response {
        if (!open) return Response.text(HttpURLConnection.HTTP_FORBIDDEN, "Editing stopped")
        val command = ThemeColorCommand.read(body)
        return if (command == null) Response.text(HttpURLConnection.HTTP_BAD_REQUEST, "Invalid color change")
            else themeColorResult(Appearance.editColor(generation, command))
    }

    fun route(peer: String, request: Request, fingerprint: String): Response =
        when ("${request.method} ${request.path}") {
        "GET /theme/view/frame" -> independent(peer) { views.frame(request) }
        "POST /theme/navigation" -> independent(peer) { authorized -> navigation.select(request, authorized) }
        "POST /theme/companion" -> independent(peer) { authorized -> companion.select(request, authorized) }
        "POST /theme/element" -> independent(peer) { authorized -> element.select(request, authorized) }
        "GET /theme/details" -> independent(peer) { authorized -> details.catalog(authorized) }
        "POST /theme/details" -> independent(peer) { authorized -> details.select(request, authorized) }
        else -> forPeer(peer) { lockedRoute(request, fingerprint) }
    }

    /** Runs only inside forPeer's admission lock; native queue waits use independent above. */
    private fun lockedRoute(request: Request, fingerprint: String): Response =
        when ("${request.method} ${request.path}") {
            "GET /theme/views" -> views.catalog()
            "GET /theme/navigation" -> navigation.catalog()
            "GET /theme/companion" -> companion.catalog()
            "GET /theme/element" -> element.catalog()
            "GET /theme/workspace" -> workspaceState(fingerprint)
            "POST /theme/workspace" -> if (request.body.size <= ThemeWorkspaceCommand.MAX_BYTES) {
                workspaceChange(request.json(), fingerprint)
            } else Response.text(HttpURLConnection.HTTP_ENTITY_TOO_LARGE, "Theme command too large")
            "GET /theme" -> state(fingerprint)
            "POST /theme" -> if (request.body.size <= ThemeColorCommand.MAX_BYTES) change(request.json())
                else Response.text(HttpURLConnection.HTTP_ENTITY_TOO_LARGE, "Color command too large")
            else -> pictures?.route(request, fingerprint)
                ?: Response.text(HttpURLConnection.HTTP_NOT_FOUND, "Not found")
        }

    /** Stop/replacement stays synchronous while an independent bounded native readout is in flight. */
    private fun independent(token: String, action: ((() -> Unit) -> Boolean) -> Response): Response {
        val admitted = synchronized(this) {
            if (open && peer == token) {
                Appearance.workspaceState(generation, trialOwner, heartbeat = true); peerTurn
            } else null
        }
            ?: return Response.text(HttpURLConnection.HTTP_FORBIDDEN, "Editing session changed")
        val authorized = { selection: () -> Unit -> synchronized(this) {
            if (open && peer == token && peerTurn == admitted) { selection(); true } else false
        } }
        val response = action(authorized)
        return synchronized(this) {
            if (open && peer == token && peerTurn == admitted) response
            else Response.text(HttpURLConnection.HTTP_FORBIDDEN, "Editing session changed")
        }
    }

    private fun workspaceState(device: String): Response = Appearance.workspaceState(generation, trialOwner)?.let {
        Response.json(ThemeWorkspaceCatalog.json(context, it, device).put("looks", looks.json(context, it)))
    } ?: Response.text(HttpURLConnection.HTTP_CONFLICT, "Appearance unavailable")

    private fun workspaceChange(body: JSONObject?, device: String): Response {
        val command = ThemeWorkspaceCommand.read(body)?.takeUnless { it.action == "picture" }
            ?: return Response.text(HttpURLConnection.HTTP_BAD_REQUEST, "Invalid theme change")
        val choice = looks.find(if (command.action == "name") command.key else command.value)
        val result = if (command.action == "try" && pictures?.hasPending == true) {
            com.goldenageretro.launcher.appearance.ThemeWorkspaceOutcome("picturePending",
                Appearance.workspaceState(generation, trialOwner))
        } else Appearance.editWorkspace(generation, command, choice, trialOwner)
        if (command.action == "try" && result.status == "trying" && !result.replayed) looks.clear()
        val reply = result.state?.let {
            ThemeWorkspaceCatalog.json(context, it, device).put("looks", looks.json(context, it))
        } ?: JSONObject()
        reply.put("outcome", result.status).put("replayed", result.replayed)
        return Response.json(reply, when (result.status) {
            "saved", "trying", "cancelled" -> HttpURLConnection.HTTP_OK
            "notSaved" -> HttpURLConnection.HTTP_UNAVAILABLE
            "refused", "nameExists", "namesFull", "namesUnavailable" -> UNPROCESSABLE_ENTITY
            else -> HttpURLConnection.HTTP_CONFLICT
        })
    }

}

private fun themeColorResult(result: com.goldenageretro.launcher.appearance.ThemeColorOutcome): Response {
    val reply = result.state?.let(::themeColorJson) ?: JSONObject()
    reply.put("outcome", result.status).put("replayed", result.replayed)
    return Response.json(reply, when (result.status) {
        "saved" -> HttpURLConnection.HTTP_OK
        "notSaved" -> HttpURLConnection.HTTP_UNAVAILABLE
        "refused" -> UNPROCESSABLE_ENTITY
        else -> HttpURLConnection.HTTP_CONFLICT
    })
}

private const val UNPROCESSABLE_ENTITY = 422

private fun themeColorJson(state: ThemeColorState): JSONObject = JSONObject().put("revision", state.revision)
    .put("color", state.color).put("effective", state.effective).put("canUndo", state.canUndo)
    .put("pickerColor", state.pickerColor)

/** A color session never admits or persists receiving credentials, even if a client requests remember=true. */
internal object ThemeColorTokenMemory : TokenMemory {
    override fun matches(token: String): Boolean = false
    override fun add(token: String, label: String): Boolean = false
}

/** The full workspace uses packaged first-party presentation under the existing strict CSP. */
internal object ThemeColorPage {
    val HTML: String by lazy { TransferPage.resource("/web/theme-workspace.html") }
    val CSS: String by lazy { TransferPage.resource("/web/theme-workspace.css") }
    val SCRIPT: String by lazy {
        (TransferPage.resource("/web/theme-workspace-file.js") + "\n" +
            TransferPage.resource("/web/theme-views.js") + "\n" + TransferPage.resource("/web/theme-workspace.js"))
            .also { check(it.toByteArray(Charsets.UTF_8).size <= MAX_SCRIPT_BYTES) }
    }
    private const val MAX_SCRIPT_BYTES = 128 * 1024
}
