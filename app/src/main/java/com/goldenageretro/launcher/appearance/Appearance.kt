/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.launcher.backup.BackupFileWrites
import com.goldenageretro.launcher.storage.WholeJson
import android.content.Context
import android.util.AtomicFile
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.lang.ref.WeakReference

/** Which screens a background picture is for (THEMING.md: global default and each logical screen role). */
internal enum class ScreenScope { BOTH, MAIN, COMPANION }

/**
 * One durable revision of the person's look: property overrides over the bundled theme, and a background picture per
 * screen scope by content hash. Absent means inherit; the bundled default is never copied in.
 */
internal data class Look(val overrides: Map<String, String>, val backdrops: Map<ScreenScope, String>,
    val sourceCredits: LookCredits897? = null, val elementCredits: Map<String, LookCredits897> = emptyMap(), val iconDependency: IconDependency984? = null) {
    fun toJson(): JSONObject = JSONObject().put("overrides", JSONObject(overrides as Map<*, *>))
        .put("backdrops", JSONObject(backdrops.mapKeys { it.key.name } as Map<*, *>))
        .also { json -> sourceCredits?.let { json.put("sourceCredits", it.toJson()) }
            if (elementCredits.isNotEmpty()) json.put("elementCredits", JSONObject(elementCredits.mapValues { it.value.toJson() }))
            iconDependency?.let { json.put(IconDependency984.FIELD, it.packageName.orEmpty()) } }

    companion object {
        val EMPTY = Look(emptyMap(), emptyMap())

        /**
         * Whether [json] reads as a look exactly as written (Codex release re-audit 15, finding 15-05): overrides and
         * backdrops, when there, objects of text with known screens, and credits and the icon choice of their own
         * kind, so nothing [of] would read as absent is ever written back as absent.
         */
        fun readable(json: JSONObject): Boolean {
            val overrides = json.opt("overrides")
            val backdrops = json.opt("backdrops")
            if (overrides != null && (overrides !is JSONObject ||
                    overrides.keys().asSequence().any { overrides.opt(it) !is String })) return false
            if (backdrops != null && (backdrops !is JSONObject || backdrops.keys().asSequence().any { key ->
                    ScreenScope.entries.none { it.name == key } || backdrops.opt(key) !is String
                })) return false
            if (json.has("sourceCredits") && json.opt("sourceCredits") !is JSONObject) return false
            if (json.has("elementCredits") && json.opt("elementCredits") !is JSONObject) return false
            return !json.has(IconDependency984.FIELD) || json.opt(IconDependency984.FIELD) is String
        }

        fun of(json: JSONObject?): Look {
            if (json == null) return EMPTY
            val overrides = json.optJSONObject("overrides")?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } }.orEmpty()
            val backdrops = json.optJSONObject("backdrops")?.let { o ->
                o.keys().asSequence().mapNotNull { key ->
                    ScreenScope.entries.firstOrNull { it.name == key }?.let { scope -> scope to o.getString(key) }
                }.toMap()
            }.orEmpty()
            val elements = overrides.keys + backdrops.keys.map { LookParts955.picture(it) } + LookParts955.supported
            return Look(overrides, backdrops, LookCredits897.fromLook(json), LookParts955.readCredits(json, elements), IconDependency984.read(json))
        }
    }
}

/** Every managed picture [this] look names: its backdrops and its cover overlays (IMP-32.09, INV-695). */
internal fun Look.pictureHashes(): Set<String> = backdrops.values.toSet() +
    overrides.filterKeys(com.goldenageretro.theme.ThemeResolver::isOverlayKey).values

/** A look the person named for reuse; naming is optional and never needed to keep changes. */
internal data class NamedLook(val name: String, val revision: Long, val look: Look)

/**
 * The person's appearance (IMP-08.02 to IMP-08.05; THEMING.md): ordinary edits commit a new revision at once, with no
 * Save; Undo restores the previous revision as a new one; Reset removes an override so the bundled value shows again.
 * A labelled trial is held in memory only until Keep or Cancel. Everything resolves through the same [ThemeResolver]
 * as the bundled theme, so a value it refuses keeps its default and a palette that would be unreadable is refused
 * whole (INV-80). Loaded only on a normal start: from the startup ladder's NoTheme level up, the bundled theme shows
 * and nothing here is read or changed.
 */
internal object Appearance {
    private const val MAX_HISTORY = 30
    private const val MAX_NAMED = ThemeLookNaming.MAX_NAMED
    private const val MAX_NAME_LENGTH = ThemeLookNaming.MAX_NAME_LENGTH
    private val lock = Any()
    private var file: AtomicFile? = null
    private var resolver: ThemeResolver? = null
    private var revision = 0L
    private var legacyIcon984: IconDependency984? = null
    private var iconProblem984 = false
    private data class Revision(val look: Look, val motion: AppearanceMotion?) {
        companion object {
            fun readHistory(array: JSONArray?): Pair<List<Revision>, Boolean> {
                val values = ArrayList<Revision>()
                var damaged = false
                if (array != null) for (index in 0 until array.length()) {
                    val value = read(array.optJSONObject(index))
                    if (value == null) damaged = true else values += value
                }
                return values to damaged
            }

            // An Undo entry whose motion and sound is not its own shape is damaged, and skipped as every damaged entry
            // is, never read leniently and written back changed (Codex release re-audit 16, finding 16-07).
            private fun read(json: JSONObject?): Revision? = json?.let {
                try {
                    if (it.has("motionSound") && !motionReadable(it.opt("motionSound"))) {
                        return@let null
                    }
                    Revision(Look.of(it), it.optJSONObject("motionSound")?.let(AppearanceMotion::fromJson))
                } catch (_: JSONException) { null }
            }
        }
    }

