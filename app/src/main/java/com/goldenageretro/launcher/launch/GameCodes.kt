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
import com.goldenageretro.persistence.DiscGameCodes
import java.io.IOException

/**
 * Reads a disc game's product number at launch (INV-800): at most [DiscGameCodes.PREFIX_BYTES] from the start of its
 * file, through the same read grant the launch uses. Null when it cannot be read or the disc has none; the game is then
 * sent without one, and the emulator says what it says.
 */
internal object GameCodes {
    fun read(resolver: ContentResolver, uri: Uri): String? = try {
        val size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(DiscGameCodes.PREFIX_BYTES)
            var total = 0
            while (total < buffer.size) {
                val n = input.read(buffer, total, buffer.size - total)
                if (n < 0) break
                total += n
            }
            DiscGameCodes.saturn(buffer.copyOf(total), if (size > 0) size else total.toLong())
        }
    } catch (_: IOException) { null } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
}
