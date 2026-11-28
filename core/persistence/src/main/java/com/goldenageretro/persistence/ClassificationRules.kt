/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * Classifier rule set 1, as data. DOC-18.03 freezes this table; nothing here decides anything.
 *
 * The rules are shipped with a reviewed application version and cannot download or execute parser
 * code. Each carries a stable id and version so a later rule version can schedule bounded
 * re-evaluation of the observations it affects, rather than rehashing a whole library or
 * overwriting a choice the user made.
 *
 * The single most important property of this table is what it may **not** conclude. A suffix match
 * suggests candidates and never establishes a platform — *even when the table lists exactly one*.
 * A filename is untrusted text that anyone can write, so treating `.nes` as proof would let the
 * name of a file decide how its bytes are interpreted. Only a validated reader, an explicit
 * mapping, or local identity evidence may resolve; see [AutomaticClassification].
 */
internal enum class ClassificationFamily {
    /** Cartridge and handheld dumps. A reader may narrow these; the suffix alone may not. */
    CartridgeHint,

    /** Shared raw and disc formats. Structure alone never selects a console. */
    SharedContainer,

    /** Container formats whose recognition is separate from platform recognition. */
    WrappedContainer,

    /** Descriptors naming one content set, not one game per track. */
    Descriptor,

    /** Ordered playlists. A playlist alone does not prove its entries are one game. */
    Playlist,

    /** Archives, which may hold several games and several platforms. */
    Archive,
}

/**
 * One rule. [candidatePlatformIds] are *candidates*, never a conclusion.
 *
 * [requiresValidatedReader] is true for every family here, and is kept explicit rather than
 * implied: the table is data, and a future rule that could resolve without a reader would have to
 * say so in the row where a reviewer reads it.
 */
internal data class ClassificationRule(
    val ruleId: String,
    val ruleVersion: String,
    val suffix: String,
    val family: ClassificationFamily,
    val candidatePlatformIds: List<String>,
    val requiresValidatedReader: Boolean = true,
)

internal object ClassificationRules {
    const val RULE_SET_VERSION: String = "1"

    /** Longest plausible name considered for suffix comparison. Hostile names are bounded (INV-09). */
    const val MAX_COMPARISON_LENGTH: Int = 512

    /**
     * The representative suffixes DOC-18.03 tabulates. Explicitly **not** an exhaustive release
     * support list; adding one is a bounded rule/version review with fixtures, not an edit here.
     */
    val TABLE: List<ClassificationRule> = listOf(
        rule("cartridge.nes", ".nes", ClassificationFamily.CartridgeHint, "nes"),
        rule("cartridge.gb", ".gb", ClassificationFamily.CartridgeHint, "gameboy"),
        rule("cartridge.gbc", ".gbc", ClassificationFamily.CartridgeHint, "gameboy-color"),
        rule("cartridge.gba", ".gba", ClassificationFamily.CartridgeHint, "gameboy-advance"),
        rule("cartridge.n64", ".n64", ClassificationFamily.CartridgeHint, "nintendo-64"),
        rule("cartridge.z64", ".z64", ClassificationFamily.CartridgeHint, "nintendo-64"),
        rule("cartridge.v64", ".v64", ClassificationFamily.CartridgeHint, "nintendo-64"),
        rule("cartridge.sfc", ".sfc", ClassificationFamily.CartridgeHint, "super-nintendo"),
        rule("cartridge.smc", ".smc", ClassificationFamily.CartridgeHint, "super-nintendo"),
        // Two platforms share this suffix, which is the ordinary case rather than the exception.
        rule("cartridge.md", ".md", ClassificationFamily.CartridgeHint, "mega-drive", "genesis"),
        rule("cartridge.gen", ".gen", ClassificationFamily.CartridgeHint, "mega-drive", "genesis"),
        rule("shared.bin", ".bin", ClassificationFamily.SharedContainer),
        rule("shared.iso", ".iso", ClassificationFamily.SharedContainer),
        rule("shared.img", ".img", ClassificationFamily.SharedContainer),
        rule("container.chd", ".chd", ClassificationFamily.WrappedContainer),
        rule("container.cso", ".cso", ClassificationFamily.WrappedContainer),
        rule("container.pbp", ".pbp", ClassificationFamily.WrappedContainer),
        rule("descriptor.cue", ".cue", ClassificationFamily.Descriptor),
        rule("descriptor.gdi", ".gdi", ClassificationFamily.Descriptor),
        rule("playlist.m3u", ".m3u", ClassificationFamily.Playlist),
        rule("playlist.m3u8", ".m3u8", ClassificationFamily.Playlist),
        rule("archive.zip", ".zip", ClassificationFamily.Archive),
        rule("archive.7z", ".7z", ClassificationFamily.Archive),
        rule("archive.rar", ".rar", ClassificationFamily.Archive),
    )

    private fun rule(
        id: String,
        suffix: String,
        family: ClassificationFamily,
        vararg platforms: String,
    ) = ClassificationRule(id, RULE_SET_VERSION, suffix, family, platforms.toList())

    /**
     * The longest known suffix of [name], or null when none is known.
     *
     * Case-insensitive and computed on a **separate comparison value**: the original name is never
     * altered, because it is the user's filename and the thing shown back to them. Longest-first
     * matters for real names — `disc.m3u8` ends with a known `.m3u` too, and resolving it as the
     * shorter rule would read a strict-UTF-8 playlist under the looser reader.
     *
     * An unknown suffix returns null, which is a discoverable observation rather than a reason to
     * discard the file.
     */
    fun match(name: String): ClassificationRule? {
        if (name.isEmpty() || name.length > MAX_COMPARISON_LENGTH) return null
        val comparison = name.lowercase()
        return TABLE
            .filter { comparison.endsWith(it.suffix) }
            .maxByOrNull { it.suffix.length }
    }
}