    private val history = ArrayDeque<Revision>()
    private val colorHistory = ArrayDeque<Boolean>()
    private var colorReceipt: ThemeColorReceipt? = null
    private val workspaceJournal = ThemeWorkspaceJournal()
    private var colorGeneration = 0L
    private var colorReady = false
    private var colorFileReady = false
    private val named = ArrayList<NamedLook>()

    // The saved appearance file is there but could not be read whole (the pre-audit sweep before Codex's fifteenth
    // re-audit): nothing is written over it, which would replace the saved look, every named look and Undo with the
    // default and one edit, until the person chooses Reset all (INV-854).
    private var fileUnreadable = false
    private val current = MutableStateFlow(Look.EMPTY)
    private val trial = MutableStateFlow<Pair<String, Look>?>(null)
    private var trialBase984: Look? = null
    private var workspaceTrialOwner: ThemeTrialOwner? = null
    private val resetGeneration = MutableStateFlow(0L)
    private val motion = MutableStateFlow<AppearanceMotion?>(null)
    private var motionContext: WeakReference<Context>? = null

    /** The look shown: a trial while one runs, otherwise the latest durable revision. */
    val shown: StateFlow<Look> get() = current.asStateFlow()
    val trying: StateFlow<Pair<String, Look>?> get() = trial.asStateFlow()
    val editorGeneration: StateFlow<Long> get() = resetGeneration.asStateFlow()
    val motionShown: StateFlow<AppearanceMotion?> get() = motion.asStateFlow()

    /** Delayed native editor work belongs to the generation visible when the edit started. */
    fun keepEditorEdit(generation: Long, keep: () -> Unit) = synchronized(lock) {
        if (generation == resetGeneration.value) keep()
    }

    fun load(context: Context) {
        val app = context.applicationContext
        val legacy = IconPacks.legacyDependency984(app)
        val legacyMotion = AppearanceMotion.readLegacy(app)
        synchronized(lock) {
            val previousMotion = motionFor(app) ?: legacyMotion
            load(File(app.filesDir, "appearance.json"), legacyMotion)
            motionContext = WeakReference(app)
            val loadedMotion = motion.value ?: legacyMotion
            if (previousMotion.song != loadedMotion.song || previousMotion.musicOn != loadedMotion.musicOn) {
                BackgroundMusic.settingsChanged(app, previousMotion.song != loadedMotion.song, emptySet())
            }
            legacyIcon984 = (legacy as? IconDependencyRead984.Known)?.choice?.takeIf { it.packageName != null }
            val old = current.value
            val seed = legacyIcon984
            if (old.iconDependency == null && seed != null) {
                val bound = LookParts955.localEdit(old, old.copy(iconDependency = seed), IconDependency984.KEY)
                if (bound != null) current.value = bound else iconProblem984 = true
            }
            if (current.value.iconDependency == null && legacy == IconDependencyRead984.Unavailable) iconProblem984 = true
        }
    }

    private fun ownsIcons984(context: Context): Boolean =
        file?.baseFile?.absoluteFile == File(context.applicationContext.filesDir, "appearance.json").absoluteFile

    fun iconDependency984(context: Context): IconDependency984? = synchronized(lock) {
        current.value.iconDependency.takeIf { ownsIcons984(context) }
    }

    fun iconProblem984(context: Context): Boolean = synchronized(lock) {
        ownsIcons984(context) && current.value.iconDependency == null && iconProblem984
    }

    /** Null means this context has no loaded appearance owner; the legacy API may retain its original route. */
    fun chooseIcon984(context: Context, choice: IconDependency984): Boolean? = synchronized(lock) {
        if (!ownsIcons984(context)) return@synchronized null
        if (current.value.iconDependency == choice) return@synchronized true
        val before = nativeEditBase()
        val next = LookParts955.localEdit(before, before.copy(iconDependency = choice), IconDependency984.KEY)
            ?: return@synchronized false
        commit(next).also { if (it) iconProblem984 = false }
    }

    /** Durable export/recovery authority, independent of a temporary trial or the renderer's fallback (baseline744). */
    fun snapshotForBackup(context: Context): Look {
        val legacy = IconPacks.legacyDependency984(context)
        return synchronized(lock) {
        val base = File(context.applicationContext.filesDir, "appearance.json")
        val bytes = try {
            KeptAtomicFile(base).readFully()
        } catch (missing: FileNotFoundException) {
            if (base.exists() || File(base.path + ".bak").exists()) throw missing
            return@synchronized portableLegacy984(Look.EMPTY, legacy)
        }
        try {
            val json = WholeJson.obj(String(bytes, Charsets.UTF_8))
            if (json.getInt("schema") != 1) throw IOException("Unsupported appearance backup schema")
            val look = json.getJSONObject("look")
            val overrides = look.getJSONObject("overrides")
            val backdrops = look.getJSONObject("backdrops")
            if (look.keys().asSequence().any { it !in setOf("overrides", "backdrops", "sourceCredits", "elementCredits", IconDependency984.FIELD) } ||
                overrides.keys().asSequence().any { overrides.get(it) !is String } ||
                backdrops.keys().asSequence().any { key ->
                    ScreenScope.entries.none { it.name == key } || backdrops.get(key) !is String
                }) throw IOException("Unsupported appearance backup fields")
            portableLegacy984(Look.of(look), legacy)
        } catch (malformed: JSONException) {
            throw IOException("Unreadable appearance backup state", malformed)
        }
    }

    }

