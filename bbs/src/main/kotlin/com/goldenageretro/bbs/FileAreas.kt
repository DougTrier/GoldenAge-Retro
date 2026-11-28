/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.IdentityHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The SYSOP's file areas (contract §7; INV-143, INV-211, INV-263). An area is open to every connected friend or private to
 * assigned friends; friends see only what the SYSOP published there, by random identifiers, with names as display text —
 * never a path. An area may also take uploads, which land in its own upload folder and stay there until the SYSOP moves
 * them. Kept with the BBS's data (IMPLEMENTATION-BASELINE-88): a published file by reference only — where it is ([Entry.ref],
 * a content address on Android), its size and SHA-256 when it was added — never a copy. A file whose source is gone or no
 * longer the size it was is shown to the SYSOP as such and is never listed or sent to a friend (INV-304).
 */
class FileAreas {
    /** Something the SYSOP published: its bytes are read on demand, never loaded whole (INV-231). */
    interface Source {
        val size: Long
        /** Reads up to [length] bytes at [offset] into [into]; the number read, or -1 at the end. */
        fun read(offset: Long, into: ByteArray, length: Int): Int
    }

    /** A source that cannot be read now (its file gone, its permission lost, the card removed). */
    object Unavailable : Source {
        override val size: Long get() = -1
        override fun read(offset: Long, into: ByteArray, length: Int): Int = -1
    }

    /** A published file on this device's own storage. */
    class LocalFile(private val file: File) : Source {
        override val size: Long get() = file.length()
        override fun read(offset: Long, into: ByteArray, length: Int): Int = RandomAccessFile(file, "r").use { f ->
            if (offset >= f.length()) -1 else { f.seek(offset); f.read(into, 0, length) }
        }
    }

    /**
     * An area. [acceptsUploads]: the SYSOP lets friends send files here (off until turned on, INV-143, INV-315); they land
     * in [uploads] when it is fixed (a directory), otherwise in the folder [uploadFolder] finds for the area.
     */
    data class Area(val id: String, val name: String, val isPrivate: Boolean, val members: Set<String>, val uploads: InboxFolder?,
        val acceptsUploads: Boolean = uploads != null)
    class Entry internal constructor(val id: String, val areaId: String, val name: String, val source: Source, val sha256: ByteArray,
        /** Where the file is, for keeping it across restarts; never shown or sent to a friend (INV-305). */
        val ref: String,
        /** Its size when it was added; a source now another size has changed and is not offered (INV-304). */
        val size: Long) {
        /** Readable now and still the size it was when added. */
        val available: Boolean get() = runCatching { source.size }.getOrDefault(-1) == size
    }

    private val areas = LinkedHashMap<String, Area>()
    private val entries = LinkedHashMap<String, Entry>()
    private val random = SecureRandom()

    private class RelayTarget(val value: RelayUploadTarget, val inbox: FileInbox, val lease: RelayReceiveOwner.TargetLease)
    private class RelayRecord(val area: String, val friend: String, val owner: RelayReceiveOwner, val target: RelayTarget)
    private val relayGate = ReentrantLock()
    private val relayRegistryIdentity = Any()
    private var relayOwner: RelayReceiveOwner? = null
    private var relayDetached = false
    private var relayChanging = false
    private val relayTargets = LinkedHashMap<String, RelayTarget>()
    private val relayRecords = IdentityHashMap<RelayReceiveOwner.Handle, RelayRecord>()

    internal fun attachRelayReceivingOwner(owner: RelayReceiveOwner): Boolean = relayGate.withLock {
        if (relayChanging || owner.targetRole != RelayReceiveOwner.Role.HOST || !owner.acceptsRelayTargets()) return@withLock false
        val previous = relayOwner
        if (previous != null) {
            if (previous === owner || !relayDetached) return@withLock false
            val retired = previous.retirement()
            if (!retired.workerFinalized || !retired.workerThreadEnded || !retired.cleanupKnown || retired.quarantined ||
                retired.credits != 0 || retired.handles != 0) return@withLock false
        }
        if (!owner.claimHostRegistry(relayRegistryIdentity)) return@withLock false
        relayTargets.clear()
        relayRecords.clear()
        relayOwner = owner
        relayDetached = false
        true
    }

