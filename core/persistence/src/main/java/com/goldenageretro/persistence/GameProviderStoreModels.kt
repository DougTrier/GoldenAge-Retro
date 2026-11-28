/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderLocator
import com.goldenageretro.persistence.providers.GameProviderTarget
import java.util.Collections
import java.util.UUID

/** Explicit addressed intent; discovery observations never grant configuration, choice or launch authority. */
data class GameProviderCommand(val generation: UUID, val epoch: Long, val operationId: UUID,
    val committedAtMillis: Long, val action: ProviderAction)

/** The one change a provider command asks for. */
sealed interface ProviderAction {
    /** Atomic canonical birth or presence-only reaffirmation of one exact provider game group. */
    data class Admit(val instanceId: UUID, val configurationRevision: Long, val gameId: UUID,
        val gameItemId: String, val expectedBindingRevision: Long, val identityLinkRevision: Long,
        val targets: List<ProviderBirthTarget>) : ProviderAction
    data class Configure(val instance: GameProviderInstance, val expectedRevision: Long) : ProviderAction
    data class Observe(val instanceId: UUID, val configurationRevision: Long,
        val observations: List<ProviderObservation>) : ProviderAction
    data class Choose(val gameId: UUID, val identityLinkRevision: Long, val targetId: UUID?,
        val expectedRevision: Long) : ProviderAction
}

/** The caller's exact canonical identity and observation CAS; labels never identify or merge games. */
data class ProviderObservation(val targetId: UUID, val gameId: UUID, val identityLinkRevision: Long,
    val itemId: String, val observedLabel: String, val locator: GameProviderLocator,
    val expectedObservationRevision: Long)

/** Which kind of provider change a receipt answers, by its stored [wire] name. */
enum class ProviderActionKind(val wire: String) { CONFIGURE("configure"), OBSERVE("observe"), CHOOSE("choose"), ADMIT("admit") }

/** Only Durable proves a committed command; stored catalog presence does not prove availability or gameplay. */
sealed interface ProviderWrite {
    data class Durable(val operationId: UUID, val revision: Long, val kind: ProviderActionKind) : ProviderWrite
    data class Conflict(val actualRevision: Long) : ProviderWrite
    data object InvalidCommand : ProviderWrite
    data object WrongGeneration : ProviderWrite
    data object OutcomeExpired : ProviderWrite
    data object OperationIdReused : ProviderWrite
    data object IdentityChanged : ProviderWrite
    data object OwnershipChanged : ProviderWrite
    data object KindChanged : ProviderWrite
    data object NotFound : ProviderWrite
    data object Capacity : ProviderWrite
    data object RevisionExhausted : ProviderWrite
}

/** Conservative admission bounds, not qualified throughput or resource measurements. */
internal object ProviderStoreLimits {
    const val MAX_INSTANCES = 1024L
    const val MAX_TARGETS = 100_000L
    const val MAX_GAME_TARGETS = 128L
    const val MAX_OBSERVATIONS = 64
    const val PAGE_SIZE = 48
    const val MAX_LABEL_POINTS = 256
    const val MAX_LABEL_BYTES = 1024
    const val MAX_ITEM_POINTS = 1024
    const val MAX_ITEM_BYTES = 4096
    const val MAX_LOCATOR_BYTES = 4096
    const val RECEIPT_BYTES = 256L
}

/** Frozen before writer admission. Neither a caller list nor a locator byte buffer is retained. */
internal class FrozenProviderCommand(val generation: UUID, val epoch: Long, val operationId: UUID,
    val committedAtMillis: Long, val action: FrozenProviderAction, val digest: String)

internal sealed interface FrozenProviderAction {
    val kind: ProviderActionKind
    class Admit(val instanceId: UUID, val configurationRevision: Long, val gameId: UUID,
        val gameItemId: String, val expectedBindingRevision: Long, val identityLinkRevision: Long,
        observations: List<FrozenProviderObservation>) : FrozenProviderAction {
        override val kind = ProviderActionKind.ADMIT
        val observations: List<FrozenProviderObservation> = Collections.unmodifiableList(ArrayList(observations))
    }
    class Configure(val instance: GameProviderInstance, val expectedRevision: Long) : FrozenProviderAction {
        override val kind = ProviderActionKind.CONFIGURE
    }
    class Observe(val instanceId: UUID, val configurationRevision: Long,
        observations: List<FrozenProviderObservation>) : FrozenProviderAction {
        override val kind = ProviderActionKind.OBSERVE
        val observations: List<FrozenProviderObservation> = Collections.unmodifiableList(ArrayList(observations))
    }
    class Choose(val gameId: UUID, val identityLinkRevision: Long, val targetId: UUID?,
        val expectedRevision: Long) : FrozenProviderAction {
        override val kind = ProviderActionKind.CHOOSE
    }
}

