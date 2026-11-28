/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.GenreWords
import com.goldenageretro.persistence.LibraryGenreIdentity
import java.util.Collections
import java.util.UUID

/**
 * An unfinished selection, not a saved command (baseline141; INV-21/90/91/96). Only bounded canonical IDs and the
 * exact observed scope/base are recoverable. No editor, operation authority, credential, title or path is encoded.
 * A recovered selection never acknowledges a write or automatically replays one.
 */
internal class GenreDraft private constructor(val identity: LibraryGenreIdentity, val revision: Long,
    val desired: List<String>?, val focusId: String, val firstId: String, val scrollOffset: Int) {

    /** Exact scope and base still observed; equality of desired values cannot acknowledge an old operation. */
    fun matches(identity: LibraryGenreIdentity, revision: Long): Boolean =
        this.identity == identity && this.revision == revision

    /** A bounded saved-state record, with reset distinct from an explicit empty set. */
    fun encoded(): String = listOf(SCHEMA, GenreWords.VERSION.toString(), identity.generation.toString(),
        identity.epoch.toString(), identity.gameId.toString(), identity.identityLinkRevision.toString(),
        revision.toString(), if (desired == null) AUTO else SET, desired.orEmpty().joinToString(","),
        focusId, firstId, scrollOffset.toString()).joinToString(SEPARATOR.toString())

    companion object {
        const val CLOSE = "close"
        private const val SCHEMA = "1"
        private const val AUTO = "auto"
        private const val SET = "set"
        private const val SEPARATOR = '\t'
        private const val FIELDS = 12
        private const val MAX_RECORD = 2048
        const val MAX_OFFSET = 65535
        private const val FOCUS_FIELD = 9
        private const val FIRST_FIELD = 10
        private val canonicalUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        /** A frozen recovery selection; invalid scope, navigation or IDs are refused, never normalized away. */
        fun create(identity: LibraryGenreIdentity, revision: Long, desired: Collection<String>?,
            focusId: String = CLOSE, firstId: String = CLOSE, scrollOffset: Int = 0): GenreDraft? {
            val scopeValid = identity.epoch > 0 && identity.identityLinkRevision > 0 && revision >= 0
            val navigationValid = knownPosition(focusId) && knownPosition(firstId) && scrollOffset in 0..MAX_OFFSET
            if (!scopeValid || !navigationValid) return null
            return if (desired == null) GenreDraft(identity, revision, null, focusId, firstId, scrollOffset)
            else freeze(desired)?.let { GenreDraft(identity, revision, it, focusId, firstId, scrollOffset) }
        }

        /** Only this version's bounded canonical record is admitted from Android saved state. */
        fun decode(record: String): GenreDraft? {
            if (record.length > MAX_RECORD) return null
            val fields = record.split(SEPARATOR)
            val supported = fields.size == FIELDS && fields[0] == SCHEMA && fields[1] == GenreWords.VERSION.toString()
            return if (supported) decodeFields(fields)?.takeIf { it.encoded() == record } else null
        }

        private fun decodeFields(fields: List<String>): GenreDraft? {
            val identity = identity(fields) ?: return null
            val revision = fields[6].toLongOrNull()
            val ids = ids(fields[7], fields[8])
            val offset = fields[11].toIntOrNull()
            return if (revision == null || ids == null || offset == null) null
            else create(identity, revision, ids.value, fields[FOCUS_FIELD], fields[FIRST_FIELD], offset)
        }

        private fun identity(fields: List<String>): LibraryGenreIdentity? {
            val generation = uuid(fields[2])
            val game = uuid(fields[4])
            if (generation == null || game == null) return null
            val epoch = fields[3].toLongOrNull()
            val link = fields[5].toLongOrNull()
            return if (epoch == null || link == null) null else LibraryGenreIdentity(generation, epoch, game, link)
        }

        /** Wrapper retains valid null separately from a refused record. */
        private class Choice(val value: List<String>?)

        private fun ids(mode: String, encoded: String): Choice? = when {
            mode == AUTO && encoded.isEmpty() -> Choice(null)
            mode == SET -> {
                val ids = if (encoded.isEmpty()) emptyList() else encoded.split(',')
                val frozen = freeze(ids)
                if (frozen != null && frozen == ids) Choice(frozen) else null
            }
            else -> null
        }

        private fun freeze(ids: Collection<String>): List<String>? {
            return if (ids.size > GenreWords.IDS.size) null else boundedCopy(ids)
        }

        private fun boundedCopy(ids: Collection<String>): List<String>? {
            val copied = ArrayList<String>()
            val iterator = ids.iterator()
            while (iterator.hasNext() && copied.size < GenreWords.IDS.size) {
                val id = iterator.next()
                if (id !in GenreWords.IDS || id in copied) return null
                copied += id
            }
            return if (iterator.hasNext()) null else Collections.unmodifiableList(copied.sorted())
        }

        private fun knownPosition(id: String) = id == CLOSE || id in GenreWords.IDS

        private fun uuid(value: String): UUID? =
            if (canonicalUuid.matches(value)) UUID.fromString(value) else null
    }
}

/** Saved-state recovery is either complete and validated, or unavailable; invalid records never become empty. */
internal sealed interface GenreRestore {
    data class Ready(val drafts: List<GenreDraft>) : GenreRestore
    data object Unavailable : GenreRestore
}

/** The bounded saved-state envelope; eight unfinished selections are a capacity limit, never an eviction rule. */
internal object GenreRecovery {
    const val MAX_UNFINISHED = 8
    const val MAX_BYTES = 32 * 1024

    /** Android's own ArrayList of canonical records, or null before any recovery state was saved. */
    fun decode(value: Any?): GenreRestore {
        if (value == null) return GenreRestore.Ready(emptyList())
        return if (value.javaClass == ArrayList::class.java && (value as ArrayList<*>).size <= MAX_UNFINISHED) {
            decodeRecords(value)
        } else GenreRestore.Unavailable
    }

    private fun decodeRecords(records: ArrayList<*>): GenreRestore {
        val drafts = ArrayList<GenreDraft>()
        val games = HashSet<UUID>()
        var bytes = 0
        for (raw in records) {
            val draft = decodeRecord(raw, MAX_BYTES - bytes)
            if (draft == null || !games.add(draft.identity.gameId)) return GenreRestore.Unavailable
            bytes += draft.encoded().toByteArray(Charsets.UTF_8).size
            drafts += draft
        }
        return GenreRestore.Ready(Collections.unmodifiableList(drafts))
    }

    private fun decodeRecord(raw: Any?, remaining: Int): GenreDraft? {
        val record = raw as? String ?: return null
        return if (record.length <= remaining && record.toByteArray(Charsets.UTF_8).size <= remaining) {
            GenreDraft.decode(record)
        } else null
    }

    /** Only valid, bounded snapshots are written to Android's saved-state envelope. */
    fun encode(drafts: Collection<GenreDraft>): ArrayList<String>? {
        if (drafts.size > MAX_UNFINISHED) return null
        val records = ArrayList<String>()
        val iterator = drafts.iterator()
        while (iterator.hasNext() && records.size < MAX_UNFINISHED) {
            records += iterator.next().encoded()
        }
        return if (iterator.hasNext()) null else records.takeIf { decode(it) is GenreRestore.Ready }
    }
}
