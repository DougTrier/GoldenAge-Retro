/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hardware

import android.content.Context
import android.util.AtomicFile
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.hardware.BundledCatalog
import com.goldenageretro.hardware.CatalogParse
import com.goldenageretro.hardware.DeviceCatalog
import com.goldenageretro.hardware.DeviceMatcher
import com.goldenageretro.hardware.ProfileMatch
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * This device against the bundled device catalog (IMP-02.02; DEVICE-PROFILE-MATCHING): the catalog is parsed by the one
 * bounded parser and matched by the deterministic matcher, never a model allowlist. Catalog updates arrive only inside a
 * signed app release (October 13 decision: no separate update channel, so the APK signature is the catalog's), and a
 * catalog that fails to parse leaves the generic behaviour. A variant the person picks is their own and is kept: a newer
 * catalog never overwrites it, and it is offered again only if the catalog no longer lists it.
 */
internal object DeviceProfiles {
    fun match(context: Context): ProfileMatch {
        val parsed = DeviceCatalog.parse(BundledCatalog.TEXT) as? CatalogParse.Parsed ?: return ProfileMatch.Generic
        return DeviceMatcher.match(AndroidCapabilityObserver(context).observe().device, parsed.profiles)
    }
}

/** The person's chosen device variant, kept in one atomically replaced file; null when none is chosen. */
internal class DeviceVariantChoice(private val file: File) {
    // Only matched profiles in the fixed bundled catalog are requested by the application UI.
    private val selections = mutableMapOf<String, DeviceVariantSelection>()

    @MainThread internal fun selection(profileId: String, io: CoroutineDispatcher): DeviceVariantSelection =
        selections.getOrPut(profileId) { DeviceVariantSelection(profileId, this, io) }

    fun read(profileId: String): String? = synchronized(fileLock) {
        choices()?.optString(profileId)?.ifBlank { null }
    }

    fun write(profileId: String, variantId: String): Boolean = synchronized(fileLock) {
        val json = choices()
        if (json == null) false else {
            json.put(profileId, variantId)
            replace(json)
        }
    }

    /** Only a genuinely absent file starts empty; unreadable or damaged preferences stay intact. */
    private fun choices(): JSONObject? = try {
        WholeJson.obj(String(KeptAtomicFile(file).readFully(), Charsets.UTF_8))
    } catch (_: FileNotFoundException) {
        if (file.exists()) null else JSONObject()
    } catch (_: IOException) {
        null
    } catch (_: org.json.JSONException) {
        null
    }

    /** Held under the shared lock through finish and verification; completion alone is not an acknowledgment. */
    private fun replace(json: JSONObject): Boolean {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        file.parentFile?.mkdirs()
        val atomic = KeptAtomicFile(file)
        val stream = try { atomic.startWrite() } catch (_: IOException) { return false }
        val finished = try {
            stream.write(bytes)
            atomic.finishWrite(stream)
            true
        } catch (_: IOException) {
            atomic.failWrite(stream)
            false
        }
        return finished && try { atomic.readFully().contentEquals(bytes) } catch (_: IOException) { false }
    }

    /** The final intent check and write share the file boundary; an obsolete job cannot queue behind a newer commit. */
    internal fun writeWhileCurrent(profileId: String, value: String, current: () -> Boolean): Boolean? =
        synchronized(fileLock) { if (current()) write(profileId, value) else null }

    companion object {
        // Reopened stores and both screens share the same process; AtomicFile itself does not serialize access.
        private val fileLock = Any()
        private val opening = Any()
        private var processStore: DeviceVariantChoice? = null

        fun open(context: Context): DeviceVariantChoice {
            val file = File(context.filesDir, "hardware/device-variant.json")
            return synchronized(opening) {
                processStore?.takeIf { it.file == file }
                    ?: DeviceVariantChoice(file).also { processStore = it }
            }
        }
    }
}

/** "This device" in Arrange your screens: the matched profile, how sure the match is, and its variant choice. */
@Composable
internal fun DeviceProfileSection(theme: Theme) {
    val context = LocalContext.current.applicationContext
    var match by remember { mutableStateOf<ProfileMatch?>(null) }
    val store = remember(context) { DeviceVariantChoice.open(context) }
    LaunchedEffect(context) {
        match = withContext(Dispatchers.IO) { DeviceProfiles.match(context) }
    }
    when (val shown = match) {
        null -> Unit
        ProfileMatch.Generic -> Copy(stringResource(R.string.device502_generic), theme, MetricRole.CAPTION, ColorRole.MUTED)
        is ProfileMatch.Ambiguous -> Copy(stringResource(R.string.device502_ambiguous), theme, MetricRole.CAPTION, ColorRole.MUTED)
        is ProfileMatch.Matched -> {
            Copy(stringResource(R.string.device502_matched, shown.profile.models.firstOrNull() ?: shown.profile.id), theme,
                MetricRole.CAPTION, ColorRole.TEXT)
            DeviceVariantChoices(theme, shown.profile.id, shown.variantCandidates, store)
        }
    }
}
