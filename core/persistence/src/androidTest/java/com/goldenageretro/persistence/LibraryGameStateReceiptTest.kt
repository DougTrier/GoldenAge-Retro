/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryGameStateReceiptTest {
    @Test fun supplementalReceiptBytesAndRetirementShareTheExistingRequestEpoch() = runBlocking {
        withLibraryScanFixture { fixture ->
            val game=UUID.randomUUID(); val operation=UUID.randomUUID()
            val initial=fixture.store.snapshot()
            fixture.store.assetTransaction { meta ->
                execSQL("INSERT INTO game_identity VALUES ('$game','local_library',NULL,1,0)")
                assertTrue(OperationReceipts.admit(this,meta,meta.epoch,160))
                OperationReceipts.record(this,operation,"digest",meta.epoch,meta.revision+1,160)
                execSQL("INSERT INTO library_game_state_receipt VALUES ('$operation','$game','digest','favorite',1,0,1,1,1,160)")
            }
            fixture.store.assetTransaction { meta ->
                assertEquals(initial.revision+1,meta.revision)
                assertEquals(1L,meta.receiptCount)
                assertEquals(284L,meta.receiptBytes)
                assertEquals(0L,LibraryGameStateEpoch.current(this))
                usePrepared("SELECT encodedBytes FROM operation_receipt WHERE operationId=?") {
                    it.bindText(1,operation.toString()); check(it.step()); assertEquals(284L,it.getLong(0))
                }
                assertNotNull(OperationReceipts.find(this,operation))
                assertFalse(OperationReceipts.admit(this,meta.copy(receiptCount=50_000),meta.epoch))
            }
            fixture.store.assetTransaction { meta ->
                assertEquals(initial.epoch+1,meta.epoch)
                assertEquals(initial.epoch,meta.retiredThrough)
                assertEquals(0L,meta.receiptCount); assertEquals(0L,meta.receiptBytes)
                assertNull(OperationReceipts.find(this,operation))
                usePrepared("SELECT COUNT(*) FROM library_game_state_receipt WHERE operationId=?") {
                    it.bindText(1,operation.toString()); check(it.step()); assertEquals(0L,it.getLong(0))
                }
                assertFalse(OperationReceipts.admit(this,meta,initial.epoch,160))
                assertEquals(0L,LibraryGameStateEpoch.current(this))
            }
        }
    }
}
