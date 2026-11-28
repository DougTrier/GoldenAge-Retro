/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/** Where a profile's claim came from. Never merged (DEVICE-CATALOG-UPDATES §5). */
enum class ProfileSource(val token: String) {
    ManufacturerDocumented("manufacturer-documented"),
    UserReported("user-reported"),
    TestedConfiguration("tested-configuration"),
}

/** What may be done with a profile (DEVICE-PROFILE-MATCHING §3). Derived, never read from a catalog. */
enum class ProfileConfidence { Tested, Reported, Generic }

/** One variant of a device profile the user can choose between, such as a model revision. */
data class ProfileVariant(val id: String, val label: String)

/** One catalog entry: the device fields that identify it, where the entry came from, and the settings it suggests. */
data class DeviceProfile(
    val id: String,
    val models: Set<String>,
    val devices: Set<String>,
    val board: String?,
    val abis: Set<String>?,
    val fingerprintPrefix: String?,
    val source: ProfileSource,
    val date: String,
    val suggestions: Map<String, String>,
    val variants: List<ProfileVariant>,
    /** The name of the display that sits on top, as Android names it, measured on the device (baseline 1143). */
    val topScreen: String? = null,
)

/** The result of reading a device catalog: every profile, or the whole catalog refused. */
sealed interface CatalogParse {
    data class Parsed(val profiles: List<DeviceProfile>) : CatalogParse
    /** The whole catalog is refused; the caller keeps its previous valid catalog. */
    data class Rejected(val reason: String, val line: Int) : CatalogParse
}

/**
 * The single bounded parser for the bundled baseline and any future update, docs/baselines/IMPLEMENTATION-BASELINE-16.md §3.
 * Every bound is enforced while reading. The format is flat: `catalog`, then `record … end` blocks of
 * `key value` lines. Anything unknown, duplicated or out of range rejects the whole catalog.
 */
object DeviceCatalog {
    const val FORMAT = "gra-devices"
    const val VERSION = "1"
    const val MAX_BYTES: Long = 64L * 1024 * 1024
    const val MAX_RECORDS = 50_000
    const val MAX_VARIANTS = 32
    const val MAX_FIELD_BYTES = 1_024
    const val PARSE_BUDGET_MS = 5_000L
    private val ID = Regex("[a-z0-9][a-z0-9-]{0,63}")
    private val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val SINGLE = setOf("board", "fingerprint-prefix", "source", "date", "abis", "top-screen")

