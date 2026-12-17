/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.custom

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.keyboardField
import com.goldenageretro.launcher.keyboardHost
import com.goldenageretro.launcher.rememberKeyboardOnRequest
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.launcher.tight
import com.goldenageretro.persistence.EndpointRefusal
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Revision-bound transient form state for [CustomProviderPage] (INV-FA-14).
 * Ensures a slow initial load never overwrites user edits, a late Test result never attaches to a modified draft,
 * changing provider identity clears stale key drafts, and a pending Remove never wipes newer user edits.
 */
internal class CustomProviderFormState {
    var name by mutableStateOf("")
        private set
    var header by mutableStateOf("")
        private set
    var key by mutableStateOf("")
        private set
    var text by mutableStateOf("")
        private set
    var check by mutableStateOf<CustomCheck?>(null)
    var test by mutableStateOf<CustomTest?>(null)
    var status by mutableStateOf<Int?>(null)
    var editRevision: Long = 0L
        private set
    private var touched = false
    private var keyBoundOrigin: String? = null

    fun applyInitialLoad(savedName: String, savedHeader: String, savedText: String): Boolean {
        if (touched) return false
        name = savedName
        header = savedHeader
        text = savedText
        return true
    }

    fun editName(value: String) {
        if (value != name) clearDraftKey()
        name = value
        markEdited()
    }

    fun editHeader(value: String) {
        if (value.isBlank() || value != header) clearDraftKey()
        header = value
        markEdited()
    }

    /**
     * Updates the provider definition and clears any typed key whenever the parsed canonical origin is absent,
     * unparseable, or differs from the origin the key was entered under (closing `A -> blank -> B`, INV-5D-08).
     */
    fun editDefinition(value: String) {
        val newOrigin = extractOrigin(value)
        if (key.isNotEmpty() && (newOrigin == null || keyBoundOrigin == null || newOrigin != keyBoundOrigin)) {
            clearDraftKey()
        }
        text = value
        markEdited()
    }

    fun editKey(value: String) {
        key = value
        keyBoundOrigin = if (value.isNotEmpty()) extractOrigin(text) else null
        touched = true
        editRevision++
        test = null
        status = null
    }

    private fun clearDraftKey() {
        key = ""
        keyBoundOrigin = null
    }

    private fun markEdited() {
        touched = true
        editRevision++
        check = null
        test = null
        status = null
    }

    fun captureTicket(): Long = editRevision

    fun applyTestResult(ticket: Long, result: CustomTest): Boolean {
        if (ticket != editRevision) return false
        test = result
        return true
    }

    /** Refuses stale save outcomes before mutating either [key] or [status] (INV-FA-14). */
    fun applySaveOutcome(ticket: Long, outcome: CustomProviders.Saving, statusRes: Int): Boolean {
        if (ticket != editRevision) return false
        if (outcome == CustomProviders.Saving.SAVED) {
            clearDraftKey()
        }
        status = statusRes
        return true
    }

    /** Refuses stale removal outcomes before mutating either [status] or draft fields (INV-FA-14). */
    fun applyRemoved(ticket: Long, removed: Boolean, removedRes: Int, notRemovedRes: Int): Boolean {
        if (ticket != editRevision) return false
        if (!removed) {
            status = notRemovedRes
            return false
        }
        status = removedRes
        name = ""
        header = ""
        clearDraftKey()
        text = ""
        check = null
        test = null
        return true
    }

    private fun extractOrigin(raw: String): String? {
        val fieldMatch = ORIGIN_FIELD_RE.find(raw)
        if (fieldMatch != null) return fieldMatch.groupValues[1].lowercase()
        val match = ORIGIN_RE.find(raw) ?: return null
        return match.groupValues[1].lowercase()
    }

    private companion object {
        val ORIGIN_FIELD_RE = Regex(""""origin"\s*:\s*"https://([^/"'\s]+)""", RegexOption.IGNORE_CASE)
        val ORIGIN_RE = Regex("https://([^/\"'\\s]+)", RegexOption.IGNORE_CASE)
    }
}

