/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.security.MessageDigest

/** Preserved v1 parser evidence encoding; the generation binding is intentional and must not be removed. */
internal object DescriptorMemberEvidence {
    fun hash(observation: ScanObservationRow): String = with(observation) {
        val encoded = listOf(
            "goldenage-retro/descriptor-member-observation/v1", generationId, documentId,
            parentDocumentId.orEmpty(), displayName.orEmpty(), sizeBytes?.toString().orEmpty(),
            lastModifiedMillis?.toString().orEmpty(), flags?.toString().orEmpty(),
        ).joinToString("\u0000").toByteArray(Charsets.UTF_8)
        MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
