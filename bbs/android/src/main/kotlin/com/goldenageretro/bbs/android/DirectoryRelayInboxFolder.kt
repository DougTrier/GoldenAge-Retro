/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import com.goldenageretro.bbs.DirectoryFolder
import com.goldenageretro.bbs.InboxFolder
import com.goldenageretro.bbs.Received
import com.goldenageretro.bbs.RelayPublicationFolder
import com.goldenageretro.bbs.RelayResumeFolder
import java.io.IOException

/** Selected-only fixed Directory target. Only its existing receiving worker may call storage methods. */
internal class DirectoryRelayInboxFolder(
    private val resolve: () -> DirectoryFolder?,
    private val authorized: () -> Boolean,
) : InboxFolder, RelayPublicationFolder, RelayResumeFolder {
    private var revoked = false
    private var attempted = false
    private var fixed: DirectoryFolder? = null
    private var unavailable: IOException? = null

    private fun permitted(): Boolean {
        if (!revoked && !authorized()) revoked = true
        return !revoked
    }

    private fun current() {
        if (!permitted()) throw IOException("Selected Directory target was revoked")
    }

    private fun backend(): DirectoryFolder {
        current()
        if (!attempted) {
            attempted = true
            try {
                fixed = resolve()
                if (fixed == null) unavailable = IOException("Selected Directory target is unavailable")
            } catch (failure: Exception) {
                unavailable = IOException("Selected Directory resolution failed", failure)
            }
        }
        // Retain the exact backend even if authority ended while resolution was held: cleanup must never retarget.
        current()
        return fixed ?: throw checkNotNull(unavailable)
    }

    override fun relayResumeDirectory(): DirectoryFolder = backend()

    override fun names(): Set<String> = backend().names()
    override fun partials(): List<InboxFolder.Partial> = backend().partials()
    override fun freeBytes(): Long = backend().freeBytes()
    override fun createPartial(name: String): InboxFolder.Partial? {
        val folder = backend()
        current()
        return folder.createPartial(name)
    }
    override fun publish(partial: InboxFolder.Partial, name: String): Received? {
        val folder = fixed ?: throw IOException("Selected Directory backend has not resolved")
        current()
        return folder.publish(partial, name)
    }
    override fun relayNames(): Set<String>? = backend().relayNames()
    override fun publishRelay(partial: InboxFolder.Partial, name: String): RelayPublicationFolder.Result {
        // Publication never resolves a new backend or gains authority from an unknown partial.
        val folder = fixed ?: return RelayPublicationFolder.Result.Refused
        if (!permitted()) return RelayPublicationFolder.Result.Refused
        return folder.publishRelay(partial, name)
    }
    override fun relayPartialPresence(partial: InboxFolder.Partial): RelayPublicationFolder.PartialPresence =
        fixed?.relayPartialPresence(partial) ?: RelayPublicationFolder.PartialPresence.UNKNOWN
}