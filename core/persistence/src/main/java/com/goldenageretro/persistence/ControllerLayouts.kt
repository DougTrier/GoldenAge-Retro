/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import java.security.MessageDigest

/**
 * Which key a controller sends for the button marked Y, learned by asking once (Doug, 2026-09-27: "Ask once"). The Odin's
 * controller sends Android's X for its Y button and Y for its X button; other handhelds differ, so nothing is assumed from
 * the model. [controllerDigest] is a digest of Android's stable device descriptor, never the descriptor itself.
 */
@Entity(tableName = "controller_layout")
internal data class ControllerLayoutRow(@PrimaryKey val controllerDigest: String, val yKeyCode: Int, val revision: Long)

internal object SchemaFiftyThreeToFiftyFour : Migration(53, 54) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(ControllerLayouts.CREATE)
    }
}

/** The durable controller layouts (INV-179): read once when the app starts, written when the user answers. */
class ControllerLayouts internal constructor(private val store: DurableStore) {
    /** Every learned controller: digest to the key it sends for Y. */
    suspend fun all(): Map<String, Int> = store.assetTransaction {
        usePrepared("SELECT controllerDigest, yKeyCode FROM controller_layout") { buildMap { while (it.step()) put(it.getText(0), it.getLong(1).toInt()) } }
    }

    /** Records that the controller [digest] sends [yKeyCode] for its Y button, replacing an earlier answer. */
    suspend fun learn(digest: String, yKeyCode: Int) {
        require(digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' })
        require(yKeyCode > 0)
        store.assetTransaction {
            usePrepared("INSERT INTO controller_layout(controllerDigest,yKeyCode,revision) VALUES (?,?,1) " +
                "ON CONFLICT(controllerDigest) DO UPDATE SET yKeyCode=excluded.yKeyCode, revision=revision+1") {
                it.bindText(1, digest); it.bindLong(2, yKeyCode.toLong()); it.step()
            }
        }
    }

    /** Forgets every learned controller, so each is asked again (Settings: learn the buttons again). */
    suspend fun forgetAll() = store.assetTransaction { usePrepared("DELETE FROM controller_layout") { it.step() } }

    companion object {
        internal const val CREATE = "CREATE TABLE controller_layout (controllerDigest TEXT NOT NULL, yKeyCode INTEGER NOT NULL, " +
            "revision INTEGER NOT NULL, PRIMARY KEY(controllerDigest))"
        private const val STORE_NAME = "goldenage-retro.db"

        fun open(context: Context): ControllerLayouts = ControllerLayouts(DurableStore.open(context.applicationContext, STORE_NAME))
        internal fun forTesting(store: DurableStore): ControllerLayouts = ControllerLayouts(store)

        /** The stored key for a controller: a digest of its Android device descriptor. */
        fun digest(descriptor: String): String = MessageDigest.getInstance("SHA-256").digest(descriptor.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
