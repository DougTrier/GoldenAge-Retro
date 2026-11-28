/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection

/** The shipped platform IDs, for callers outside this module that name platforms (a look's per-platform views, IMP-32.05). */
object RegisteredPlatforms {
    val ids: List<String> get() = PlatformRegistry.PLATFORM_IDS
}

internal sealed interface PlatformRegistryInstallResult {
    /** Every registered ID is present; [inserted] were added now and [preserved] already existed with another version. */
    data class Installed(val inserted: List<String>, val preserved: List<String>) : PlatformRegistryInstallResult
    data object ConstraintRefused : PlatformRegistryInstallResult
}

/**
 * Shipped platform registry, version 3. Stable IDs only; labels are presentation and never identity.
 *
 * Installed as an ordinary insert-if-absent store write rather than in a migration, because each
 * migration is proven by fingerprinting every existing table, `platform` included, before and after.
 * See docs/critical/PLATFORM-EVIDENCE.md Parts A and E.
 */
internal object PlatformRegistry {
    const val REGISTRY_VERSION: Int = 4

    private val EARLIER: Map<String, Int> = linkedMapOf(
        "gameboy" to 1, "gameboy-advance" to 1, "gameboy-color" to 1, "nes" to 1, "nintendo-64" to 1,
        "super-nintendo" to 1, "mega-drive" to 2,
    ).apply {
        // Version 3: the 37 systems of platform table revisions 1 and 2 (IMPLEMENTATION-BASELINE-17).
        for (id in listOf(
            "famicom-disk", "gamecube", "wii", "nintendo-ds", "nintendo-3ds", "virtual-boy", "master-system",
            "game-gear", "sg-1000", "sega-cd", "sega-32x", "saturn", "dreamcast", "playstation", "playstation-2", "psp",
            "ps-vita", "pc-engine", "pc-engine-cd", "neo-geo-pocket", "neo-geo-pocket-color", "wonderswan",
            "wonderswan-color", "atari-2600", "atari-7800", "atari-lynx", "atari-jaguar", "arcade", "dos", "switch",
        )) put(id, 3)
    }

    /**
     * Each ID with the registry version that introduced it. A row keeps the version it was installed with; a later
     * registry adds rows and never rewrites earlier ones. Version 4 registers every system in platform table
     * revision 3 (docs/critical/PLATFORM-TABLE.md).
     */
    val INTRODUCED: Map<String, Int> = LinkedHashMap(EARLIER).apply {
        for (entry in PlatformTable.ENTRIES) putIfAbsent(entry.platformId, REGISTRY_VERSION)
    }

    val PLATFORM_IDS: List<String> = INTRODUCED.keys.toList()

    /**
     * Other names for a registered platform, never registered themselves. Rule set 1 is frozen and
     * still lists `genesis` beside `mega-drive` for `.md`/`.gen`; they are the regional names of one
     * console, and the owner chose one platform with both names (PLATFORM-EVIDENCE Part E).
     */
    val ALIASES: Map<String, String> = mapOf("genesis" to "mega-drive")

    /** The registered ID a name stands for; an unknown ID is returned unchanged, never guessed. */
    fun canonical(platformId: String): String = ALIASES[platformId] ?: platformId

    private val ID_SHAPE = Regex("[a-z0-9][a-z0-9-]{0,63}")

    fun wellFormed(platformId: String): Boolean = ID_SHAPE.matches(platformId)

    suspend fun install(store: DurableStore): PlatformRegistryInstallResult = try {
        store.assetTransaction { install(this) }
    } catch (_: android.database.SQLException) { PlatformRegistryInstallResult.ConstraintRefused }

    /** Same-writer install; each insert is acknowledged and every ID is read back before returning. */
    internal suspend fun install(db: PooledConnection): PlatformRegistryInstallResult {
        val inserted = ArrayList<String>()
        val preserved = ArrayList<String>()
        for (platformId in PLATFORM_IDS) {
            val existing = db.usePrepared("SELECT registryVersion, typeof(registryVersion) FROM platform WHERE platformId=?") {
                it.bindText(1, platformId); if (it.step()) it.getLong(0) to it.getText(1) else null
            }
            if (existing != null) {
                if (existing.second != "integer") return PlatformRegistryInstallResult.ConstraintRefused
                if (existing.first != INTRODUCED.getValue(platformId).toLong()) preserved += platformId
                continue
            }
            db.usePrepared("INSERT INTO platform(platformId, registryVersion) VALUES (?, ?)") {
                it.bindText(1, platformId); it.bindLong(2, INTRODUCED.getValue(platformId).toLong()); it.step()
            }
            if (db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) } != 1L)
                throw android.database.sqlite.SQLiteConstraintException("Platform registry insert not acknowledged")
            inserted += platformId
        }
        val present = db.usePrepared("SELECT COUNT(*) FROM platform WHERE platformId IN (${PLATFORM_IDS.joinToString(",") { "?" }})") {
            PLATFORM_IDS.forEachIndexed { index, id -> it.bindText(index + 1, id) }; check(it.step()); it.getLong(0)
        }
        if (present != PLATFORM_IDS.size.toLong())
            throw android.database.sqlite.SQLiteConstraintException("Platform registry readback mismatch")
        return PlatformRegistryInstallResult.Installed(inserted, preserved)
    }

    /** Registered for projection purposes: present in the store with an integer version of at least 1. */
    internal suspend fun registered(db: PooledConnection, platformId: String): Boolean =
        wellFormed(platformId) && db.usePrepared(
            "SELECT COUNT(*) FROM platform WHERE platformId=? AND typeof(registryVersion)='integer' AND registryVersion>=1",
        ) { it.bindText(1, platformId); check(it.step()); it.getLong(0) == 1L }
}