    fun parse(text: String, nowMs: () -> Long = System::currentTimeMillis): CatalogParse {
        val started = nowMs()
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return CatalogParse.Rejected("catalog exceeds $MAX_BYTES bytes", 0)
        val lines = text.split('\n')
        fun reject(reason: String, index: Int) = CatalogParse.Rejected(reason, index + 1)
        if (lines.firstOrNull()?.trimEnd('\r') != "catalog $FORMAT $VERSION") return reject("missing or unsupported catalog header", 0)
        val profiles = ArrayList<DeviceProfile>()
        val ids = HashSet<String>(); val keys = HashSet<String>()
        var index = 1
        while (index < lines.size) {
            if (nowMs() - started > PARSE_BUDGET_MS) return reject("parse budget exceeded", index)
            val line = lines[index].trimEnd('\r')
            if (line.isEmpty() || line.startsWith("#")) { index++; continue }
            val head = line.split(' ', limit = 2)
            if (head.size != 2 || head[0] != "record") return reject("expected a record", index)
            val id = head[1]
            if (!ID.matches(id) || !ids.add(id)) return reject("invalid or duplicate record id", index)
            if (profiles.size >= MAX_RECORDS) return reject("more than $MAX_RECORDS records", index)
            val models = LinkedHashSet<String>(); val devices = LinkedHashSet<String>()
            val single = HashMap<String, String>(); val suggestions = LinkedHashMap<String, String>()
            val variants = ArrayList<ProfileVariant>()
            index++
            var closed = false
            while (index < lines.size) {
                val field = lines[index].trimEnd('\r')
                if (field == "end") { closed = true; index++; break }
                if (field.toByteArray(Charsets.UTF_8).size > MAX_FIELD_BYTES) return reject("field exceeds $MAX_FIELD_BYTES bytes", index)
                val parts = field.split(' ', limit = 2)
                if (parts.size != 2 || parts[1].isEmpty() || parts[1] != parts[1].trim()) return reject("malformed field", index)
                val (key, value) = parts
                when (key) {
                    "model" -> if (!models.add(value)) return reject("duplicate model", index)
                    "device" -> if (!devices.add(value)) return reject("duplicate device", index)
                    in SINGLE -> if (single.put(key, value) != null) return reject("duplicate $key", index)
                    "suggest" -> {
                        val kv = value.split(' ', limit = 2)
                        if (kv.size != 2 || !ID.matches(kv[0]) || suggestions.put(kv[0], kv[1]) != null) return reject("malformed suggestion", index)
                    }
                    "variant" -> {
                        val kv = value.split(' ', limit = 2)
                        if (kv.size != 2 || !ID.matches(kv[0]) || variants.any { it.id == kv[0] }) return reject("malformed variant", index)
                        if (variants.size >= MAX_VARIANTS) return reject("more than $MAX_VARIANTS variants", index)
                        variants += ProfileVariant(kv[0], kv[1])
                    }
                    else -> return reject("unknown field '$key'", index)
                }
                index++
            }
            if (!closed) return reject("record not closed", index - 1)
            if (models.isEmpty() && devices.isEmpty()) return reject("record has no identifying field", index - 1)
            for (key in models.map { "model:$it" } + devices.map { "device:$it" }) {
                if (!keys.add(key)) return reject("identifying key used by two records", index - 1)
            }
            val source = ProfileSource.entries.singleOrNull { it.token == single["source"] } ?: return reject("missing or unknown source", index - 1)
            // A catalog can never assert what only this project's own matrix can earn.
            if (source == ProfileSource.TestedConfiguration) return reject("a catalog cannot claim a tested configuration", index - 1)
            val date = single["date"]?.takeIf { DATE.matches(it) } ?: return reject("missing or malformed date", index - 1)
            profiles += DeviceProfile(id, models, devices, single["board"], single["abis"]?.split(',')?.toSet(),
                single["fingerprint-prefix"], source, date, suggestions, variants, single["top-screen"])
        }
        return CatalogParse.Parsed(profiles)
    }
}

/** A locally owned proof that this project's matrix ran on this exact build and app version. None exist yet. */
data class QualificationRecord(val profileId: String, val fingerprint: String, val appVersion: String)

/** Which catalog profile, if any, fits this device. */
sealed interface ProfileMatch {
    data class Matched(val profile: DeviceProfile, val confidence: ProfileConfidence, val variantCandidates: List<ProfileVariant>) : ProfileMatch
    /** Two or more profiles fit: generic behaviour, candidates offered for the user to choose. */
    data class Ambiguous(val candidates: List<DeviceProfile>) : ProfileMatch
    data object Generic : ProfileMatch
}

/** docs/baselines/IMPLEMENTATION-BASELINE-16.md §4. Deterministic, explainable, never a model allowlist. */
object DeviceMatcher {