    internal fun isRelayReceivingOwnerCurrent(owner: RelayReceiveOwner): Boolean = relayGate.withLock {
        currentRelayOwner(owner)
    }

    internal fun detachRelayReceivingOwner(owner: RelayReceiveOwner) = relayGate.withLock {
        if (relayOwner === owner && !relayDetached) {
            relayDetached = true
            owner.detachActor() // Revoke live actor authority before retiring bindings; retain its chosen cleanup.
            relayTargets.values.forEach { it.inbox.revokeRelayTarget() }
        }
    }

    internal fun claimRelayUploadTarget(areaId: String, friend: String, target: RelayUploadTarget,
        owner: RelayReceiveOwner): RelayReceiveOwner.TargetLease? = relayGate.withLock {
        if (!currentRelayOwner(owner) || !relayAreaAllows(areaId, friend)) return@withLock null
        val inbox = target.ownedRelayInbox() ?: return@withLock null
        if (!inbox.canClaimHostRelayTarget(owner, areaId)) return@withLock null
        val previous = relayTargets[areaId]
        if (previous != null && previous.value === target) return@withLock if (inbox.relayClaimMatches(owner, previous.lease, areaId)) previous.lease else null
        if (previous == null && relayTargets.size >= MAX_AREAS) return@withLock null
        previous?.inbox?.revokeRelayTarget()
        relayTargets.remove(areaId)
        val lease = inbox.claimHostRelayReceivingOwner(owner, areaId) ?: return@withLock null
        relayTargets[areaId] = RelayTarget(target, inbox, lease)
        lease
    }

    /** Called immediately after accepted BEGIN on the same actor turn, never around offerBegin/thread start. */
    internal fun registerRelayReceiveHandle(areaId: String, friend: String, target: RelayUploadTarget,
        owner: RelayReceiveOwner, handle: RelayReceiveOwner.Handle): Boolean = relayGate.withLock {
        val current = relayTargets[areaId]
        val previous = relayRecords[handle]
        if (previous != null) return@withLock previous.area == areaId && previous.friend == friend && previous.owner === owner && previous.target === current &&
            current.value === target && currentRelayOwner(owner) && relayAreaAllows(areaId, friend) &&
            current.inbox.relayClaimMatches(owner, current.lease, areaId) && owner.isCurrent(handle)
        if (!currentRelayOwner(owner) || !relayAreaAllows(areaId, friend) || current == null || current.value !== target ||
            !current.inbox.relayClaimMatches(owner, current.lease, areaId) || !current.inbox.relayHandleMatches(owner, handle) ||
            !owner.isCurrent(handle)) {
            owner.cancel(handle)
            return@withLock false
        }
        if (relayRecords.size >= 10) { owner.cancel(handle); return@withLock false }
        relayRecords[handle] = RelayRecord(areaId, friend, owner, current)
        true
    }

    internal fun authorizeRelayPublication(areaId: String, friend: String, target: RelayUploadTarget,
        owner: RelayReceiveOwner, handle: RelayReceiveOwner.Handle, candidate: RelayReceiveOwner.Candidate): RelayReceiveOwner.Grant? = relayGate.withLock {
        val current = relayTargets[areaId]
        val record = relayRecords[handle]
        if (!currentRelayOwner(owner) || !relayAreaAllows(areaId, friend) || current == null || current.value !== target || record == null ||
            record.area != areaId || record.friend != friend || record.owner !== owner || record.target !== current ||
            !current.inbox.relayClaimMatches(owner, current.lease, areaId) || !current.inbox.relayHandleMatches(owner, handle)) return@withLock null
        owner.authorize(handle, candidate)
    }

