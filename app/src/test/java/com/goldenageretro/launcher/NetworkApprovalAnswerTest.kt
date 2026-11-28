/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869: the answer to voice search's network question (baseline 417). */
class NetworkApprovalAnswerTest {
    private val answer = NetworkApprovalAnswer()

    @Test
    fun onlyAQuestionThatOwnsTheScreenTakesAnAnswer() {
        assertFalse(answer.canAnswer(owns = false))
        assertFalse(answer.approve(owns = false))
        assertFalse("nothing begins for a question not in front", answer.remembering)
        assertTrue(answer.canAnswer(owns = true))
    }

    @Test
    fun onePressRemembersAndNoSecondAnswerIsTakenMeanwhile() {
        assertTrue(answer.approve(owns = true))
        assertTrue(answer.remembering)
        assertFalse("a second Use", answer.approve(owns = true))
        assertFalse("Not now while remembering", answer.canAnswer(owns = true))
        answer.ended()
        assertTrue(answer.canAnswer(owns = true))
    }

    @Test
    fun aRememberedApprovalClosesTheQuestion() {
        answer.approve(owns = true)
        assertTrue(answer.remembered(remembered = true, owns = true))
        assertFalse(answer.failed)
    }

    @Test
    fun aFailedRememberingKeepsTheQuestionAndSaysSoUntilTheNextTry() {
        answer.approve(owns = true)
        assertFalse(answer.remembered(remembered = false, owns = true))
        assertTrue(answer.failed)
        answer.ended()
        answer.approve(owns = true)
        assertFalse("a new try clears the older failure", answer.failed)
    }

    @Test
    fun aResultAfterTheQuestionWentDecidesNothing() {
        answer.approve(owns = true)
        assertFalse(answer.remembered(remembered = true, owns = false))
        assertFalse(answer.remembered(remembered = false, owns = false))
        assertFalse("no failure is said on what replaced it", answer.failed)
    }
}