    private fun portableLegacy984(look: Look, legacy: IconDependencyRead984): Look {
        if (look.iconDependency != null) return look
        val known = legacy as? IconDependencyRead984.Known ?: throw IOException("Unreadable icon dependency")
        if (known.choice.packageName == null) return look
        return LookParts955.localEdit(look, look.copy(iconDependency = known.choice), IconDependency984.KEY)
            ?: throw IOException("Icon attribution exceeds portable bounds")
    }

    /** As [load], from [where]: a device test's own folder, so the installed app's look is never written by a test. */
    internal fun load(where: File) = load(where, null)

    internal fun load(where: File, legacyMotion: AppearanceMotion?) = synchronized(lock) {
        val target = KeptAtomicFile(where)
        file = target
        colorGeneration++
        colorHistory.clear(); colorReceipt = null; colorReady = false; colorFileReady = false
        workspaceJournal.clear()
        legacyIcon984 = null; iconProblem984 = false
        trial.value = null
        trialBase984 = null
        retireWorkspaceTrial()
        revision = 0L
        history.clear(); named.clear()
        fileUnreadable = false
        motionContext = null; motion.value = legacyMotion
        resolver = ThemeResolver.bundled()
        try {
            val json = WholeJson.obj(String(target.readFully(), Charsets.UTF_8))
            revision = json.optLong("revision")
            val (loadedHistory, damagedHistory) = Revision.readHistory(json.optJSONArray("history"))
            history.addAll(loadedHistory)
            // A schema this version does not write, or a look, Undo list or named list of the wrong kind, makes the
            // file unreadable, never read as absent and written back as absent by the next edit (15-05). Individual
            // damaged Undo entries are still skipped, as before.
            if (json.has("schema") && json.opt("schema") != 1) throw JSONException("schema")
            if (json.has("history") && json.opt("history") !is JSONArray) throw JSONException("history")
            if (json.has("revision") && !whole(json.opt("revision"))) throw JSONException("revision")
            if (json.has("motionSound") && !motionReadable(json.opt("motionSound"))) throw JSONException("motion")
            val look = if (json.has("look")) json.opt("look") as? JSONObject ?: throw JSONException("look") else null
            if (look != null && !Look.readable(look)) throw JSONException("look")
            if (json.has("named")) {
                val list = json.opt("named") as? JSONArray ?: throw JSONException("named")
                // A named look that cannot be read makes the file unreadable, never one dropped by the next save.
                for (i in 0 until list.length()) {
                    val entry = list.opt(i) as? JSONObject ?: throw JSONException("named look")
                    val name = entry.opt("name") as? String ?: throw JSONException("named look")
                    val saved = entry.opt("look") as? JSONObject ?: throw JSONException("named look")
                    if (!Look.readable(saved)) throw JSONException("named look")
                    if (entry.has("revision") && !whole(entry.opt("revision"))) throw JSONException("named look")
                    named += NamedLook(name, entry.optLong("revision"), Look.of(saved))
                }
            }
            current.value = Look.of(look)
            motion.value = AppearanceMotion.fromRecord(json, legacyMotion)
            val tags = json.optJSONArray("colorHistory")
            repeat(history.size) { colorHistory.addLast(!damagedHistory && tags?.opt(it) == true) }
            val receipt = json.optJSONObject("colorReceipt")
            colorReceipt = receipt?.let { saved ->
                ThemeColorCommand.read(saved.optJSONObject("command"))?.let { command ->
                    saved.optLong("revision", -1).takeIf { it in 0..revision }?.let { ThemeColorReceipt(command, it) }
                }
            }
            colorFileReady = json.optInt("schema") == 1 && (receipt == null || colorReceipt != null)
            colorReady = colorFileReady && !damagedHistory
            workspaceJournal.load(json, revision, history.size, damagedHistory)
        } catch (_: IOException) {
            current.value = Look.EMPTY
            repeat(history.size) { colorHistory.addLast(false) }
            colorFileReady = !where.exists() && !File(where.path + ".bak").exists()
            colorReady = colorFileReady
            fileUnreadable = !colorFileReady
            workspaceJournal.clear(colorReady, history.size)
        } catch (_: JSONException) {
            current.value = Look.EMPTY
            history.clear(); named.clear()
            fileUnreadable = true
        }
    }

    private fun whole(value: Any?): Boolean = value is Int || value is Long

