/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context

internal data object ImageRetired1009 : ImagePublication1008
internal data object ImageRecoveryPreserved1009 : ImagePublication1008
internal data class ImageRecovered1009(val observed: ImageJournalRead1007) : ImagePublication1008

/** No shared-storage deletion. Each mutation requires a separate explicit caller action. */
internal class ImageMaintenance1009(context: Context) {
    private val journal = ImageJournal1007(context)
    fun inspect(): ImageRecoveryView1009? = journal.recoveryView1009()
    fun archives(): ImageRecoveryArchives1009? = journal.archives1009()
    fun recover(expectedToken: String): ImagePublication1008 = ImagePublicationLane1008.run(journal) {
        if (journal.recover1009(expectedToken)) ImageRecovered1009(journal.read()) else ImagePending1008(journal.read())
    }
    fun resume(): ImagePublication1008 = ImagePublicationLane1008.run(journal) {
        if (journal.resumeRecovery1009()) ImageRecovered1009(journal.read()) else ImagePending1008(journal.read())
    }
    fun preserveUnready(expectedToken: String): ImagePublication1008 = ImagePublicationLane1008.run(journal) {
        if (journal.preserveUnready1009(expectedToken)) ImageRecoveryPreserved1009 else ImagePending1008(journal.read())
    }
    fun retire(expected: ImageJournalRecord1007): ImagePublication1008 = ImagePublicationLane1008.run(journal) {
        if (journal.retire1009(expected)) ImageRetired1009 else ImagePending1008(journal.read())
    }
    fun preserveUnresolved(expectedToken: String): ImagePublication1008 = ImagePublicationLane1008.run(journal) {
        if (journal.preserveUnresolved1009(expectedToken)) ImageRecoveryPreserved1009
        else ImagePending1008(journal.read())
    }
}
