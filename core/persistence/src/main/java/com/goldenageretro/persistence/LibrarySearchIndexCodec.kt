/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.GameProviderKind
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

/** Serializes the exact presentation fields and durable genre decisions that participate in search. */
internal object LibrarySearchIndexCodec {
    const val MAX_ROW_BYTES = 16 * 1024
    private const val MAX_TITLE_LENGTH = 4_096
    private const val MAX_PLATFORM_LENGTH = 256
    private const val MAX_PROVIDER_KINDS = 16

    private const val NO_GENRE = 0
    private const val USER_GENRE = 1
    private const val SOURCE_GENRE = 2

    fun encode(entry: LibrarySearchIndex.Entry): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { output ->
            output.writeGame(entry.game)
            output.writeResolution(entry.game.gameId, entry.resolution)
        }
        return buffer.toByteArray().also { check(it.size <= MAX_ROW_BYTES) }
    }

    fun decode(payload: ByteArray): LibrarySearchIndex.Entry {
        check(payload.size in 1..MAX_ROW_BYTES)
        return DataInputStream(ByteArrayInputStream(payload)).use { input ->
            val game = input.readGame()
            val resolution = input.readResolution(game.gameId)
            check(input.read() == -1)
            LibrarySearchIndex.Entry(game, resolution)
        }
    }

    private fun DataOutputStream.writeGame(game: LibraryGamePreview) {
        writeLong(game.gameId.mostSignificantBits)
        writeLong(game.gameId.leastSignificantBits)
        writeOptionalText(game.platformId, MAX_PLATFORM_LENGTH)
        writeOptionalText(game.title, MAX_TITLE_LENGTH)
        writeUTF(game.titleSource.name)
        writeBoolean(game.unavailable)
        writeChoice(game.favorite)
        writeChoice(game.hidden)
        writeLong(game.favoriteRevision)
        writeLong(game.hiddenRevision)
        writeLong(game.identityLinkRevision)
        writeBoolean(game.editable)
        writeBoolean(game.hasCurrentLocalSource)
        check(game.providerKinds.size <= MAX_PROVIDER_KINDS)
        writeByte(game.providerKinds.size)
        for (kind in game.providerKinds) writeUTF(kind.wire)
    }

    private fun DataInputStream.readGame(): LibraryGamePreview = LibraryGamePreview(
        gameId = UUID(readLong(), readLong()),
        platformId = readOptionalText(MAX_PLATFORM_LENGTH),
        title = readOptionalText(MAX_TITLE_LENGTH),
        titleSource = LibraryTitleSource.valueOf(readUTF()),
        unavailable = readFlag(),
        favorite = readChoice(),
        hidden = readChoice(),
        favoriteRevision = readLong(),
        hiddenRevision = readLong(),
        identityLinkRevision = readLong(),
        editable = readFlag(),
        hasCurrentLocalSource = readFlag(),
        providerKinds = List(readUnsignedByte().also { check(it <= MAX_PROVIDER_KINDS) }) {
            GameProviderKind(readUTF())
        },
    )

    private fun DataOutputStream.writeResolution(id: UUID, resolution: GenreProvenance.Resolution) {
        when (resolution) {
            GenreProvenance.Resolution.None -> writeByte(NO_GENRE)
            is GenreProvenance.Resolution.Unavailable -> error("An unavailable genre decision cannot be indexed")
            is GenreProvenance.Resolution.Resolved -> {
                check(resolution.gameId == id.toString() && resolution.genreIds.size <= GenreWords.IDS.size)
                val provenance = resolution.provenance
                writeByte(if (provenance is GenreProvenance.Provenance.User) USER_GENRE else SOURCE_GENRE)
                writeLong(provenance.revision)
                writeLong(provenance.atMillis)
                writeByte(resolution.genreIds.size)
                for (genre in resolution.genreIds.sorted()) {
                    check(genre in GenreWords.IDS)
                    writeUTF(genre)
                }
                if (provenance is GenreProvenance.Provenance.Source) {
                    check(provenance.sourceId != VerifiedGenrePack.SOURCE_ID)
                    writeUTF(provenance.sourceId)
                    writeLong(provenance.epoch)
                }
            }
        }
    }

    private fun DataInputStream.readResolution(id: UUID): GenreProvenance.Resolution {
        val kind = readUnsignedByte()
        if (kind == NO_GENRE) return GenreProvenance.Resolution.None
        check(kind == USER_GENRE || kind == SOURCE_GENRE)
        val revision = readLong()
        val atMillis = readLong()
        val genres = List(readUnsignedByte().also { check(it <= GenreWords.IDS.size) }) { readUTF() }
        val key = id.toString()
        val result = if (kind == USER_GENRE) {
            val user = GenreProvenance.UserGenres(key, GenreWords.VERSION, genres, revision, atMillis)
            GenreProvenance.resolve(key, user, emptyList(), emptyList())
        } else {
            val sourceId = readUTF()
            val epoch = readLong()
            check(sourceId != VerifiedGenrePack.SOURCE_ID)
            val source = GenreProvenance.SourceGenres(sourceId, epoch, key, GenreWords.VERSION, genres, revision, atMillis)
            GenreProvenance.resolve(key, null, listOf(source), listOf(GenreProvenance.SourceAuthorization(sourceId, epoch)))
        }
        check(result is GenreProvenance.Resolution.Resolved)
        return result
    }

    private fun DataOutputStream.writeOptionalText(text: String?, maxLength: Int) {
        writeBoolean(text != null)
        if (text != null) {
            check(text.length <= maxLength)
            writeUTF(text)
        }
    }

    private fun DataInputStream.readOptionalText(maxLength: Int): String? =
        if (readFlag()) readUTF().also { check(it.length <= maxLength) } else null

    private fun DataOutputStream.writeChoice(value: Boolean?) = writeByte(when (value) {
        null -> 0
        false -> 1
        true -> 2
    })

    private fun DataInputStream.readChoice(): Boolean? = when (readUnsignedByte()) {
        0 -> null
        1 -> false
        2 -> true
        else -> error("Invalid choice in the search index")
    }

    private fun DataInputStream.readFlag(): Boolean = when (readUnsignedByte()) {
        0 -> false
        1 -> true
        else -> error("Invalid flag in the search index")
    }
}
