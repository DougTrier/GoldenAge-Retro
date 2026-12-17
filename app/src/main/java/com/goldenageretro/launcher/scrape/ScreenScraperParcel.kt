/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.os.Parcel
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.persistence.ScreenScraperGenreMap

/** Fixed typed wire schema; no provider JSON, exception message, class loader or arbitrary object crosses Binder. */
internal object ScreenScraperParcel {
    const val DESCRIPTOR = "com.goldenageretro.screenscraper.v1"
    const val MAX_PARCEL = 64 * 1024
    const val ACCOUNT = 1
    const val INFRASTRUCTURE = 2
    const val GAME = 3
    const val MEDIA = 4
    const val CLEAR = 5

    fun text(parcel: Parcel, max: Int = 8192): String =
        checkNotNull(parcel.readString()).also { check(it.length <= max) }
    fun optional(parcel: Parcel, max: Int = 8192): String? = parcel.readString()?.also { check(it.length <= max) }
    fun login(parcel: Parcel): ScraperLogin.Saved? = when (parcel.readInt()) {
        0 -> null
        1 -> ScraperLogin.Saved(text(parcel, 1024), text(parcel, 1024))
        else -> error("invalid login marker")
    }
    fun login(parcel: Parcel, saved: ScraperLogin.Saved?) {
        parcel.writeInt(if (saved == null) 0 else 1)
        saved?.let { parcel.writeString(it.user); parcel.writeString(it.password) }
    }

    fun <T> result(out: Parcel, result: ScraperResult<T>, value: (T) -> Unit) {
        when (result) {
            is ScraperResult.Ok -> { out.writeInt(0); value(result.value) }
            ScraperResult.WrongLogin -> out.writeInt(1)
            ScraperResult.NotFound -> out.writeInt(2)
            is ScraperResult.Refused -> { out.writeInt(3); out.writeInt(result.code); out.writeString(result.message) }
            is ScraperResult.Unreachable -> { out.writeInt(4); out.writeString(result.reason) }
            is ScraperResult.Paused -> { out.writeInt(5); out.writeLong(result.untilMillis) }
            ScraperResult.NotInThisBuild -> out.writeInt(6)
            ScraperResult.CredentialsUnavailable -> out.writeInt(7)
        }
    }
    fun <T> result(input: Parcel, value: () -> T): ScraperResult<T> = when (input.readInt()) {
        0 -> ScraperResult.Ok(value())
        1 -> ScraperResult.WrongLogin
        2 -> ScraperResult.NotFound
        3 -> ScraperResult.Refused(input.readInt(), text(input, 200))
        4 -> ScraperResult.Unreachable(text(input, 200))
        5 -> ScraperResult.Paused(input.readLong())
        6 -> ScraperResult.NotInThisBuild
        7 -> ScraperResult.CredentialsUnavailable
        else -> error("invalid result marker")
    }

    fun account(out: Parcel, value: ScraperAccount) {
        out.writeString(value.name)
        listOf(value.level, value.contributions, value.requestsToday, value.maxRequestsPerDay, value.failedToday,
            value.maxFailedPerDay, value.maxPerMinute, value.maxThreads,
                value.maxDownloadKbps).forEach { out.writeString(it?.toString()) }
        out.writeString(value.lastVisit); out.writeString(value.region)
    }
    fun account(input: Parcel): ScraperAccount {
        val name = text(input, 1024)
        val numbers = List(9) { optional(input, 16)?.toInt() }
        return ScraperAccount(name, numbers[0], numbers[1], numbers[2], numbers[3], numbers[4], numbers[5],
            numbers[6], numbers[7], numbers[8], optional(input, 1024), optional(input, 1024))
    }

    fun game(out: Parcel, game: ScrapedGame, references: ScreenScraperMediaReferences) {
        listOf(game.id, game.title, game.description, game.year, game.publisher).forEach(out::writeString)
        out.writeInt(game.media.size)
        for ((kind, file) in game.media) {
            out.writeString(kind.name); out.writeString(references.seal(file.url))
            out.writeString(file.size?.toString()); out.writeString(file.format)
        }
        when (val genres = game.genres) {
            ScreenScraperGenreMap.Observation.Absent -> out.writeInt(0)
            is ScreenScraperGenreMap.Observation.Complete -> {
                out.writeInt(1); out.writeInt(genres.sourceIds.size); genres.sourceIds.forEach(out::writeInt)
            }
            is ScreenScraperGenreMap.Observation.Rejected -> { out.writeInt(2); out.writeString(genres.reason.name) }
        }
    }
    fun game(input: Parcel): ScrapedGame {
        val id = optional(input); val title = optional(input); val description = optional(input, 32768)
        val year = ScrapedGame.cleanYear(optional(input)); val publisher = optional(input)
        val count = input.readInt(); check(count in 0..MediaKind.entries.size)
        val files = linkedMapOf<MediaKind, ScrapedFile>()
        repeat(count) {
            val kind = MediaKind.valueOf(text(input, 32)); check(kind !in files)
            files[kind] = ScrapedFile(text(input, ScreenScraperMediaReferences.MAX_REFERENCE), optional(input,
                24)?.toLong(), optional(input, 32))
        }
        val genres = when (input.readInt()) {
            0 -> ScreenScraperGenreMap.Observation.Absent
            1 -> { val size = input.readInt(); check(size in 0..ScreenScraperGenreMap.MAX_ENTRIES)
                ScreenScraperGenreMap.map(List(size) { input.readInt() }) }
            2 -> ScreenScraperGenreMap.Observation.Rejected(ScreenScraperGenreMap.Reason.valueOf(text(input, 32)))
            else -> error("invalid genre marker")
        }
        return ScrapedGame(id, title, description, year, publisher, files, genres)
    }
}
