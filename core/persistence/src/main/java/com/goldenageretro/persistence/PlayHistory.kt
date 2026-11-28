/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import java.util.UUID

/**
 * One play session (IMPLEMENTATION-BASELINE-497; INV-31–INV-35): it starts at a dispatch the launch journal acknowledged
 * and its ID is that launch's, so a launch has at most one session. The game is kept as a detached snapshot (its ID,
 * system and title when it started), never a link a library change could remove (INV-33). The start and end readings
 * and every screen mark are kept, so the credit is rebuildable; [activeMillis] and [uncertainMillis] are written once,
 * when the session closes.
 */
@Entity(tableName = "history_session", indices = [Index("gameId"), Index("startWallMillis"), Index("state")])
internal data class HistorySessionRow(@PrimaryKey val sessionId: String, val gameId: String, val platformId: String,
    val title: String?, val emulatorPackage: String, val state: String, val sequence: Long, val startWallMillis: Long,
    val startBoot: Long?, val startElapsedMillis: Long, val startUptimeMillis: Long, val startProcess: String,
    val startInteractive: Boolean, val endWallMillis: Long?, val endBoot: Long?, val endElapsedMillis: Long?,
    val endUptimeMillis: Long?, val endProcess: String?, val endInteractive: Boolean?, val ending: String?,
    val quality: String?, val activeMillis: Long, val uncertainMillis: Long?, val marksLost: Boolean)

/** One screen change seen while its session was open, in the order seen. */
@Entity(tableName = "history_mark", primaryKeys = ["sessionId", "ordinal"],
    foreignKeys = [ForeignKey(entity = HistorySessionRow::class, parentColumns = ["sessionId"],
        childColumns = ["sessionId"], onDelete = ForeignKey.CASCADE)])
internal data class HistoryMarkRow(val sessionId: String, val ordinal: Long, val kind: String, val boot: Long?,
    val elapsedMillis: Long, val uptimeMillis: Long, val wallMillis: Long, val process: String, val interactive: Boolean)

/** The user's recording choice; no row means never chosen, which records (the bundled default). */
@Entity(tableName = "history_meta")
internal data class HistoryMetaRow(@PrimaryKey val id: Long, val recording: Boolean, val revision: Long)