    internal fun releaseRelayReceiveHandle(owner: RelayReceiveOwner, handle: RelayReceiveOwner.Handle): Boolean = relayGate.withLock {
        val record = relayRecords[handle] ?: return@withLock false
        if (record.owner !== owner || !owner.release(handle)) return@withLock false
        relayRecords.remove(handle)
        true
    }

    private fun currentRelayOwner(owner: RelayReceiveOwner) =
        !relayChanging && !relayDetached && relayOwner === owner && owner.acceptsRelayTargets()
    private fun relayAreaAllows(id: String, friend: String) = areas[id]?.let { it.acceptsUploads && (!it.isPrivate || friend in it.members) } == true

    private fun invalidateRelayArea(id: String) = relayGate.withLock {
        check(!relayChanging)
        relayChanging = true
        relayTargets.remove(id)?.inbox?.revokeRelayTarget()
    }
    private fun invalidateRelayAccess(id: String, friend: String) = relayGate.withLock {
        check(!relayChanging)
        relayChanging = true
        relayRecords.entries.filter { it.value.area == id && it.value.friend == friend }.forEach { (handle, record) ->
            record.owner.revokeTargetAccess(record.target.lease, handle.key.channel)
        }
    }
    private fun invalidateAllRelayTargets() = relayGate.withLock {
        check(!relayChanging)
        relayChanging = true
        relayTargets.values.forEach { it.inbox.revokeRelayTarget() }
        relayTargets.clear()
    }
    private fun finishRelayMutation() = relayGate.withLock { relayChanging = false }
    fun all(): List<Area> = areas.values.toList()

    /** A new area; [uploads], when given, is the folder friends' uploads land in (inside the Goldenage BBS folder). */
    fun createArea(name: String, isPrivate: Boolean, uploads: File? = null): Area {
        require(areas.size < MAX_AREAS) { "at most $MAX_AREAS areas" }
        val clean = CallFrame.cleanName(name)
        require(clean.isNotEmpty()) { "an area needs a name" }
        return Area(newId(), clean, isPrivate, emptySet(), uploads?.let { DirectoryFolder(it) }).also { areas[it.id] = it }
    }

    /** Where uploads to an area land on this device (the app's Goldenage BBS folder); null, nowhere yet. */
    @Volatile var uploadFolder: (Area) -> InboxFolder? = { null }

    /** Relay-only controlled target; absent never invokes the dynamic Android folder resolver (700). */
    data class RelayUploadTarget(val folder: InboxFolder, val permit: () -> String?) {
        private var ownedInbox: FileInbox? = null
        internal constructor(inbox: FileInbox) : this(inbox.ownedRelayFolder(), inbox::relayTargetIdentity) { ownedInbox = inbox }
        internal fun ownedRelayInbox(): FileInbox? = ownedInbox
        /** A copied or legacy target has no owned authority to revoke. */
        fun revokeRelayTarget() { ownedInbox?.revokeRelayTarget() }
    }
    @Volatile var relayUploadTarget: (Area) -> RelayUploadTarget? = { null }
        set(value) {
            if (field === value) { field = value; return }
            invalidateAllRelayTargets()
            try { field = value } finally { finishRelayMutation() }
        }

    /** The SYSOP lets friends send files into [id], or stops it. */
    fun setUploads(id: String, on: Boolean) {
        val current = areas[id] ?: return
        val withdraw = current.acceptsUploads && !on
        if (withdraw) invalidateRelayArea(id)
        try { areas[id] = current.copy(acceptsUploads = on) } finally { if (withdraw) finishRelayMutation() }
    }

    /** The folder an area's uploads land in now, or null: the area takes none, or there is nowhere to put them. */
    fun uploadFolderFor(area: Area): InboxFolder? = if (!area.acceptsUploads) null else area.uploads ?: uploadFolder(area)

