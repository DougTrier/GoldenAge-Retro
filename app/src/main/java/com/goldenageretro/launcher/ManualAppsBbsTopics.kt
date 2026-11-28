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
 * Bundled offline help topic bindings for Apps, App sources, Android Home, and Private BBS
 * (IMPLEMENTATION-BASELINE-259; IMP-13.01, IMP-13.08, INV-50).
 *
 * Exposes immutable defensive copies of the topic catalog and each topic's reviewed English task phrases.
 * Contains purely passive data references; performs no system calls, Compose operations, or network activity.
 */
internal object ManualAppsBbsTopics {
    val ALL: List<ManualBundledTopic> = Collections.unmodifiableList(
        listOf(
            ManualBundledTopic(
                id = "manual.apps",
                title = R.string.manual259_apps_title,
                body = R.string.manual259_apps_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "installed apps",
                        "android apps",
                        "app actions",
                        "app info",
                        "uninstall app",
                        "missing app",
                        "refresh apps",
                        "work profile apps"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.app_sources",
                title = R.string.manual259_app_sources_title,
                body = R.string.manual259_app_sources_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "obtainium",
                        "app sources",
                        "install new apps",
                        "github apps",
                        "update apps",
                        "app source address",
                        "untrusted obtainium",
                        "sideload apps"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.android_home",
                title = R.string.manual259_android_home_title,
                body = R.string.manual259_android_home_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "android home",
                        "default launcher",
                        "other launcher",
                        "exit goldenage",
                        "switch home screen",
                        "change default launcher",
                        "home app settings",
                        "leave launcher"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.bbs_start",
                title = R.string.manual259_bbs_start_title,
                body = R.string.manual259_bbs_start_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "private bbs",
                        "turn on bbs",
                        "bbs number",
                        "let friend in",
                        "bbs caller",
                        "bbs off",
                        "sysop",
                        "trusted devices"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.bbs_call",
                title = R.string.manual259_bbs_call_title,
                body = R.string.manual259_bbs_call_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "call a friend",
                        "dial bbs",
                        "connect to bbs",
                        "bbs call waiting",
                        "leave voice message",
                        "bbs busy",
                        "bbs not found",
                        "call status"
                    )
                )
            ),
            ManualBundledTopic(
                id = "manual.bbs_content",
                title = R.string.manual259_bbs_content_title,
                body = R.string.manual259_bbs_content_body,
                phrases = Collections.unmodifiableList(
                    listOf(
                        "bbs chat",
                        "message boards",
                        "shared files",
                        "download bbs files",
                        "voice mail greeting",
                        "private board",
                        "bbs folder",
                        "send file to bbs"
                    )
                )
            )
        )
    )
}