/** Already registered encoded locator bytes; every access supplies a defensive copy to the admitted transaction. */
internal class FrozenProviderObservation(val targetId: UUID, val gameId: UUID, val identityLinkRevision: Long,
    val itemId: String, val observedLabel: String, locatorBytes: ByteArray, val locatorDigest: String,
    val expectedObservationRevision: Long) {
    private val bytes = locatorBytes.copyOf()
    fun locatorBytes(): ByteArray = bytes.copyOf()
}

/** A coherent read stamp grants neither mutation nor external handoff; unrelated writes invalidate a next page. */
data class ProviderReadStamp(val generation: UUID, val epoch: Long, val storeRevision: Long)
/** One configured provider, at its configuration revision. */
data class ProviderInstanceView(val instance: GameProviderInstance, val configurationRevision: Long)
/** Where the next page of configured providers starts, at one read stamp. */
data class ProviderInstanceCursor(val stamp: ProviderReadStamp, val afterInstanceId: UUID)
/** Where the next page of a game's provider targets starts, at one read stamp. */
data class ProviderTargetCursor(val stamp: ProviderReadStamp, val gameId: UUID, val afterTargetId: UUID)
/** One provider target for a game, with the label the provider last showed. */
data class ProviderTargetView(val target: GameProviderTarget, val observedLabel: String,
    val configurationRevision: Long, val observationRevision: Long)
/** The provider target the person chose for a game, at one read stamp. */
data class ProviderPreferenceView(val stamp: ProviderReadStamp, val gameId: UUID, val targetId: UUID?,
    val identityLinkRevision: Long, val currentIdentityLinkRevision: Long?, val choiceRevision: Long)

/** One page of configured providers, or Changed when the store moved on since its stamp. */
sealed interface ProviderInstancesRead {
    class Ready(val stamp: ProviderReadStamp, items: List<ProviderInstanceView>,
        val next: ProviderInstanceCursor?) : ProviderInstancesRead {
        val items: List<ProviderInstanceView> = Collections.unmodifiableList(ArrayList(items))
        init { require(items.size <= ProviderStoreLimits.PAGE_SIZE) }
    }
    data object Changed : ProviderInstancesRead
}

/** Retained targets remain visible independently from the game's current canonical-link eligibility. */
sealed interface ProviderTargetsRead {
    class Ready(val stamp: ProviderReadStamp, val gameId: UUID, val currentIdentityLinkRevision: Long?,
        items: List<ProviderTargetView>, val next: ProviderTargetCursor?) : ProviderTargetsRead {
        val items: List<ProviderTargetView> = Collections.unmodifiableList(ArrayList(items))
        init { require(items.size <= ProviderStoreLimits.PAGE_SIZE) }
    }
    data object Changed : ProviderTargetsRead
}

/** The person's provider choice for a game, or its absence. */
sealed interface ProviderPreferenceRead {
    data class Absent(val stamp: ProviderReadStamp, val gameId: UUID,
        val currentIdentityLinkRevision: Long?) : ProviderPreferenceRead
    data class Ready(val view: ProviderPreferenceView) : ProviderPreferenceRead
}

/** One positively observed exact provider target; title and source-group identity remain separate. */
data class ProviderBirthTarget(val targetId: UUID, val itemId: String, val observedLabel: String,
    val locator: GameProviderLocator, val expectedObservationRevision: Long)

/** Retained source membership; a nullable current link describes eligibility, never availability. */
data class ProviderBindingView(val instanceId: UUID, val gameItemId: String, val gameId: UUID,
    val bindingRevision: Long, val firstSeenMillis: Long, val birthRevision: Long,
    val currentIdentityLinkRevision: Long?)

/** Where the next page of a provider's games starts, at one read stamp. */
data class ProviderBindingCursor(val stamp: ProviderReadStamp, val instanceId: UUID, val afterGameItemId: String)

/** One page of a provider's games, or Changed when the store moved on since its stamp. */
sealed interface ProviderBindingsRead {
    class Ready(val stamp: ProviderReadStamp, val instanceId: UUID, items: List<ProviderBindingView>,
        val next: ProviderBindingCursor?) : ProviderBindingsRead {
        val items: List<ProviderBindingView> = Collections.unmodifiableList(ArrayList(items))
        init { require(items.size <= ProviderStoreLimits.PAGE_SIZE) }
    }
    data object Changed : ProviderBindingsRead
}

/** One provider game's binding, or its absence. */
sealed interface ProviderBindingRead {
    data class Absent(val stamp: ProviderReadStamp, val instanceId: UUID, val gameItemId: String) : ProviderBindingRead
    data class Ready(val stamp: ProviderReadStamp, val binding: ProviderBindingView) : ProviderBindingRead
}

/** One exact configured source at a coherent stamp; absence never means an empty catalog. */
sealed interface ProviderInstanceRead {
    data class Absent(val stamp: ProviderReadStamp, val instanceId: UUID) : ProviderInstanceRead
    data class Ready(val stamp: ProviderReadStamp, val view: ProviderInstanceView) : ProviderInstanceRead
}
