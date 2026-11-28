/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.TalkFailure
import com.goldenageretro.hardware.VoiceInput
import kotlin.coroutines.cancellation.CancellationException

/**
 * Android's speech recognizer behind [com.goldenageretro.hardware.TalkSession] (IMPLEMENTATION-BASELINE-29, INV-376). One
 * recognizer per talk; it asks for one best result, prefers offline, and never records or keeps audio or text (INV-162).
 * Results are reported once with their session; retired recognizers have no callback authority (baseline246,
 * INV-163). Platform refusal uses the controller's existing failure state, without a retry. Main thread only.
 */
internal class VoiceCapture(
    private val context: Context,
    private val onResult: (Long, String) -> Unit,
    private val onError: (Long, TalkFailure) -> Unit,
    private val inputCheck: (() -> VoiceInput)? = null,
) {
    private class Capture(val session: Long, val recognizer: SpeechRecognizer)
    private var current: Capture? = null

    fun apply(effect: TalkEffect) {
        when (effect) {
            is TalkEffect.Start -> start(effect.session, effect.onDevice)
            is TalkEffect.Stop -> current?.takeIf { it.session == effect.session }?.let { capture ->
                try {
                    if (speechCall { capture.recognizer.stopListening(); true } != true) fail(capture)
                } catch (cancelled: CancellationException) {
                    retireOnCancellation(capture, cancelled)
                }
            }
            is TalkEffect.Cancel -> current?.takeIf { it.session == effect.session }?.let { close() }
        }
    }

    fun close() {
        // Retire before Android can call back while cancel/destroy runs. Neither a late result nor an old effect
        // can affect the next hold; destroy is attempted even when cancel refuses (INV-161/163).
        val capture = current ?: return
        current = null
        var cancelled: CancellationException? = null
        try {
            try { speechCall { capture.recognizer.cancel() } }
            catch (failure: CancellationException) { cancelled = failure; throw failure }
        } finally {
            try { speechCall { capture.recognizer.destroy() } }
            catch (failure: CancellationException) {
                val primary = cancelled
                if (primary == null) throw failure
                if (primary !== failure) primary.addSuppressed(failure)
            }
        }
    }

    private fun start(session: Long, onDevice: Boolean) {
        close()
        // Recheck input capability before actual start (INV-376)
        val input = inputCheck?.invoke() ?: VoiceInputCapability.check(context)
        if (input != VoiceInput.Available) {
            onError(session, TalkFailure.AudioError)
            return
        }
        // A requested on-device route must never fall through to a network recognizer, even for an invalid effect.
        if (onDevice && Build.VERSION.SDK_INT < 31) { onError(session, TalkFailure.RecognizerError); return }
        val created = speechCall { if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else SpeechRecognizer.createSpeechRecognizer(context)
        } ?: run { onError(session, TalkFailure.RecognizerError); return }
        val capture = Capture(session, created)
        current = capture
        val listener = object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                if (current !== capture) return
                val text = speechCall {
                    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                }
                if (text == null) fail(capture) else finish(capture, text)
            }
            override fun onError(error: Int) {
                if (current !== capture) return
                when (error) {
                    // Heard nothing usable: the same as an empty result, not a fault.
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> finish(capture, "")
                    SpeechRecognizer.ERROR_AUDIO -> fail(capture, TalkFailure.AudioError)
                    else -> fail(capture, TalkFailure.RecognizerError)
                }
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            // Offline only where Android offers on-device recognition. On a recognizer the user already agreed may use the
            // network (Android 11), asking for offline fails outright when the device has no offline language pack: found on
            // the Odin 2026-09-27 ("Failed to get language pack of required locale"), every hold stopped at once.
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        try {
            if (speechCall { created.setRecognitionListener(listener); true } != true) { fail(capture); return }
            if (current !== capture) return
            if (speechCall { created.startListening(intent); true } != true) fail(capture)
        } catch (cancelled: CancellationException) {
            retireOnCancellation(capture, cancelled)
        }
    }

    /** A final callback consumes its capture before delivery, so the controller never keeps an open recognizer. */
    private fun finish(capture: Capture, text: String) {
        if (current !== capture) return
        close()
        onResult(capture.session, text)
    }

    /** Refusal belongs only to the capture that made the platform call; it cannot fail a newer hold. */
    private fun fail(capture: Capture, failure: TalkFailure = TalkFailure.RecognizerError) {
        if (current !== capture) return
        close()
        onError(capture.session, failure)
    }

    /** Cancellation still retires a current capture; cleanup cannot replace the original cancellation. */
    private fun retireOnCancellation(capture: Capture, cancelled: CancellationException): Nothing {
        if (current === capture) try { close() }
        catch (cleanup: CancellationException) { if (cleanup !== cancelled) cancelled.addSuppressed(cleanup) }
        throw cancelled
    }

    companion object {
        /** On-device where Android 12+ offers it; otherwise any recognizer, which may use the network. */
        fun available(context: Context): Recognizer = speechCall { when {
            Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) -> Recognizer.OnDevice
            SpeechRecognizer.isRecognitionAvailable(context) -> Recognizer.NetworkOnly
            else -> Recognizer.None
        } } ?: Recognizer.None
    }
}

/** Only Android recognizer calls use this boundary. Cancellation and fatal errors are never a usable answer. */
private inline fun <T> speechCall(call: () -> T): T? = try {
    call()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: RuntimeException) {
    null
}
