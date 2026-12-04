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

/** An explicit configured target ID; never a guessed basename, URI, command line or executable configuration. */
internal object ScummVmTargets {
    private const val MAX_BYTES = 66
    private val ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")

    fun valid(id: String): Boolean = ID.matches(id)

    fun parse(bytes: ByteArray): String? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
        return bytes.toString(Charsets.US_ASCII).removeSuffix("\n").removeSuffix("\r").takeIf(::valid)
    }

    fun read(resolver: ContentResolver, uri: Uri): String? = try {
        resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(MAX_BYTES + 1)
            var total = 0
            while (total < buffer.size) {
                val count = input.read(buffer, total, buffer.size - total)
                if (count < 0) break
                if (count == 0) return null
                total += count
            }
            parse(buffer.copyOf(total))
        }
    } catch (_: IOException) { null } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
}