/** Three additive empty tables; only a copied generation 66 is migrated. No history is inferred from old launches. */
internal object PlayHistoryMigration {
    const val FROM = 66
    const val TO = 67
    val CREATE = listOf(
        "CREATE TABLE IF NOT EXISTS `history_session` (`sessionId` TEXT NOT NULL, `gameId` TEXT NOT NULL, " +
            "`platformId` TEXT NOT NULL, `title` TEXT, `emulatorPackage` TEXT NOT NULL, `state` TEXT NOT NULL, " +
            "`sequence` INTEGER NOT NULL, `startWallMillis` INTEGER NOT NULL, `startBoot` INTEGER, " +
            "`startElapsedMillis` INTEGER NOT NULL, `startUptimeMillis` INTEGER NOT NULL, `startProcess` TEXT NOT NULL, " +
            "`startInteractive` INTEGER NOT NULL, `endWallMillis` INTEGER, `endBoot` INTEGER, `endElapsedMillis` INTEGER, " +
            "`endUptimeMillis` INTEGER, `endProcess` TEXT, `endInteractive` INTEGER, `ending` TEXT, `quality` TEXT, " +
            "`activeMillis` INTEGER NOT NULL, `uncertainMillis` INTEGER, `marksLost` INTEGER NOT NULL, " +
            "PRIMARY KEY(`sessionId`))",
        "CREATE INDEX IF NOT EXISTS `index_history_session_gameId` ON `history_session` (`gameId`)",
        "CREATE INDEX IF NOT EXISTS `index_history_session_startWallMillis` ON `history_session` (`startWallMillis`)",
        "CREATE INDEX IF NOT EXISTS `index_history_session_state` ON `history_session` (`state`)",
        "CREATE TABLE IF NOT EXISTS `history_mark` (`sessionId` TEXT NOT NULL, `ordinal` INTEGER NOT NULL, " +
            "`kind` TEXT NOT NULL, `boot` INTEGER, `elapsedMillis` INTEGER NOT NULL, `uptimeMillis` INTEGER NOT NULL, " +
            "`wallMillis` INTEGER NOT NULL, `process` TEXT NOT NULL, `interactive` INTEGER NOT NULL, " +
            "PRIMARY KEY(`sessionId`, `ordinal`), FOREIGN KEY(`sessionId`) REFERENCES `history_session`(`sessionId`) " +
            "ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE TABLE IF NOT EXISTS `history_meta` (`id` INTEGER NOT NULL, `recording` INTEGER NOT NULL, " +
            "`revision` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    )
}

internal object SchemaSixtySixToSixtySeven : Migration(PlayHistoryMigration.FROM, PlayHistoryMigration.TO) {
    override fun migrate(connection: SQLiteConnection) { PlayHistoryMigration.CREATE.forEach(connection::execSQL) }
}

/** The recording choice: [on] is what applies; [chosen] false means the user never chose and the default applies. */
data class PlayRecording(val on: Boolean, val chosen: Boolean, val revision: Long)

/** A recording change: durable at its new revision, or refused because a newer choice was made meanwhile. */
sealed interface PlayRecordingWrite {
    data class Durable(val recording: PlayRecording) : PlayRecordingWrite
    data class Conflict(val current: PlayRecording) : PlayRecordingWrite
}

/** What a session starts with: the acknowledged launch, the game as it was then, and the reading at dispatch. */
data class PlayStart(val sessionId: String, val gameId: String, val platformId: String, val title: String?,
    val emulatorPackage: String, val at: PlayPoint)

/** One session as stored; [credit] is null while it is open. */
data class PlaySession(val sessionId: String, val gameId: String, val platformId: String, val title: String?,
    val startWallMillis: Long, val endWallMillis: Long?, val ending: PlayEnding?, val credit: PlayCredit?,
    val marks: Int, val marksLost: Boolean)

/** One game's measured play in a period, with how many of its sessions could not be fully measured. */
data class PlayedGame(val gameId: String, val platformId: String, val title: String?, val activeMillis: Long,
    val sessions: Int, val incompleteSessions: Int)

/**
 * My most played for one window: [games] ranked by measured time with the game ID as the stable tie-breaker, games
 * with no measured time left out; the window's closed [sessions], how many were [incompleteSessions], and its total
 * measured [activeMillis]. Uncertain time appears only as these counts, never as playtime.
 */
data class MostPlayed(val games: List<PlayedGame>, val sessions: Int, val incompleteSessions: Int, val activeMillis: Long)

/**
 * Conservative play history on the launcher's shared store (IMPLEMENTATION-BASELINE-497; INV-31–INV-35, INV-89–INV-96).
 * A session starts at an acknowledged dispatch and ends at the observed return; screen changes seen in between are
 * marks. Each operation is one durable store transaction, so a session is started, marked and closed at most once each
 * and a retry or a restart cannot credit time twice (INV-32). Closing computes its credit once with [PlayAccounting];
 * an open session credits nothing. Recording can be turned off; that stops new sessions only, and launching never
 * depends on any of this. Clearing removes history only: launches, choices, favorites and settings stay.
 */
class PlayHistory internal constructor(private val store: DurableStore) {

    /** The recording choice as stored; never chosen means on. */
    suspend fun recording(): PlayRecording = store.assetTransaction { HistoryRows.recording(this) }

