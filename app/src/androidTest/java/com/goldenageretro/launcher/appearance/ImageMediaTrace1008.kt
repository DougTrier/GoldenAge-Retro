/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import java.io.IOException

/** Observe and rethrow the real provider's verification failure; never changes its result or writes extra data. */
internal class ImageMediaTrace1008(private val delegate: ImagePublicStore1008) : ImagePublicStore1008 by delegate {
    val events = mutableListOf<String>()
    override fun verified(uri: String, artifact: ImageJournalArtifact1007): Boolean {
        events += "verify " + uri
        return try {
            delegate.verified(uri, artifact).also { events += "verified=" + it }
        } catch (error: IOException) {
            events += error.javaClass.name + ": " + error.message
            throw error
        }
    }
}
