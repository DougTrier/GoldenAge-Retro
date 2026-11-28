/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.security.MessageDigest
import kotlinx.coroutines.async
import java.util.UUID

/**
 * Settings → Library → Needs review and Ignored files (WF-04, IMPLEMENTATION-BASELINE-24). Reading never assigns;
 * choices go through the append-only mapping history and take effect at the next ordinary scan and publication.
 */
class NeedsReviewService private constructor(private val store: DurableStore) {

    /** A system the user can choose; [displayName] comes from the shipped platform table. */
    data class System(val platformId: String, val displayName: String)

    data class File(val gameId: String, val documentId: String, val name: String?, val rootId: String,
        /**
         * The systems this file's own contents still fit when they narrowed it without deciding (INV-805): a disc that
         * is PlayStation or PlayStation 2, a GD-ROM that is Dreamcast or NAOMI. Empty when nothing narrowed it.
         */
        val fits: List<System> = emptyList())

    enum class Kind { Unresolved, Disputed, Mismatch }

    /**
     * Files sharing one decision. For [Kind.Unresolved] [key] is the lower-case extension ("" when none); for the other
     * kinds it is the platform in effect. [likelySystems] come from the shipped table only, never a guess.
     */
    data class Group(val kind: Kind, val rootId: String, val folderDocumentId: String?, val key: String,
        val files: List<File>, val likelySystems: List<System>,
        /** The folder's provider name ("Downloads"), or null when it could not be read. */
        val folderName: String? = null,
        /** The system the folder's name means, for folder mismatches ("your Handheld folder"). */
        val folderSystem: System? = null,
        /** For header disagreements: the systems the files' headers prove (baseline 25). */
        val headerSystems: List<System> = emptyList())

    /** Ignored non-game files by why they were ignored (baseline 19); [reason] is a stable name for the UI's wording. */
    data class IgnoredGroup(val reason: String, val files: List<File>, val extensions: List<String>)

    data class Snapshot(val unresolved: List<Group>, val disputed: List<Group>, val mismatched: List<Group>,
        val ignored: List<IgnoredGroup>) {
        val unresolvedCount: Int get() = unresolved.sumOf { it.files.size }
        val disputedCount: Int get() = disputed.sumOf { it.files.size }
        val mismatchCount: Int get() = mismatched.sumOf { it.files.size }
        val ignoredCount: Int get() = ignored.sumOf { it.files.size }
        /** "Nothing needs review" only when all three review counts are exactly zero (WF-04 Empty). */
        val empty: Boolean get() = unresolvedCount == 0 && disputedCount == 0 && mismatchCount == 0
    }

    sealed interface Load {
        data class Ready(val snapshot: Snapshot) : Load
        /** No library has been published yet: scan first. */
        data object NoLibrary : Load
        data object Unavailable : Load
    }

    /**
     * Proof of what one action wrote, for Undo: each mapping with the platform it replaced (null: nothing was chosen),
     * and each "Keep" acknowledgement (baseline 25).
     */
    class Choice internal constructor(internal val mappings: List<Pair<ManualMappingRecord, String?>>,
        internal val acks: List<MappingDisputeAckRow> = emptyList()) {
        internal constructor(record: ManualMappingRecord, previous: String?) : this(listOf(record to previous))
        val size: Int get() = mappings.size + acks.size
    }

    sealed interface Result {
        data class Recorded(val choice: Choice) : Result
        /** Undo reverted [undone] of [total]; the rest were changed afterwards and were left as the user set them. */
        data class Partial(val undone: Int, val total: Int) : Result
        /** A newer choice exists for the same files; nothing was overwritten. */
        data object Conflict : Result
        data object Unavailable : Result
    }

