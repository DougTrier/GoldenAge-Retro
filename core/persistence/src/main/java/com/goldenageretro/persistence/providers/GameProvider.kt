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

private const val MAX_PROVIDER_LABEL = 256
private const val MAX_PACKAGE_NAME = 256
private const val MAX_ACTIVITY_NAME = 512
private const val MAX_APP_NAME = 512
private const val MAX_SHORTCUT_ID = 512
private const val MAX_ITEM_ID = 1024

/** Stable service identity. A new adapter adds a wire ID without changing canonical game identity. */
@JvmInline
value class GameProviderKind(val wire: String) {
    init { require(wire.matches(Regex("[a-z][a-z0-9_.-]{0,63}"))) }

    /** Qualified integrations register their service identity; no generic app-menu provider is registered. */
    companion object {
        val LOCAL = GameProviderKind("local-emulator")
        val ANDROID = GameProviderKind("android-game")
        val MOONLIGHT = GameProviderKind("moonlight")

        /** Steam: the person's owned games, and titles run through GameNative; one source holds both routes. */
        val STEAM = GameProviderKind("steam")

        /** A game shortcut another app published (Moonlight, GameNative, Steam Link, Xbox), kept in Goldenage. */
        val APP_SHORTCUT = GameProviderKind("app-shortcut")
    }
}

/** Host/account/profile boundary. Display names are never keys or credentials. */
data class GameProviderInstance(val instanceId: UUID, val kind: GameProviderKind, val label: String) {
    init { require(label.isNotBlank() && label.length <= MAX_PROVIDER_LABEL) }
}

/** Typed service-owned locator; codecs/adapters, rather than library cards, understand its fields. */
interface GameProviderLocator { val kind: GameProviderKind }

/** Existing local content identity and emulator choice remain under their current owners. */
data class LocalGameLocator(val contentSetId: UUID) : GameProviderLocator {
    override val kind = GameProviderKind.LOCAL
}

/** A public Android launch component in one specific user profile; no raw intent is retained. */
data class AndroidGameLocator(
    val packageName: String, val activityName: String, val userSerial: Long,
) : GameProviderLocator {
    override val kind = GameProviderKind.ANDROID
    init {
        require(packageName.isNotBlank() && packageName.length <= MAX_PACKAGE_NAME)
        require(activityName.isNotBlank() && activityName.length <= MAX_ACTIVITY_NAME)
        require(userSerial >= 0)
    }
}

/**
 * One app's shortcut in one user profile, started only as its app defined it through `LauncherApps.startShortcut`
 * (IMP-30.03). No Intent, URL or argument of the shortcut is kept.
 */
data class AppShortcutLocator(
    val packageName: String, val shortcutId: String, val userSerial: Long,
) : GameProviderLocator {
    override val kind = GameProviderKind.APP_SHORTCUT
    init {
        require(packageName.isNotBlank() && packageName.length <= MAX_PACKAGE_NAME)
        require(shortcutId.isNotEmpty() && shortcutId.length <= MAX_SHORTCUT_ID)
        require(userSerial >= 0)
    }
}

/**
 * A game the person owns on Steam, from the owned-games list kept in one profile (IMP-26.05). It starts through
 * Steam's own `steam://run` link or Steam Link, never through a URL or argument of Goldenage's own.
 */
data class SteamLibraryLocator(val appId: Int, val userSerial: Long) : GameProviderLocator {
    override val kind = GameProviderKind.STEAM
    init {
        require(appId > 0)
        require(userSerial >= 0)
    }
}

/** Sunshine config names are not GameStream numeric IDs. An exact name may need Moonlight's own cached app list. */
data class MoonlightGameLocator(val hostId: UUID, val app: MoonlightApplication) : GameProviderLocator {
    override val kind = GameProviderKind.MOONLIGHT
}

/** Host application identity. Config-list position is never a numeric streaming identity. */
sealed interface MoonlightApplication {
    /** Numeric identity obtained from the authenticated GameStream app list, not Sunshine's config index. */
    data class VerifiedId(val id: Int) : MoonlightApplication {
        init { require(id > 0) }
    }
    /** Exact host application name; qualification must account for Moonlight's own cache lookup. */
    data class ExactName(val name: String) : MoonlightApplication {
        init { require(name.isNotBlank() && name.length <= MAX_APP_NAME) }
    }
}

/** One canonical game may own many service targets. Provider refresh uses instance/item identity, never the label. */
data class GameProviderTarget(
    val targetId: UUID,
    val gameId: UUID,
    val instance: GameProviderInstance,
    val itemId: String,
    val locator: GameProviderLocator,
) {
    init {
        require(itemId.isNotBlank() && itemId.length <= MAX_ITEM_ID)
        require(instance.kind == locator.kind) { "Provider and locator do not match" }
    }
}
