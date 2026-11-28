/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentHashWorkWaitTest {
    @Test fun theWaitIncludesThePassesFinalHeldWrite() = runBlocking {
        val finalWrite = CompletableDeferred<Unit>()
        val pass = launch(start = CoroutineStart.UNDISPATCHED) { finalWrite.await() }
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { ContentHashWork.awaitCurrentPass(pass) }
        try {
            assertTrue("the proof producer is still running", pass.isActive)
            assertFalse("the layout precondition cannot finish before its last write", waiter.isCompleted)
            finalWrite.complete(Unit)
            pass.join(); waiter.join()
            assertTrue(waiter.isCompleted)
        } finally { finalWrite.complete(Unit); waiter.cancelAndJoin(); pass.cancelAndJoin() }
    }

    @Test fun cancellingTheWaiterNeverCancelsTheOwnedPass() = runBlocking {
        val finalWrite = CompletableDeferred<Unit>()
        val pass = launch(start = CoroutineStart.UNDISPATCHED) { finalWrite.await() }
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) { ContentHashWork.awaitCurrentPass(pass) }
        try {
            assertFalse("the waiter is awaiting the owned pass", waiter.isCompleted)
            waiter.cancelAndJoin()
            assertTrue("only the worker owner can stop its pass", pass.isActive)
            finalWrite.complete(Unit); pass.join()
        } finally { finalWrite.complete(Unit); waiter.cancelAndJoin(); pass.cancelAndJoin() }
    }

    @Test fun noPassHasNothingToWaitFor() = runBlocking { ContentHashWork.awaitCurrentPass(null) }
}