    /**
     * Motion and sound as this version writes it: music on or off, the song's text when there is one, and each known
     * choice on or off. A name this version does not know, or a known one of another kind (the song as on/off, a choice
     * as text), is not its shape (Codex release re-audit 16, finding 16-07), so nothing is dropped or turned into
     * something else by the next edit.
     */
    private fun motionReadable(value: Any?): Boolean = value is JSONObject && value.keys().asSequence().all { key ->
        when (key) {
            "music-on" -> value.opt(key) is Boolean
            "music-file" -> value.opt(key) is String
            else -> MotionSound.Choice.entries.any { it.key == key } && value.opt(key) is Boolean
        }
    }

    /** Whether the saved appearance file is there but could not be read; nothing is saved over it but Reset all. */
    fun unreadable(): Boolean = synchronized(lock) { fileUnreadable }

    /** Why a name would not be kept as a named look: too long to keep whole, or no room for another. */
    enum class NameRefusal { TOO_LONG, FULL }

    fun nameRefusal(name: String): NameRefusal? = synchronized(lock) {
        val clean = ThemeLookNaming.nativeName(name) ?: return@synchronized null
        when {
            clean != name.trim() -> NameRefusal.TOO_LONG
            named.size >= MAX_NAMED && named.none { it.name == clean } -> NameRefusal.FULL
            else -> null
        }
    }

    /** [base] with the look shown, or [base] unchanged when appearance was not loaded this start. */
    fun theme(base: Theme, look: Look): Theme = resolver?.resolve(look.overrides)?.theme ?: base

    /** The keys of [look] the resolver refused, for the editor to name. */
    fun refused(look: Look): Set<String> = resolver?.resolve(look.overrides)?.rejectedKeys.orEmpty()

    /** The cached validator counts admitted overrides; an explicit icon choice is one additional setting. */
    fun acceptedProperties(look: Look): Int = (resolver?.acceptedPropertyCount(look.overrides) ?: 0) +
        if (look.iconDependency != null) 1 else 0

    fun names(): List<NamedLook> = synchronized(lock) { named.toList() }

    fun motionFor(context: Context): AppearanceMotion? = synchronized(lock) {
        motion.value.takeIf { ownsIcons984(context) }
    }

    /** Grant acquisition and publication share the owner lock used to retire Undo grants. */
    fun withSongPermissionUpdate(update: () -> Boolean): Boolean = synchronized(lock, update)

    /** Local settings never keep an unconfirmed visual trial or reuse a stale PC Undo entry. */
    fun updateMotion(context: Context, edit: (AppearanceMotion) -> AppearanceMotion): Boolean? = synchronized(lock) {
        if (!ownsIcons984(context)) return@synchronized null
        val before = motion.value ?: return@synchronized null
        val after = edit(before)
        if (after == before) return@synchronized true
        val saved = nativeEditBase()
        commitColorAware(saved, false, baseline = saved, nextMotion = after,
            preserveNativeTrial = trial.value != null && workspaceTrialOwner == null)
    }

    private fun retainedSongs(): Set<String> =
        history.mapNotNull { it.motion?.song }.toSet() + listOfNotNull(motion.value?.song)

    private fun publishMotion(next: AppearanceMotion?, oldSongs: Set<String>) {
        val previous = motion.value
        motion.value = next
        val context = motionContext?.get() ?: return
        val retired = oldSongs - retainedSongs()
        if (previous?.song != next?.song || previous?.musicOn != next?.musicOn || retired.isNotEmpty()) {
            BackgroundMusic.settingsChanged(context, previous?.song != next?.song, retired)
        }
    }

    /** Publishes a deliberate native replacement; failed publication leaves the visible trial untouched. */
    fun commit(requested: Look): Boolean = synchronized(lock) {
        val before = nativeEditBase()
        val next = inheritIcons(requested, before)
        commitColorAware(next, false, baseline = before).also { accepted ->
            if (accepted) {
                current.value = next // An unchanged committed replacement still ends a different visible trial.
                trial.value = null; trialBase984 = null; retireWorkspaceTrial()
            }
        }
    }

    /** The owner lock also protects the temporary preview's separate committed baseline. */
    private fun nativeEditBase(): Look = trialBase984 ?: current.value

    /** Candidate comparison and native publication must agree on an absent icon dependency. */
    private fun inheritIcons(requested: Look, before: Look): Look =
        if (requested.iconDependency == null) requested.copy(iconDependency = before.iconDependency) else requested

    private fun commitColorAware(
        requested: Look, fromColor: Boolean, fromWorkspace: Boolean = false, baseline: Look? = null,
        nextMotion: AppearanceMotion? = motion.value, preserveNativeTrial: Boolean = false,
    ): Boolean = synchronized(lock) {
        val before = baseline ?: current.value
        val next = inheritIcons(requested, before)
        if (next == before && nextMotion == motion.value) return true
        val oldSongs = retainedSongs()
        val beforeHistory = history.toList()
        val beforeTags = colorHistory.toList()
        val beforeWorkspace = workspaceJournal.tags.toList()
        val beforePictures = workspaceJournal.pictures
        history.addLast(Revision(before, motion.value.takeIf { it != nextMotion }))
        colorHistory.addLast(fromColor)
        workspaceJournal.tags.addLast(fromWorkspace)
        while (history.size > MAX_HISTORY) {
            history.removeFirst(); colorHistory.removeFirst(); workspaceJournal.tags.removeFirst()
        }
        revision++
        workspaceJournal.pictures = beforePictures.retained(next)
        if (!write(next, settings = nextMotion)) {
            history.clear(); history.addAll(beforeHistory)
            colorHistory.clear(); colorHistory.addAll(beforeTags)
            workspaceJournal.tags.clear(); workspaceJournal.tags.addAll(beforeWorkspace)
            workspaceJournal.pictures = beforePictures
            revision--
            return false
        }
        publishMotion(nextMotion, oldSongs)
        if (!preserveNativeTrial) {
            current.value = next
            trial.value = null
            trialBase984 = null
            retireWorkspaceTrial()
        }
        true
    }