    fun match(device: DeviceFields, catalog: List<DeviceProfile>, qualifications: List<QualificationRecord> = emptyList(),
        appVersion: String = ""): ProfileMatch {
        val model = (device.model as? Observed.Known)?.value
        val name = (device.device as? Observed.Known)?.value
        val board = (device.board as? Observed.Known)?.value
        val abis = (device.supportedAbis as? Observed.Known)?.value?.toSet()
        val fingerprint = (device.fingerprint as? Observed.Known)?.value
        val fits = catalog.filter { profile ->
            val identifies = (model != null && model in profile.models) || (name != null && name in profile.devices)
            // A known observation that disagrees with a stated expectation rules the profile out.
            val contradicted = (model != null && profile.models.isNotEmpty() && model !in profile.models) ||
                (name != null && profile.devices.isNotEmpty() && name !in profile.devices) ||
                (board != null && profile.board != null && board != profile.board) ||
                (abis != null && profile.abis != null && !abis.containsAll(profile.abis)) ||
                (fingerprint != null && profile.fingerprintPrefix != null && !fingerprint.startsWith(profile.fingerprintPrefix))
            val corroborated = (board != null && board == profile.board) ||
                (abis != null && profile.abis != null && abis.containsAll(profile.abis)) ||
                (fingerprint != null && profile.fingerprintPrefix != null && fingerprint.startsWith(profile.fingerprintPrefix))
            identifies && corroborated && !contradicted
        }.sortedBy { it.id }
        val profile = when (fits.size) {
            0 -> return ProfileMatch.Generic
            1 -> fits.single()
            else -> return ProfileMatch.Ambiguous(fits)
        }
        val tested = fingerprint != null && qualifications.any {
            it.profileId == profile.id && it.fingerprint == fingerprint && it.appVersion == appVersion
        }
        return ProfileMatch.Matched(profile, if (tested) ProfileConfidence.Tested else ProfileConfidence.Reported,
            profile.variants.takeIf { it.size > 1 }.orEmpty())
    }
}

/** Where a setting's value came from: the user's own choice, a profile, or the generic default. */
enum class SettingOrigin { User, Profile, Generic }

/** The value in effect and where it came from; [offered] is a Reported suggestion shown but not applied. */
data class EffectiveSetting(val value: String, val origin: SettingOrigin, val offered: String?, val reducedBy: String?)

/** docs/baselines/IMPLEMENTATION-BASELINE-16.md §5. Reads desired and suggested values; writes nothing. */
object DeviceSettings {
    fun resolve(setting: String, desired: String?, genericDefault: String, match: ProfileMatch, unavailableReason: String?): EffectiveSetting {
        val matched = match as? ProfileMatch.Matched
        val suggestion = matched?.profile?.suggestions?.get(setting)
        val automatic = matched != null && suggestion != null && matched.confidence == ProfileConfidence.Tested
        // Shown whenever it is not the value already in effect: a user override still sees what the profile recommends.
        val offered = suggestion?.takeIf { it != desired && !(automatic && desired == null) }
        // A missing capability lowers what is in effect now; the desired value is kept for when it returns.
        if (unavailableReason != null) return EffectiveSetting(genericDefault, SettingOrigin.Generic, null, unavailableReason)
        return when {
            desired != null -> EffectiveSetting(desired, SettingOrigin.User, offered, null)
            automatic -> EffectiveSetting(suggestion, SettingOrigin.Profile, null, null)
            else -> EffectiveSetting(genericDefault, SettingOrigin.Generic, offered, null)
        }
    }
}

/**
 * The bundled baseline: only records whose identifying fields were measured on real hardware
 * (docs/baselines/IMPLEMENTATION-BASELINE-16.md §6). Unowned devices are not added from memory or marketing names.
 */
object BundledCatalog {
    val TEXT: String = """
        catalog gra-devices 1
        # Measured on the owner's device, read-only, 2026-09-24. Brand reads "google" and manufacturer
        # "alps"; neither is used, by design. Build.BOARD is ro.product.board (odinlite_6877_fhd_v1),
        # not ro.board.platform (mt6877), which this app never reads.
        record odin-lite-m2
        model OdinLite_M2
        device odinlite_6877_fhd_v1
        board odinlite_6877_fhd_v1
        abis arm64-v8a,armeabi-v7a,armeabi
        source user-reported
        date 2026-09-24
        end
        # Measured read-only on the owner's devices (config/verify-devices.json identities): the model and
        # ABI list from the device, and the stable start of its build fingerprint as corroboration.
        record retroid-pocket-5
        model Retroid Pocket 5
        abis arm64-v8a,armeabi-v7a,armeabi
        fingerprint-prefix qti/kona/kona:
        source user-reported
        date 2026-10-04
        end
        record ayn-thor
        model AYN Thor
        abis arm64-v8a,armeabi-v7a,armeabi
        fingerprint-prefix qti/kalama/kalama:
        top-screen Built-in Screen
        source user-reported
        date 2026-09-25
        end
    """.trimIndent() + "\n"
}