    fun removeArea(id: String) {
        val withdraw = id in areas
        if (withdraw) invalidateRelayArea(id)
        try { areas.remove(id); entries.values.removeAll { it.areaId == id } } finally { if (withdraw) finishRelayMutation() }
    }
    fun renameArea(id: String, name: String) {
        val clean = CallFrame.cleanName(name).takeIf { it.isNotEmpty() } ?: return
        val current = areas[id] ?: return
        val withdraw = current.name != clean
        if (withdraw) invalidateRelayArea(id)
        try { areas[id] = current.copy(name = clean) } finally { if (withdraw) finishRelayMutation() }
    }
    fun assign(id: String, friend: String) { areas[id]?.let { areas[id] = it.copy(members = it.members + friend) } }
    fun unassign(id: String, friend: String) {
        val current = areas[id] ?: return
        val withdraw = current.isPrivate && friend in current.members
        if (withdraw) invalidateRelayAccess(id, friend)
        try { areas[id] = current.copy(members = current.members - friend) } finally { if (withdraw) finishRelayMutation() }
    }

    fun area(id: String): Area? = areas[id]
    fun open(id: String, friend: String): Boolean = areas[id]?.let { !it.isPrivate || friend in it.members } ?: false
    fun visibleTo(friend: String): List<Area> = areas.values.filter { open(it.id, friend) }

    /** The SYSOP publishes a file in an area under a display name; friends only ever see its identifier, name and size. */
    fun publish(areaId: String, name: String, source: Source, sha256: ByteArray, ref: String = ""): Entry {
        require(areaId in areas) { "no such area" }
        require(entries.values.count { it.areaId == areaId } < MAX_ENTRIES) { "at most $MAX_ENTRIES files in an area" }
        require(entries.size < MAX_SHARED) { "at most $MAX_SHARED shared files" }
        require(ref.isEmpty() || entries.values.none { it.ref == ref && it.areaId == areaId }) { "already shared in this area" }
        // The name a friend sees is display text only, cleaned here whatever the file's provider called it (INV-305).
        val clean = SafeName.of(name) ?: throw IllegalArgumentException("not a usable name")
        return Entry(newId(), areaId, clean, source, sha256.copyOf(), ref, source.size).also { entries[it.id] = it }
    }

    fun unpublish(id: String) { entries.remove(id) }
    fun entries(areaId: String): List<Entry> = entries.values.filter { it.areaId == areaId }

    /** What a friend may see listed in [areaId]: only files still there and unchanged (INV-304). */
    fun offered(areaId: String): List<Entry> = entries(areaId).filter { it.available }

    /** Every place a shared file is, so the app can let go of the permission to read one no longer shared. */
    fun refs(): Set<String> = entries.values.map { it.ref }.filter { it.isNotEmpty() }.toSet()

    /** A published file [friend] may download, or null — unknown, unpublished, changed, gone and not-allowed look the same. */
    fun entryFor(id: String, friend: String): Entry? = entries[id]?.takeIf { open(it.areaId, friend) && it.available }

    /** The durable form: areas and their files by reference (INV-275, INV-304). Upload folders are not part of it. */
    fun save(): Map<String, Any?> = mapOf(
        "areas" to areas.values.map {
            mapOf("id" to it.id, "name" to it.name, "private" to it.isPrivate, "members" to it.members.sorted(), "uploads" to it.acceptsUploads)
        },
        "files" to entries.values.map {
            mapOf("id" to it.id, "area" to it.areaId, "name" to it.name, "ref" to it.ref, "size" to it.size, "sha256" to SessionProtocol.hex(it.sha256))
        })

    private fun newId(): String = ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_AREAS = 32
        const val MAX_ENTRIES = 10_000
        /**
         * Shared files in all: Android keeps at most 512 persisted read permissions per app (128 before Android 11) and
         * silently drops the oldest beyond that, so Goldenage stays well under it (INV-304; baseline 88 failure research).
         */
        const val MAX_SHARED = 256

