/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Process;
import android.os.SystemClock;
import android.provider.MediaStore;

/** Framework-only receiver in the test APK's distinct UID/process. Never shipped or a general file endpoint. */
public final class ClipShare782Receiver extends Activity {
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Bundle report = new Bundle();
        try {
            if (!"com.goldenageretro.launcher.proof.test".equals(getPackageName())
                    || !"com.goldenageretro.launcher.proof".equals(getCallingPackage())) {
                throw new SecurityException("not the isolated proof caller782");
            }
            Intent request = getIntent();
            String token = request.getStringExtra("clip782.token");
            String[] values = request.getStringArrayExtra("clip782.uris");
            if (token == null || token.length() != 36 || values == null || values.length != 3
                    || !Intent.ACTION_SEND.equals(request.getAction()) || !"video/mp4".equals(request.getType())) {
                throw new IllegalArgumentException("invalid bounded probe782");
            }
            report.putString("token", token);
            report.putInt("uid", Process.myUid());
            report.putInt("pid", Process.myPid());
            report.putString("package", getPackageName());
            report.putString("caller", getCallingPackage());
            report.putInt("flags", request.getFlags());
            report.putBoolean("broadRead", checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE")
                    == PackageManager.PERMISSION_GRANTED || checkSelfPermission("android.permission.READ_MEDIA_VIDEO")
                    == PackageManager.PERMISSION_GRANTED || Environment.isExternalStorageManager());
            report.putInt("persisted", getContentResolver().getPersistedUriPermissions().size());
            ClipData clip = request.getClipData();
            report.putInt("clipCount", clip == null ? 0 : clip.getItemCount());
            report.putString("clipUri", clip == null || clip.getItemCount() == 0
                    ? null : String.valueOf(clip.getItemAt(0).getUri()));
            report.putBoolean("streamPresent", request.hasExtra(Intent.EXTRA_STREAM));
            for (int index = 0; index < values.length; index++) {
                Uri uri = canonical782(values[index]);
                report.putInt("read" + index, checkUriPermission(uri, Process.myPid(), Process.myUid(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION));
                report.putInt("write" + index, checkUriPermission(uri, Process.myPid(), Process.myUid(),
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION));
                try { report.putInt("frames" + index, frames782(uri)); }
                catch (Exception error) {
                    report.putInt("frames" + index, -1);
                    report.putString("error" + index, error.getClass().getSimpleName());
                }
            }
            setResult(RESULT_OK, new Intent().putExtra("clip782.report", report));
        } catch (Exception error) {
            report.putString("fixtureError", error.toString());
            setResult(RESULT_CANCELED, new Intent().putExtra("clip782.report", report));
        } finally { finish(); }
    }

    private Uri canonical782(String value) {
        if (value.length() > 256) throw new IllegalArgumentException("oversized fixture URI782");
        Uri uri = Uri.parse(value);
        long id = ContentUris.parseId(uri);
        Uri expected = ContentUris.withAppendedId(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), id);
        if (id <= 0 || !expected.equals(uri)) throw new IllegalArgumentException("not a canonical video URI782");
        return uri;
    }

    /** Independent full decoder: capability checks alone never count as successful access. */
    private int frames782(Uri uri) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(this, uri, null);
            MediaFormat format = null;
            for (int track = 0; track < extractor.getTrackCount(); track++) {
                MediaFormat candidate = extractor.getTrackFormat(track);
                if (MediaFormat.MIMETYPE_VIDEO_AVC.equals(candidate.getString(MediaFormat.KEY_MIME))) {
                    format = candidate;
                    extractor.selectTrack(track);
                    break;
                }
            }
            if (format == null) throw new IllegalArgumentException("no AVC fixture track782");
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            codec.configure(format, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int frames = 0;
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (!outputDone && SystemClock.elapsedRealtime() < deadline) {
                if (!inputDone) {
                    int input = codec.dequeueInputBuffer(10000);
                    if (input >= 0) {
                        int size = extractor.readSampleData(codec.getInputBuffer(input), 0);
                        inputDone = size < 0;
                        codec.queueInputBuffer(input, 0, Math.max(0, size),
                                inputDone ? 0 : extractor.getSampleTime(),
                                inputDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!inputDone) extractor.advance();
                    }
                }
                int output = codec.dequeueOutputBuffer(info, 10000);
                if (output >= 0) {
                    if (info.size > 0) frames++;
                    outputDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    codec.releaseOutputBuffer(output, false);
                }
            }
            if (!outputDone) throw new IllegalStateException("bounded decode deadline782");
            return frames;
        } finally {
            if (codec != null) codec.release();
            extractor.release();
        }
    }
}
