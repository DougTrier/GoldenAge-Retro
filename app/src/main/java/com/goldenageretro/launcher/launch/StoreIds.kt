/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException

/**
 * A store game's ID file (baseline 1082): the small text file GameNative exports for a Steam, Epic, GOG or Amazon game,
 * as ES-DE's Android systems read it. Read whole within [MAX_BYTES]; only a positive whole number that fits an Int, with
 * at most a line ending after it, is an ID. Nothing in the file is ever run, opened or passed on but those digits.
 */
internal object StoreIds {
    private const val MAX_BYTES = 16
    private val ID = Regex("[1-9][0-9]{0,9}")

    fun valid(id: String): Boolean = ID.matches(id) && id.toLongOrNull()?.let { it <= Int.MAX_VALUE } == true

    /** The ID in [bytes], or null when they are not one. */
    fun parse(bytes: ByteArray): String? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        val text = bytes.toString(Charsets.US_ASCII).removeSuffix("\n").removeSuffix("\r")
        return text.takeIf(::valid)
    }

    /** The ID in the file at [uri], or null when it cannot be read whole or is not one. */
    fun read(resolver: ContentResolver, uri: Uri): String? = try {
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(MAX_BYTES + 1)
            var total = 0
            while (total < buffer.size) {
                val n = input.read(buffer, total, buffer.size - total)
                if (n < 0) break
                total += n
            }
            parse(buffer.copyOf(total))
        }
    } catch (_: IOException) { null } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
}
