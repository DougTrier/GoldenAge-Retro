/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import java.net.URI
import java.net.URISyntaxException

/** Admission for recognizable references in bounded outgoing text; never edits attribution or resolves a location. */
internal object LookReferences902 {
    private const val NAME_LIMIT = 48
    private const val BOUNDARY = """(?:^|[\s"'(<>=:;,])"""
    private val localReference = Regex(listOf(
        """$BOUNDARY[a-z]:[\\/]""",
        """\\\\[^\s\\/]+[\\/]""",
        """$BOUNDARY/(?!/)[^\s/]""",
        """$BOUNDARY~[\\/]""",
        """%[a-z_][a-z0-9_]*%[\\/]""",
        """${BOUNDARY}local-only[\\/]""",
        """\b(?:file:/|content://|android\.resource://)""",
    ).joinToString("|"), RegexOption.IGNORE_CASE)
    private val urls = Regex("""[a-z][a-z0-9+.-]*://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** The name is checked at its serialized bound; author and protected credits already carry897's limits. */
    fun portable(name: String, attribution: LookCredits897): Boolean =
        sequenceOf(name.take(NAME_LIMIT), attribution.author, attribution.credits).all(::portableText)

    private fun portableText(value: String): Boolean {
        if (localReference.containsMatchIn(value)) return false
        return urls.findAll(value).all { portableUrl(it.value) }
    }

    /** URI is syntax-only: no DNS, fetch, file open, grant lookup or device/credential-store access. */
    private fun portableUrl(value: String): Boolean = try {
        val uri = URI(value)
        uri.rawUserInfo == null && listOfNotNull(uri.query, uri.fragment).none(localReference::containsMatchIn)
    } catch (_: URISyntaxException) { false }
}
