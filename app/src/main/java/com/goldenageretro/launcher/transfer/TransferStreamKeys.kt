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
import com.goldenageretro.launcher.capture.RtmpUrl
import com.goldenageretro.launcher.capture.StreamDestinations
import com.goldenageretro.launcher.capture.StreamEdit
import com.goldenageretro.launcher.capture.StreamService
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * A stream key sent from the computer's File Transfer page (IMP-24.07; Doug, 2026-11-03: "that would make life a lot
 * easier"), so a long key is pasted on the computer instead of typed on a handheld. Only a paired session with its CSRF
 * header and the page's own origin reaches it ([TransferServer]). The key goes straight into the protected vault, as one
 * typed in Recordings does (INV-113); it is never echoed back, logged or put in an address (INV-767). A key for a service
 * and server already set up replaces that destination's key, so a key the service reset is simply sent again (INV-768).
 */
internal class TransferStreamKeys(context: Context) {
    private val store = StreamDestinations(context.applicationContext)

    sealed interface Outcome {
        data class Added(val service: StreamService) : Outcome
        data class Replaced(val service: StreamService) : Outcome
        /** Why it was not kept; [reason] is a short code the page turns into words, never the key. */
        data class Refused(val reason: String) : Outcome
    }

    /**
     * The route's answer for [body]: the service it was kept for, or why not. A blocking bridge: File Transfer's
     * server runs each request on its own pool thread, never in a coroutine.
     */
    fun receive(body: JSONObject?): Response = when (val outcome = runBlocking {
        if (body == null) Outcome.Refused(BAD_REQUEST)
        else add(body.optString("service"), body.optString("server"), body.optString("key"))
    }) {
        is Outcome.Added -> Response.json(JSONObject().put("added", outcome.service.label))
        is Outcome.Replaced -> Response.json(JSONObject().put("replaced", outcome.service.label))
        is Outcome.Refused -> Response.json(JSONObject().put("refused", outcome.reason), status = 422)
    }

    suspend fun add(serviceName: String, serverText: String, keyText: String): Outcome {
        val service = StreamService.entries.firstOrNull { it.name == serviceName } ?: return Outcome.Refused(SERVICE)
        // A guided service's own address is used; Kick and Custom bring theirs, and only rtmps:// (CAP-13).
        val server = service.server ?: serverText.trim()
        if (RtmpUrl.parse(server) == null) return Outcome.Refused(SERVER)
        val key = keyText.trim()
        if (key.isEmpty() || key.length > MAX_KEY || key.any { it.isWhitespace() || it.isISOControl() }) {
            return Outcome.Refused(KEY)
        }
        val saved = store.saveFromComputer(service, server, key)
        return when (saved.result) {
            StreamEdit.SAVED -> {
                AccountArrivals.arrived()
                if (saved.replaced) Outcome.Replaced(service) else Outcome.Added(service)
            }
            StreamEdit.FULL -> Outcome.Refused(FULL)
            StreamEdit.KEY_LEFT -> Outcome.Refused(KEY_LEFT)
            StreamEdit.UNCONFIRMED -> Outcome.Refused(UNCONFIRMED)
            StreamEdit.PENDING_UNREADABLE -> Outcome.Refused(PENDING)
            StreamEdit.AMBIGUOUS -> Outcome.Refused(AMBIGUOUS)
            else -> Outcome.Refused(VAULT)
        }
    }

    companion object {
        /** Longer than any service's key; a paste of something else is refused, never stored. */
        const val MAX_KEY = 512
        const val BAD_REQUEST = "request"
        const val SERVICE = "service"
        const val SERVER = "server"
        const val KEY = "key"
        const val FULL = "full"
        const val VAULT = "vault"
        const val KEY_LEFT = "keyleft"
        const val UNCONFIRMED = "keyunconfirmed"
        const val PENDING = "keypending"
        const val AMBIGUOUS = "ambiguous"
    }
}