    /**
     * The published library's review and ignored files. [groupIgnored] reads each ignored file's folders to name the rule
     * that ignored it (INV-788); counts and Needs review need only the files, so they skip that walk (INV-793; found
     * 2026-11-04 on the Thor: Needs review took about 5 seconds to open beside 28,766 ignored files).
     */
    suspend fun load(groupIgnored: Boolean = true): Load {
        // One read per published library: the Settings tiles and the list share it, and opening again is immediate
        // until a scan publishes anew (INV-793). The list and the counts stay one read, so they always agree (INV-168).
        val head = try {
            store.assetTransaction { meta ->
                usePrepared("SELECT buildId, revision FROM library_projection_head WHERE sourceKind='local_library'") {
                    if (it.step()) "${meta.generation}|${it.getText(0)}|${it.getLong(1)}" else null
                }
            }
        } catch (_: android.database.SQLException) { null } ?: return read(groupIgnored)
        val key = Triple(store, head, groupIgnored)
        val shared = synchronized(SHARED) {
            SHARED.entry?.takeIf { it.first == key }?.second
                ?: SHARED.scope.async { read(groupIgnored) }.also { SHARED.entry = key to it }
        }
        val result = shared.await()
        if (result is Load.Unavailable) synchronized(SHARED) { if (SHARED.entry?.second === shared) SHARED.entry = null }
        return result
    }

    /** The latest published library's read, kept while it is still the published one; a failed read is not kept. */
    private object SHARED {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        var entry: Pair<Triple<DurableStore, String, Boolean>, kotlinx.coroutines.Deferred<Load>>? = null
    }

    private suspend fun read(groupIgnored: Boolean): Load {
        val reader = LibraryPublishedReader.forStore(store)
        val cards = ArrayList<LibraryPublishedCard>()
        val ignored = ArrayList<LibraryPublishedCard>()
        var page = when (val first = reader.begin()) {
            is LibraryPublishedResult.Page -> first
            LibraryPublishedResult.NoSnapshot -> return Load.NoLibrary
            else -> return Load.Unavailable
        }
        while (true) {
            cards += page.cards; ignored += page.ignoredCards
            val token = page.nextToken ?: break
            page = reader.next(token) as? LibraryPublishedResult.Page ?: return Load.Unavailable
        }
        val model = NeedsReview.from(cards)
        val names = folderNames(cards) ?: return Load.Unavailable
        fun convert(kind: Kind, groups: List<NeedsReviewGroup>) = groups.map { g ->
            val name = names[g.rootId to g.folderDocumentId]
            Group(kind, g.rootId, g.folderDocumentId, g.key, g.files.map { File(it.gameId, it.documentId, it.displayName, g.rootId) },
                g.likelySystems.map(::system), name, name?.let(PlatformRecognition::folderPlatform)?.let(::system))
        }
        val disputed = disputes(convert(Kind.Disputed, model.disputed), cards) ?: return Load.Unavailable
        val above = if (groupIgnored) ancestors(ignored) ?: return Load.Unavailable else emptyMap()
        val unresolved = fits(convert(Kind.Unresolved, model.unresolved)) ?: return Load.Unavailable
        return Load.Ready(Snapshot(unresolved, disputed,
            convert(Kind.Mismatch, model.mismatched), ignoredGroups(ignored, above)))
    }

    /** "Apply to all": this folder and file type, including matching files added later (Doug's option (a)). */
    suspend fun chooseGroup(group: Group, platformId: String): Result {
        val folder = group.folderDocumentId ?: return Result.Unavailable
        val extension = when (group.kind) {
            Kind.Unresolved -> group.key.takeIf { it.isNotEmpty() }
            else -> group.files.firstNotNullOfOrNull { f -> f.name?.let(PlatformRecognition::extensionOf) }
        } ?: return Result.Unavailable
        return choose(group.rootId, ManualMappingScope.AncestorExtension, "$folder|$extension", folder, extension, platformId)
    }

    /** One file only; also "This is a game" for an ignored file. */
    suspend fun chooseFile(file: File, platformId: String): Result =
        choose(file.rootId, ManualMappingScope.Source, file.documentId, file.documentId, null, platformId)