    /** Records [on] if the stored choice is still at [expectedRevision]; a newer choice is never overwritten (INV-91). */
    suspend fun record(on: Boolean, expectedRevision: Long): PlayRecordingWrite = store.assetTransaction {
        val current = HistoryRows.recording(this)
        if (current.revision != expectedRevision || current.revision == Long.MAX_VALUE) {
            return@assetTransaction PlayRecordingWrite.Conflict(current)
        }
        usePrepared("INSERT INTO history_meta(id,recording,revision) VALUES (1,?,?) " +
            "ON CONFLICT(id) DO UPDATE SET recording=excluded.recording, revision=excluded.revision") {
            it.bindLong(1, if (on) 1 else 0); it.bindLong(2, current.revision + 1); it.step()
        }
        val written = HistoryRows.recording(this)
        check(written == PlayRecording(on, true, current.revision + 1)) { "Recording choice not written" }
        PlayRecordingWrite.Durable(written)
    }

    /**
     * Opens the session for [start], once. False when recording is off or the session already exists. Any other open
     * session ends here without an observed return: a new game was sent, so its end is not known (INV-34).
     */
    suspend fun start(start: PlayStart): Boolean {
        HistoryRows.validate(start)
        return store.assetTransaction {
            if (!HistoryRows.recording(this).on) return@assetTransaction false
            HistoryRows.closeOpen(this, start.at, except = start.sessionId)
            val sequence = usePrepared("SELECT coalesce(max(sequence),0)+1 FROM history_session") { check(it.step()); it.getLong(0) }
            val at = start.at
            usePrepared("INSERT INTO history_session(sessionId,gameId,platformId,title,emulatorPackage,state,sequence," +
                "startWallMillis,startBoot,startElapsedMillis,startUptimeMillis,startProcess,startInteractive,activeMillis," +
                "marksLost) VALUES (?,?,?,?,?,'open',?,?,?,?,?,?,?,0,0) ON CONFLICT(sessionId) DO NOTHING") {
                it.bindText(1, start.sessionId); it.bindText(2, start.gameId); it.bindText(3, start.platformId)
                it.bindNullableText(4, start.title); it.bindText(5, start.emulatorPackage); it.bindLong(6, sequence)
                it.bindLong(7, at.wallMillis); it.bindNullableLong(8, at.boot); it.bindLong(9, at.elapsedMillis)
                it.bindLong(10, at.uptimeMillis); it.bindText(11, at.process); it.bindLong(12, if (at.interactive) 1 else 0)
                it.step()
            }
            HistoryRows.changedOne(this)
        }
    }

    /**
     * Adds [kind] seen at [at] to every open session, in order; gives how many were marked. A session already holding
     * [MAX_MARKS] marks takes no more and is flagged, so the time after its last mark is never counted. A session
     * flagged for a lost mark takes no more either: a later mark would end the interval holding the loss, and that
     * interval could then count (baseline 525).
     */
    suspend fun mark(kind: PlayMark, at: PlayPoint): Int {
        HistoryRows.validate(at)
        return store.assetTransaction {
            var marked = 0
            for (session in HistoryRows.open(this)) {
                val flagged = usePrepared("SELECT marksLost FROM history_session WHERE sessionId=?") {
                    it.bindText(1, session); check(it.step()); it.getLong(0) == 1L
                }
                if (flagged) continue
                val count = usePrepared("SELECT COUNT(*) FROM history_mark WHERE sessionId=?") {
                    it.bindText(1, session); check(it.step()); it.getLong(0)
                }
                if (count >= MAX_MARKS) {
                    usePrepared("UPDATE history_session SET marksLost=1 WHERE sessionId=? AND state='open'") {
                        it.bindText(1, session); it.step()
                    }
                    continue
                }
                usePrepared("INSERT INTO history_mark(sessionId,ordinal,kind,boot,elapsedMillis,uptimeMillis,wallMillis," +
                    "process,interactive) VALUES (?,?,?,?,?,?,?,?,?)") {
                    it.bindText(1, session); it.bindLong(2, count); it.bindText(3, kind.wire); it.bindNullableLong(4, at.boot)
                    it.bindLong(5, at.elapsedMillis); it.bindLong(6, at.uptimeMillis); it.bindLong(7, at.wallMillis)
                    it.bindText(8, at.process); it.bindLong(9, if (at.interactive) 1 else 0); it.step()
                }
                marked++
            }
            marked
        }
    }

