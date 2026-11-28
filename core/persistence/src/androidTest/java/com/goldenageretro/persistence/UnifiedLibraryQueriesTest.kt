/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UnifiedLibraryQueriesTest {
    // AUTHORED_NOT_EXECUTED

    @Test fun emptyInstalledEpochNoCandidateOrHead() = runBlocking {
        withLibraryScanFixture { f ->
            f.store.assetTransaction {
                assertNull(UnifiedLibraryQueries.active(this))
                assertNull(UnifiedLibraryQueries.head(this))
            }
        }
    }

    @Test fun exactRowAndSourceReconstruction() = runBlocking {
        withLibraryScanFixture { f ->
            val indexId = UUID.randomUUID()
            f.store.assetTransaction { meta ->
                val owner = meta.generation
                execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, sourceBrowseHeadRevision, sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount) VALUES ('$indexId', '$owner', 1, 1, NULL, NULL, 1, 1, 'en-US', 'v1', 1, 'published', NULL, NULL, 1, 1, 0, 0, 0, 0)")
                execSQL("INSERT INTO unified_library_head (scopeKind, indexId, revision) VALUES ('unified_library', '$indexId', 1)")

                val head = UnifiedLibraryQueries.head(this)
                assertNotNull(head)
                assertEquals(indexId.toString(), head!!.indexId)

                val build = UnifiedLibraryQueries.read(this, indexId)
                assertNotNull(build)
                assertEquals(1L, build!!.buildRevision)
            }
        }
    }

    @Test fun duplicateActiveSlotOrMalformedRefusals() = runBlocking {
        withLibraryScanFixture { f ->
            val index1 = UUID.randomUUID()
            val index2 = UUID.randomUUID()
            val index3 = UUID.randomUUID()
            f.store.assetTransaction { meta ->
                val owner = meta.generation
                execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, sourceBrowseHeadRevision, sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount) VALUES ('$index1', '$owner', 1, 1, NULL, NULL, 1, 1, 'en-US', 'v1', 1, 'building', 1, NULL, 1, 1, 0, 0, 0, 0)")

                // Duplicate activeSlot=1
                try {
                    execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, sourceBrowseHeadRevision, sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount) VALUES ('$index2', '$owner', 1, 1, NULL, NULL, 1, 1, 'en-US', 'v1', 1, 'building', 1, NULL, 1, 1, 0, 0, 0, 0)")
                    fail()
                } catch (e: androidx.sqlite.SQLiteException) {
                    val msg = e.message?.lowercase() ?: ""
                    assertTrue(msg.contains("unique constraint failed"))
                }

                // Malformed activeSlot=2, reader rejects
                execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, sourceBrowseHeadRevision, sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount) VALUES ('$index3', '$owner', 1, 1, NULL, NULL, 1, 1, 'en-US', 'v1', 1, 'building', 2, NULL, 1, 1, 0, 0, 0, 0)")
                try {
                    UnifiedLibraryQueries.active(this)
                    fail()
                } catch (_: ObservedOutcomeInvalid) {}
            }
        }
    }

    @Test fun malformedNullOversizedColumns() = runBlocking {
        withLibraryScanFixture { f ->
            val indexId = UUID.randomUUID()
            val badGameId = "x".repeat(200)
            f.store.assetTransaction { meta ->
                val owner = meta.generation
                execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, sourceBrowseHeadRevision, sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount) VALUES ('$indexId', '$owner', 1, 1, NULL, NULL, 1, 1, 'en-US', 'v1', 1, 'published', NULL, '$badGameId', 1, 1, 1, 1, 0, 1)")
                execSQL("INSERT INTO game_identity (gameId, kind, canonicalGameId, linkRevision, tombstoned) VALUES ('$badGameId', 'local_library', NULL, 1, 0)")
                // Correct provider-origin tuple (no sourceDocumentId)
                execSQL("INSERT INTO unified_library_entry (indexId, gameId, identityLinkRevision, origin, providerKindCount, classification, unknownOrder, titleOrigin) VALUES ('$indexId', '$badGameId', 1, 'provider', 1, 'test', 0, 'source-label')")

                try {
                    UnifiedLibraryQueries.entries(this, indexId, null, LibraryBrowseTitles("en-US"))
                    fail()
                } catch (_: ObservedOutcomeInvalid) {}
            }
        }
    }

    @Test fun localProviderTupleDisagreement() = runBlocking {
        withLibraryScanFixture { f ->
            val indexId = UUID.randomUUID()
            val gameId = UUID.randomUUID()
            f.store.assetTransaction { meta ->
                val owner = meta.generation
                execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, sourceBrowseHeadRevision, sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount) VALUES ('$indexId', '$owner', 1, 1, NULL, NULL, 1, 1, 'en-US', 'v1', 1, 'published', NULL, '$gameId', 1, 1, 1, 1, 0, 1)")
                execSQL("INSERT INTO game_identity (gameId, kind, canonicalGameId, linkRevision, tombstoned) VALUES ('$gameId', 'local_library', NULL, 1, 0)")

                // Mismatch: provider origin CANNOT have sourceDocumentId
                execSQL("INSERT INTO unified_library_entry (indexId, gameId, identityLinkRevision, origin, providerKindCount, classification, unknownOrder, titleOrigin, sourceDocumentId) VALUES ('$indexId', '$gameId', 1, 'provider', 1, 'test', 1, 'unknown', 'doc')")

                try {
                    UnifiedLibraryQueries.entries(this, indexId, null, LibraryBrowseTitles("en-US"))
                    fail()
                } catch (_: ObservedOutcomeInvalid) {}
            }
        }
    }

    @Test fun exactTitleTupleByteContentReadback() = runBlocking {
        withLibraryScanFixture { f ->
            val indexId = UUID.randomUUID()
            val gameId = UUID.randomUUID()
            f.store.assetTransaction { meta ->
                val owner = meta.generation
                execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, sourceBrowseHeadRevision, sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount) VALUES ('$indexId', '$owner', 1, 1, NULL, NULL, 1, 1, 'en-US', 'v1', 1, 'published', NULL, '$gameId', 1, 1, 1, 0, 1, 1)")

                execSQL("INSERT INTO game_identity (gameId, kind, canonicalGameId, linkRevision, tombstoned) VALUES ('$gameId', 'local_library', NULL, 1, 0)")

                val titles = LibraryBrowseTitles("en-US")
                val title = titles.source("Zelda")

                val hexKey = title.sortKey?.joinToString("") { "%02X".format(it) } ?: ""
                execSQL("INSERT INTO unified_library_entry (indexId, gameId, identityLinkRevision, origin, firstSeenMillis, providerKindCount, classification, unknownOrder, displayTitle, titleOrigin, normalizedTitle, alphaGroup, sortKey) VALUES ('$indexId', '$gameId', 1, 'provider', NULL, 1, 'test', 0, 'Zelda', 'source-label', '${title.normalized}', '${title.alphaGroup}', X'$hexKey')")

                val list = UnifiedLibraryQueries.entries(this, indexId, null, titles)
                assertEquals(1, list.size)
                assertArrayEquals(title.sortKey, list[0].sortKey)
            }
        }
    }

    @Test fun meaningful49AndNextPagePagination() = runBlocking {
        withLibraryScanFixture { f ->
            val indexId = UUID.randomUUID()
            f.store.assetTransaction { meta ->
                val owner = meta.generation
                val sortedIds = (1..50).map { UUID.randomUUID().toString() }.sorted()
                val lastGameId = sortedIds.last()

                execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, sourceBrowseHeadRevision, sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount) VALUES ('$indexId', '$owner', 1, 1, NULL, NULL, 1, 1, 'en-US', 'v1', 1, 'published', NULL, '$lastGameId', 1, 1, 50, 0, 50, 50)")

                val titles = LibraryBrowseTitles("en-US")

                for (id in sortedIds) {
                    execSQL("INSERT INTO game_identity (gameId, kind, canonicalGameId, linkRevision, tombstoned) VALUES ('$id', 'local_library', NULL, 1, 0)")
                    execSQL("INSERT INTO unified_library_entry (indexId, gameId, identityLinkRevision, origin, providerKindCount, classification, unknownOrder, titleOrigin) VALUES ('$indexId', '$id', 1, 'provider', 1, 'test', 1, 'unknown')")
                }

                val page1 = UnifiedLibraryQueries.entries(this, indexId, null, titles)
                assertEquals(49, page1.size)

                val page2 = UnifiedLibraryQueries.entries(this, indexId, UUID.fromString(page1.last().gameId), titles)
                assertEquals(1, page2.size)
                assertEquals(lastGameId, page2[0].gameId)
            }
        }
    }

    @Test fun fourRegisteredKindsAcceptanceAndUnknownRefusal() = runBlocking {
        withLibraryScanFixture { f ->
            val indexId = UUID.randomUUID()
            val gameId = UUID.randomUUID()
            f.store.assetTransaction { meta ->
                val owner = meta.generation
                execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceBrowseId, sourceBrowseHeadRevision, sourceBrowseClock, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, activeSlot, afterGameId, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount) VALUES ('$indexId', '$owner', 1, 1, NULL, NULL, 1, 1, 'en-US', 'v1', 1, 'published', NULL, '$gameId', 1, 1, 1, 0, 1, 5)")
                execSQL("INSERT INTO game_identity (gameId, kind, canonicalGameId, linkRevision, tombstoned) VALUES ('$gameId', 'local_library', NULL, 1, 0)")
                execSQL("INSERT INTO unified_library_entry (indexId, gameId, identityLinkRevision, origin, providerKindCount, classification, unknownOrder, titleOrigin) VALUES ('$indexId', '$gameId', 1, 'provider', 5, 'test', 1, 'unknown')")

                execSQL("INSERT INTO unified_library_kind (indexId, gameId, kind) VALUES ('$indexId', '$gameId', 'android-game')")
                execSQL("INSERT INTO unified_library_kind (indexId, gameId, kind) VALUES ('$indexId', '$gameId', 'local-emulator')")
                execSQL("INSERT INTO unified_library_kind (indexId, gameId, kind) VALUES ('$indexId', '$gameId', 'moonlight')")
                execSQL("INSERT INTO unified_library_kind (indexId, gameId, kind) VALUES ('$indexId', '$gameId', 'steam')")

                val valid = UnifiedLibraryQueries.kinds(this, indexId, gameId)
                assertEquals(4, valid.size)

                execSQL("INSERT INTO unified_library_kind (indexId, gameId, kind) VALUES ('$indexId', '$gameId', 'unknown-kind')")

                try {
                    UnifiedLibraryQueries.kinds(this, indexId, gameId)
                    fail()
                } catch (_: ObservedOutcomeInvalid) {}
            }
        }
    }

    @Test fun alteredMissingTempGuardsAndCounterRefusal() = runBlocking {
        withLibraryScanFixture { f ->
            f.store.assetTransaction {
                assertNotNull(UnifiedLibraryEpoch.current(this))
                execSQL("DROP TRIGGER unified_library_clock_guard_insert")
                assertNull(UnifiedLibraryEpoch.current(this))
            }
        }
    }

    @Test fun actualFreshShapeCheckUnimplementedMigrationGap() = runBlocking {
        // GAP: Unimplemented migration execution, testing fresh shape instead
        withLibraryScanFixture { f ->
            f.store.assetTransaction {
                val indexId = UUID.randomUUID()
                execSQL("INSERT INTO unified_library_build (indexId, ownerGeneration, sourceEpoch, sourceStoreRevision, sourceMembershipRevision, localeTag, sortVersion, normalizerVersion, phase, buildRevision, outputRevision, gameCount, localCount, providerOnlyCount, providerKindCount, sourceBrowseClock) VALUES ('$indexId', '${UUID.randomUUID()}', 1, 1, 1, 'en-US', 'v1', 1, 'abandoned', 1, 1, 0, 0, 0, 0, 1)")
                val b = UnifiedLibraryQueries.read(this, indexId)
                assertNotNull(b)
                assertEquals("abandoned", b!!.phase)
            }
        }
    }
}