        private val ID = Regex("[0-9a-f]{16}")
        private val FINGERPRINT = Regex("[0-9a-f]{64}")

        /** One admitted saved file, before its source is looked up. */
        private class SavedFile(
            val id: String,
            val area: String,
            val name: String,
            val ref: String,
            val size: Long,
            val sha256: ByteArray,
        )

        /**
         * The saved form back, each file's source found again by [resolve] from its reference
         * ([Unavailable] when it cannot be); null when the form is not understood. The whole form is
         * admitted before any source is looked up (baseline 112).
         */
        fun restore(saved: Map<*, *>, resolve: (String) -> Source?): FileAreas? {
            val (areas, files) = admit(saved) ?: return null
            val restored = FileAreas()
            areas.forEach { restored.areas[it.id] = it }
            for (f in files) {
                val source = if (f.ref.isEmpty()) Unavailable
                    else runCatching { resolve(f.ref) }.getOrNull() ?: Unavailable
                restored.entries[f.id] = Entry(f.id, f.area, f.name, source, f.sha256, f.ref, f.size)
            }
            return restored
        }

        /**
         * Bounded like [createArea] and [publish], and of the kinds [save] writes; null for anything else.
         * Never default a present value, replace an identity, drop a file or accept an uncleaned name
         * (INV-143, INV-304, INV-305, INV-315).
         */
        private fun admit(saved: Map<*, *>): Pair<List<Area>, List<SavedFile>>? {
            val areaForms = saved["areas"] as? List<*> ?: return null
            val fileForms = saved["files"] as? List<*> ?: return null
            if (areaForms.size > MAX_AREAS || fileForms.size > MAX_SHARED) return null
            val areas = LinkedHashMap<String, Area>()
            for (form in areaForms) {
                val area = (form as? Map<*, *>)?.let(::admitArea) ?: return null
                if (areas.put(area.id, area) != null) return null
            }
            val files = LinkedHashMap<String, SavedFile>()
            val refs = HashSet<Pair<String, String>>()
            for (form in fileForms) {
                val file = (form as? Map<*, *>)?.let(::admitFile) ?: return null
                if (file.area !in areas || files.put(file.id, file) != null) return null
                // Publishing refuses the same place twice in one area. Across areas and empty legacy
                // references are supported.
                if (file.ref.isNotEmpty() && !refs.add(file.area to file.ref)) return null
            }
            return areas.values.toList() to files.values.toList()
        }

        private fun admitArea(form: Map<*, *>): Area? {
            val id = (form["id"] as? String)?.takeIf { it.matches(ID) } ?: return null
            val name = (form["name"] as? String)?.takeIf {
                it.isNotEmpty() && CallFrame.cleanName(it) == it
            } ?: return null
            val isPrivate = form["private"] as? Boolean ?: return null
            val members = (form["members"] as? List<*>)?.map { member ->
                (member as? String)?.takeIf { it.matches(FINGERPRINT) } ?: return null
            } ?: return null
            // Saved before uploads were kept: off, the default (INV-143, INV-315).
            val uploads = when (val value = form["uploads"]) { null -> false; is Boolean -> value; else -> return null }
            return Area(id, name, isPrivate, members.toSet(), null, acceptsUploads = uploads)
        }

        private fun admitFile(form: Map<*, *>): SavedFile? {
            val id = (form["id"] as? String)?.takeIf { it.matches(ID) } ?: return null
            val area = form["area"] as? String ?: return null
            val name = (form["name"] as? String)?.takeIf { SafeName.of(it) == it } ?: return null
            val ref = form["ref"] as? String ?: return null
            val size = (form["size"] as? Long)?.takeIf { it >= 0 } ?: return null
            val sha = SessionProtocol.sha256Of(form["sha256"]) ?: return null
            return SavedFile(id, area, name, ref, size, sha)
        }
    }
}
