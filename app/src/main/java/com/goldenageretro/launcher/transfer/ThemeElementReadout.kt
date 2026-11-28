/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import com.goldenageretro.launcher.appearance.ThemeElementCommand
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.launcher.appearance.ThemeContextRegistry
import com.goldenageretro.launcher.appearance.ThemeContextSnapshot
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.net.HttpURLConnection
import org.json.JSONObject

/** Fixed native element samples share the root turn/peer guard, preserving both older packet shapes. */
internal class ThemeElementReadout(private val registry: ThemeContextRegistry) {
    fun catalog(): Response = registry.current()?.snapshot()?.let { Response.json(json(it)) } ?: unavailable()

    fun select(request: Request, authorized: (() -> Unit) -> Boolean): Response {
        val command = request.takeIf { it.body.size <= MAX_BYTES }?.json()?.let(::read)
        return if (command == null) Response.text(UNPROCESSABLE_ENTITY, "Unsupported element preview")
            else select(command, authorized)
    }

    private fun select(command: ThemeElementCommand, authorized: (() -> Unit) -> Boolean): Response {
        val host = registry.current() ?: return unavailable()
        val pending = host.request(command) { selection ->
            if (!registry.owns(host)) false else authorized { if (registry.owns(host)) selection() }
        }
        return try {
            pending.get(WAIT_MS, TimeUnit.MILLISECONDS)?.let { Response.json(json(it)) } ?: unavailable()
        } catch (_: TimeoutException) { pending.cancel(true); unavailable() }
          catch (_: CancellationException) { unavailable() }
          catch (_: ExecutionException) { unavailable() }
          catch (_: InterruptedException) { pending.cancel(true); Thread.currentThread().interrupt(); unavailable() }
    }

    private fun read(body: JSONObject): ThemeElementCommand? {
        if (body.keys().asSequence().toSet() != setOf("source", "turn", "element")) return null
        val source = (body.opt("source") as? String)?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
        val raw = body.opt("turn")
        val turn = (if (raw is Int || raw is Long) (raw as Number).toLong() else null)
            ?.takeIf { it in 0..MAX_TURN }
        val element = ThemeElement.entries.firstOrNull { it.key == body.opt("element") }
        return if (source != null && turn != null && element != null) ThemeElementCommand(source, turn, element) else null
    }

    private fun json(state: ThemeContextSnapshot): JSONObject = JSONObject().put("source", state.source)
        .put("turn", state.turn).put("context", state.context.key).put("companion", state.companion.key)
        .put("companionAvailable", state.companionAvailable).put("element", state.element.key)

    private fun unavailable() = Response.text(HttpURLConnection.HTTP_CONFLICT,
        "Element preview unavailable; refresh the native context")

    private companion object {
        const val MAX_BYTES = 512
        const val UNPROCESSABLE_ENTITY = 422
        const val WAIT_MS = 2_000L
        const val MAX_TURN = 9_007_199_254_740_991L
    }
}
