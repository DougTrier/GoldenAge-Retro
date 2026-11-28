/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * Recovery receipt formats and prepared-candidate verification (baseline 194). A receipt keeps the meaning it was
 * written with across upgrades (research: flyway/flyway#4063, a checksum reinterpreted after an upgrade): legacy
 * GARREC1 bytes, digest and parse are exactly the old ones and are never rewritten into another format; GARREC2
 * binds the fingerprint's schema explicitly. A prepared candidate is verified only at its receipt's own schema.
 */
internal object RecoveryReceipts {
    const val LEGACY = "GARREC1"
    const val CURRENT = "GARREC2"

    /**
     * The one schema a GARREC1 fingerprint is read at: the immediately preceding implementation baseline (no project
     * release has occurred) wrote it at its VERSION 55. Inventories hash their table names, so a receipt written at 54
     * or earlier cannot match it (D-194-1); no other schema is tried.
     */
    const val LEGACY_SCHEMA = 55

    private const val LEGACY_LINES = 9
    private const val CURRENT_LINES = 10
    private const val REQUEST = 1
    private const val LOGICAL = 2
    private const val REVISION = 3
    private const val PREVIOUS = 4
    private const val SCHEMA = 5
    private const val CLOCK_ROWS = 2
    private const val TRIGGER_BYTES = 4096
    private val hex64 = Regex("[a-f0-9]{64}")
    private val canonical = Regex("0|[1-9][0-9]{0,18}")
    private val states = setOf("applied", "prepared")

    /** The receipt's exact bytes: GARREC1 when it has no schema (legacy), GARREC2 otherwise. */
    fun encode(receipt: DatabaseRecovery.Receipt): ByteArray {
        val state = if (receipt.applied) "applied" else "prepared"
        val head = "${receipt.request}\n${receipt.logical}\n${receipt.revision}\n${receipt.previous}\n"
        val body = when (val schema = receipt.schema) {
            null -> "$LEGACY\n$head${receipt.fingerprint}\n$state\n"
            else -> "$CURRENT\n$head$schema\n${receipt.fingerprint}\n$state\n"
        }
        return (body + digest(body.toByteArray()) + "\n").toByteArray()
    }

    /** The receipt [bytes] hold, in their own format; anything else is refused by name before any use. */
    fun decode(bytes: ByteArray): DatabaseRecovery.Receipt {
        val lines = String(bytes).split('\n')
        return when (lines.first()) {
            LEGACY -> legacy(lines)
            CURRENT -> current(lines)
            else -> error("Unsupported recovery receipt format")
        }
    }

    /**
     * GARREC1, with exactly the checks it always had: 9 lines (the last empty), the digest of the first 7, the state,
     * a non-negative `toLong` revision, 64-hex request and fingerprint, and `UUID.fromString` generations.
     */
    private fun legacy(lines: List<String>): DatabaseRecovery.Receipt {
        val end = LEGACY_LINES - 1
        val sealed = end - 1
        val state = sealed - 1
        val fingerprint = state - 1
        check(lines.size == LEGACY_LINES && lines[0] == LEGACY && lines[end].isEmpty())
        check(digest(lines.take(sealed).joinToString("\n", postfix = "\n").toByteArray()) == lines[sealed])
        check(lines[state] in states && lines[REVISION].toLong() >= 0)
        check(lines[REQUEST].matches(hex64) && lines[fingerprint].matches(hex64))
        return DatabaseRecovery.Receipt(lines[REQUEST], UUID.fromString(lines[LOGICAL]), lines[REVISION].toLong(),
            UUID.fromString(lines[PREVIOUS]), lines[fingerprint], lines[state] == "applied", null)
    }

    /** GARREC2: strict canonical fields and an explicit fingerprint schema after the previous generation. */
    private fun current(lines: List<String>): DatabaseRecovery.Receipt {
        val end = CURRENT_LINES - 1
        val sealed = end - 1
        val state = sealed - 1
        val fingerprint = state - 1
        check(lines.size == CURRENT_LINES && lines[end].isEmpty()) { "Malformed recovery receipt" }
        check(digest(lines.take(sealed).joinToString("\n", postfix = "\n").toByteArray()) == lines[sealed]) {
            "Recovery receipt digest mismatch"
        }
        val hexes = lines[REQUEST].matches(hex64) && lines[fingerprint].matches(hex64)
        check(lines[state] in states && hexes) { "Malformed recovery receipt" }
        val revision = lines[REVISION].takeIf { it.matches(canonical) }?.toLongOrNull()
        val schema = lines[SCHEMA].takeIf { it.matches(canonical) }?.toIntOrNull()
        checkNotNull(revision) { "Non-canonical recovery receipt revision" }
        checkNotNull(schema) { "Non-canonical recovery receipt fingerprint schema" }
        return DatabaseRecovery.Receipt(lines[REQUEST], uuid(lines[LOGICAL]), revision, uuid(lines[PREVIOUS]),
            lines[fingerprint], lines[state] == "applied", schema)
    }

    private fun uuid(text: String): UUID {
        val value = runCatching { UUID.fromString(text) }.getOrNull()
        check(value != null && value.toString() == text) { "Non-canonical recovery receipt generation" }
        return value
    }

    /**
     * Verifies a prepared [target], after its staged validation, against [receipt] at the receipt's own schema only.
     * A current receipt must be schema VERSION. A legacy one is read at [LEGACY_SCHEMA] and accepted only by schema 56
     * code, on a schema 56 target whose additions are exactly the 55→56 migration's initial membership clock.
     */
    fun verifyPrepared(target: File, receipt: DatabaseRecovery.Receipt) {
        val legacy = receipt.schema == null
        check(legacy || receipt.schema == DatabaseGenerations.VERSION) {
            "Unsupported recovery receipt fingerprint schema"
        }
        check(!legacy || DatabaseGenerations.VERSION == LibraryMembershipEpoch.TO) {
            "Legacy recovery receipts need schema ${LibraryMembershipEpoch.TO} code"
        }
        check(DatabaseGenerations.version(target) == DatabaseGenerations.VERSION) {
            "Recovery candidate is not current"
        }
        val schema = receipt.schema ?: LEGACY_SCHEMA
        check(DatabaseGenerations.fingerprint(target, schema) == receipt.fingerprint) {
            "Recovery candidate differs from its receipt"
        }
        check(!legacy || initialMembership(target)) {
            "Legacy recovery candidate is not schema $LEGACY_SCHEMA plus the initial membership clock"
        }
    }

    /** Whether [file]'s membership clock is exactly its migration's initial state: one (1, 0) row, exact triggers. */
    private fun initialMembership(file: File): Boolean = DatabaseGenerations.readOnly(file).use { db ->
        val row = db.prepare("SELECT id,revision,typeof(id),typeof(revision) FROM library_membership_epoch " +
            "ORDER BY id LIMIT $CLOCK_ROWS").use {
            val first = if (it.step()) listOf(it.getText(2), it.getText(3), it.getText(0), it.getText(1)) else null
            first.takeIf { _ -> !it.step() }
        }
        val triggers = db.prepare("SELECT CASE WHEN length(CAST(sql AS BLOB))<=$TRIGGER_BYTES THEN sql ELSE NULL END " +
            "FROM ${LibraryMembershipEpoch.TRIGGER_TABLE} LIMIT ${LibraryMembershipEpoch.definitions.size + 1}").use {
            buildList { while (it.step()) add(if (it.isNull(0)) "" else it.getText(0)) }
        }
        row == listOf("integer", "integer", "1", "0") && triggers.size == LibraryMembershipEpoch.definitions.size &&
            triggers.toSet() == LibraryMembershipEpoch.definitions
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and BYTE_MASK) }

    private const val BYTE_MASK = 0xFF
}