/**
 * Settings, Custom art source (IMP-09.04, INV-FA-14): a person's own provider as a data-only definition, an optional
 * key kept in the protected vault and sent only to the source's own origin, Check, Test one game and Save. A test shows
 * the request, the answer and the first picture, and saves nothing; saving a source never rewrites the library.
 */
@Composable
internal fun CustomProviderPage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val form = remember { CustomProviderFormState() }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // One Remove at a time: a second press while one runs is ignored, never a second forget.
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { CustomProviders.saved(context) }?.let { (savedName, savedHeader, savedText) ->
            form.applyInitialLoad(savedName, savedHeader, savedText)
        }
    }
    fun checked(): CustomSource? {
        val result = CustomProviders.check(form.name, form.header, form.text)
        form.check = result
        return (result as? CustomCheck.Ready)?.source
    }
    var area by remember { mutableStateOf(CustomArea875.Source) }
    CustomProviderLayout875(theme, area, { area = it }, information = {
        form.check?.let { Copy(checkLine(it), theme, MetricRole.CAPTION,
            if (it is CustomCheck.Ready) ColorRole.MUTED else ColorRole.ACCENT) }
        if (busy) Copy(stringResource(R.string.custom_testing), theme, MetricRole.CAPTION, ColorRole.MUTED)
        form.status?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        form.test?.let { TestResult(theme, it) }
    }) {
        when (area) {
            CustomArea875.Source -> {
                SignInField(theme, stringResource(R.string.custom_name), form.name, secret = false) { form.editName(it) }
                SignInField(theme, stringResource(R.string.custom_header), form.header, secret = false) { form.editHeader(it) }
            }
            CustomArea875.Definition -> DefinitionField(theme, form.text) { form.editDefinition(it) }
            CustomArea875.Key -> {
                if (form.header.isNotBlank()) SignInField(theme, stringResource(R.string.custom_key), form.key, secret = true) { form.editKey(it) }
                else Copy(stringResource(R.string.connected875_no_header), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                Action(stringResource(R.string.custom_check), theme, compact = true) { checked(); form.status = null }
                Action(stringResource(R.string.custom_test), theme, compact = true) {
                    val source = checked() ?: return@Action
                    if (busy) return@Action
                    val ticket = form.captureTicket()
                    val typed = form.key.trim().ifEmpty { null }
                    busy = true; form.test = null
                    scope.launch {
                        try {
                            val https = AppProviderPauses.client(context)
                            val outcome = withContext(Dispatchers.IO) {
                                try {
                                    if (source.keyHeader == null || typed != null) CustomProviders.test(context, https, source, typed)
                                    else CustomProviders.withKey(context, source) { saved -> CustomProviders.test(context, https, source, saved) }
                                        ?: CustomTest.KeyUnavailable
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) { CustomTest.Unreachable }
                            }
                            form.applyTestResult(ticket, outcome)
                        } finally {
                            busy = false
                        }
                    }
                }
                Action(stringResource(R.string.custom_save), theme, compact = true, primary = true) {
                    val source = checked() ?: return@Action
                    if (saving) return@Action
                    saving = true
                    val ticket = form.captureTicket()
                    val typed = form.key
                    scope.launch {
                        try {
                            // The key is kept only beside a saved definition (13-01).
                            val savedOutcome = CustomProviders.saveWithKey(context, source, typed)
                            val statusRes = when (savedOutcome) {
                                CustomProviders.Saving.SAVED -> R.string.custom_saved
                                CustomProviders.Saving.KEY_UNCONFIRMED -> R.string.custom_saved_key_unconfirmed
                                CustomProviders.Saving.NOT_SAVED -> R.string.custom_not_saved
                                CustomProviders.Saving.UNCONFIRMED -> R.string.custom_unconfirmed
                            }
                            form.applySaveOutcome(ticket, savedOutcome, statusRes)
                        } finally {
                            saving = false
                        }
                    }
                }
                Action(stringResource(R.string.custom_remove), theme, compact = true) {
                    if (removing) return@Action
                    removing = true
                    val ticket = form.captureTicket()
                    val checkedSource = (form.check as? CustomCheck.Ready)?.source
                    scope.launch {
                        try {
                            // The saved source's own key is forgotten, whether or not the page checked it (INV-113).
                            val removed = CustomProviders.removeWithKey(context, checkedSource)
                            form.applyRemoved(ticket, removed, R.string.custom_removed, R.string.custom_not_removed)
                        } finally {
                            removing = false
                        }
                    }
                }
            }
    }
}

/** The definition, typed or pasted; the keyboard opens only when asked (INV-307). */
@Composable
private fun DefinitionField(theme: Theme, value: String, onValue: (String) -> Unit) {
    val entry = rememberKeyboardOnRequest()
    val label = stringResource(R.string.custom_definition)
    val shape = RoundedCornerShape(theme.tight())
    Box(Modifier.fillMaxWidth().heightIn(min = 120.dp).background(theme.ink(ColorRole.INSET), shape).keyboardHost(entry)
        .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.INSET), shape).padding(12.dp)) {
        if (value.isEmpty()) Copy(label, theme, MetricRole.CAPTION, ColorRole.MUTED)
        BasicTextField(value, onValue, Modifier.fillMaxWidth().keyboardField(entry).semantics { contentDescription = label },
            textStyle = TextStyle(color = theme.ink(ColorRole.TEXT), fontSize = theme.metric(MetricRole.CAPTION).sp,
                fontFamily = FontFamily.Monospace),
            cursorBrush = SolidColor(theme.ink(ColorRole.FOCUS)),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
    }
}

