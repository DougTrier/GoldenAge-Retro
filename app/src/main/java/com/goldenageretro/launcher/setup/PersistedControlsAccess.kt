/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.content.Context
import android.content.UriPermission
import android.net.Uri
import kotlin.coroutines.cancellation.CancellationException

/** A revoked grant or an unavailable Android permissions service cannot authorize a saved control profile. */
internal fun Context.hasPersistedControlsAccess(uri: Uri): Boolean = uri in persistedControlsTrees()

internal fun Context.persistedControlsTrees(): Set<Uri> =
    readControlsGrants { contentResolver.persistedUriPermissions }

internal fun readControlsGrants(read: () -> List<UriPermission>): Set<Uri> = try {
    read().filter { it.isReadPermission && it.isWritePermission }.mapTo(mutableSetOf()) { it.uri }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: RuntimeException) {
    emptySet()
}
