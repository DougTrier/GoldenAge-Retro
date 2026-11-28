/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.util.Collections

/**
 * The bundled Manual's current launcher help topics (baseline 284; IMP-07.04, IMP-28.08, IMP-13.01, IMP-13.08):
 * six passive topics appended after the existing twenty-nine topics. Each binds a stable id to its English title
 * and body resources and to reviewed whole task phrases. Pure data: no Context, Resources, Compose, effect,
 * callback, clock or storage; reading a topic never acts. Both [ALL] and each topic's phrase list are unmodifiable
 * defensive snapshots.
 */
internal object ManualLauncherTopics {
    val ALL: List<ManualBundledTopic> = Collections.unmodifiableList(
        listOf(
            ManualBundledTopic(
                id = "manual.cover_style",
                title = R.string.manual284_cover_style_title,
                body = R.string.manual284_cover_style_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "cover style",
                        "3d box",
                        "cartridge art",
                        "game covers",
                        "flat cover",
                        "box art style",
                        "disc art",
                        "change cover art"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.emulator_capabilities",
                title = R.string.manual284_emulator_capabilities_title,
                body = R.string.manual284_emulator_capabilities_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "emulator choice",
                        "play with",
                        "retroarch cores",
                        "missing core",
                        "verify cores",
                        "recommended emulator",
                        "installed emulators",
                        "core access"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.folder_access",
                title = R.string.manual284_folder_access_title,
                body = R.string.manual284_folder_access_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "game folders",
                        "folder browser",
                        "sd card games",
                        "system picker",
                        "rom directory",
                        "storage access",
                        "choose folder",
                        "add rom folder"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.favorite_jobs",
                title = R.string.manual284_favorite_jobs_title,
                body = R.string.manual284_favorite_jobs_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "favorite games",
                        "add all favorites",
                        "favorite progress",
                        "undo favorites",
                        "resume favorites",
                        "cancel favorite job",
                        "bulk favorites",
                        "add selected favorites"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.voice_input",
                title = R.string.manual284_voice_input_title,
                body = R.string.manual284_voice_input_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "voice search",
                        "microphone permission",
                        "speech recognizer",
                        "voice privacy",
                        "talk button",
                        "voice not working",
                        "offline voice",
                        "hold to talk"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.protected_account",
                title = R.string.manual284_protected_account_title,
                body = R.string.manual284_protected_account_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "screenscraper login",
                        "sign out",
                        "account password",
                        "scraper account",
                        "optional account",
                        "sign in",
                        "account retry",
                        "protected account"
                    )
                )
            )
        )
    )
}
