/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Caller-supplied opaque event. It has no provider locator, scan permit, display name, or UI state. */
internal data class DescriptorReaderForegroundEvent(
    val receipt: ScanPublicationReceipt,
    val provenance: RootReconciliationProvenance?,
    val descriptorDocumentId: String,
)

/** A finite one-event foreground result. Nothing here is durable or publishable. */
internal sealed interface DescriptorReaderForegroundEventResult {
    data class SelectionResult(val result: DescriptorReaderForegroundSelectionResult) : DescriptorReaderForegroundEventResult
    data class CallerResult(val result: DescriptorReaderForegroundCallerResult) : DescriptorReaderForegroundEventResult
    data object Busy : DescriptorReaderForegroundEventResult
    data object Consumed : DescriptorReaderForegroundEventResult
    data object Closed : DescriptorReaderForegroundEventResult
    data object Cancelled : DescriptorReaderForegroundEventResult
}

/**
 * One explicit foreground relay. It relays a supplied opaque event exactly once and never derives
 * a descriptor from scanner state or accesses a provider, store, UI, queue, or background work.
 */
internal class DescriptorReaderForegroundEventRelay(
    private val selections: DescriptorReaderForegroundSelectionSource,
    private val caller: DescriptorReaderForegroundPlanner,
) {
    private val active = AtomicBoolean(false)
    private val consumed = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    fun close() {
        closed.set(true)
    }

    suspend fun relay(event: DescriptorReaderForegroundEvent): DescriptorReaderForegroundEventResult {
        if (closed.get()) return DescriptorReaderForegroundEventResult.Closed
        if (!active.compareAndSet(false, true)) return DescriptorReaderForegroundEventResult.Busy
        if (!consumed.compareAndSet(false, true)) {
            active.set(false)
            return DescriptorReaderForegroundEventResult.Consumed
        }
        return try {
            currentCoroutineContext().ensureActive()
            val selection = selections.select(DescriptorReaderAndroidAuthorityRequest(
                event.receipt, event.provenance, event.descriptorDocumentId,
            ))
            currentCoroutineContext().ensureActive()
            if (closed.get()) return DescriptorReaderForegroundEventResult.Cancelled
            val request = (selection as? DescriptorReaderForegroundSelectionResult.Selected)?.request
                ?: return DescriptorReaderForegroundEventResult.SelectionResult(selection)
            DescriptorReaderForegroundEventResult.CallerResult(caller.plan(request))
        } catch (_: CancellationException) {
            DescriptorReaderForegroundEventResult.Cancelled
        } finally {
            active.set(false)
        }
    }
}
