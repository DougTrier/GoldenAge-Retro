/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorRelationshipReaderTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000260")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)

    @Test fun playlistProducesOrderedOpaqueMembersForTheExistingPlanner() {
        val result = DescriptorRelationshipReader.read(request("#EXTM3U\ndiscs/one.cue\ndiscs/two.cue\n"))

        val parsed = result as DescriptorRelationshipReadResult.Parsed
        assertEquals("playlist", parsed.declaration.descriptorDocumentId)
        assertEquals("disc-one", parsed.declaration.primaryMemberDocumentId)
        assertEquals(listOf("disc-one", "disc-two"), parsed.declaration.members.map { it.documentId })
        assertEquals(
            DescriptorRelationshipPlanResult.Planned(DescriptorRelationshipPlan(receipt, listOf(
                PlannedDescriptorRelationship("playlist", parsed.declaration.descriptorEvidenceHash, "disc-one", listOf(
                    PlannedDescriptorMember(0, "disc-one", "discs/one.cue", parsed.declaration.members[0].evidenceHash),
                    PlannedDescriptorMember(1, "disc-two", "discs/two.cue", parsed.declaration.members[1].evidenceHash),
                )),
            ))),
            DescriptorRelationshipPlanner(receipt, observations()).plan(listOf(parsed.declaration)),
        )
    }

    @Test fun escapingMissingDuplicateAndNonPlaylistInputsRefuse() {
        assertEquals(DescriptorRelationshipReadResult.ReferenceIneligible, DescriptorRelationshipReader.read(request("../one.cue\n")))
        assertEquals(DescriptorRelationshipReadResult.ReferenceIneligible, DescriptorRelationshipReader.read(request("missing.cue\n")))
        assertEquals(DescriptorRelationshipReadResult.ReferenceIneligible, DescriptorRelationshipReader.read(request("discs/one.cue\ndiscs/one.cue\n")))
        assertEquals(DescriptorRelationshipReadResult.UnsupportedFormat, DescriptorRelationshipReader.read(request("discs/one.cue\n", "notes.txt")))
    }

    @Test fun invalidEncodingAndLineBoundRefuseWithoutAnyPlannerOutput() {
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(request(byteArrayOf(0xc3.toByte(), 0x28))))
        assertEquals(DescriptorRelationshipReadResult.LimitReached, DescriptorRelationshipReader.read(request("a".repeat(8_193))))
    }

    @Test fun wrongGenerationOrDuplicateObservationRefusesBeforeParsing() {
        val stale = request("discs/one.cue\n").copy(observations = observations().map { it.copy(generationId = "other") })
        assertEquals(DescriptorRelationshipReadResult.EvidenceIneligible, DescriptorRelationshipReader.read(stale))
        val duplicate = request("discs/one.cue\n").copy(observations = observations() + observations().first())
        assertEquals(DescriptorRelationshipReadResult.EvidenceIneligible, DescriptorRelationshipReader.read(duplicate))
    }

    @Test fun cueRetainsDistinctFilesAndOrderedTracksForTheExistingPlanner() {
        val result = DescriptorRelationshipReader.read(cueRequest(
            "FILE \"discs/game.bin\" BINARY\nTRACK 01 MODE1/2352\nINDEX 01 00:00:00\nTRACK 02 AUDIO\nINDEX 01 02:00:00\nFILE \"discs/audio.bin\" BINARY\nTRACK 03 AUDIO\nINDEX 01 00:00:00\n",
        )) as DescriptorRelationshipReadResult.Parsed

        assertEquals(listOf("game-bin", "audio-bin"), result.declaration.members.map { it.documentId })
        // Fixed v1 fixtures protect durable evidence identity across syntax/resolution separation.
        assertEquals("ba602739a6333827a39ac7639f16542ece22bc2eb3aa4822ff29c6016fd0c948", result.declaration.descriptorEvidenceHash)
        assertEquals(listOf("d29500a86d2e26a7377a6812f2179604787d5a4dad249fadf785443bd3250e56", "58953a8c12aea0b888a208723a271329a8645407e8025da294af677705fdcce4", "e57a646bd1ad4f727ebbb99919fe364aa1fdabe653baf8f9f8db0305bfb2e010"), result.declaration.tracks.map { it.evidenceHash })
        assertEquals(listOf(1, 2, 3), result.declaration.tracks.map { it.trackNumber })
        assertEquals(listOf("game-bin", "game-bin", "audio-bin"), result.declaration.tracks.map { it.memberDocumentId })
        assertEquals(listOf(0L, 9_000L, 0L), result.declaration.tracks.map { it.indexFrames })
        val planned = DescriptorRelationshipPlanner(receipt, cueObservations()).plan(listOf(result.declaration)) as DescriptorRelationshipPlanResult.Planned
        assertEquals(listOf(0, 0, 1), planned.plan.relationships.single().tracks.map { it.memberOrdinal })
    }

    @Test fun cueMalformedUnsafeAndUnsupportedDirectivesRefuseWithoutDeclaration() {
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(cueRequest("TRACK 01 AUDIO\nINDEX 01 00:00:00\n")))
        assertEquals(DescriptorRelationshipReadResult.ReferenceIneligible, DescriptorRelationshipReader.read(cueRequest("FILE \"../game.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n")))
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(cueRequest("FILE \"discs/game.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 00 00:00:00\n")))
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(cueRequest("FILE \"discs/game.bin\" BINARY\nTRACK 01 UNKNOWN\nINDEX 01 00:00:00\n")))
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(cueRequest("FILE \"discs/game.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\nTRACK 01 AUDIO\nINDEX 01 02:00:00\n")))
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(cueRequest("FILE \"discs/game.bin\" BINARY\nFILE \"discs/audio.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n")))
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(cueRequest("FILE \"discs/game.bin\" BINARY\nTRACK 02 AUDIO\nINDEX 01 00:00:00\nTRACK 01 AUDIO\nINDEX 01 02:00:00\n")))
        assertEquals(DescriptorRelationshipReadResult.UnsupportedFormat, DescriptorRelationshipReader.read(cueRequest("SESSION 2\nFILE \"discs/game.bin\" BINARY\nTRACK 01 AUDIO\nINDEX 01 00:00:00\n")))
    }

    @Test fun canonicalGdiRetainsEveryTrackFieldForTheExistingPlanner() {
        val result = DescriptorRelationshipReader.read(gdiRequest(
            "3\n1 0 4 2352 track01.bin 0\n2 756 0 2352 track02.raw 0\n3 45000 4 2048 track03.bin 0\n",
        )) as DescriptorRelationshipReadResult.Parsed

        assertEquals(listOf("track-one", "track-two", "track-three"), result.declaration.members.map { it.documentId })
        assertEquals("79dbb214c24adf690f3bc0b537d0fca6a3b9df7d15c876f6abc1f2958e23d1d2", result.declaration.descriptorEvidenceHash)
        assertEquals(listOf("265d33bf81cc609db332d62441c9e2233ad595cf9d0aaf1b7f799c1a24fa6882", "41ba05c00c8eff33472be079b7891807a31fce96c31069bd9bc1d033b051d209", "63d2ba48297da6bb1ef430572ca2500a616be0bc75f6dc3b061b4494dea0ccfc"), result.declaration.tracks.map { it.evidenceHash })
        assertEquals(listOf("GDI-4-2352", "GDI-0-2352", "GDI-4-2048"), result.declaration.tracks.map { it.mode })
        assertEquals(listOf(0L, 756L, 45_000L), result.declaration.tracks.map { it.indexFrames })
        val planned = DescriptorRelationshipPlanner(receipt, gdiObservations()).plan(listOf(result.declaration)) as DescriptorRelationshipPlanResult.Planned
        assertEquals(listOf(0, 1, 2), planned.plan.relationships.single().tracks.map { it.memberOrdinal })
    }

    @Test fun malformedUnsafeAndNoncanonicalGdiRefuseWithoutDeclaration() {
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(gdiRequest("2\n1 0 4 2352 track01.bin 0\n2 756 4 2352 track02.bin 0\n")))
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(gdiRequest("3\n1 0 4 2352 track01.bin 1\n2 756 0 2352 track02.raw 0\n3 45000 4 2352 track03.bin 0\n")))
        assertEquals(DescriptorRelationshipReadResult.ReferenceIneligible, DescriptorRelationshipReader.read(gdiRequest("3\n1 0 4 2352 ../track01.bin 0\n2 756 0 2352 track02.raw 0\n3 45000 4 2352 track03.bin 0\n")))
        assertEquals(DescriptorRelationshipReadResult.InvalidStructure, DescriptorRelationshipReader.read(gdiRequest("3\n1 0 4 2352 track01.bin 0\n2 756 0 2352 track02.raw 0\n3 45000 0 2352 track03.bin 0\n")))
    }

    private fun request(text: String, name: String = "collection.m3u") = request(text.toByteArray(), name)
    private fun request(bytes: ByteArray, name: String = "collection.m3u") =
        DescriptorReadRequest(receipt, "playlist", bytes, observations(name))
    private fun cueRequest(text: String) = DescriptorReadRequest(receipt, "cue", text.toByteArray(), cueObservations())
    private fun gdiRequest(text: String) = DescriptorReadRequest(receipt, "gdi", text.toByteArray(), gdiObservations())

    private fun observations(playlistName: String = "collection.m3u") = listOf(
        ScanObservationRow(generation.toString(), "folder", null, "vnd.android.document/directory", "library", null, null, null),
        ScanObservationRow(generation.toString(), "playlist", "folder", "audio/x-mpegurl", playlistName, 20, 1, 0),
        ScanObservationRow(generation.toString(), "discs", "folder", "vnd.android.document/directory", "discs", null, null, null),
        ScanObservationRow(generation.toString(), "disc-one", "discs", null, "one.cue", 20, 1, 0),
        ScanObservationRow(generation.toString(), "disc-two", "discs", null, "two.cue", 20, 1, 0),
    )
    private fun cueObservations() = listOf(
        ScanObservationRow(generation.toString(), "folder", null, "vnd.android.document/directory", "library", null, null, null),
        ScanObservationRow(generation.toString(), "cue", "folder", null, "game.cue", 20, 1, 0),
        ScanObservationRow(generation.toString(), "discs", "folder", "vnd.android.document/directory", "discs", null, null, null),
        ScanObservationRow(generation.toString(), "game-bin", "discs", null, "game.bin", 20, 1, 0),
        ScanObservationRow(generation.toString(), "audio-bin", "discs", null, "audio.bin", 20, 1, 0),
    )
    private fun gdiObservations() = listOf(
        ScanObservationRow(generation.toString(), "folder", null, "vnd.android.document/directory", "library", null, null, null),
        ScanObservationRow(generation.toString(), "gdi", "folder", null, "game.gdi", 20, 1, 0),
        ScanObservationRow(generation.toString(), "track-one", "folder", null, "track01.bin", 20, 1, 0),
        ScanObservationRow(generation.toString(), "track-two", "folder", null, "track02.raw", 20, 1, 0),
        ScanObservationRow(generation.toString(), "track-three", "folder", null, "track03.bin", 20, 1, 0),
    )
}
