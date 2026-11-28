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

/** Baseline405 test-APK service: independent process, no Kotlin runtime, audio or network. */
public class AppsRecognitionFixture extends RecognitionService {
    /** The app under test: this test package's name without ".test" (the debug app or its isolated copy). */
    private String target() {
        String own = getPackageName();
        return own.endsWith(".test") ? own.substring(0, own.length() - ".test".length()) : own;
    }
    private Callback current;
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
        ArrayList<String> fixture = new ArrayList<>();
        fixture.add(resultWords());
        Bundle result = new Bundle();
        result.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, fixture);
        try {
            listener.results(result);
        } catch (RemoteException disconnected) {
            // A retired client gets no result; the test cannot accept a missing native dispatch.
        }
    }

    /**
     * Fixed test vocabulary; subclasses remain in the test APK and share the same native admission checks. "open
     * Settings" is also the global Android Settings command, so the Apps page's own launch asks for Contacts instead
     * (baseline 1099).
     */
    private volatile String words = "open Settings";

    protected String resultWords() {
        return words;
    }

    @Override
    protected void onCancel(Callback listener) {
        if (current == listener) current = null;
    }

    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        // The test reads the other process through Android, never an instrumentation-process static.
        for (String arg : args) {
            if (arg.equals("apps405-phrase=contacts")) words = "open Contacts";
        }
        writer.println("APPS405_NATIVE_STARTS=" + starts);
    }
}
