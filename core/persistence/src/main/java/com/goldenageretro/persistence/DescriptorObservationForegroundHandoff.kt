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

internal sealed interface DescriptorObservationForegroundHandoffResult {
    data class Nomination(val value: DescriptorObservationNominationResult) : DescriptorObservationForegroundHandoffResult
    data class Eligibility(val value: DescriptorEligibilityResult) : DescriptorObservationForegroundHandoffResult
    data class Relay(val value: DescriptorReaderForegroundEventResult) : DescriptorObservationForegroundHandoffResult
    data object Busy : DescriptorObservationForegroundHandoffResult
    data object Closed : DescriptorObservationForegroundHandoffResult
    data object Cancelled : DescriptorObservationForegroundHandoffResult
}

/** One foreground attempt; it composes completed seams but owns neither scan nor provider work. */
internal class DescriptorObservationForegroundHandoff(
    private val nominations: DescriptorObservationNominationSource,
    private val relay: suspend (DescriptorReaderForegroundEvent) -> DescriptorReaderForegroundEventResult,
) {
    private val active = AtomicBoolean(false)
    private val consumed = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    fun close() { closed.set(true) }
    suspend fun handoff(request: DescriptorObservationNominationRequest): DescriptorObservationForegroundHandoffResult {
        if (closed.get()) return DescriptorObservationForegroundHandoffResult.Closed
        if (!active.compareAndSet(false, true)) return DescriptorObservationForegroundHandoffResult.Busy
        if (!consumed.compareAndSet(false, true)) { active.set(false); return DescriptorObservationForegroundHandoffResult.Closed }
        return try {
            currentCoroutineContext().ensureActive()
            val nominated = nominations.current(request)
            currentCoroutineContext().ensureActive()
            if (closed.get()) return DescriptorObservationForegroundHandoffResult.Cancelled
            val observation = (nominated as? DescriptorObservationNominationResult.Current)?.observation
                ?: return DescriptorObservationForegroundHandoffResult.Nomination(nominated)
            val eligibility = DescriptorEligibility.check(DescriptorEligibilityInput(request.receipt, request.provenance, observation))
            if (eligibility !is DescriptorEligibilityResult.Eligible) return DescriptorObservationForegroundHandoffResult.Eligibility(eligibility)
            currentCoroutineContext().ensureActive()
            if (closed.get()) return DescriptorObservationForegroundHandoffResult.Cancelled
            DescriptorObservationForegroundHandoffResult.Relay(relay(DescriptorReaderForegroundEvent(request.receipt, request.provenance, observation.documentId)))
        } catch (_: CancellationException) { DescriptorObservationForegroundHandoffResult.Cancelled } finally { active.set(false) }
    }
}
