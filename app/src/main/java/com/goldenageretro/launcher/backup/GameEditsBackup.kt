/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import com.goldenageretro.launcher.art.GameEdits
import org.json.JSONArray
import org.json.JSONObject

/**
 * A game's hand edits (IMP-32.04) in a backup (baseline 1074): one entry per edited game, named portably by its
 * [GameRef] and never by this device's identifiers, with its title, its description and the SHA-256 of its cover, whose
 * bytes travel beside the section under `pictures/` (INV-688). A cover is carried as bytes, never as a reference to a
 * file, so a restore on another device has the picture itself.
 */
internal object GameEditsBackup {
    private const val GAME = "game"
    private const val TITLE = "title"
    private const val DESCRIPTION = "description"
    private const val COVER = "cover"
    /** A game's own cover overlay (IMP-32.09, baseline 1077), carried like its cover. */
    private const val OVERLAY = "overlay"
    private val KEYS = setOf(GAME, TITLE, DESCRIPTION, COVER, OVERLAY)
    private val HASH = Regex("[0-9a-f]{64}")

    /**
     * Every game [edits] keeps edits for that [refOf] can name, with its cover put in [pictures] by its SHA-256. An edit
     * for a game no longer in the library cannot be named for another device and is left out. An edit that is there but
     * cannot be read, or a folder of edits that cannot be listed, is an [java.io.IOException]: the backup fails rather
     * than recording the game as having none (Codex release re-audit 16, finding 16-04).
     */
    suspend fun capture(edits: GameEdits, refOf: suspend (String) -> GameRef?,
        pictures: MutableMap<String, ByteArray>, budget: Backups.CaptureBudget? = null): JSONArray {
        val list = JSONArray()
        for (gameId in edits.editedGamesForBackup()) {
            // A game that cannot be named is left out before its edits are read, so its edits never fail the backup.
            val ref = refOf(gameId) ?: continue
            // A picture already held is known by its hash before it is read and carried as held, never counted again;
            // any other is counted before it is read (18-01), so the order games come in never makes a backup too large
            // that is not (Codex release re-audit 19, finding 19-01).
            val kept = edits.backup(gameId) { hash, size ->
                pictures[hash] ?: null.also { budget?.reserve(size) }
            } ?: continue
            val item = JSONObject().put(GAME, ref.toJson())
            kept.title?.let { item.put(TITLE, it) }
            kept.description?.let { item.put(DESCRIPTION, it) }
            kept.cover?.let { bytes -> item.put(COVER, hold(bytes, pictures)) }
            kept.overlay?.let { bytes -> item.put(OVERLAY, hold(bytes, pictures)) }
            if (item.length() > 1) list.put(item)
        }
        return list
    }

    /** Keeps [bytes] among [pictures] by hash (a picture already held was never counted again). */
    private fun hold(bytes: ByteArray, pictures: MutableMap<String, ByteArray>): String {
        val hash = Backups.sha256(bytes)
        if (!pictures.containsKey(hash)) pictures[hash] = bytes
        return hash
    }

    /**
     * The section's count when [list] has exactly the shape [capture] writes, so staging can refuse anything else as
     * damaged before a restore is offered; null when it does not.
     */
    fun count(list: JSONArray): Int? {
        for (index in 0 until list.length()) {
            val item = list.opt(index) as? JSONObject ?: return null
            if (item.keys().asSequence().any { it !in KEYS } || item.length() < 2) return null
            val game = item.opt(GAME) as? JSONObject ?: return null
            GameRef.of(game) ?: return null
            if (game.has("file") && !game.isNull("file") && game.opt("file") !is String) return null
            if (item.has(TITLE) && item.opt(TITLE) !is String) return null
            if (item.has(DESCRIPTION) && item.opt(DESCRIPTION) !is String) return null
            if (item.has(COVER) && (item.opt(COVER) as? String)?.let(HASH::matches) != true) return null
            if (item.has(OVERLAY) && (item.opt(OVERLAY) as? String)?.let(HASH::matches) != true) return null
        }
        return list.length()
    }

    internal data class EditPayload(
        val title: String?,
        val description: String?,
        val coverHash: String?,
        val overlayHash: String?,
    )

    internal data class EditEntry(val gameId: String?, val malformed: Boolean, val payload: EditPayload?)

    internal data class PreflightEditPlan(
        val writes: List<Pair<String, EditPayload>>,
        val notFound: Int,
        val failed: Int,
    )

    /**
     * Preflights an entire game-edits restore section before mutating any game (INV-FA-06).
     * Identical duplicate entries targeting the same game coalesce to one write; conflicting edits targeting the same
     * game are all refused without writing so reversing archive order never changes the outcome.
     */
    internal fun preflightRestore(entries: List<EditEntry>): PreflightEditPlan {
        var notFound = 0
        var failed = 0
        val byGame = LinkedHashMap<String, MutableList<EditPayload>>()
        for (entry in entries) {
            if (entry.malformed || entry.payload == null) { failed++; continue }
            val gameId = entry.gameId
            if (gameId == null) { notFound++; continue }
            byGame.getOrPut(gameId) { ArrayList() }.add(entry.payload)
        }
        val writes = ArrayList<Pair<String, EditPayload>>()
        for ((gameId, payloads) in byGame) {
            val distinct = payloads.distinct()
            if (distinct.size == 1) {
                writes.add(gameId to distinct.single())
            } else {
                failed += payloads.size
            }
        }
        return PreflightEditPlan(writes, notFound, failed)
    }

    /**
     * Restores [list] onto this device's games, each found by [find] (platform and title, the file name deciding between
     * copies; IMP-11.03). Preflights the entire section first so conflicting edits targeting the same game never
     * overwrite one another in archive order (INV-FA-06). A game not found is counted as not found, never guessed. Each
     * game is applied when everything its entry names came back; a cover missing from the backup or refused by the cover
     * limits counts it as failed, its text still restored (INV-688). [changed] is told each game written, so its cards
     * read it again.
     */
    suspend fun restore(edits: GameEdits, list: JSONArray, pictures: Map<String, ByteArray>,
        find: suspend (GameRef) -> String?, changed: (String) -> Unit): SectionResult {
        val entries = (0 until list.length()).map { index ->
            val item = list.getJSONObject(index)
            val ref = GameRef.of(item.getJSONObject(GAME))
            if (ref == null) {
                EditEntry(gameId = null, malformed = true, payload = null)
            } else {
                val payload = EditPayload(
                    title = if (item.has(TITLE)) item.getString(TITLE) else null,
                    description = if (item.has(DESCRIPTION)) item.getString(DESCRIPTION) else null,
                    coverHash = if (item.has(COVER)) item.getString(COVER) else null,
                    overlayHash = if (item.has(OVERLAY)) item.getString(OVERLAY) else null,
                )
                EditEntry(gameId = find(ref), malformed = false, payload = payload)
            }
        }
        val plan = preflightRestore(entries)
        var applied = 0
        var failed = plan.failed
        for ((gameId, payload) in plan.writes) {
            val cover = payload.coverHash?.let { pictures[it] }
            val overlay = payload.overlayHash?.let { pictures[it] }
            val kept = try {
                edits.restore(gameId, payload.title, payload.description, cover, overlay)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { false }
            changed(gameId)
            if (kept && (payload.coverHash == null || cover != null) && (payload.overlayHash == null || overlay != null)) {
                applied++
            } else {
                failed++
            }
        }
        return SectionResult(BackupSection.GAME_EDITS, applied, plan.notFound, failed)
    }
}
