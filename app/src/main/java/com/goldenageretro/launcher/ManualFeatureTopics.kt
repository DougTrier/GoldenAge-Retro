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
 * Offline help for the pages built in October 2026 (baseline 618): eleven topics appended after the existing
 * thirty-five, so every page has its own topic. Pure data, as [ManualLauncherTopics]: a stable id, the English title
 * and body resources and reviewed whole task phrases; reading a topic never acts.
 */
internal object ManualFeatureTopics {
    private fun topic(id: String, title: Int, body: Int, vararg phrases: String) =
        ManualBundledTopic(id, title, body, Collections.unmodifiableList(phrases.toList()))

    val ALL: List<ManualBundledTopic> = Collections.unmodifiableList(listOf(
        topic("manual.recordings", R.string.manual617_recordings_title, R.string.manual617_recordings_body,
            "record a game", "recordings", "go live", "stream key", "share a clip", "stop recording", "frame rate",
            "recording control"),
        topic("manual.transfer", R.string.manual617_transfer_title, R.string.manual617_transfer_body,
            "file transfer", "copy games from a computer", "start receiving", "pairing code", "certificate fingerprint",
            "received files", "network share", "nas"),
        topic("manual.backup", R.string.manual617_backup_title, R.string.manual617_backup_body,
            "backup", "back up now", "restore", "move to another device", "backup file", "what a backup holds"),
        topic("manual.look", R.string.manual617_appearance_title, R.string.manual617_appearance_body,
            "appearance", "change colours", "change colors", "background picture", "fonts", "text size", "reset look",
            "share a look"),
        topic("manual.achievements", R.string.manual617_achievements_title, R.string.manual617_achievements_body,
            "retroachievements", "achievements", "web api key", "achievement progress", "points"),
        topic("manual.steam", R.string.manual617_steam_title, R.string.manual617_steam_body,
            "steam games", "steam link", "steam id", "pc games", "moonlight", "game shortcuts", "xbox app", "gamenative"),
        topic("manual.custom_source", R.string.manual617_custom_source_title, R.string.manual617_custom_source_body,
            "custom art source", "own art provider", "source definition", "art provider key"),
        topic("manual.panels", R.string.manual617_panels_title, R.string.manual617_panels_body,
            "panels", "continue playing", "recently added", "clock and battery"),
        topic("manual.discover", R.string.manual617_discover_title, R.string.manual617_discover_body,
            "discover", "game releases", "wikidata", "ratings", "find new games"),
        topic("manual.collections", R.string.manual617_collections_title, R.string.manual617_collections_body,
            "collections", "new collection", "add to a collection", "deleted collections"),
        topic("manual.copies", R.string.manual617_copies_title, R.string.manual617_copies_body,
            "keep a copy", "copies of network games", "play offline", "copies folder", "copies limit", "remove a copy"),
        // Share Goldenage (IMP-32.17, baseline 1062), appended.
        topic("manual.share", R.string.share1062_manual_title, R.string.share1062_manual_body,
            "share goldenage", "install on another device", "send the app", "quick share", "save a copy", "share nearby", "qr code",
            "file fingerprint"),
        // BIOS files (baseline 1066), appended.
        topic("manual.bios", R.string.manual1066_bios_title, R.string.manual1066_bios_body,
            "bios files", "bios", "missing bios", "firmware file", "retroarch bios check"),
        // Offline legal/About reading (baseline 1204), appended; existing topics and phrases stay unchanged.
        topic("manual.about", R.string.manual1204_about_title, R.string.manual1204_about_body,
            "about", "licenses", "licences", "credits", "open source"),
        topic("manual.notice", R.string.manual1204_notice_title, R.string.manual1204_notice_body,
            "project notice", "copyright notice"),
        topic("manual.licence_apache", R.string.manual1204_licence_apache_title,
            R.string.manual1204_licence_apache_body,
            "apache license", "apache licence"),
        topic("manual.licence_mpl_one", R.string.manual1204_licence_mpl_one_title,
            R.string.manual1204_licence_mpl_one_body,
            "mozilla public license", "mpl licence"),
        topic("manual.licence_mpl_two", R.string.manual1204_licence_mpl_two_title,
            R.string.manual1204_licence_mpl_two_body,
            "mozilla license part two", "mpl licence part two"),
        topic("manual.licence_androidx", R.string.manual1204_licence_androidx_title,
            R.string.manual1204_licence_androidx_body,
            "androidx licence", "androidx license"),
        topic("manual.licence_monoton", R.string.manual1204_licence_monoton_title,
            R.string.manual1204_licence_monoton_body,
            "monoton font licence"),
        topic("manual.licence_selawik", R.string.manual1204_licence_selawik_title,
            R.string.manual1204_licence_selawik_body,
            "selawik font licence"),
        topic("manual.licence_vt", R.string.manual1204_licence_vt_title, R.string.manual1204_licence_vt_body,
            "vt323 font licence"),
        topic("manual.sound_credits", R.string.manual1204_sound_credits_title, R.string.manual1204_sound_credits_body,
            "bbs sound credits", "dial up sound licence"),
        topic("manual.third_party", R.string.manual1204_third_party_title, R.string.manual1204_third_party_body,
            "third party notices", "runtime licences", "sqlite licence", "bios data credits"),
        topic("manual.historical_data", R.string.manual1204_historical_data_title,
            R.string.manual1204_historical_data_body,
            "historical data notices", "madb", "gacn", "musicbrainz", "wikidata", "gamedb"),
        // Random game (baseline 1229), appended after the existing topics.
        topic("manual.random_game", R.string.manual1229_random_title, R.string.manual1229_random_body,
            "random game", "slot machine", "spin the reels", "pick a game", "systems on the reels"),
        // The Hop & Network Music Libraries (build 42, Astra R09), appended after existing topics.
        topic("manual.the_hop", R.string.hop_manual_title, R.string.hop_manual_body,
            "the hop", "record player", "vinyl", "turntable", "cd player", "cassette", "music folder",
            "music controls", "music edition", "pocket watch", "network music", "online album art", "scrape art", "offline music"),
    ))
}