    /**
     * Reverts exactly this choice to what it replaced (WF-04 Undo); a newer choice for the same files refuses instead of
     * being overwritten.
     */
    suspend fun undo(choice: Choice): Result {
        var undone = 0
        for ((r, previous) in choice.mappings) {
            val result = record(ManualMappingChange(UUID.randomUUID(), r.mappingId, r.sourceRootId, r.scope, r.scopeTargetDigest,
                r.contentSetId, r.ancestorDocumentId, previous, r.revision, r.extension), null)
            if (result is Result.Recorded) undone++ else if (result == Result.Unavailable) return Result.Unavailable
        }
        if (choice.acks.isNotEmpty()) undone += try {
            store.assetTransaction { choice.acks.count { MappingDisputeAcks.removeIfExactly(this, it) } }
        } catch (_: android.database.SQLException) { return Result.Unavailable }
        return when (undone) {
            choice.size -> Result.Recorded(choice)
            0 -> Result.Conflict
            else -> Result.Partial(undone, choice.size)
        }
    }

    /** "Use <header system>": one-file choices for exactly the disputed games (baseline 25). */
    suspend fun useHeaderSystem(group: Group, platformId: String): Result {
        val written = ArrayList<Pair<ManualMappingRecord, String?>>()
        for (file in group.files) when (val result = chooseFile(file, platformId)) {
            is Result.Recorded -> written += result.choice.mappings
            else -> return if (written.isEmpty()) result else Result.Recorded(Choice(written))
        }
        return Result.Recorded(Choice(written))
    }

    /**
     * "Keep <my choice>": records the user's answer for each file against the exact mapping revision and header evidence
     * shown, so a new choice or new evidence asks again (INV-133, baseline 25). The mapping itself is untouched.
     */
    suspend fun keepChoice(group: Group): Result {
        val acks = group.files.map { disputeAnswers[it.rootId to it.documentId] ?: return Result.Conflict }
        return try {
            store.assetTransaction { acks.forEach { MappingDisputeAcks.record(this, it) } }
            Result.Recorded(Choice(emptyList(), acks))
        } catch (_: android.database.SQLException) { Result.Unavailable }
    }

    /**
     * Each unresolved file's systems that still fit, from its stored evidence (INV-805; IMP-32.19: "Needs review offers
     * only the systems that still fit"). Groups stay whole, so "Set all the same" still covers the folder's files.
     */
    private suspend fun fits(groups: List<Group>): List<Group>? = try {
        store.assetTransaction {
            groups.map { group ->
                group.copy(files = group.files.map { file ->
                    // Only a file a shipped reader reads can hold evidence; the rest are not looked up.
                    if (FormatReaders.forName(file.name) == null) return@map file
                    val evidence = SourceFormatEvidenceStore.stored(this, file.rootId, file.documentId)
                    val proven = evidence?.takeIf { it.status == AutomaticClassification.ValidatedEvidence.Status.Validated }
                        ?.platformIds.orEmpty()
                    if (proven.isEmpty()) file else file.copy(fits = proven.map(::system))
                })
            }
        }
    } catch (_: SourceFormatEvidenceMalformed) { null }
      catch (_: android.database.SQLException) { null }

    /** What each disputed file's current mapping and header evidence were when last loaded. */
    private val disputeAnswers = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, MappingDisputeAckRow>()

    /** Splits disputes by the systems the headers prove and remembers what each file's "Keep" would answer. */
    private suspend fun disputes(groups: List<Group>, cards: List<LibraryPublishedCard>): List<Group>? = try {
        val byFile = cards.associateBy { it.entry.base.rootId to it.entry.base.documentId }
        store.assetTransaction {
            groups.flatMap { group ->
                group.files.groupBy { file ->
                    val entry = byFile[file.rootId to file.documentId]?.entry?.base ?: return@groupBy emptyList<String>()
                    val evidence = SourceFormatEvidenceStore.stored(this, entry.rootId, entry.documentId)
                    val mappingId = entry.mappingId; val revision = entry.mappingRevision
                    if (evidence != null && mappingId != null && revision != null) disputeAnswers[entry.rootId to entry.documentId] =
                        MappingDisputeAckRow(entry.rootId, entry.documentId, mappingId, revision, evidence.observationDigest,
                            evidence.readerId, evidence.readerVersion)
                    evidence?.platformIds.orEmpty()
                }.map { (proven, files) -> group.copy(files = files, headerSystems = proven.map(::system)) }
            }
        }
    } catch (_: SourceFormatEvidenceMalformed) { null }
      catch (_: android.database.SQLException) { null }

