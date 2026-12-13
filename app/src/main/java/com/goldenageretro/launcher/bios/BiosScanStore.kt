/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.bios

import android.content.Context
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** The last BIOS scan, kept in Goldenage's own storage so the page shows it without scanning again (INV-632). */
internal object BiosScanStore {
    private fun file(context: Context) = KeptAtomicFile(File(context.applicationContext.filesDir, "bios-scan.json"))

    fun read(context: Context): BiosScan.Result? = try {
        val json = WholeJson.obj(String(file(context).readFully(), Charsets.UTF_8))
        val found = json.getJSONArray("found")
        BiosScan.Result(json.getLong("at"), json.getInt("files"), (0 until found.length()).map { i ->
            val row = found.getJSONObject(i)
            val platforms = row.getJSONArray("platforms")
            BiosScan.Found(row.getString("path"), row.getString("name"), (0 until platforms.length()).map { platforms.getString(it) }.toSet())
        }, json.getBoolean("complete"))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { null }

    // Two page instances share the same atomic file and its temporary output.
    @Synchronized
    fun write(context: Context, result: BiosScan.Result, checkActive: () -> Unit): Boolean {
        return try {
            checkActive()
            val target = file(context)
            val stream = target.startWrite()
            try {
                val found = JSONArray()
                result.found.forEach { f ->
                    found.put(JSONObject().put("path", f.path).put("name", f.name)
                        .put("platforms", JSONArray(f.platforms.sorted())))
                }
                val json = JSONObject().put("at", result.at).put("files", result.files)
                    .put("complete", result.complete).put("found", found)
                stream.write(json.toString().toByteArray(Charsets.UTF_8))
                checkActive()
                target.finishWrite(stream)
                true
            } catch (failure: Exception) {
                target.failWrite(stream)
                throw failure
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { false }
    }
}
