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
import androidx.room.PooledConnection
import androidx.room.PrimaryKey
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import java.util.UUID

/** The guarded membership clock's one row (baseline 193). */
@Entity(tableName="library_membership_epoch")
internal data class LibraryMembershipEpochRow(@PrimaryKey val id: Int, val revision: Long)

/** What the membership clock reads as now (baseline 193). */
internal sealed interface MembershipClock {
    /** A trusted revision that can still advance. */
    data class Valid(val revision: Long) : MembershipClock
    /** Trusted but at its last value: membership can no longer change, and no authority is issued. */
    data object Exhausted : MembershipClock
    /** Missing, altered, extra or malformed: never trusted, never repaired here. */
    data object Unavailable : MembershipClock
}

/**
 * Guarded clock of the Library's shown-list membership (baseline 193; Doug, 2026-09-27/28, INV-181/267): every insert,
 * update or delete of a folder, a folder tick, a scan generation or a walk record advances it, whoever writes (folder
 * selection, scans, retention, restore or direct SQL). Browse rows have their own clock ([LibraryBrowseEpoch]); game
 * choices never touch either, so a plan's own hides keep it. The bump is refused below the last value, so a successful
 * change can never leave an unreadable clock. Installed only on create or by its staged migration; never repaired.
 */
internal object LibraryMembershipEpoch : RoomDatabase.Callback() {
    private const val TABLE="library_membership_epoch"
    /** The last schema without the membership clock. */
    internal const val FROM=55
    /** The first schema with it. */
    internal const val TO=56
    /** The last value: readable, never passed; one below it is the last that may advance. */
    internal const val LAST=9223372036854775806L
    private val tables=listOf("library_root","library_root_include","scan_generation","scan_observation")
    private val events=listOf("insert","update","delete")
    /** The exact trigger definitions; tests restore a guard from these, never a hand copy. */
    internal val definitions=buildSet {
        for(table in tables) for(event in listOf("INSERT","UPDATE","DELETE")) {
            add("CREATE TRIGGER library_membership_clock_${table}_${event.lowercase()} AFTER $event ON $table BEGIN " +
                "SELECT CASE WHEN (SELECT COUNT(*) FROM (SELECT id FROM $TABLE LIMIT 2))!=1 OR NOT EXISTS " +
                "(SELECT 1 FROM $TABLE WHERE typeof(id)='integer' AND id=1 AND typeof(revision)='integer' " +
                "AND revision>=0 AND revision<$LAST) THEN RAISE(ABORT,'membership clock unavailable') END; " +
                "UPDATE $TABLE SET revision=revision+1 WHERE id=1; END")
        }
        add("CREATE TRIGGER library_membership_clock_guard_insert BEFORE INSERT ON $TABLE " +
            "WHEN typeof(NEW.id)!='integer' OR NEW.id!=1 OR typeof(NEW.revision)!='integer' OR NEW.revision!=0 " +
            "OR EXISTS (SELECT 1 FROM $TABLE LIMIT 1) " +
            "BEGIN SELECT RAISE(ABORT,'membership clock cannot be replaced'); END")
        add("CREATE TRIGGER library_membership_clock_guard_update BEFORE UPDATE ON $TABLE WHEN NOT " +
            "(typeof(OLD.id)='integer' AND OLD.id=1 AND NEW.id=OLD.id AND typeof(NEW.id)='integer' " +
            "AND typeof(OLD.revision)='integer' AND OLD.revision>=0 AND OLD.revision<$LAST " +
            "AND typeof(NEW.revision)='integer' AND NEW.revision=OLD.revision+1) " +
            "BEGIN SELECT RAISE(ABORT,'membership clock requires exact successor'); END")
        add("CREATE TRIGGER library_membership_clock_guard_delete BEFORE DELETE ON $TABLE " +
            "BEGIN SELECT RAISE(ABORT,'membership clock cannot be deleted'); END")
    }
    /**
     * The schema 56 fingerprint's trigger selection (193 C1): exactly the clock's own trigger names, so a fingerprint
     * reads at most that many bounded rows; an extra or altered trigger is refused by [current], not hashed here.
     */
    internal val VERSION_56_TRIGGER_TABLE="sqlite_master WHERE type='trigger' AND name IN (" +
        (tables.flatMap { table -> events.map { "library_membership_clock_${table}_$it" } } +
            events.map { "library_membership_clock_guard_$it" })
            .joinToString(",") { "'$it'" } + ")"
    internal const val TRIGGER_TABLE="sqlite_master WHERE type='trigger' AND " +
        "(name GLOB 'library_membership_clock_*' OR tbl_name='library_membership_epoch')"
    private val boundedDefinitions="SELECT 'main' AS origin,CASE WHEN length(CAST(sql AS BLOB))<=4096 " +
        "THEN sql ELSE NULL END AS definition " +
        "FROM $TRIGGER_TABLE UNION ALL SELECT 'temp',NULL FROM sqlite_temp_master WHERE type='trigger' AND " +
        "(name GLOB 'library_membership_clock_*' OR tbl_name='$TABLE') LIMIT ${definitions.size+1}"
    // Exact complete set on every read; NULL/temp/extra rows cannot disappear through an aggregate or filter.
    // Bind immutable code definitions, never expectations read from the database being validated.
    private val definitionQuery="SELECT CASE WHEN COUNT(*)=${definitions.size} AND " +
        "COUNT(DISTINCT CAST(definition AS TEXT) COLLATE BINARY)=${definitions.size} AND " +
        "MIN(CASE WHEN origin='main' AND CAST(definition AS TEXT) COLLATE BINARY IN (" +
        definitions.joinToString(",") { "?" } + ") THEN 1 ELSE 0 END)=1 THEN 1 ELSE 0 END " +
        "FROM ($boundedDefinitions)"
    private const val COUNTER_QUERY=
        "SELECT id,revision,typeof(id),typeof(revision) FROM library_membership_epoch ORDER BY id LIMIT 2"

