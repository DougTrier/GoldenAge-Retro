/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Exact-game routing and retained preference; these are not Android/provider qualification tests. */
class GameProviderSelectionTest {
    private val game = id(1)
    private val host = GameProviderInstance(id(2), GameProviderKind.MOONLIGHT, "Gaming PC")

    private fun id(value: Long) = UUID(0, value)

    private fun target(number: Long, instance: GameProviderInstance = host, gameId: UUID = game) = GameProviderTarget(
        id(number), gameId, instance, "app-$number",
        MoonlightGameLocator(instance.instanceId, MoonlightApplication.VerifiedId(7)),
    )

    private fun ready(number: Long) = ProviderCandidate(
        target(number), ProviderAvailability.Ready, supported = true, qualified = true,
    )

    private fun refused(reason: ProviderSelection.Reason, desired: UUID? = null) =
        ProviderSelection.Refused(reason, desired)

    @Test fun oneQualifiedTargetCanBeSelectedWithoutChangingPreference() {
        val candidate = ready(3)
        assertEquals(ProviderSelection.Selected(candidate), GameProviderSelection.select(game, listOf(candidate)))
    }

    @Test fun severalProvidersRequireChoiceInStableTargetOrder() {
        val candidates = listOf(ready(5), ready(3), ready(4))
        val expected = ProviderSelection.Choose(listOf(ready(3), ready(4), ready(5)))
        assertEquals("several targets require a choice", expected, GameProviderSelection.select(game, candidates))
        assertEquals(expected, GameProviderSelection.select(game, candidates.reversed()))
    }

    @Test fun explicitTargetOverridesPreferenceForOnlyThisRequest() {
        val preferred = PreferredGameProvider(id(3), 12)
        assertEquals(ProviderSelection.Selected(ready(4)),
            GameProviderSelection.select(game, listOf(ready(3), ready(4)), preferred, id(4)))
        assertEquals(id(3), preferred.targetId)
        assertEquals(12, preferred.revision)
    }

    @Test fun missingPreferredTargetNeverFallsBackToAnotherReadyService() {
        assertEquals("the missing preferred target never falls back",
            refused(ProviderSelection.Reason.MissingTarget, id(8)),
            GameProviderSelection.select(game, listOf(ready(3)), PreferredGameProvider(id(8), 1)))
    }

    @Test fun eachUnavailablePreferredTargetRetainsItsIdentity() {
        val reasons = mapOf(
            ProviderAvailability.Missing to ProviderSelection.Reason.Missing,
            ProviderAvailability.Offline to ProviderSelection.Reason.Offline,
            ProviderAvailability.NeedsSetup to ProviderSelection.Reason.NeedsSetup,
            ProviderAvailability.Unavailable to ProviderSelection.Reason.Unavailable,
        )
        reasons.forEach { (availability, reason) ->
            val wanted = ready(3).copy(availability = availability)
            assertEquals("the desired target remains $availability", refused(reason, id(3)),
                GameProviderSelection.select(game, listOf(wanted, ready(4)), PreferredGameProvider(id(3), 2)))
        }
    }

    @Test fun unqualifiedPreferredRouteIsNotOfferedDespiteReadyObservation() {
        val wanted = ready(3).copy(qualified = false)
        assertEquals("ready does not qualify a preferred route", refused(ProviderSelection.Reason.Unqualified, id(3)),
            GameProviderSelection.select(game, listOf(wanted, ready(4)), PreferredGameProvider(id(3), 2)))
    }

    @Test fun unsupportedExplicitTargetIsRefusedWithoutDefaultDispatch() {
        val wanted = ready(3).copy(supported = false)
        assertEquals(refused(ProviderSelection.Reason.Unsupported, id(3)),
            GameProviderSelection.select(game, listOf(wanted, ready(4)), explicitTargetId = id(3)))
    }

    @Test fun foreignGameTargetInvalidatesTheSnapshotEvenWithValidExplicitSelection() {
        val foreign = ready(4).copy(target = target(4, gameId = id(99)))
        assertEquals("a foreign game cannot enter dispatch selection",
            refused(ProviderSelection.Reason.InvalidSnapshot),
            GameProviderSelection.select(game, listOf(ready(3), foreign), explicitTargetId = id(3)))
    }

    @Test fun duplicateTargetIdentityRefusesRatherThanPickingTheFirstRow() {
        assertEquals(refused(ProviderSelection.Reason.InvalidSnapshot),
            GameProviderSelection.select(game, listOf(ready(3), ready(3))))
    }

    @Test fun repeatedProviderItemCannotBecomeTwoTargetsInOneGame() {
        val repeated = ready(3).copy(target = target(3).copy(targetId = id(4)))
        assertEquals("one provider item cannot duplicate a target", refused(ProviderSelection.Reason.InvalidSnapshot),
            GameProviderSelection.select(game, listOf(ready(3), repeated)))
    }

    @Test fun sameRemoteItemOnTwoHostsRemainsTwoDistinctLaunchChoices() {
        val secondHost = host.copy(instanceId = id(6), label = "Other PC")
        val other = ready(4).copy(target = target(4, secondHost).copy(itemId = target(3).itemId))
        assertEquals(ProviderSelection.Choose(listOf(ready(3), other)),
            GameProviderSelection.select(game, listOf(other, ready(3))))
        assertNotEquals(ready(3).target.instance.instanceId, other.target.instance.instanceId)
    }

    @Test fun absentExplicitTargetNeverUsesTheSavedTarget() {
        assertEquals(refused(ProviderSelection.Reason.MissingTarget, id(9)),
            GameProviderSelection.select(game, listOf(ready(3)), PreferredGameProvider(id(3), 1), id(9)))
    }

    @Test fun targetBoundIsEnforcedBeforeSelectingAnyRow() {
        val candidates = (1L..65L).map { ready(it + 10) }
        assertEquals("an oversized target snapshot is refused", refused(ProviderSelection.Reason.InvalidSnapshot),
            GameProviderSelection.select(game, candidates, explicitTargetId = candidates.first().target.targetId))
    }

    @Test fun unsupportedOrUnqualifiedTargetsDoNotBecomeAutomaticChoices() {
        val candidates = listOf(ready(3).copy(supported = false), ready(4).copy(qualified = false))
        assertEquals(refused(ProviderSelection.Reason.Unavailable), GameProviderSelection.select(game, candidates))
        assertEquals(refused(ProviderSelection.Reason.Unavailable), GameProviderSelection.select(game, emptyList()))
    }

    @Test fun providerLocatorMismatchCannotBeConstructed() {
        assertThrows("provider and typed locator must agree", IllegalArgumentException::class.java) {
            target(3).copy(instance = host.copy(kind = GameProviderKind.ANDROID))
        }
    }

    @Test fun moonlightAppNamesStayExactAndNeverBecomeConfigIndexes() {
        val byName = MoonlightApplication.ExactName("Game: Complete Edition")
        assertEquals("Game: Complete Edition", byName.name)
        assertThrows(IllegalArgumentException::class.java) { MoonlightApplication.VerifiedId(0) }
        assertThrows(IllegalArgumentException::class.java) { MoonlightApplication.ExactName(" ") }
    }
}
