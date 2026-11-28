/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import com.goldenageretro.launcher.appearance.ThemeContext
import com.goldenageretro.launcher.appearance.ThemeContextCommand
import com.goldenageretro.launcher.appearance.ThemeContextRegistry
import com.goldenageretro.launcher.appearance.ThemeContextSnapshot
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.net.HttpURLConnection
import org.json.JSONObject

/** Native context selection only. No generic navigation, launch, input or durable theme mutation. */
internal class ThemeContextReadout(private val registry: ThemeContextRegistry) {
    fun catalog(): Response = registry.current()?.snapshot()?.let { Response.json(json(it)) } ?: unavailable()

    fun select(request: Request, authorized: (() -> Unit) -> Boolean): Response {
        val command = if (request.body.size <= MAX_BYTES) read(request.json()) else null
        return if (command == null) Response.text(UNPROCESSABLE_ENTITY, "Unsupported theme context")
            else selectCurrent(command, authorized)
    }

    private fun selectCurrent(command: ThemeContextCommand, authorized: (() -> Unit) -> Boolean): Response {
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

    private fun read(body: JSONObject?): ThemeContextCommand? = body
        ?.takeIf { it.keys().asSequence().toSet() == setOf("source", "turn", "context") }?.let {
            val source = (it.opt("source") as? String)?.takeIf { id -> id.matches(Regex("[0-9a-f]{32}")) }
            val number = it.opt("turn")
            val turn = (if (number is Int || number is Long) (number as Number).toLong() else null)
                ?.takeIf { value -> value in 0..MAX_TURN }
            val context = listOf(ThemeContext.CONTROLS, ThemeContext.LIBRARY).firstOrNull { entry ->
                entry.key == it.opt("context")
            }
            if (source != null && turn != null && context != null)
                ThemeContextCommand(source, turn, context) else null
        }

    private fun json(state: ThemeContextSnapshot): JSONObject = JSONObject().put("source", state.source)
        .put("turn", state.turn).put("context", state.context.key)
    private fun unavailable() = Response.text(HttpURLConnection.HTTP_CONFLICT,
        "Theme navigation unavailable; refresh the displayed context")

    private companion object {
        const val MAX_BYTES = 512
        const val UNPROCESSABLE_ENTITY = 422
        const val WAIT_MS = 2_000L
        const val MAX_TURN = 9_007_199_254_740_991L
    }
}