    /**
     * Marks that could not be recorded at all: every open session is flagged and takes no more marks, so nothing after
     * them is counted.
     */
    suspend fun marksLost(): Int = store.assetTransaction {
        usePrepared("UPDATE history_session SET marksLost=1 WHERE state='open' AND marksLost=0") { it.step() }
        usePrepared("SELECT changes()") { check(it.step()); it.getLong(0).toInt() }
    }

    /**
     * Closes [sessionId] at its observed return [at], once, and every other open session without one. True only when
     * exactly that session moved from open to closed.
     */
    suspend fun end(sessionId: String, at: PlayPoint): Boolean {
        HistoryRows.validate(at)
        return store.assetTransaction {
            val closed = HistoryRows.close(this, sessionId, at, PlayEnding.Returned)
            HistoryRows.closeOpen(this, at, except = null)
            closed
        }
    }

    /** Closes every open session without an observed return: the launcher is back and there is nothing to return to. */
    suspend fun settle(at: PlayPoint): Int {
        HistoryRows.validate(at)
        return store.assetTransaction { HistoryRows.closeOpen(this, at, except = null) }
    }

    /** The session [sessionId] as stored, or null. */
    suspend fun session(sessionId: String): PlaySession? = store.assetTransaction { HistoryRows.read(this, sessionId) }

    /** My most played in [window], at most [limit] games. */
    /**
     * The games played most recently, newest first, one row each with its last known title and system (IMP-26.07's
     * Continue playing). Only closed sessions count; [limit] is at most [MAX_RANKED].
     */
    suspend fun recentlyPlayed(limit: Int = 10): List<RecentGame> {
        require(limit in 1..MAX_RANKED)
        return store.assetTransaction {
            usePrepared("SELECT s.gameId, max(s.startWallMillis) AS last, " +
                "(SELECT t.title FROM history_session t WHERE t.gameId=s.gameId AND t.title IS NOT NULL " +
                "ORDER BY t.sequence DESC LIMIT 1), " +
                "(SELECT p.platformId FROM history_session p WHERE p.gameId=s.gameId ORDER BY p.sequence DESC LIMIT 1) " +
                "FROM history_session s WHERE s.state='closed' GROUP BY s.gameId ORDER BY last DESC, s.gameId ASC LIMIT ?") {
                it.bindLong(1, limit.toLong())
                buildList {
                    while (it.step()) add(RecentGame(it.getText(0), if (it.isNull(3)) null else it.getText(3),
                        if (it.isNull(2)) null else it.getText(2), it.getLong(1)))
                }
            }
        }
    }

    suspend fun mostPlayed(window: PlayWindow, limit: Int = 20): MostPlayed {
        require(limit in 1..MAX_RANKED)
        val from = window.fromWallMillis ?: Long.MIN_VALUE
        val until = window.untilWallMillis ?: Long.MAX_VALUE
        return store.assetTransaction {
            val games = usePrepared("SELECT s.gameId, sum(s.activeMillis) AS active, count(*), " +
                "sum(CASE WHEN s.quality='incomplete' THEN 1 ELSE 0 END), " +
                "(SELECT t.title FROM history_session t WHERE t.gameId=s.gameId AND t.title IS NOT NULL " +
                "ORDER BY t.sequence DESC LIMIT 1), " +
                "(SELECT p.platformId FROM history_session p WHERE p.gameId=s.gameId ORDER BY p.sequence DESC LIMIT 1) " +
                "FROM history_session s WHERE s.state='closed' AND s.startWallMillis>=? AND s.startWallMillis<? " +
                "GROUP BY s.gameId HAVING active>0 ORDER BY active DESC, s.gameId ASC LIMIT ?") {
                it.bindLong(1, from); it.bindLong(2, until); it.bindLong(3, limit.toLong())
                buildList {
                    while (it.step()) add(PlayedGame(it.getText(0), it.getText(5), if (it.isNull(4)) null else it.getText(4),
                        it.getLong(1), it.getLong(2).toInt(), it.getLong(3).toInt()))
                }
            }
            usePrepared("SELECT count(*), coalesce(sum(CASE WHEN quality='incomplete' THEN 1 ELSE 0 END),0), " +
                "coalesce(sum(activeMillis),0) FROM history_session WHERE state='closed' AND startWallMillis>=? " +
                "AND startWallMillis<?") {
                it.bindLong(1, from); it.bindLong(2, until); check(it.step())
                MostPlayed(games, it.getLong(0).toInt(), it.getLong(1).toInt(), it.getLong(2))
            }
        }
    }

