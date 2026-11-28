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
import android.media.AudioDeviceInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.NetworkChoice
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.TalkFailure
import com.goldenageretro.hardware.TalkSession
import com.goldenageretro.hardware.TalkStep
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Microphone capability and lifecycle regressions (INV-376; baseline 279).
 * Proves truthful refusal when input is missing, muted or unknown, session retirement on removal,
 * truthful disconnection message when other input remains, no auto-listening on reconnect,
 * deterministic observation event handling, listener cleanup, and preserved network controls.
 */
@RunWith(AndroidJUnit4::class)
class VoiceInputCapabilityTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val now = AtomicLong(1_000)
    private val effects = Collections.synchronizedList(mutableListOf<TalkEffect>())
    @Volatile private var controller: VoiceController? = null

    private class TestAudioDeviceObserver : AudioDeviceObserver {
        @Volatile var listener: AudioDeviceListener? = null
        @Volatile var registerSucceeds: Boolean = true
        @Volatile var unregistered: Boolean = false

        override fun register(context: Context, listener: AudioDeviceListener): Boolean {
            return if (registerSucceeds) {
                this.listener = listener
                this.unregistered = false
                true
            } else {
                false
            }
        }

        override fun unregister(context: Context, listener: AudioDeviceListener) {
            if (this.listener === listener) {
                this.listener = null
                this.unregistered = true
            }
        }
    }

    private val defaultTestObserver = TestAudioDeviceObserver()

    private fun text(id: Int) = context.getString(id)
    private fun present(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()

    private var previousVoiceOn = true

    @Before
    fun setUp() {
        previousVoiceOn = VoiceSwitch.on(context)
        VoiceSwitch.set(context, true)
    }

    @After
    fun tearDown() {
        VoiceSwitch.set(context, previousVoiceOn)
    }

    private fun screen(
        input: (() -> VoiceInput)? = null,
        permitted: Boolean = true,
        recognizer: Recognizer = Recognizer.OnDevice,
        observer: AudioDeviceObserver = defaultTestObserver,
    ) {
        controller = null
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column(Modifier.fillMaxSize()) {
                    VoiceScreen(
                        theme = theme,
                        clock = { now.get() },
                        permittedCheck = { permitted },
                        recognizerCheck = { recognizer },
                        inputCheck = input,
                        observer = observer,
                        effects = { e -> effects += e },
                        onController = { c -> controller = c },
                    )
                }
            }
        }
        ui.waitUntil(5_000) { controller != null && ui.activity.unhandledY != null }
    }

    /**
     * Service present and permission granted with no microphone input (T376):
     * Explains missing microphone truthfully without showing Listening or starting capture.
     */
    @Test fun servicePresentAndPermissionGrantedWithNoInputExplainsNoMicrophone() {
        screen(input = { VoiceInput.Missing }, permitted = true, recognizer = Recognizer.OnDevice)
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center); up() }
        ui.waitForIdle()
        assertTrue("explains no microphone truthfully", present(R.string.voice_no_microphone))
        assertFalse("never shows listening", present(R.string.voice_listening))
        assertTrue("nothing started in effects", effects.isEmpty())
        assertTrue("search results pane stays ready", present(R.string.voice_results_later))
    }

    /**
     * Muted or blocked input (T376):
     * Explains muted microphone truthfully without showing Listening.
     */
    @Test fun blockedOrMutedInputExplainsMutedTruthfully() {
        screen(input = { VoiceInput.Muted }, permitted = true, recognizer = Recognizer.OnDevice)
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center); up() }
        ui.waitForIdle()
        assertTrue("explains muted microphone truthfully", present(R.string.voice_microphone_muted))
        assertFalse("never shows listening", present(R.string.voice_listening))
        assertTrue("nothing started in effects", effects.isEmpty())
    }

    /**
     * Unknown or uncheckable input observation (T376):
     * Explains unknown microphone status truthfully without showing Listening.
     */
    @Test fun unknownInputObservationExplainsMicrophoneUnknownTruthfully() {
        screen(input = { VoiceInput.Unknown }, permitted = true, recognizer = Recognizer.OnDevice)
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center); up() }
        ui.waitForIdle()
        assertTrue("explains microphone unknown truthfully", present(R.string.voice_microphone_unknown))
        assertFalse("never shows listening", present(R.string.voice_listening))
        assertTrue("nothing started in effects", effects.isEmpty())
    }

    /**
     * Disconnecting microphone during active capture retires the exact session and rejects late callbacks (T376).
     * Non-microphone output removal does not interrupt capture; only microphone source removal retires capture.
     * When no microphone remains, explains no microphone truthfully.
     */
    @Test fun removalDuringCaptureRetiresSessionAndRejectsLateCallbacks() {
        val inputState = mutableStateOf(VoiceInput.Available)
        val testObserver = TestAudioDeviceObserver()
        screen(input = { inputState.value }, permitted = true, recognizer = Recognizer.OnDevice, observer = testObserver)
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
        ui.waitUntil(5_000) { present(R.string.voice_listening) }
        val session = effects.filterIsInstance<TalkEffect.Start>().single().session

        // Deterministic output removal event: does not cancel active capture
        ui.runOnIdle {
            testObserver.listener?.onAudioDevicesRemoved(
                listOf(AudioDeviceDescription(isSource = false, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
            )
        }
        ui.waitForIdle()
        assertTrue("listening continues after non-microphone output device removal", present(R.string.voice_listening))

        // Deterministic microphone source removal when no microphone remains in inventory
        ui.runOnIdle {
            inputState.value = VoiceInput.Missing
            testObserver.listener?.onAudioDevicesRemoved(
                listOf(AudioDeviceDescription(isSource = true, type = AudioDeviceInfo.TYPE_USB_HEADSET))
            )
        }
        ui.waitForIdle()
        assertTrue("effects contain cancellation for session", effects.contains(TalkEffect.Cancel(session)))
        assertFalse("listening stopped", present(R.string.voice_listening))
        assertTrue("explains missing microphone truthfully after disconnect", present(R.string.voice_no_microphone))

        // Late callback arriving after retirement has no effect
        ui.runOnUiThread { controller?.deliver(session, "late speech words") }
        ui.waitForIdle()
        assertFalse("late words never shown as heard", ui.onAllNodesWithText(context.getString(R.string.voice_you_said, "late speech words")).fetchSemanticsNodes().isNotEmpty())
    }

    /**
     * When microphone source is removed during active capture but another input remains in inventory,
     * retires the capture conservatively and explains disconnected truthfully without claiming no microphone (T376).
     */
    @Test fun removalDuringCaptureWhenAnotherMicrophoneRemainsExplainsDisconnectedTruthfully() {
        val inputState = mutableStateOf(VoiceInput.Available)
        val testObserver = TestAudioDeviceObserver()
        screen(input = { inputState.value }, permitted = true, recognizer = Recognizer.OnDevice, observer = testObserver)
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
        ui.waitUntil(5_000) { present(R.string.voice_listening) }
        val session = effects.filterIsInstance<TalkEffect.Start>().single().session

        // Microphone source removal while another microphone remains available
        ui.runOnIdle {
            testObserver.listener?.onAudioDevicesRemoved(
                listOf(AudioDeviceDescription(isSource = true, type = AudioDeviceInfo.TYPE_USB_HEADSET))
            )
        }
        ui.waitForIdle()
        assertTrue("effects contain cancellation for session", effects.contains(TalkEffect.Cancel(session)))
        assertFalse("listening stopped", present(R.string.voice_listening))
        assertTrue("explains microphone disconnected truthfully", present(R.string.voice_microphone_disconnected))
        assertFalse("does not falsely claim no microphone", present(R.string.voice_no_microphone))
    }

    /**
     * Reconnection updates availability without auto-listening; requires a fresh explicit press (T376).
     * Triggered via observer event without direct dismiss() call.
     */
    @Test fun reconnectPermitsNewExplicitPressWithoutAutoListen() {
        val inputState = mutableStateOf(VoiceInput.Missing)
        val testObserver = TestAudioDeviceObserver()
        screen(input = { inputState.value }, permitted = true, recognizer = Recognizer.OnDevice, observer = testObserver)
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center); up() }
        ui.waitForIdle()
        assertTrue("explains no microphone", present(R.string.voice_no_microphone))

        // Reconnect microphone: observer callback triggers dismiss() on registered listener
        ui.runOnIdle {
            inputState.value = VoiceInput.Available
            testObserver.listener?.onAudioDevicesAdded(
                listOf(AudioDeviceDescription(isSource = true, type = AudioDeviceInfo.TYPE_USB_HEADSET))
            )
        }
        ui.waitForIdle()
        assertFalse("does not automatically start listening", present(R.string.voice_listening))
        assertTrue("hold button is ready for fresh explicit press", present(R.string.voice_hold))

        // Explicit press now listens
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
        ui.waitUntil(5_000) { present(R.string.voice_listening) }
        ui.onNodeWithContentDescription(text(R.string.voice_hold)).performTouchInput { up() }
    }

    /**
     * Audio device callback registration failure reports unknown input truthfully (T376).
     */
    @Test fun supervisionRegistrationFailureReportsUnknownTruthfully() {
        val testObserver = TestAudioDeviceObserver().apply { registerSucceeds = false }
        screen(input = null, permitted = true, recognizer = Recognizer.OnDevice, observer = testObserver)
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center); up() }
        ui.waitForIdle()
        assertTrue("explains microphone unknown truthfully", present(R.string.voice_microphone_unknown))
        assertFalse("never shows listening", present(R.string.voice_listening))
        assertTrue("nothing started in effects", effects.isEmpty())
    }

    /**
     * Disposing the screen unregisters the audio device listener from the injected observer (INV-376).
     */
    @Test fun listenerCleanupOnDispose() {
        val testObserver = TestAudioDeviceObserver()
        screen(input = { VoiceInput.Available }, observer = testObserver)
        assertFalse("registered initially", testObserver.unregistered)
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        assertTrue("unregistered on dispose", testObserver.unregistered)
    }

    /**
     * Network consent controls in TalkQuestion are preserved for NeedsNetworkChoice and NetworkDeclined (INV-175).
     */
    @Test fun networkConsentControlsPreservedInTalkQuestion() {
        val testController = VoiceController(context, { now.get() }, null, { VoiceInput.Available })
        testController.press(permitted = true, recognizer = Recognizer.OnDevice, input = VoiceInput.Available)

        // NeedsNetworkChoice shows title, body, Use it and Not now buttons
        testController.step(TalkStep(TalkState.NeedsNetworkChoice, emptyList(), 1L))
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column {
                    TalkQuestion(theme, testController.talk, testController, allow = {})
                }
            }
        }
        ui.waitForIdle()
        assertTrue("shows network title", present(R.string.voice_network_title))
        assertTrue("shows network body", present(R.string.voice_network_body))
        assertTrue("shows use it button", present(R.string.voice_network_use))
        assertTrue("shows not now button", present(R.string.voice_not_now))

        // Click Use it
        ui.onNodeWithText(text(R.string.voice_network_use)).performClick()
        ui.waitUntil(5_000) { testController.talk == TalkState.Idle }
        assertEquals(NetworkChoice.Accepted, testController.choice)
        assertEquals(TalkState.Idle, testController.talk)

        // NetworkDeclined shows declined heading and body
        testController.step(TalkStep(TalkState.Unavailable(Unavailability.NetworkDeclined), emptyList(), 1L))
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column {
                    TalkQuestion(theme, testController.talk, testController, allow = {})
                }
            }
        }
        ui.waitForIdle()
        assertTrue("shows network declined heading", present(R.string.voice_network_declined))
        assertTrue("shows network body", present(R.string.voice_network_body))

        // Click Not now
        ui.onNodeWithText(text(R.string.voice_not_now)).performClick()
        ui.waitForIdle()
        assertEquals(NetworkChoice.Declined, testController.choice)
        assertEquals(TalkState.Idle, testController.talk)
    }

    /**
     * Actual ERROR_AUDIO is truthful capture failure (T376, INV-161/162/164/179/376).
     */
    @Test fun audioRecordingErrorExplainsAudioErrorTruthfully() {
        screen(input = { VoiceInput.Available }, permitted = true, recognizer = Recognizer.OnDevice)
        ui.onNodeWithText(text(R.string.voice_hold)).performTouchInput { down(center) }
        ui.waitUntil(5_000) { present(R.string.voice_listening) }
        val session = effects.filterIsInstance<TalkEffect.Start>().single().session
        ui.onNodeWithContentDescription(text(R.string.voice_hold)).performTouchInput { up() }

        // Inject TalkFailure.AudioError (from SpeechRecognizer.ERROR_AUDIO)
        ui.runOnUiThread {
            controller?.step(TalkSession.error(controller!!.talk, controller!!.captureRevision, session, TalkFailure.AudioError))
        }
        ui.waitForIdle()
        assertTrue("explains audio recording error truthfully", present(R.string.voice_audio_error))
    }

    /**
     * Eligible external microphone device classes are counted as valid microphone inputs (INV-376).
     */
    @Test fun eligibleExternalInputClassesAreRecognized() {
        assertTrue("builtin mic is eligible", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertTrue("wired headset is eligible", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertTrue("usb headset is eligible", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_USB_HEADSET))
        assertTrue("usb device is eligible", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_USB_DEVICE))
        assertTrue("bluetooth sco is eligible", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            assertTrue("ble headset is eligible on api 31+", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_BLE_HEADSET))
        }
    }

    /**
     * Non-microphone and output audio devices are excluded from microphone eligibility (INV-376).
     */
    @Test fun nonMicrophoneAndOutputDevicesAreExcluded() {
        assertFalse("output device is excluded even if type matches mic", VoiceInputCapability.isEligibleMicrophone(isSource = false, type = AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertFalse("builtin speaker is excluded", VoiceInputCapability.isEligibleMicrophone(isSource = false, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse("builtin speaker is excluded as input", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse("bluetooth a2dp is excluded", VoiceInputCapability.isEligibleMicrophone(isSource = false, type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertFalse("line analog is excluded", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_LINE_ANALOG))
        assertFalse("line digital is excluded", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_LINE_DIGITAL))
        assertFalse("fm tuner is excluded", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_FM_TUNER))
        assertFalse("tv tuner is excluded", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_TV_TUNER))
        assertFalse("telephony is excluded", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_TELEPHONY))
        assertFalse("remote submix is excluded", VoiceInputCapability.isEligibleMicrophone(isSource = true, type = AudioDeviceInfo.TYPE_REMOTE_SUBMIX))
    }

    /**
     * VoiceCapture start guard rechecks availability at start-time before invoking SpeechRecognizer (INV-376).
     */
    @Test fun voiceCaptureStartGuardRechecksAvailabilityAtStartTime() {
        val capturedErrors = mutableListOf<TalkFailure>()
        ui.runOnUiThread {
            val captureMissing = VoiceCapture(
                context = context,
                onResult = { _, _ -> },
                onError = { _, failure -> capturedErrors += failure },
                inputCheck = { VoiceInput.Missing },
            )
            captureMissing.apply(TalkEffect.Start(session = 100L, onDevice = false))
            assertEquals(listOf(TalkFailure.AudioError), capturedErrors)

            capturedErrors.clear()
            val captureMuted = VoiceCapture(
                context = context,
                onResult = { _, _ -> },
                onError = { _, failure -> capturedErrors += failure },
                inputCheck = { VoiceInput.Muted },
            )
            captureMuted.apply(TalkEffect.Start(session = 101L, onDevice = false))
            assertEquals(listOf(TalkFailure.AudioError), capturedErrors)

            capturedErrors.clear()
            val captureUnknown = VoiceCapture(
                context = context,
                onResult = { _, _ -> },
                onError = { _, failure -> capturedErrors += failure },
                inputCheck = { VoiceInput.Unknown },
            )
            captureUnknown.apply(TalkEffect.Start(session = 102L, onDevice = false))
            assertEquals(listOf(TalkFailure.AudioError), capturedErrors)
        }
    }

    @Test fun refusedAudioServiceLookupStaysUnknownAndDoesNotRegister() {
        val refused = object : android.content.ContextWrapper(context) {
            override fun getSystemService(name: String): Any? = throw SecurityException("synthetic service refusal")
        }
        val listener = object : AudioDeviceListener {
            override fun onAudioDevicesRemoved(devices: List<AudioDeviceDescription>) = Unit
            override fun onAudioDevicesAdded(devices: List<AudioDeviceDescription>) = Unit
        }
        assertEquals(VoiceInput.Unknown, VoiceInputCapability.check(refused))
        assertFalse(DefaultAudioDeviceObserver.register(refused, listener))
        DefaultAudioDeviceObserver.unregister(refused, listener)
    }

    @Test fun sharedLibraryAppsHoldUsesTheSameDisconnectAndReconnectBoundary() {
        val input = mutableStateOf(VoiceInput.Available)
        val observer = TestAudioDeviceObserver()
        var hold: TalkHold? = null
        var heard = 0
        ui.activityRule.scenario.onActivity { it.setContent {
            val current = rememberTalkHold(clock = { now.get() }, permittedCheck = { true },
                recognizerCheck = { Recognizer.OnDevice }, inputCheck = { input.value },
                observer = observer, effects = { effects += it }, onHeard = { heard++ })
            androidx.compose.runtime.SideEffect { hold = current }
        } }
        ui.waitUntil(5_000) { hold != null && observer.listener != null }
        ui.runOnIdle {
            val activeHold = checkNotNull(hold)
            activeHold.down()
            assertTrue(activeHold.controller.talk is TalkState.Listening)
            observer.listener!!.onAudioDevicesRemoved(listOf(AudioDeviceDescription(false, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
            assertTrue(activeHold.controller.talk is TalkState.Listening)
            val session = (activeHold.controller.talk as TalkState.Listening).session
            input.value = VoiceInput.Missing
            observer.listener!!.onAudioDevicesRemoved(listOf(AudioDeviceDescription(true, AudioDeviceInfo.TYPE_USB_HEADSET)))
            assertEquals(TalkState.Unavailable(Unavailability.NoMicrophone), activeHold.controller.talk)
            assertTrue(effects.contains(TalkEffect.Cancel(session)))
            activeHold.controller.deliver(session, "late shared capture")
            assertEquals(TalkState.Unavailable(Unavailability.NoMicrophone), activeHold.controller.talk)
            input.value = VoiceInput.Available
            observer.listener!!.onAudioDevicesAdded(listOf(AudioDeviceDescription(true, AudioDeviceInfo.TYPE_USB_HEADSET)))
            assertEquals(TalkState.Idle, activeHold.controller.talk)
            assertEquals(1, effects.filterIsInstance<TalkEffect.Start>().size)
            activeHold.down()
            assertTrue(activeHold.controller.talk is TalkState.Listening)
            assertEquals(2, effects.filterIsInstance<TalkEffect.Start>().size)
        }
        ui.waitForIdle()
        assertEquals(0, heard)
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        assertTrue(observer.unregistered)
    }

    @Test fun replacedObserverCannotCancelANewerSharedCapture() {
        val first = TestAudioDeviceObserver()
        val second = TestAudioDeviceObserver()
        val currentObserver = mutableStateOf<AudioDeviceObserver>(first)
        var hold: TalkHold? = null
        ui.activityRule.scenario.onActivity { it.setContent {
            val current = rememberTalkHold(clock = { now.get() }, permittedCheck = { true },
                recognizerCheck = { Recognizer.OnDevice }, inputCheck = { VoiceInput.Available },
                observer = currentObserver.value, effects = { effects += it }, onHeard = {})
            androidx.compose.runtime.SideEffect { hold = current }
        } }
        ui.waitUntil(5_000) { first.listener != null && hold != null }
        val retired = checkNotNull(first.listener)
        ui.runOnIdle { checkNotNull(hold).down(); currentObserver.value = second }
        ui.waitUntil(5_000) { second.listener != null && first.unregistered }
        ui.runOnIdle {
            val activeHold = checkNotNull(hold)
            activeHold.down()
            val listening = activeHold.controller.talk
            assertTrue(listening is TalkState.Listening)
            retired.onAudioDevicesRemoved(listOf(AudioDeviceDescription(true, AudioDeviceInfo.TYPE_USB_HEADSET)))
            assertEquals(listening, activeHold.controller.talk)
        }
    }
}
