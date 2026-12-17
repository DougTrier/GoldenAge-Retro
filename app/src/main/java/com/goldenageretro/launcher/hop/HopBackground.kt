/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.goldenageretro.launcher.hop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay

internal object HopBackground {
    val artwork = Dispatchers.IO.limitedParallelism(2)
    val online = Dispatchers.IO.limitedParallelism(1)
    val scan = Dispatchers.IO.limitedParallelism(3)
    val search = Dispatchers.IO.limitedParallelism(1)

    fun mayReadTags(network: Boolean, ownedNetworkDocument: Boolean) = !network && !ownedNetworkDocument
}

internal fun HopTrack.canReadLocalTags(): Boolean =
    HopBackground.mayReadTags(isNetwork, uri.authority?.endsWith(".ownedfolders") == true &&
        uri.lastPathSegment?.startsWith("smb-") == true)

/** Bound suspended requests too. A dispatcher alone cannot limit delayed HTTP jobs. */
internal class HopArtQueue(private val capacity: Int = 8) {
    private val requests = mutableMapOf<String, Job>()
    @Volatile var paused = false
        private set

    fun submit(scope: CoroutineScope, key: String, block: suspend () -> Unit): Boolean {
        val job = synchronized(this) {
            if (paused || key in requests || requests.size >= capacity) return false
            scope.launch(start = CoroutineStart.LAZY) { block() }.also { requests[key] = it }
        }
        job.invokeOnCompletion { synchronized(this) { if (requests[key] === job) requests.remove(key) } }
        return job.start()
    }

    fun pause(active: Boolean) {
        synchronized(this) { paused = active }
        if (active) cancel()
    }

    fun cancel() {
        val jobs = synchronized(this) { requests.values.toList() }
        jobs.forEach { it.cancel() }
    }
}

/** Only mounted cards own a state cell. Completing one album never wakes its neighbours. */
internal class HopArtVersions {
    private val listeners = mutableMapOf<String, MutableSet<MutableStateFlow<Long>>>()
    @Synchronized fun attach(key: String, state: MutableStateFlow<Long>) {
        listeners.getOrPut(key) { mutableSetOf() }.add(state)
    }
    @Synchronized fun detach(key: String, state: MutableStateFlow<Long>) {
        listeners[key]?.let { if (it.remove(state) && it.isEmpty()) listeners.remove(key) }
    }
    @Synchronized fun publish(key: String?, revision: Long) {
        if (key == null) listeners.values.forEach { entries -> entries.forEach { it.value = revision } }
        else listeners[key]?.forEach { it.value = revision }
    }
}

internal class HopPreviewPacing {
    private var next = 0L
    @Synchronized fun due(now: Long): Boolean {
        if (now < next) return false
        next = now + 5_000L
        return true
    }
}

internal suspend fun <T> Flow<T>.latestMusicQuery(action: suspend (T) -> Unit) {
    collectLatest { request ->
        delay(160)
        action(request)
    }
}
