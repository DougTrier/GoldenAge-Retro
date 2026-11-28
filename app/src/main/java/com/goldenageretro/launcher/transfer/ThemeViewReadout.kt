/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.os.SystemClock
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.ScreenScope
import com.goldenageretro.launcher.appearance.ThemeViewReadBudget
import com.goldenageretro.launcher.appearance.ThemeViewRegistry
import com.goldenageretro.launcher.appearance.ThemeViewSource
import com.goldenageretro.launcher.appearance.ThemeViewTag
import com.goldenageretro.launcher.appearance.ThemeViewRequest
import com.goldenageretro.launcher.appearance.ThemeViewPixels
import java.net.HttpURLConnection
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONArray
import org.json.JSONObject

/** Paired session admission belongs to ThemeColorSession; native UI work never holds that peer lock. */
internal class ThemeViewReadout(generation: Long, private val sources: ThemeViewRegistry,
    private val state: () -> com.goldenageretro.launcher.appearance.ThemeWorkspaceState? = {
        Appearance.workspaceState(generation)
    }) {
    fun catalog(): Response {
        val state = state() ?: return unavailable()
        val entries = sources.snapshot().mapNotNull { source ->
            val tag = source.current()?.takeIf { sources.valid(source, it, state.look) }
            tag?.let { descriptor(source, it) }
        }
        return Response.json(JSONObject().put("revision", state.revision).put("views", JSONArray(entries))
            .put("trial", state.trial?.id ?: JSONObject.NULL))
    }

    private fun descriptor(source: ThemeViewSource, tag: ThemeViewTag): JSONObject = JSONObject()
        .put("source", source.id).put("screen", screenName(source.screen)).put("display", source.display)
        .put("kind", source.kind).put("label", source.label)
        .put("epoch", tag.epoch)
        .put("width", tag.outputWidth()).put("height", tag.outputHeight())

    fun frame(request: Request): Response {
        val before = state() ?: return unavailable()
        val revision = request.query("revision")?.takeIf { it.matches(Regex("[0-9]{1,19}")) }?.toLongOrNull()
        val epoch = request.query("epoch")?.takeIf { it.matches(Regex("[0-9]{1,19}")) }?.toLongOrNull()
        val screen = when (request.query("screen")) {
            "main" -> ScreenScope.MAIN
            "companion" -> ScreenScope.COMPANION
            else -> null
        }
        val id = request.query("source")?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
        val source = if (screen != null && id != null) sources.find(screen, id) else null
        val tag = source?.current()
        return when {
            revision != before.revision || source == null || tag == null -> unavailable()
            epoch != tag.epoch || !sources.valid(source, tag, before.look) -> unavailable()
            !ThemeViewReadBudget.claim(SystemClock.elapsedRealtime()) ->
                Response.text(TOO_MANY_REQUESTS, "View readout busy").with("Retry-After", "1")
            else -> readBlocking(source, tag, before.revision)
        }
    }

    /** Only the bounded blocking HTTPS worker waits; the composable's own coroutine controls rendering/cancellation. */
    private fun readBlocking(source: ThemeViewSource, tag: ThemeViewTag, revision: Long): Response {
        val operation = begin(source, tag) ?: return unavailable()
        operation.finished.whenComplete { _, _ -> ThemeViewReadBudget.release() }
        return try {
            val image = operation.result.get(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val after = state()
            val matching = image != null && image.tag == tag && after?.revision == revision
            val current = matching && sources.valid(source, tag, checkNotNull(after).look)
            if (!current || !validPng(image)) unavailable()
            else Response(HttpURLConnection.HTTP_OK, "image/png", checkNotNull(image).png)
                .with("X-Goldenage-View-Source", source.id).with("X-Goldenage-View-Screen", screenName(source.screen))
                .with("X-Goldenage-View-Revision", revision.toString())
                .with("X-Goldenage-View-Epoch", tag.epoch.toString())
        } catch (_: TimeoutException) { operation.cancel(); unavailable() }
          catch (_: CancellationException) { unavailable() }
          catch (_: ExecutionException) { unavailable() }
          catch (_: InterruptedException) { operation.cancel(); Thread.currentThread().interrupt(); unavailable() }
    }

    private fun begin(source: ThemeViewSource, tag: ThemeViewTag): ThemeViewRequest? = try { source.read(tag) }
        catch (_: IllegalStateException) { ThemeViewReadBudget.release(); null }
        catch (_: OutOfMemoryError) { ThemeViewReadBudget.release(); null }

    private fun validPng(image: ThemeViewPixels?): Boolean = image != null &&
        image.png.size in PNG_HEADER.size..MAX_FRAME_BYTES &&
        image.png.take(PNG_HEADER.size).toByteArray().contentEquals(PNG_HEADER)

    private fun unavailable() = Response.text(HttpURLConnection.HTTP_CONFLICT, "Theme view unavailable")
    private fun screenName(screen: ScreenScope) = if (screen == ScreenScope.MAIN) "main" else "companion"

    companion object {
        const val MAX_FRAME_BYTES = 4 * 1024 * 1024
        private const val READ_TIMEOUT_MS = 2_000L
        private const val TOO_MANY_REQUESTS = 429
        private val PNG_HEADER = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    }
}