    /** The table, exactly as Room creates it from [LibraryMembershipEpochRow]. */
    internal const val CREATE="CREATE TABLE library_membership_epoch " +
        "(id INTEGER NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(id))"

    override fun onCreate(connection: SQLiteConnection) { install(connection) }

    /** Fresh database or the staged 55→56 migration only; normal open never repairs membership authority. */
    fun install(connection: SQLiteConnection) {
        connection.execSQL("INSERT INTO $TABLE(id,revision) VALUES (1,0)")
        definitions.forEach(connection::execSQL)
    }

    suspend fun current(db: PooledConnection): MembershipClock {
        val trusted=db.usePrepared(definitionQuery) { validDefinitions(it) }
        val revision=if(trusted) db.usePrepared(COUNTER_QUERY,::counter) else null
        return when(revision) {
            null -> MembershipClock.Unavailable
            LAST -> MembershipClock.Exhausted
            else -> MembershipClock.Valid(revision)
        }
    }

    private fun validDefinitions(statement: SQLiteStatement): Boolean {
        definitions.forEachIndexed { index, definition -> statement.bindText(index + 1, definition) }
        return statement.step() && statement.getLong(0) == 1L && !statement.step()
    }

    private fun counter(statement: SQLiteStatement): Long? {
        val present=statement.step() && statement.getLong(0)==1L
        val typed=present && statement.getText(2)=="integer" && statement.getText(3)=="integer"
        val revision=if(typed) statement.getLong(1) else -1L
        return revision.takeIf { typed && it in 0..LAST && !statement.step() }
    }
}

/** Adds the membership clock (baseline 193). Additive only; runs only in a staged generation, never in place. */
internal object SchemaFiftyFiveToFiftySix : Migration(LibraryMembershipEpoch.FROM,LibraryMembershipEpoch.TO) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(LibraryMembershipEpoch.CREATE)
        LibraryMembershipEpoch.install(connection)
    }
}

/**
 * The authority a bounded selection was read under (baseline 193), distinct from [LibraryReadStamp]: the store
 * generation, the browse head and its guarded clock, and the membership clock. A checked hide is admitted only while
 * every part is unchanged, checked inside its own write transaction.
 */
data class LibraryScopeAuthority(val generation: UUID, val browseId: UUID, val browseHeadRevision: Long,
    val browseClock: Long, val membershipRevision: Long, val aliasClock: Long? = null)

/** Reads and checks [LibraryScopeAuthority] inside the caller's transaction (baseline 193). */
internal object LibraryScopeAuthorities {
    /** What can be said about the current authority. */
    sealed interface Read {
        /** The current authority. */
        data class Current(val authority: LibraryScopeAuthority) : Read
        /** The membership clock is at its last value. */
        data object Exhausted : Read
        /** A part is missing, malformed or untrusted. */
        data object Unavailable : Read
    }

    private const val HEAD_QUERY="SELECT browseId,revision,typeof(browseId),typeof(revision)," +
        "length(CAST(browseId AS BLOB)) FROM library_browse_head WHERE scopeKind='local_library' LIMIT 2"

    /** The authority now, for the store [generation]. */
    suspend fun read(db: PooledConnection, generation: UUID): Read {
        val head=db.usePrepared(HEAD_QUERY,::head)
        val browse=LibraryBrowseEpoch.current(db)
        val membership=LibraryMembershipEpoch.current(db)
        val aliases=LibraryAliasEpoch.current(db)
        return when {
            membership==MembershipClock.Exhausted -> Read.Exhausted
            head==null || browse==null || aliases==null || membership !is MembershipClock.Valid -> Read.Unavailable
            else -> Read.Current(LibraryScopeAuthority(generation,head.first,head.second,browse,membership.revision,aliases))
        }
    }

    /** Null when [expected] is still the authority of the store [generation]; otherwise its refusal. */
    suspend fun check(db: PooledConnection, generation: UUID, expected: LibraryScopeAuthority): GameStateWrite? =
        when(val now=read(db,generation)) {
            is Read.Current -> if(now.authority==expected) null else GameStateWrite.ScopeChanged
            else -> GameStateWrite.ScopeUnavailable
        }

    private fun head(row: SQLiteStatement): Pair<UUID,Long>? {
        val present=row.step() && row.getText(2)=="text"
        val typed=present && row.getText(3)=="integer" && row.getLong(4)==UUID_BYTES
        val id=if(typed) canonical(row.getText(0)) else null
        val revision=if(id!=null) row.getLong(1) else 0L
        return if(id!=null && revision>0 && !row.step()) id to revision else null
    }

    private fun canonical(text: String): UUID? =
        runCatching { UUID.fromString(text) }.getOrNull()?.takeIf { it.toString()==text }

    private const val UUID_BYTES=36L
}
