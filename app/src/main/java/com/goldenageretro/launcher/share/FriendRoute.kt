/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.content.Context
import android.net.Uri

/**
 * Share Goldenage's way to a friend who already has Goldenage (IMP-32.17, baseline 1071): this copy's installed file,
 * offered in one of the SYSOP's own file areas on the private BBS, which carries it with its authenticated encryption.
 * Offered by reference through [AppPackageProvider] (never a copy); the BBS measures and hashes it as it does every
 * shared file, and stops offering it once the installed file changes (an update here). Two exact reviewed entries into
 * the BBS module (config/source-policy.json), and nothing else of it is touched.
 */
internal object FriendRoute {
    /** The SYSOP's file areas, (id, name), as the BBS keeps them. Blocking: call off the main thread. */
    fun areas(context: Context): List<Pair<String, String>> =
        com.goldenageretro.bbs.android.AndroidBbs.view(context).areas.map { it.id to it.name }

    /** Offers [uri] in [areaId]; null when offered, else the BBS's reason name. Blocking: it reads the file whole. */
    fun offer(context: Context, areaId: String, uri: Uri): String? =
        (com.goldenageretro.bbs.android.AndroidBbs.share(context, areaId, listOf(uri)).single() as? com.goldenageretro.bbs.android.AndroidBbs.ShareResult.NotShared)?.reason?.name
}
