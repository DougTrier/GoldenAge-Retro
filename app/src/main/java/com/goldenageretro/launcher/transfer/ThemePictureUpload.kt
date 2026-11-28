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
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.ThemePictureTargets
import com.goldenageretro.launcher.appearance.ThemeWorkspaceCommand
import com.goldenageretro.launcher.appearance.ThemeWorkspaceOutcome
import com.goldenageretro.launcher.appearance.ThemeWorkspaceState
import java.io.File
import java.net.HttpURLConnection.HTTP_BAD_REQUEST
import java.net.HttpURLConnection.HTTP_CONFLICT
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_UNAVAILABLE
import org.json.JSONObject

/** Called only under ThemeColorSession's peer lock; staging never owns a theme publication or live authorization. */
internal class ThemePictureUpload(private val context: Context, private val generation: Long,
    private val renderState: (ThemeWorkspaceState, String) -> JSONObject,
    private val readState: () -> com.goldenageretro.launcher.appearance.ThemeWorkspaceState? = {
        Appearance.workspaceState(generation)
    }) {
    private val staging = ThemePictureStaging(File(context.cacheDir, "computer-theme-picture"))
    private var pending: ThemePicturePlan? = null
    private var completed: ThemePicturePlan? = null
    private var receipt: ThemeWorkspaceCommand? = null

    val hasPending: Boolean get() = pending != null

    fun route(request: Request, device: String): Response? = when ("${request.method} ${request.path}") {
        "POST /theme/picture/start" -> start(request.json())
        "PUT /theme/picture/chunk" -> chunk(request)
        "POST /theme/picture/finish" -> pictureOperationId(request)?.let { finish(it, device) } ?: refusal()
        "POST /theme/picture/cancel" -> pictureOperationId(request)?.let(::cancel) ?: refusal()
        "GET /theme/picture/progress" -> progress(request.query("id"))
        "GET /theme/picture/thumbnail" -> ThemePictureThumbnail.read(context, generation, request, readState)
        else -> null
    }

    private fun start(json: JSONObject?): Response {
        val plan = ThemePicturePlan.read(json) ?: return refusal()
        val available = Appearance.workspaceState(generation) != null
        val finished = completed
        return when {
            !available -> Response.text(HTTP_CONFLICT, "Appearance unavailable")
            finished?.id == plan.id -> {
                if (finished == plan) stage(plan, ThemeStageResult("ready", plan.size), true)
                else refusal(HTTP_CONFLICT)
            }
            pending != null && pending != plan -> refusal(HTTP_CONFLICT)
            else -> {
                val result = staging.begin(plan)
                if (result.status == "ready") { pending = plan; completed = null; receipt = null }
                stage(plan, result)
            }
        }
    }

    private fun chunk(request: Request): Response {
        val id = request.header("x-goldenage-upload") ?: return refusal()
        val offset = request.header("x-goldenage-offset")?.takeIf { it.matches(Regex("[0-9]{1,8}")) }?.toLong()
        val sha = request.header("x-goldenage-sha256")
        val plan = pending?.takeIf { it.id == id }
        val data = request.header("content-type") == "application/octet-stream" && sha != null && offset != null
        return if (plan != null && data)
            stage(plan, staging.append(id, checkNotNull(offset), checkNotNull(sha), request.body))
            else refusal(HTTP_CONFLICT)
    }

    private fun progress(id: String?): Response {
        val plan = pending?.takeIf { id == null || it.id == id }
        val finished = completed?.takeIf { it.id == id }
        return when {
            plan != null -> stage(plan, staging.begin(plan))
            finished != null -> stage(finished, ThemeStageResult("ready", finished.size), true)
            else -> refusal(HTTP_CONFLICT)
        }
    }

    private fun finish(id: String, device: String): Response {
        val old = receipt?.takeIf { it.id == id }
        val plan = pending?.takeIf { it.id == id }
        return when {
            old != null -> reply(Appearance.editWorkspace(generation, old), device)
            plan != null -> finishPending(plan, device)
            else -> refusal(HTTP_CONFLICT)
        }
    }

    private fun finishPending(plan: ThemePicturePlan, device: String): Response {
        val source = staging.bytes(plan.id)
        val imported = source?.let { ThemePictureImporter.store(context, plan.key, it) }
        val hash = imported?.hash
        val importStatus = if (imported?.problem in setOf("NoRoom", "NotSaved")) HTTP_UNAVAILABLE
            else UNPROCESSABLE_ENTITY
        return when {
            source == null -> Response.json(JSONObject().put("outcome", "incomplete"), UNPROCESSABLE_ENTITY)
            hash == null -> Response.json(JSONObject().put("outcome", imported?.problem ?: "NotSaved"), importStatus)
            else -> {
                val command = ThemeWorkspaceCommand(plan.id, plan.revision, "picture", plan.key, hash)
                val outcome = Appearance.editWorkspace(generation, command)
                if (outcome.status == "saved") {
                    completed = plan; receipt = command; pending = null; staging.close()
                }
                reply(outcome, device)
            }
        }
    }

    private fun reply(outcome: ThemeWorkspaceOutcome, device: String): Response {
        val reply = outcome.state?.let { renderState(it, device) } ?: JSONObject()
        reply.put("outcome", outcome.status).put("replayed", outcome.replayed)
        return Response.json(reply, when (outcome.status) {
            "saved" -> HTTP_OK
            "notSaved" -> HTTP_UNAVAILABLE
            "refused" -> UNPROCESSABLE_ENTITY
            else -> HTTP_CONFLICT
        })
    }

    private fun cancel(id: String): Response = when {
        completed?.id == id -> Response.json(JSONObject().put("outcome", "alreadySaved"), HTTP_CONFLICT)
        pending?.id != id -> refusal(HTTP_CONFLICT)
        else -> {
            val cleared = staging.cancel(id); pending = null
            Response.json(JSONObject().put("outcome", if (cleared) "cancelled" else "cleanupFailed"))
        }
    }

    fun clear() { staging.close(); pending = null; completed = null; receipt = null }

    private fun stage(plan: ThemePicturePlan, result: ThemeStageResult, completed: Boolean = false): Response {
        val reply = JSONObject().put("id", plan.id).put("key", plan.key).put("offset", result.offset)
            .put("size", plan.size).put("outcome", result.status).put("completed", completed)
        return Response.json(reply, if (result.status == "ready") HTTP_OK else HTTP_CONFLICT)
    }

    private fun refusal(code: Int = HTTP_BAD_REQUEST): Response = Response.text(code, "Invalid picture operation")
}

private fun pictureOperationId(request: Request): String? = request.json()?.takeIf {
    it.keys().asSequence().toSet() == setOf("id")
}?.opt("id")?.let { it as? String }?.takeIf(ThemePictureTargets.identity::matches)

private const val UNPROCESSABLE_ENTITY = 422
