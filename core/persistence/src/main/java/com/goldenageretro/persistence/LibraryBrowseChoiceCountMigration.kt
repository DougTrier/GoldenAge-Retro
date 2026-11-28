/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/** Empty derived counts: existing source, browse head and user choices remain authoritative. */
internal object SchemaFortyTwoToFortyThree : Migration(42, 43) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE library_browse_choice_count (browseId TEXT NOT NULL, scopeKind TEXT NOT NULL, scopeId TEXT NOT NULL, choiceEpoch INTEGER NOT NULL, sourceCount INTEGER NOT NULL, sourceUnavailable INTEGER NOT NULL, sourceUnclassified INTEGER NOT NULL, favoriteCount INTEGER NOT NULL, favoriteUnavailable INTEGER NOT NULL, favoriteUnclassified INTEGER NOT NULL, hiddenCount INTEGER NOT NULL, hiddenUnavailable INTEGER NOT NULL, hiddenUnclassified INTEGER NOT NULL, favoriteHiddenCount INTEGER NOT NULL, favoriteHiddenUnavailable INTEGER NOT NULL, favoriteHiddenUnclassified INTEGER NOT NULL, PRIMARY KEY(browseId,scopeKind,scopeId), FOREIGN KEY(browseId) REFERENCES library_browse_build(browseId) ON UPDATE NO ACTION ON DELETE RESTRICT)")
    }
}
