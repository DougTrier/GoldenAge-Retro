/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.CacheTransferIntentDecoding.Reason
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.FIRST_MEMBER
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.LITERAL_LINES
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.MEMBER_COUNT
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.edited
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.reason
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.reseal
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.resealBytes
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Canonical field spellings behind a valid digest (baseline 241; research: CWE-20, the Java UUID contract's permissive
 * aliases). Every bad record is resealed independently, so each refusal comes from its own field guard; each guard is
 * reached with the other fields exact.
 */
class CacheTransferIntentFieldTest {
    private val operation = LITERAL_LINES[1]
    private val firstMember = LITERAL_LINES[FIRST_MEMBER]

    private fun withLines(vararg changes: Pair<Int, String>): List<String> =
        LITERAL_LINES.toMutableList().also { lines -> changes.forEach { (index, value) -> lines[index] = value } }

    @Test fun anUppercaseUuidIsRefused() {
        val upper = operation.dropLast(1) + "A"
        assertEquals("prerequisite: the spelling differs from its lowercase form only by case", upper.lowercase(),
            operation.dropLast(1) + "a")
        assertEquals("an uppercase UUID is refused", Reason.MalformedUuid, reason(edited(1, upper)))
    }

    @Test fun shortAndAliasedUuidsAreRefused() {
        val aliases = listOf("0-0-0-0-0", "{$operation}", operation.replace("-", ""), operation.drop(1),
            "0" + operation.drop(1).replaceFirst("-", "--"))
        assertEquals("short and aliased UUID spellings are refused", aliases.map { Reason.MalformedUuid },
            aliases.map { reason(edited(1, it)) })
    }

    @Test fun leadingZeroPlusAndNegativeDecimalsAreRefused() {
        assertEquals("a leading zero is refused", Reason.MalformedDecimal, reason(edited(3, "07")))
        assertEquals("signed and empty decimals are refused", List(3) { Reason.MalformedDecimal },
            listOf("+7", "-7", "").map { reason(edited(3, it)) })
    }

    @Test fun unicodeDigitsAreRefusedAsInvalidBytes() {
        val arabicIndicSeven = "" + ARABIC_INDIC_SEVEN.toChar()
        val lines = withLines(3 to arabicIndicSeven)
        val record = resealBytes(lines.joinToString("") { "$it\n" }.toByteArray(Charsets.UTF_8))
        assertEquals("a non-ASCII digit is refused at the byte gate", Reason.InvalidByte, reason(record))
    }

    @Test fun decimalOverflowIsRefused() {
        val beyond = "9223372036854775808"
        assertEquals("a decimal beyond Long is refused as overflow",
            listOf(Reason.DecimalOverflow, Reason.DecimalOverflow),
            listOf(reason(edited(3, beyond)), reason(edited(8, beyond))))
    }

    @Test fun nonPositiveFencesAreRefused() {
        assertEquals("zero revisions and generation are refused", List(3) { Reason.NonPositiveFence },
            listOf(3, 4, 6).map { reason(edited(it, "0")) })
    }

    @Test fun aDeclaredCountOutsideOneToTheBoundIsRefusedBeforeAnyMemberIsRead() {
        assertEquals("a count above the bound is refused before any member is read", Reason.MemberCountOutOfRange,
            reason(edited(MEMBER_COUNT, "${CacheTransferManifest.MAX_MEMBERS + 1}")))
        assertEquals("a zero count is refused", Reason.MemberCountOutOfRange, reason(edited(MEMBER_COUNT, "0")))
    }

    @Test fun aLineCountMismatchIsRefused() {
        assertEquals("a count below the member lines is refused", Reason.LineCountMismatch,
            reason(edited(MEMBER_COUNT, "2")))
        assertEquals("a count above the member lines is refused", Reason.LineCountMismatch,
            reason(edited(MEMBER_COUNT, "4")))
    }

    @Test fun malformedMemberLinesAreRefused() {
        assertEquals("a member line with an extra field is refused", Reason.MalformedMember,
            reason(edited(FIRST_MEMBER, "$firstMember|extra")))
        assertEquals("short and empty member lines are refused", List(2) { Reason.MalformedMember },
            listOf(firstMember.substringBeforeLast('|'), "").map { reason(edited(FIRST_MEMBER, it)) })
    }

    @Test fun uppercaseOrShortHexIsRefused() {
        assertEquals("uppercase and short hashes are refused", List(2) { Reason.MalformedHex },
            listOf(reason(edited(7, LITERAL_LINES[7].uppercase().replace('5', 'F'))),
                reason(edited(FIRST_MEMBER, firstMember.dropLast(1)))))
    }

    @Test fun duplicateMembersAndTotalOverflowAreRefusedThroughTheUnchangedCapture() {
        val second = LITERAL_LINES[FIRST_MEMBER + 1]
        val duplicate = withLines(FIRST_MEMBER + 1 to firstMember.substringBefore('|') + second.substring(36))
        val half = Long.MAX_VALUE / 2 + 1
        val overflow = withLines(FIRST_MEMBER to firstMember.replace("4294967296", "$half"),
            FIRST_MEMBER + 1 to second.replace("|0|", "|$half|"))
        assertEquals("a duplicate member and an overflowing total are refused",
            listOf(Reason.DuplicateMember, Reason.TotalOverflow),
            listOf(reason(reseal(duplicate)), reason(reseal(overflow))))
    }

    @Test fun aTotalThatDoesNotMatchTheMembersIsRefused() {
        assertEquals("a total that does not match the members is refused", Reason.TotalMismatch,
            reason(edited(8, "4294967302")))
    }

    private companion object {
        const val ARABIC_INDIC_SEVEN = 0x0667
    }
}
