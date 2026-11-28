/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.custom.CustomCheck
import com.goldenageretro.launcher.custom.CustomProviders
import com.goldenageretro.launcher.custom.JSONTokenRoot
import com.goldenageretro.launcher.transfer.Request
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-714 (baseline 1095): JSON from outside the device is read through the depth-checked reader, so deep nesting is an
 * ordinary refusal, never a StackOverflowError. Android's JSONObject reads nesting by recursion with no limit of its
 * own; each case runs on a new thread with the default stack, as File Transfer's connection pool does.
 */
@RunWith(AndroidJUnit4::class)
class RemoteJsonDepth1095Test {
    /** As deep as a not-yet-paired computer may send File Transfer (its 16 KiB body bound). */
    private val deep = "{\"a\":" + "[".repeat(DEPTH)

    /** [block]'s outcome on a fresh thread with the default stack: its Throwable, or null when it returned. */
    private fun onPoolThread(block: () -> Unit): Throwable? {
        var thrown: Throwable? = null
        val thread = Thread { try { block() } catch (t: Throwable) { thrown = t } }
        thread.start()
        thread.join(JOIN_MS)
        assertTrue("the parse finished", !thread.isAlive)
        return thrown
    }

    @Test fun fileTransferRefusesDeepJsonFromTheNetworkAsAnOrdinaryBadRequest() {
        var parsed: Any? = "unset"
        val thrown = onPoolThread {
            parsed = Request("POST", "/pair", "", emptyMap(), deep.toByteArray(Charsets.UTF_8)).json()
        }
        assertNull("no error escapes the request's JSON: $thrown", thrown)
        assertNull("deep JSON is no request body", parsed)
    }

    @Test fun aCustomSourceDefinitionThatNestsTooDeepIsNotJson() {
        var result: CustomCheck? = null
        val thrown = onPoolThread { result = CustomProviders.check("Deep", "", deep) }
        assertNull("no error escapes the definition check: $thrown", thrown)
        assertEquals(CustomCheck.NotJson, result)
    }

    @Test fun aCustomSourceAnswerThatNestsTooDeepIsRefusedAsJson() {
        val thrown = onPoolThread { JSONTokenRoot.parse("[".repeat(DEPTH)) }
        assertTrue("an ordinary JSON refusal, not $thrown", thrown is JSONException)
    }

    private companion object {
        const val DEPTH = 16_000
        const val JOIN_MS = 60_000L
    }
}
