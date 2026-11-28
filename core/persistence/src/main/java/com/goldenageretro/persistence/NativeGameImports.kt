/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import com.goldenageretro.persistence.providers.AndroidGameKeys
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.Collections
import java.util.UUID

/**
 * Source-bound native Android game import (baseline 297; INV-03/04/07/17/27/89–96/370). One copied package/profile
 * group becomes at most one ADMIT for the existing provider writer. Preparation only reads: the addressed source,
 * its retained binding and the bound game's retained targets must share one exact read stamp, or it refuses CHANGED.
 * An existing binding keeps its original canonical game, birth and remembered choice; titles never identify or merge.
 * Omitted activities and other sources' targets are left untouched. A source is never configured here, an unknown
 * outcome never authorizes replay, and a stored target is neither installed availability nor launch proof.
 */
class NativeGameImports private constructor(private val providers: GameProviders) {
    /** Reads only; corruption, cancellation and fatal errors propagate rather than becoming a refusal. */
    suspend fun prepare(request: NativeGameImportRequest): NativeGameImportPreparation {
        val group = groupKey(request) ?: return refused(NativeGameImportRefusal.INVALID_GROUP)
        val keys = targetKeys(request) ?: return refused(NativeGameImportRefusal.INVALID_GROUP)

        val source = when (val read = providers.instance(request.instanceId)) {
            is ProviderInstanceRead.Absent -> return refused(NativeGameImportRefusal.SOURCE_MISSING)
            is ProviderInstanceRead.Ready -> read
        }
        if (source.view.instance.kind != GameProviderKind.ANDROID) {
            return refused(NativeGameImportRefusal.SOURCE_KIND)
        }
        val stamp = source.stamp

        val bound = when (val read = providers.binding(request.instanceId, group)) {
            is ProviderBindingRead.Absent -> {
                if (read.stamp != stamp) return refused(NativeGameImportRefusal.CHANGED)
                null
            }
            is ProviderBindingRead.Ready -> {
                if (read.stamp != stamp) return refused(NativeGameImportRefusal.CHANGED)
                read.binding
            }
        }
        val gameId: UUID
        val bindingRevision: Long
        val linkRevision: Long
        val retained: Map<String, ProviderTargetView>
        if (bound == null) {
            gameId = request.proposedGameId
            bindingRevision = 0
            linkRevision = 0
            retained = emptyMap()
        } else {
            check(bound.instanceId == request.instanceId && bound.gameItemId == group) { "Binding read mismatched" }
            val link = bound.currentIdentityLinkRevision
            if (link == null || link <= 0) return refused(NativeGameImportRefusal.INELIGIBLE_BINDING)
            gameId = bound.gameId
            bindingRevision = bound.bindingRevision
            linkRevision = link
            val views = retainedTargets(gameId, stamp) ?: return refused(NativeGameImportRefusal.CHANGED)
            retained = sameSource(views, request.instanceId)
        }

        val targets = ArrayList<ProviderBirthTarget>(request.targets.size)
        for ((locator, key) in keys) {
            val existing = retained[key]
            targets += if (existing == null) {
                // A retained target for this exact component under another item key is ambiguous ownership.
                if (retained.values.any { it.target.locator == locator }) {
                    return refused(NativeGameImportRefusal.INELIGIBLE_BINDING)
                }
                ProviderBirthTarget(request.proposedTargetIds.getValue(locator), key, request.observedTitle, locator, 0)
            } else {
                if (!sameExactTarget(existing, request.instanceId, gameId, locator)) {
                    return refused(NativeGameImportRefusal.INELIGIBLE_BINDING)
                }
                ProviderBirthTarget(existing.target.targetId, key, request.observedTitle, locator,
                    existing.observationRevision)
            }
        }
        val command = GameProviderCommand(stamp.generation, stamp.epoch, request.operationId, request.committedAtMillis,
            ProviderAction.Admit(request.instanceId, source.view.configurationRevision, gameId, group, bindingRevision,
                linkRevision, Collections.unmodifiableList(targets)))
        GameProviderCommands.freeze(command) ?: return refused(NativeGameImportRefusal.INVALID_GROUP)
        return NativeGameImportPreparation.Ready(command, newGame = bound == null)
    }

    /** The exact prepared command through the one admitted writer; races keep their existing refusals. */
    suspend fun execute(prepared: NativeGameImportPreparation.Ready): ProviderWrite = providers.execute(prepared.command)