    /** Removes [gameId]'s sessions and their marks only; gives how many sessions went. */
    suspend fun clear(gameId: String): Int {
        HistoryRows.requireUuid(gameId)
        return store.assetTransaction {
            usePrepared("DELETE FROM history_mark WHERE sessionId IN (SELECT sessionId FROM history_session WHERE gameId=?)") {
                it.bindText(1, gameId); it.step()
            }
            usePrepared("DELETE FROM history_session WHERE gameId=?") { it.bindText(1, gameId); it.step() }
            usePrepared("SELECT changes()") { check(it.step()); it.getLong(0).toInt() }
        }
    }

    /** Removes every session and mark; the recording choice and everything outside history stay. */
    suspend fun clearAll(): Int = store.assetTransaction {
        usePrepared("DELETE FROM history_mark") { it.step() }
        usePrepared("DELETE FROM history_session") { it.step() }
        usePrepared("SELECT changes()") { check(it.step()); it.getLong(0).toInt() }
    }

    companion object {
        /** Screen marks one session keeps; beyond it the session is flagged and its later time is not counted. */
        const val MAX_MARKS = 512L
        /** Most games one My most played answer ranks. */
        const val MAX_RANKED = 100
        /** Open sessions one operation closes or marks; there is normally one. */
        internal const val MAX_OPEN = 64L
    }
}

/** History's row reads and moves, each run inside one store transaction by its caller. */
private object HistoryRows {
    suspend fun recording(db: PooledConnection): PlayRecording =
        db.usePrepared("SELECT recording, revision FROM history_meta WHERE id=1") {
            if (!it.step()) PlayRecording(on = true, chosen = false, revision = 0)
            else PlayRecording(it.getLong(0) == 1L, true, it.getLong(1).also { revision -> check(revision > 0) })
        }

    /** Open session IDs, oldest first, bounded. */
    suspend fun open(db: PooledConnection): List<String> =
        db.usePrepared("SELECT sessionId FROM history_session WHERE state='open' ORDER BY sequence LIMIT ?") {
            it.bindLong(1, PlayHistory.MAX_OPEN); buildList { while (it.step()) add(it.getText(0)) }
        }

    /** Closes every open session except [except] without an observed return at [at]; gives how many closed. */
    suspend fun closeOpen(db: PooledConnection, at: PlayPoint, except: String?): Int =
        open(db).filter { it != except }.count { close(db, it, at, PlayEnding.Unobserved) }