    /** Per-field snapshots and publication share the lock, so a waiting native edit cannot erase a PC edit. */
    fun set(key: String, value: String?): Boolean = synchronized(lock) {
        if (current.value.overrides[key] == value) return@synchronized true
        nativeEditBase().let { LookParts955.localEdit(it,
            it.copy(overrides = if (value == null) it.overrides - key else it.overrides + (key to value)), key) }
            ?.let { commit(it) } ?: false
    }

    /**
     * Several values in one revision, so one Undo puts all of them back (baseline 1052: "Match all" sets the shared value
     * and lets go of each element's own). A null value removes that key.
     */
    fun setMany(changes: Map<String, String?>): Boolean = synchronized(lock) {
        if (changes.all { (key, value) -> current.value.overrides[key] == value }) return@synchronized true
        nativeEditBase().let { before ->
            var edited: Look? = before
            for ((key, value) in changes) {
                val now = edited ?: return@let false
                edited = LookParts955.localEdit(now,
                    now.copy(overrides = if (value == null) now.overrides - key else now.overrides + (key to value)),
                    key)
            }
            edited?.let { commit(it) } ?: false
        }
    }

    fun setBackdrop(scope: ScreenScope, hash: String?): Boolean = synchronized(lock) {
        if (current.value.backdrops[scope] == hash) return@synchronized true
        nativeEditBase().let { LookParts955.localEdit(it,
            it.copy(backdrops = if (hash == null) it.backdrops - scope else it.backdrops + (scope to hash)), LookParts955.picture(scope)) }
            ?.let { commit(it) } ?: false
    }

    /** Undo: the previous revision becomes a new revision; nothing is lost. */
    fun undo(): Boolean = synchronized(lock) {
        val entry = history.lastOrNull() ?: return false
        val old = entry.look
        val previous = legacyIcon984?.takeIf { old.iconDependency == null }?.let {
            LookParts955.localEdit(old, old.copy(iconDependency = it), IconDependency984.KEY)
                ?: return false
        } ?: old
        val oldSongs = retainedSongs()
        val nextMotion = entry.motion ?: motion.value
        history.removeLast()
        val tag = if (colorHistory.isEmpty()) false else colorHistory.removeLast()
        val workspaceTag = if (workspaceJournal.tags.isEmpty()) false else workspaceJournal.tags.removeLast()
        val beforePictures = workspaceJournal.pictures
        workspaceJournal.pictures = beforePictures.retained(previous)
        revision++
        if (!write(previous, settings = nextMotion)) {
            history.addLast(entry); colorHistory.addLast(tag)
            workspaceJournal.pictures = beforePictures
            workspaceJournal.tags.addLast(workspaceTag); revision--; return false
        }
        publishMotion(nextMotion, oldSongs)
        current.value = previous
        trial.value = null
        trialBase984 = null
        retireWorkspaceTrial()
        true
    }

    fun canUndo(): Boolean = synchronized(lock) { history.isNotEmpty() }

    /** A generation fences callbacks from an earlier owner load; live authorization is never stored. */
    internal fun colorGeneration(): Long = synchronized(lock) { colorGeneration }

    internal fun colorState(generation: Long): ThemeColorState? = synchronized(lock) {
        if (generation != colorGeneration || !colorReady || trial.value != null) return@synchronized null
        val bundled = ThemeResolver.bundled().resolve(emptyMap()).theme
        val element = com.goldenageretro.theme.ThemeElement.PRIMARY_BUTTON
        val style = theme(bundled, current.value).element(element)
        val effective = style.fill?.let(com.goldenageretro.theme.ThemeColor::hex) ?: Theme.NO_FILL
        val desired = current.value.overrides[ThemeColorCommand.KEY] ?: effective
        val seed = com.goldenageretro.theme.ThemeColor.parse(desired) ?: style.fill
            ?: bundled.element(element).fill ?: bundled.color(element.readOn)
        ThemeColorState(revision, desired, effective, colorHistory.lastOrNull() == true && history.isNotEmpty(),
            com.goldenageretro.theme.ThemeColor.hex(seed))
    }

    /** State, Undo and a bounded duplicate receipt share the existing atomic publication. */
    internal fun editColor(generation: Long, command: ThemeColorCommand): ThemeColorOutcome = synchronized(lock) {
        val state = colorState(generation) ?: return@synchronized ThemeColorOutcome("unavailable", null)
        command.admission(state, colorReceipt)?.let { return@synchronized it }
        val beforeReceipt = colorReceipt
        val next = command.color?.let { color ->
            LookParts955.localEdit(current.value,
                current.value.copy(overrides = current.value.overrides + (ThemeColorCommand.KEY to color)),
                ThemeColorCommand.KEY)
        }
        if (command.color != null && (next == null || ThemeColorCommand.KEY in refused(next))) {
            return@synchronized ThemeColorOutcome("refused", state)
        }
        val changes = command.color == null || next != current.value
        colorReceipt = ThemeColorReceipt(command, revision + if (changes) 1 else 0)
        val kept = when {
            command.color == null -> undo()
            !changes -> write(current.value)
            else -> commitColorAware(checkNotNull(next), true)
        }
        if (!kept) colorReceipt = beforeReceipt
        ThemeColorOutcome(if (kept) "saved" else "notSaved", colorState(generation))
    }