@Composable
private fun checkLine(check: CustomCheck): String = when (check) {
    is CustomCheck.Ready -> stringResource(R.string.custom_ready, check.source.definition.imageRoles.joinToString { it.wire })
    CustomCheck.NotJson -> stringResource(R.string.custom_not_json)
    CustomCheck.BadName -> stringResource(R.string.custom_bad_name)
    CustomCheck.BadHeader -> stringResource(R.string.custom_bad_header)
    CustomCheck.BadResponseMap -> stringResource(R.string.custom_bad_response)
    is CustomCheck.Refused -> stringResource(R.string.custom_refused, refusalName(check.refusal), check.field ?: "—")
}

private fun refusalName(refusal: EndpointRefusal): String = refusal.name.replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase()

@Composable
private fun TestResult(theme: Theme, test: CustomTest) {
    when (test) {
        is CustomTest.Found -> {
            Copy(stringResource(R.string.custom_test_game, test.game), theme, MetricRole.CAPTION)
            Copy(test.request, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 4)
            Copy(stringResource(R.string.custom_test_found, test.title ?: "—", test.roles.joinToString { it.wire }.ifEmpty { "—" }),
                theme, MetricRole.CAPTION)
            if (test.refusedMedia > 0) Copy(stringResource(R.string.custom_test_refused_media, test.refusedMedia), theme,
                MetricRole.CAPTION, ColorRole.ACCENT)
            test.picture?.let { Image(it.asImageBitmap(), test.title, Modifier.sizeIn(maxWidth = 240.dp, maxHeight = 240.dp)) }
        }
        CustomTest.NoGame -> Copy(stringResource(R.string.custom_test_no_game), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        CustomTest.MissingValue -> Copy(stringResource(R.string.custom_test_missing), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        CustomTest.KeyUnavailable -> Copy(stringResource(R.string.custom_test_key), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        is CustomTest.Answered -> {
            Copy(test.request, theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 4)
            Copy(stringResource(R.string.custom_test_status, test.status), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
        CustomTest.TooLarge -> Copy(stringResource(R.string.custom_test_too_large), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        CustomTest.Unreadable -> Copy(stringResource(R.string.custom_test_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        CustomTest.Unreachable -> Copy(stringResource(R.string.custom_test_unreachable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        CustomTest.Paused -> Copy(stringResource(R.string.custom_test_paused), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
}