    /** The original retained outcome of exactly this command; null never authorizes a new operation or replay. */
    suspend fun receipt(prepared: NativeGameImportPreparation.Ready): ProviderWrite.Durable? =
        providers.receipt(prepared.command)

    /**
     * The group's source key, or null for invalid input: 1–64 unique targets all in the group's exact package and
     * profile, a valid title, nonnegative time and exactly one distinct proposal per target.
     */
    private fun groupKey(request: NativeGameImportRequest): String? {
        val targets = request.targets
        if (targets.size !in 1..ProviderStoreLimits.MAX_OBSERVATIONS || request.committedAtMillis < 0) return null
        if (targets.toSet().size != targets.size) return null
        if (targets.any { it.packageName != request.packageName || it.userSerial != request.userSerial }) return null
        val proposals = request.proposedTargetIds
        if (proposals.keys != targets.toSet() || proposals.values.toSet().size != proposals.size) return null
        if (!GameProviderCommands.validText(request.observedTitle, ProviderStoreLimits.MAX_LABEL_POINTS,
                ProviderStoreLimits.MAX_LABEL_BYTES)) return null
        return AndroidGameKeys.group(request.packageName, request.userSerial)?.takeIf(::itemKey)
    }

    /** Exact target keys in request order; any unkeyable or colliding locator refuses the whole group. */
    private fun targetKeys(request: NativeGameImportRequest): List<Pair<AndroidGameLocator, String>>? {
        val keys = ArrayList<Pair<AndroidGameLocator, String>>(request.targets.size)
        for (locator in request.targets) {
            keys += locator to (AndroidGameKeys.target(locator)?.takeIf(::itemKey) ?: return null)
        }
        return keys.takeIf { list -> list.map { it.second }.toSet().size == list.size }
    }

    /** Store item bounds: 1024 UTF-16 units, 1024 code points and 4096 UTF-8 bytes. */
    private fun itemKey(key: String): Boolean = key.length <= MAX_ITEM_UTF16_UNITS &&
        GameProviderCommands.validText(key, ProviderStoreLimits.MAX_ITEM_POINTS, ProviderStoreLimits.MAX_ITEM_BYTES)

    /** Every retained target of [gameId] at exactly [stamp], or null when any page disagrees with it. */
    private suspend fun retainedTargets(gameId: UUID, stamp: ProviderReadStamp): List<ProviderTargetView>? {
        val views = ArrayList<ProviderTargetView>()
        var cursor: ProviderTargetCursor? = null
        do {
            val page = when (val read = providers.targets(gameId, cursor)) {
                ProviderTargetsRead.Changed -> return null
                is ProviderTargetsRead.Ready -> read
            }
            if (page.stamp != stamp) return null
            check(page.gameId == gameId) { "Target page belongs to another game" }
            views += page.items
            check(views.size <= ProviderStoreLimits.MAX_GAME_TARGETS) { "Retained game targets exceed store bound" }
            cursor = page.next
        } while (cursor != null)
        return views
    }

    /** This source's retained targets by item key; other sources' targets are neither read further nor rewritten. */
    private fun sameSource(views: List<ProviderTargetView>, instanceId: UUID): Map<String, ProviderTargetView> {
        val byItem = LinkedHashMap<String, ProviderTargetView>()
        for (view in views) {
            if (view.target.instance.instanceId != instanceId) continue
            check(byItem.put(view.target.itemId, view) == null) { "Retained source item owned twice" }
        }
        return byItem
    }

    private fun sameExactTarget(view: ProviderTargetView, instanceId: UUID, gameId: UUID,
        locator: AndroidGameLocator): Boolean {
        val stored = view.target.locator as? AndroidGameLocator ?: return false
        return view.target.instance.instanceId == instanceId && view.target.gameId == gameId &&
            view.target.instance.kind == GameProviderKind.ANDROID && stored == locator &&
            stored.packageName == locator.packageName && stored.userSerial == locator.userSerial &&
            stored.activityName == locator.activityName
    }

    private fun refused(reason: NativeGameImportRefusal) = NativeGameImportPreparation.Refused(reason)

    companion object {
        private const val MAX_ITEM_UTF16_UNITS = 1024

        suspend fun open(context: Context): NativeGameImports = NativeGameImports(GameProviders.open(context))
        internal fun forTesting(store: DurableStore): NativeGameImports =
            NativeGameImports(GameProviders.forTesting(store))
    }
}
