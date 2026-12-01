/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

import java.net.URI

/** The same bounded public routing set for the app and live checks; every route remains untrusted. */
object PublicBbsRelays {
    val uris: List<URI> = listOf(
        URI("wss://relay.nostr.net/"),
        URI("wss://relay.snort.social/"),
        // Retain reachable earlier routes so older clients still have routes in common.
        URI("wss://nos.lol/"),
        URI("wss://relay.primal.net/"),
    )
}
