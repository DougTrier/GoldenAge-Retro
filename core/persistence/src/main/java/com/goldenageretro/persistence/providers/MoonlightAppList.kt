/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.providers

import java.util.Collections
import java.util.UUID

private const val MAX_OBSERVED_LABEL = 512

/**
 * The caller-proved host and the configuration/observation revisions the response was fetched under. The parser only
 * echoes it: response bytes cannot establish host identity, pairing, trust, availability or a current source.
 */
data class MoonlightHostFence(val hostId: UUID, val configurationRevision: Long, val observationRevision: Long) {
    init { require(configurationRevision > 0 && observationRevision > 0) }
}

/**
 * One application the host listed: its GameStream numeric ID and the title it reported, if any. The label is display
 * text only, never identity; a null label cannot erase a durable user label (INV-26/27).
 */
data class MoonlightAppObservation(val appId: Int, val observedLabel: String?) {
    init {
        require(appId > 0)
        require(observedLabel == null || (observedLabel.isNotBlank() && observedLabel.length <= MAX_OBSERVED_LABEL))
    }
}

/**
 * Presence-only observations in response order. Absence is never authoritative, even for a complete empty list: an
 * application missing here is unknown, not removed (INV-02/08/89–96). No canonical game, merge or launch authority.
 */
class MoonlightAppListObservation internal constructor(
    val host: MoonlightHostFence,
    apps: List<MoonlightAppObservation>,
) {
    val apps: List<MoonlightAppObservation> = Collections.unmodifiableList(apps.toList())
    val absenceAuthoritative: Boolean = false
}

/** Why a response was refused as a whole; it carries no server or response text. */
enum class MoonlightAppListRefusal {
    EmptyInput, InputTooLarge, MalformedUtf8, UnsupportedEncoding, DoctypeRejected, MalformedXml, UnreadableInput,
    NamespaceRejected, WrongRoot, StatusMissing, StatusNotOk, NestedField, RepeatedField, UnexpectedText, MissingId,
    MissingTitle, InvalidId, IdTooLong, TitleTooLong, IllegalTitleCharacter, DuplicateId, TooManyApps, TooDeep,
    TooManyElements, TooManyAttributes, AttributeTooLong, EntityResolutionDenied,
}

/** The secure-reader step that could not be installed. Parsing never starts after any of them fails. */
enum class MoonlightXmlSetupStage { Factory, ExternalGeneralEntities, ExternalParameterEntities, LexicalHandler }

/** A parsed application list, a whole-response refusal, or a truthful report that no secure parser is available. */
sealed interface MoonlightAppListResult {
    /** Every listed application was valid; see [MoonlightAppListObservation] for what this does not prove. */
    data class Observed(val observation: MoonlightAppListObservation) : MoonlightAppListResult

    /** Nothing from this response is usable; a previous complete catalog stays as it was. */
    data class Refused(val reason: MoonlightAppListRefusal) : MoonlightAppListResult

    /** The required XML protections could not be installed; there is no unprotected fallback. */
    data class ParserUnavailable(val stage: MoonlightXmlSetupStage) : MoonlightAppListResult
}
