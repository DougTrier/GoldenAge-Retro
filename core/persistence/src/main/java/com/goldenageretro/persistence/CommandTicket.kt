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
import kotlinx.coroutines.CompletableDeferred

/** Only a matching successful field-writing receipt may satisfy a later field's dependency. */
internal sealed interface FieldRevisionTicket {
    val queueId: UUID
    val operationId: UUID
    val origin: UUID
    val generation: UUID
    val epoch: Long
    val fields: Set<SettingKey>
    fun durableRevision(): Long?
}

internal data class CommandOutcome<C, R>(val result: R, val command: C, val snapshot: StoreSnapshot?)

internal class CommandTicket<C, R> internal constructor(
    override val queueId: UUID,
    override val operationId: UUID,
    override val origin: UUID,
    override val generation: UUID,
    override val epoch: Long,
    override val fields: Set<SettingKey>,
    private val revision: (R) -> Long?,
) : FieldRevisionTicket {
    private val completion = CompletableDeferred<CommandOutcome<C, R>>()
    @Volatile var outcome: CommandOutcome<C, R>? = null
        private set
    suspend fun await(): CommandOutcome<C, R> = completion.await()
    override fun durableRevision(): Long? = outcome?.let { revision(it.result) }
    internal fun finish(value: CommandOutcome<C, R>) {
        outcome = value
        completion.complete(value)
    }
}

internal sealed interface CommandAdmission<out C, out R> {
    data class Accepted<C, R>(val ticket: CommandTicket<C, R>) : CommandAdmission<C, R>
    data class Rejected<R>(val reason: R) : CommandAdmission<Nothing, R>
}
