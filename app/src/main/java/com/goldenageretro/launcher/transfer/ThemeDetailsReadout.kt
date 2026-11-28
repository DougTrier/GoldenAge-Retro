/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import com.goldenageretro.launcher.appearance.ThemeContextHost
import com.goldenageretro.launcher.appearance.ThemeContextRegistry
import com.goldenageretro.launcher.appearance.ThemeDetailsCommand
import com.goldenageretro.launcher.appearance.ThemeDetailsSnapshot
import java.net.HttpURLConnection
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONArray
import org.json.JSONObject

/** Fixed offered choices only; suspended source checks and native queue waits never hold session admission. */
internal class ThemeDetailsReadout(private val registry: ThemeContextRegistry) {
    fun catalog(authorized: (() -> Unit) -> Boolean): Response {
        val host = registry.current() ?: return unavailable()
        return await(host.detailsPreview.catalog(guarded(host, authorized)))
    }

    fun select(request: Request, authorized: (() -> Unit) -> Boolean): Response {
        val command = request.takeIf { it.body.size <= MAX_BYTES }?.json()?.let(::read)
            ?: return Response.text(UNPROCESSABLE_ENTITY, "Unsupported Details preview")
        val host = registry.current() ?: return unavailable()
        return await(host.detailsPreview.request(command, guarded(host, authorized)))
    }

    private fun guarded(host: ThemeContextHost, authorized: (() -> Unit) -> Boolean): (() -> Unit) -> Boolean = { action ->
        if (!registry.owns(host)) false else authorized { if (registry.owns(host)) action() }
    }

    private fun await(pending: CompletableFuture<ThemeDetailsSnapshot?>): Response = try {
        pending.get(WAIT_MS, TimeUnit.MILLISECONDS)?.let { Response.json(json(it)) } ?: unavailable()
    } catch (_: TimeoutException) { pending.cancel(true); unavailable() }
      catch (_: CancellationException) { unavailable() }
      catch (_: ExecutionException) { unavailable() }
      catch (_: InterruptedException) { pending.cancel(true); Thread.currentThread().interrupt(); unavailable() }

    private fun read(body: JSONObject): ThemeDetailsCommand? {
        if (body.keys().asSequence().toSet() != setOf("source", "turn", "choice")) return null
        val source = (body.opt("source") as? String)?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
        val choice = (body.opt("choice") as? String)?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
        val raw = body.opt("turn")
        val turn = (if (raw is Int || raw is Long) (raw as Number).toLong() else null)?.takeIf { it in 0..MAX_TURN }
        return if (source != null && choice != null && turn != null) ThemeDetailsCommand(source, turn, choice) else null
    }

    private fun json(state: ThemeDetailsSnapshot): JSONObject = JSONObject().put("source", state.root.source)
        .put("turn", state.root.turn).put("choices", JSONArray(state.choices.map {
            JSONObject().put("choice", it.choice).put("label", it.label)
        })).put("selected", state.selected ?: JSONObject.NULL)

    private fun unavailable() = Response.text(HttpURLConnection.HTTP_CONFLICT,
        "Details preview unavailable; refresh the native choices")

    private companion object {
        const val MAX_BYTES = 512
        const val UNPROCESSABLE_ENTITY = 422
        const val WAIT_MS = 2_000L
        const val MAX_TURN = 9_007_199_254_740_991L
    }
}
