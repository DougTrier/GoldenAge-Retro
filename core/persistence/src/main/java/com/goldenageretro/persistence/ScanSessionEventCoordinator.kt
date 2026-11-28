/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

/** Provenance supplied by an upper caller; it is not an event source or admission authority. */
internal enum class ScanSessionWakeSource { ForegroundCaller, LifecycleRecovery, RetryEligible }

/** One externally delivered event; no event is retained or scheduled after [handle] returns. */
internal sealed interface ScanSessionEvent {
    data object Recover : ScanSessionEvent
    data class Start(val request: ScanGenerationRequest) : ScanSessionEvent
    data class Wake(val source: ScanSessionWakeSource) : ScanSessionEvent
    data class Continue(val source: ScanSessionWakeSource, val permit: ScanScheduledPermit) : ScanSessionEvent
    data class Stop(val generationId: UUID) : ScanSessionEvent
}

/** Exact result of one [ScanSessionEvent]; callers own any next event and continuation. */
internal sealed interface ScanSessionEventResult {
    data class Recovery(val result: ScanAdmissionSnapshotResult) : ScanSessionEventResult
    data class Started(val result: ScanScheduleStartResult) : ScanSessionEventResult
    data class Dispatch(
        val source: ScanSessionWakeSource,
        val result: ScanEntryDispatchResult,
    ) : ScanSessionEventResult
    data class Stopped(val result: ScanScheduleStopResult) : ScanSessionEventResult
}

/**
 * Stateless upper caller boundary for one scan-session event. It has no coroutine, event source,
 * timer, continuation, retry or fairness policy, and therefore cannot self-schedule a scan loop.
 */
internal class ScanSessionEventCoordinator private constructor(
    private val session: ScanSessionCoordinator,
) : LibraryScanEventSource {
    override suspend fun handle(event: ScanSessionEvent): ScanSessionEventResult = when (event) {
        ScanSessionEvent.Recover -> ScanSessionEventResult.Recovery(session.recover())
        is ScanSessionEvent.Start -> ScanSessionEventResult.Started(session.start(event.request))
        is ScanSessionEvent.Wake -> ScanSessionEventResult.Dispatch(event.source, session.dispatchNext())
        is ScanSessionEvent.Continue -> ScanSessionEventResult.Dispatch(
            event.source,
            session.dispatch(event.permit),
        )
        is ScanSessionEvent.Stop -> ScanSessionEventResult.Stopped(session.stop(event.generationId))
    }

    internal companion object {
        /** Opens one current-store session; upper layers must deliver every later event explicitly. */
        suspend fun open(store: DurableStore, grants: PersistedSafGrants,
            reader: SafChildReader): ScanSessionEventCoordinator = ScanSessionEventCoordinator(
            ScanSessionCoordinator.open(store, grants, reader),
        )
    }
}