    /** The native owner is the only snapshot/revision authority for the wider computer workspace. */
    internal fun workspaceState(generation: Long, owner: ThemeTrialOwner? = null,
        heartbeat: Boolean = false): ThemeWorkspaceState? = synchronized(lock) {
        if (!workspaceReady(generation, owner, heartbeat)) return@synchronized null
        val depth = colorHistory.zip(workspaceJournal.tags) { color, workspace -> color || workspace }
            .reversed().takeWhile { it }.size.coerceAtMost(history.size)
        val namesReady = named.size <= MAX_NAMED &&
            named.all { it.name.isNotBlank() && it.name.length <= MAX_NAME_LENGTH } &&
            named.map { it.name }.distinct().size == named.size
        ThemeWorkspaceState(revision, current.value, depth, workspaceJournal.pictures,
            if (namesReady) named.toList() else emptyList(), namesReady, workspaceTrialOwner?.active)
    }

    private fun workspaceReady(generation: Long, owner: ThemeTrialOwner?, heartbeat: Boolean): Boolean {
        val generationReady = generation == colorGeneration && colorReady
        if (!workspaceJournal.ready || revision < 0 || !generationReady) return false
        workspaceTrialOwner?.takeIf { it.remaining() == 0L }?.let(::cancelWorkspaceTrial)
        val owned = owner != null && workspaceTrialOwner === owner
        val allowed = trial.value == null || owned
        if (heartbeat && owned && allowed) owner.renew()
        return allowed
    }

    /** A bounded command receipt and its appearance/history publication are one atomic write. */
    internal fun editWorkspace(generation: Long, command: ThemeWorkspaceCommand,
        choice: ThemeLookChoice? = null, owner: ThemeTrialOwner? = null): ThemeWorkspaceOutcome = synchronized(lock) {
        val state = workspaceState(generation, owner)
            ?: return@synchronized ThemeWorkspaceOutcome("unavailable", null)
        val admission = if (ThemeWorkspaceCommand.read(command.json()) != command) {
            ThemeWorkspaceOutcome("refused", state)
        } else owner?.replay(command, state) ?: workspaceJournal.admission(command, state)
        when {
            admission != null -> admission
            command.action in setOf("try", "keep", "cancel") ->
                changeWorkspaceTrial(generation, command, state, choice, owner)
            state.trial != null -> ThemeWorkspaceOutcome("trialActive", state)
            command.action == "name" -> nameWorkspace(generation, command, state, choice)
            else -> {
                val selected = if (command.action == "look") choice?.forUse(named) else null
                if (command.action == "look" && selected == null) ThemeWorkspaceOutcome("conflict", state)
                else publishWorkspace(generation, command, state, selected)
            }
        }
    }

    /** Cleanup from an old session can never cancel a newer native or remote preview. */
    internal fun cancelWorkspaceTrial(owner: ThemeTrialOwner): Unit = synchronized(lock) {
        if (workspaceTrialOwner === owner) cancelTrial()
    }

    private fun retireWorkspaceTrial() {
        workspaceTrialOwner?.retire(); workspaceTrialOwner = null
    }

    private fun expireWorkspaceTrial(owner: ThemeTrialOwner, identity: String): Unit = synchronized(lock) {
        if (workspaceTrialOwner === owner && owner.active?.id == identity) {
            if (owner.remaining() == 0L) cancelWorkspaceTrial(owner) else owner.schedule(::expireWorkspaceTrial)
        }
    }

    private fun changeWorkspaceTrial(generation: Long, command: ThemeWorkspaceCommand, state: ThemeWorkspaceState,
        choice: ThemeLookChoice?, owner: ThemeTrialOwner?): ThemeWorkspaceOutcome = when {
        owner == null -> ThemeWorkspaceOutcome("refused", state)
        command.action == "try" -> if (state.trial == null && choice is ThemeLookChoice.Bundled) {
            startTrial(choice.snapshot.name, choice.current(named))
            workspaceTrialOwner = owner
            owner.begin(command, choice.snapshot.name, ::expireWorkspaceTrial)
            ThemeWorkspaceOutcome("trying", workspaceState(generation, owner))
        } else ThemeWorkspaceOutcome("refused", state)
        workspaceTrialOwner !== owner || state.trial?.id != command.value -> ThemeWorkspaceOutcome("conflict", state)
        command.action == "keep" -> keepWorkspaceTrial(generation, command, state, owner)
        else -> {
            owner.cancelled(command); cancelTrial()
            ThemeWorkspaceOutcome("cancelled", workspaceState(generation, owner))
        }
    }