    /** Systems whose files use this file's extension, from the shipped table only ("This is a game" suggestions). */
    /**
     * The file behind [gameId] in the published library, so its system can be changed from the game's own page
     * (INV-794); null when there is no library or the game is not in it.
     */
    suspend fun fileOf(gameId: String): File? = try {
        store.assetTransaction {
            val head = usePrepared("SELECT buildId FROM library_projection_head WHERE sourceKind='local_library'") {
                if (it.step()) it.getText(0) else null
            } ?: return@assetTransaction null
            usePrepared("SELECT e.rootId, e.documentId, o.displayName FROM library_projection_entry e LEFT JOIN scan_observation o " +
                "ON o.generationId=e.generationId AND o.documentId=e.documentId WHERE e.buildId=? AND e.gameId=?") {
                it.bindText(1, head); it.bindText(2, gameId)
                if (it.step()) File(gameId, it.getText(1), if (it.isNull(2)) null else it.getText(2), it.getText(0)) else null
            }
        }
    } catch (_: android.database.SQLException) { null }

    fun likelySystems(fileName: String?): List<System> =
        fileName?.let(PlatformRecognition::extensionOf)?.let(PlatformRecognition::usersOf).orEmpty().map(::system)

    /** Every shipped system, for "Other…", sorted by display name. */
    fun allSystems(): List<System> = PlatformTable.ENTRIES.map { System(it.platformId, it.displayName) }.sortedBy { it.displayName }

    private suspend fun choose(rootId: String, scope: ManualMappingScope, target: String, document: String,
        extension: String?, platformId: String): Result {
        val root = try { UUID.fromString(rootId) } catch (_: IllegalArgumentException) { return Result.Unavailable }
        val digest = sha256("${scope.name}|$target")
        // One stable mapping per exact target, so choosing again revises it rather than adding a rival rule.
        val mappingId = UUID.nameUUIDFromBytes("$rootId|$digest".toByteArray())
        val prior = when (val current = store.manualMappings().current(mappingId)) {
            is ManualMappingCurrent.Found -> current.value
            ManualMappingCurrent.Absent -> null
            else -> return Result.Unavailable
        }
        return record(ManualMappingChange(UUID.randomUUID(), mappingId, root, scope, digest, null, document, platformId, prior?.revision, extension),
            prior?.selectedPlatformId)
    }

    private suspend fun record(change: ManualMappingChange, previous: String?): Result = when (val result = store.manualMappings().record(change)) {
        is ManualMappingResult.Recorded -> Result.Recorded(Choice(result.value, previous))
        is ManualMappingResult.AlreadyRecorded -> Result.Recorded(Choice(result.value, previous))
        is ManualMappingResult.Conflict -> Result.Conflict
        else -> Result.Unavailable
    }

    /**
     * Display names of the review groups' folders, from the exact historical observations; the picked folder itself
     * has no observation, so its recorded scan label is used (baseline 21). Null when the store cannot be read.
     */
    private suspend fun folderNames(cards: List<LibraryPublishedCard>): Map<Pair<String, String?>, String>? = try {
        store.assetTransaction {
            val result = HashMap<Pair<String, String?>, String>()
            val seen = HashSet<Pair<String, String>>()
            for (card in cards) {
                val folder = card.sourceParentDocumentId ?: continue
                val generation = card.entry.base.generationId
                if (!seen.add(generation to folder)) continue
                val name = usePrepared("SELECT displayName FROM scan_observation WHERE generationId=? AND documentId=?") {
                    it.bindText(1, generation); it.bindText(2, folder)
                    if (it.step() && !it.isNull(0)) it.getText(0) else null
                } ?: ScanRootLabels.read(this, generation).takeIf {
                    usePrepared("SELECT 1 FROM scan_generation WHERE generationId=? AND rootTreeDocumentId=?") {
                        it.bindText(1, generation); it.bindText(2, folder); it.step()
                    }
                }
                if (name != null) result[card.entry.base.rootId to folder] = name
            }
            result
        }
    } catch (_: android.database.SQLException) { null }

