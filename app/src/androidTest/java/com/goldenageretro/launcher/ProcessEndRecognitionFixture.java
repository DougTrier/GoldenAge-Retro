/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.ArrayList;

/**
 * QA-09.15 test-APK recognizer (IMPLEMENTATION-BASELINE-540), selected only on the owned disposable API 30 emulator by
 * the host script: no audio, network or Kotlin runtime, only the debug app may use it. It answers every finished listen
 * with one fixed canary phrase, which the next start must not show, store or log (INV-162), and reports through
 * {@code dumpsys} whether a listen is open, so a test can see that the recognizer was still listening when the host
 * ended the app and that nothing keeps listening for the ended process (INV-161).
 */
public final class ProcessEndRecognitionFixture extends RecognitionService {
    /** The canary: no game, command or text the app ships contains it. */
    public static final String WORDS = "quasar marigold";
    /** The app under test: this test package's name without ".test" (the debug app or its isolated copy). */
    private String target() {
        String own = getPackageName();
        return own.endsWith(".test") ? own.substring(0, own.length() - ".test".length()) : own;
    }
    // Written on the service's main thread, read by dump on a binder thread.
    private volatile Callback current;
    private volatile int starts;

    @Override
    protected void onStartListening(Intent intent, Callback listener) {
        try {
            int uid = getPackageManager().getApplicationInfo(target(), 0).uid;
            if (listener.getCallingUid() != uid || !target().equals(intent.getStringExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE))) {
                listener.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
                return;
            }
            current = listener;
            starts++;
            listener.readyForSpeech(new Bundle());
        } catch (PackageManager.NameNotFoundException | RemoteException disconnected) {
            current = null;
        }
    }

    @Override
    protected void onStopListening(Callback listener) {
        if (current != listener) return;
        current = null;
        ArrayList<String> heard = new ArrayList<>();
        heard.add(WORDS);
        Bundle result = new Bundle();
        result.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, heard);
        try {
            listener.results(result);
        } catch (RemoteException disconnected) {
            // An ended client gets no result.
        }
    }

    /** Android cancels the listen of a client whose process ended (its binder died); nothing keeps listening for it. */
    @Override
    protected void onCancel(Callback listener) {
        if (current == listener) current = null;
    }

    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        // Read from the app's test through Android, never through a static of another process.
        writer.println("QA0915_STARTS=" + starts);
        writer.println("QA0915_LISTENING=" + (current != null ? 1 : 0));
    }
}