    /** Open → closed for [sessionId] at [at], credited once by [PlayAccounting]; true only when that one row changed. */
    suspend fun close(db: PooledConnection, sessionId: String, at: PlayPoint, ending: PlayEnding): Boolean {
        val row = db.usePrepared("SELECT startBoot,startElapsedMillis,startUptimeMillis,startWallMillis,startProcess," +
            "startInteractive,marksLost FROM history_session WHERE sessionId=? AND state='open'") {
            it.bindText(1, sessionId)
            if (!it.step()) null
            else PlayPoint(it.nullableLong(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getText(4),
                it.getLong(5) == 1L) to (it.getLong(6) == 1L)
        } ?: return false
        val marks = db.usePrepared("SELECT kind,boot,elapsedMillis,uptimeMillis,wallMillis,process,interactive " +
            "FROM history_mark WHERE sessionId=? ORDER BY ordinal") {
            it.bindText(1, sessionId)
            buildList {
                while (it.step()) add(PlayMark.of(it.getText(0)) to PlayPoint(it.nullableLong(1), it.getLong(2),
                    it.getLong(3), it.getLong(4), it.getText(5), it.getLong(6) == 1L))
            }
        }
        val credit = PlayAccounting.credit(row.first, marks, at, ending, row.second)
        db.usePrepared("UPDATE history_session SET state='closed', endWallMillis=?, endBoot=?, endElapsedMillis=?, " +
            "endUptimeMillis=?, endProcess=?, endInteractive=?, ending=?, quality=?, activeMillis=?, uncertainMillis=? " +
            "WHERE sessionId=? AND state='open'") {
            it.bindLong(1, at.wallMillis); it.bindNullableLong(2, at.boot); it.bindLong(3, at.elapsedMillis)
            it.bindLong(4, at.uptimeMillis); it.bindText(5, at.process); it.bindLong(6, if (at.interactive) 1 else 0)
            it.bindText(7, ending.wire); it.bindText(8, credit.quality.wire); it.bindLong(9, credit.activeMillis)
            it.bindNullableLong(10, credit.uncertainMillis); it.bindText(11, sessionId); it.step()
        }
        return changedOne(db)
    }

    suspend fun read(db: PooledConnection, sessionId: String): PlaySession? {
        val marks = db.usePrepared("SELECT COUNT(*) FROM history_mark WHERE sessionId=?") {
            it.bindText(1, sessionId); check(it.step()); it.getLong(0).toInt()
        }
        return db.usePrepared("SELECT sessionId,gameId,platformId,title,startWallMillis,endWallMillis,ending,quality," +
            "activeMillis,uncertainMillis,marksLost,state FROM history_session WHERE sessionId=?") {
            it.bindText(1, sessionId)
            if (!it.step()) null else {
                val closed = it.getText(11) == "closed"
                PlaySession(it.getText(0), it.getText(1), it.getText(2), if (it.isNull(3)) null else it.getText(3),
                    it.getLong(4), it.nullableLong(5), if (closed) PlayEnding.of(it.getText(6)) else null,
                    if (closed) PlayCredit(it.getLong(8), it.nullableLong(9), PlayQuality.of(it.getText(7))) else null,
                    marks, it.getLong(10) == 1L)
            }
        }
    }

    /** Whether the statement just run changed exactly one row: its acknowledgement, never assumed. */
    suspend fun changedOne(db: PooledConnection): Boolean =
        db.usePrepared("SELECT changes()") { it.step() && it.getLong(0) == 1L }

    fun requireUuid(value: String) {
        require(try { UUID.fromString(value).toString() == value } catch (_: IllegalArgumentException) { false })
    }

    fun validate(at: PlayPoint) {
        require(at.process.length in 1..64 && at.elapsedMillis >= 0 && at.uptimeMillis >= 0 && (at.boot ?: 0) >= 0)
    }

    fun validate(start: PlayStart) {
        requireUuid(start.sessionId); requireUuid(start.gameId); validate(start.at)
        require(start.platformId.length in 1..64 && start.emulatorPackage.length in 1..255 &&
            (start.title?.length ?: 1) in 1..512)
    }
}

private fun SQLiteStatement.bindNullableText(index: Int, value: String?) =
    if (value == null) bindNull(index) else bindText(index, value)

private fun SQLiteStatement.bindNullableLong(index: Int, value: Long?) =
    if (value == null) bindNull(index) else bindLong(index, value)

private fun SQLiteStatement.nullableLong(index: Int): Long? = if (isNull(index)) null else getLong(index)

/** One recently played game: its id, last known system and title, and when its last session started (wall clock). */
data class RecentGame(val gameId: String, val platformId: String?, val title: String?, val lastStartWallMillis: Long)