    private fun system(platformId: String) = System(platformId, PlatformTable.BY_ID[platformId]?.displayName ?: platformId)

    /**
     * The folder names above each ignored file's folder, nearest first, read once per folder from its scan's own
     * observations (the picked folder by its recorded label). The scan decided a file by these folders as well as its
     * name, so the list must too (INV-788).
     */
    private suspend fun ancestors(cards: List<LibraryPublishedCard>): Map<Pair<String, String>, List<String>>? = try {
        store.assetTransaction {
            val result = HashMap<Pair<String, String>, List<String>>()
            for (card in cards) {
                val start = card.sourceParentDocumentId ?: continue
                val generation = card.entry.base.generationId
                if ((generation to start) in result) continue
                val names = ArrayList<String>(PlatformRecognition.MAX_ANCESTOR_DEPTH)
                var folder: String? = start
                while (names.size < PlatformRecognition.MAX_ANCESTOR_DEPTH) {
                    val current = folder ?: break
                    val known = result[generation to current]
                    if (known != null) { names += known.take(PlatformRecognition.MAX_ANCESTOR_DEPTH - names.size); break }
                    val row = usePrepared("SELECT displayName, parentDocumentId, mimeType FROM scan_observation WHERE generationId=? AND documentId=?") {
                        it.bindText(1, generation); it.bindText(2, current)
                        if (it.step()) Triple(if (it.isNull(0)) null else it.getText(0), if (it.isNull(1)) null else it.getText(1),
                            if (it.isNull(2)) null else it.getText(2)) else null
                    }
                    if (row == null) { ScanRootLabels.read(this, generation)?.let(names::add); break }
                    if (row.third != android.provider.DocumentsContract.Document.MIME_TYPE_DIR) break
                    row.first?.let(names::add)
                    folder = row.second
                }
                result[generation to start] = names
            }
            result
        }
    } catch (_: android.database.SQLException) { null }

    /**
     * Ignored files by why the scan ignored them: the same rule, on the file's name and the folders above it, so a
     * file ignored for its folder (a console game's data folder, a BIOS folder) is listed under that reason, not as
     * "Other" (INV-788; found 2026-11-04 on the Thor: 23,781 PS3 game files read "Other files").
     */
    private fun ignoredGroups(cards: List<LibraryPublishedCard>, above: Map<Pair<String, String>, List<String>>): List<IgnoredGroup> =
        cards.groupBy { card ->
            val folders = card.sourceParentDocumentId?.let { above[card.entry.base.generationId to it] }.orEmpty()
            card.sourceDisplayName?.let { name ->
                (PlatformRecognition.nonGame(name, folders) ?: NonGameFiles.group(name))?.name
                    // An ignored .ccd or .img is a CloneCD companion of the disc beside it (INV-807).
                    ?: NonGameGroup.DiscCompanion.name.takeIf { PlatformRecognition.extensionOf(name) in setOf(".ccd", ".img") }
            } ?: "Other"
        }
            .map { (reason, members) ->
                IgnoredGroup(reason, members.map { File(it.entry.base.gameId, it.entry.base.documentId, it.sourceDisplayName, it.entry.base.rootId) }
                    .sortedWith(compareBy({ it.name ?: "" }, { it.gameId })),
                    members.mapNotNull { it.sourceDisplayName?.let(PlatformRecognition::extensionOf) }.distinct().sorted())
            }.sortedBy { it.reason }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        private const val STORE_NAME = "goldenage-retro.db"

        /** The same app-private durable store as the scan controller and folder selection. */
        fun open(context: Context): NeedsReviewService = NeedsReviewService(DurableStore.open(context.applicationContext, STORE_NAME))

        internal fun forStore(store: DurableStore) = NeedsReviewService(store)
    }
}