    private fun keepWorkspaceTrial(generation: Long, command: ThemeWorkspaceCommand, state: ThemeWorkspaceState,
        owner: ThemeTrialOwner): ThemeWorkspaceOutcome {
        val candidate = trial.value?.second; val baseline = trialBase984
        return if (candidate == null || baseline == null) ThemeWorkspaceOutcome("conflict", state) else {
            val changed = candidate != baseline
            val before = workspaceJournal.stage(command, revision + if (changed) 1 else 0)
            current.value = baseline
            val kept = if (changed) commitColorAware(candidate, false, true) else write(candidate)
            if (kept) {
                trial.value = null; trialBase984 = null; retireWorkspaceTrial()
            } else {
                workspaceJournal.rollback(before); current.value = candidate
            }
            ThemeWorkspaceOutcome(if (kept) "saved" else "notSaved", workspaceState(generation, owner))
        }
    }

    private fun nameWorkspace(generation: Long, command: ThemeWorkspaceCommand,
        state: ThemeWorkspaceState, choice: ThemeLookChoice?): ThemeWorkspaceOutcome {
        val candidate = ThemeLookNaming.plan(command, state, choice)
        val next = candidate.names ?: return ThemeWorkspaceOutcome(candidate.refusal, state)
        val namesBefore = named.toList()
        val journalBefore = workspaceJournal.stage(command, revision)
        named.clear(); named.addAll(next)
        val kept = write(current.value)
        if (!kept) {
            named.clear(); named.addAll(namesBefore)
            workspaceJournal.rollback(journalBefore)
        }
        return ThemeWorkspaceOutcome(if (kept) "saved" else "notSaved", workspaceState(generation))
    }

    private fun publishWorkspace(generation: Long, command: ThemeWorkspaceCommand,
        state: ThemeWorkspaceState, selected: Look? = null): ThemeWorkspaceOutcome {
        val next = workspaceNext(command, selected)
        val pictures = when {
            command.action != "picture" -> workspaceJournal.pictures
            next == null -> null
            else -> workspaceJournal.pictures.dropped(current.value, next, checkNotNull(command.key), command.id)
        }
        if (command.action != "undo" && next == null || pictures == null) return ThemeWorkspaceOutcome("refused", state)
        val changed = command.action == "undo" || next != current.value
        val before = workspaceJournal.stage(command, revision + if (changed) 1 else 0)
        workspaceJournal.pictures = checkNotNull(pictures)
        val kept = when {
            command.action == "undo" -> undo()
            !changed -> write(current.value)
            else -> commitColorAware(checkNotNull(next), false, true)
        }
        if (!kept) workspaceJournal.rollback(before)
        return ThemeWorkspaceOutcome(if (kept) "saved" else "notSaved", workspaceState(generation))
    }

    private fun workspaceNext(command: ThemeWorkspaceCommand, selected: Look? = null): Look? = when (command.action) {
        "undo" -> null
        "look" -> selected?.let { inheritIcons(it, current.value) }
        "picture", "pictureDefault" -> {
            val key = checkNotNull(command.key)
            val next = workspacePictureCandidate(current.value, key, command.value)
            LookParts955.localEdit(current.value, next, key)?.takeIf {
                val rejected = refused(it)
                key !in rejected && "package-size" !in rejected && (rejected - refused(current.value)).isEmpty()
            }
        }
        "restore" -> workspaceJournal.pictures.restored(current.value,
            checkNotNull(command.key), checkNotNull(command.value))
        else -> workspaceCandidate(current.value, command.changes(), ::refused)
    }

    internal fun workspaceProblem(): Boolean = synchronized(lock) { workspaceJournal.problem }

    /** Native-only explicit repair: current look, revision, normal history and named looks stay intact. */
    internal fun recoverWorkspace(): Boolean = synchronized(lock) {
        if (!workspaceJournal.problem) return@synchronized true
        val kept = colorFileReady && trial.value == null && write(current.value, resetWorkspace = true)
        if (kept) {
            workspaceJournal.clear(ready = true, historySize = history.size)
            colorReady = true
            colorGeneration++
        }
        kept
    }

    fun resetAll(): Boolean = synchronized(lock) {
        val saved = nativeEditBase()
        val defaults = Look.EMPTY.copy(iconDependency = saved.iconDependency?.let { IconDependency984(null) })
        val nextMotion = motion.value?.let { AppearanceMotion() }
        if (fileUnreadable) {
            // Reset all is the person's own choice to start again, so it alone replaces an unreadable file: a new
            // saved file is written outright, even when the defaults are already shown, and the PC editor's state
            // starts again with it, as Recover does.
            history.clear(); colorHistory.clear(); colorReceipt = null
            revision++
            fileUnreadable = false
            if (!write(defaults, resetWorkspace = true, settings = nextMotion)) {
                fileUnreadable = true
                return@synchronized false
            }
            motion.value = nextMotion
            workspaceJournal.clear(ready = true, historySize = history.size)
            colorFileReady = true
            colorReady = true
            colorGeneration++
        } else if (!commitColorAware(defaults, false, baseline = saved, nextMotion = nextMotion)) {
            return@synchronized false
        }
        current.value = defaults
        trial.value = null; trialBase984 = null; retireWorkspaceTrial()
        resetGeneration.value++
        true
    }

