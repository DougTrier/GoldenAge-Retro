/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher;

/** Platform-only cleanup access for the separately optimized identity-test APK. */
final class SQLiteIdentityResources {
    private SQLiteIdentityResources() { }

    /** Retains the primary error and ignores self-suppression, matching the resource-scope contract. */
    static void suppress(Throwable primary, Throwable secondary) {
        if (primary != secondary) primary.addSuppressed(secondary);
    }

    static Throwable[] suppressed(Throwable primary) {
        return primary.getSuppressed();
    }
}