    /**
     * Names the current look for reuse; an existing name gets this revision, older ones are kept. A name too long to
     * keep whole, or a new one when [MAX_NAMED] are kept, is refused: it never replaces a different name that shares
     * its start, and never drops the oldest (the pre-audit sweep before Codex's fifteenth re-audit; [nameRefusal]).
     */
    fun name(name: String): Boolean = synchronized(lock) {
        if (trial.value != null || nameRefusal(name) != null) return@synchronized false
        val clean = ThemeLookNaming.nativeName(name) ?: return@synchronized false
        val before = named.toList()
        named.removeAll { it.name == clean }
        named.add(0, NamedLook(clean, revision, current.value))
        if (write(current.value)) true else {
            named.clear(); named.addAll(before)
            false
        }
    }

    fun use(look: NamedLook): Boolean = commit(look.look)

    /**
     * All background-music song URIs currently referenced in Appearance (live setting + undo history) (X06).
     * Throws if Appearance storage is unreadable so callers fail closed and retain persisted read grants.
     */
    fun referencedSongUris(context: Context): Set<String> = synchronized(lock) {
        if (file == null) {
            val target = KeptAtomicFile(java.io.File(context.applicationContext.filesDir, "appearance.json"))
            if (target.baseFile.exists()) {
                val json = WholeJson.obj(String(target.readFully(), Charsets.UTF_8))
                val out = LinkedHashSet<String>()
                json.optJSONObject("motionSound")?.optString("song")?.takeIf { it.isNotBlank() }?.let(out::add)
                val hist = json.optJSONArray("history")
                if (hist != null) {
                    for (i in 0 until hist.length()) {
                        hist.optJSONObject(i)?.optJSONObject("motionSound")?.optString("song")
                            ?.takeIf { it.isNotBlank() }?.let(out::add)
                    }
                }
                return@synchronized out
            }
        }
        check(!fileUnreadable) { "Appearance file unreadable" }
        val out = LinkedHashSet<String>()
        motion.value?.song?.takeIf { it.isNotBlank() }?.let(out::add)
        history.forEach { rev -> rev.motion?.song?.takeIf { it.isNotBlank() }?.let(out::add) }
        out
    }

    /** A labelled trial: shown at once, kept only on [keepTrial], dropped on [cancelTrial] or the next start. */
    fun startTrial(label: String, look: Look) = synchronized(lock) {
        retireWorkspaceTrial()
        if (trial.value == null) trialBase984 = current.value
        val next = if (look.iconDependency == null) look.copy(iconDependency = current.value.iconDependency) else look
        trial.value = label to next; current.value = next
    }

    /** Merge at the deliberate Try action, not at the earlier picker/read snapshot. */
    fun startScopedTrial955(label: String, read: PackageRead.Ready, selection: LookScope955): LookMerge955 = synchronized(lock) {
        val unavailable = read.refused + read.unavailable
        val result = LookParts955.merge(current.value, read.look, selection, unavailable)
        startTrial(label, result.look)
        result
    }


    fun keepTrial(): Boolean = synchronized(lock) {
        val (_, look) = trial.value ?: return@synchronized false
        val saved = trialBase984 ?: durableLook()
        current.value = saved
        commit(look).also { accepted ->
            if (accepted) { trial.value = null; trialBase984 = null; retireWorkspaceTrial() }
            else current.value = look // Failed publication leaves the still-active preview visible.
        }
    }

    fun cancelTrial() = synchronized(lock) {
        current.value = trialBase984 ?: durableLook()
        trial.value = null; trialBase984 = null; retireWorkspaceTrial()
    }

    private fun durableLook(): Look = try {
        val bytes = file?.readFully() ?: return Look.EMPTY
        Look.of(WholeJson.obj(String(bytes, Charsets.UTF_8)).optJSONObject("look")).let {
            if (it.iconDependency == null && legacyIcon984 != null) {
                LookParts955.localEdit(it, it.copy(iconDependency = legacyIcon984), IconDependency984.KEY)
                    ?: it.also { iconProblem984 = true }
            } else it
        }
    } catch (_: IOException) { Look.EMPTY } catch (_: JSONException) { Look.EMPTY }

    private fun write(look: Look, resetWorkspace: Boolean = false,
        settings: AppearanceMotion? = motion.value): Boolean =
        BackupFileWrites.changing {
            val target = file ?: return@changing false
            if (fileUnreadable) return@changing false
            val json = JSONObject().put("schema", 1).put("revision", revision).put("look", look.toJson())
                .put("motionSound", settings?.toJson())
                .put("history", JSONArray(history.map { it.look.toJson().put("motionSound", it.motion?.toJson()) }))
                .put("colorHistory", JSONArray(colorHistory.toList())).put("colorReceipt", colorReceipt?.json())
                .put("workspaceReceipt", if (resetWorkspace) null else workspaceJournal.envelope)
                .put("workspaceHistory", if (resetWorkspace) null else workspaceJournal.historyEnvelope())
                .put("workspacePictures", if (resetWorkspace) null else workspaceJournal.picturesEnvelope())
                .put("workspaceFault", if (resetWorkspace) null else workspaceJournal.fault)
                .put("named", JSONArray(named.map { JSONObject().put("name", it.name).put("revision", it.revision).put("look", it.look.toJson()) }))
            publishAppearanceFile(target, json.toString().toByteArray(Charsets.UTF_8))
        }
}
