/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * A generated game library served through the real Storage Access Framework (IMPLEMENTATION-BASELINE-41). It is
 * packaged only in the instrumentation APK, which runs as its own app: the launcher reaches it through DocumentsUI and
 * a system-issued tree grant, exactly as it reaches a user's SD card folder. FOLDERS folders of GAMES Game Boy Color
 * cartridges each, generated headers only (no copyrighted content), enough that a scan is still running when the test
 * interrupts it.
 *
 * <p>Java, not Kotlin: this provider runs in the instrumentation package's own process, and the app's test APK does
 * not carry the Kotlin runtime (the app under test supplies it to the test code, not to this process).
 */
public final class ScanFixtureProvider extends DocumentsProvider {
    // Read the packaged field: a constant expression can leave Kotlin callers bound to a prior APK variant.
    public static final String AUTHORITY = fixtureAuthority();

    private static String fixtureAuthority() {
        return com.goldenageretro.launcher.test.BuildConfig.APPLICATION_ID + ".scan-fixture";
    }
    public static final String ROOT = "scan-fixture";
    public static final String TITLE = "Goldenage Scan Fixture";
    public static final int FOLDERS = 10;
    public static final int GAMES = 100;
    private static final int CARTRIDGE_BYTES = 32 * 1024;
    private static final long MODIFIED = 1_758_000_000_000L;
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS};
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};

    @Override public boolean onCreate() { return true; }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection != null ? projection : ROOT_COLUMNS);
        cursor.newRow()
            .add(Root.COLUMN_ROOT_ID, ROOT)
            .add(Root.COLUMN_DOCUMENT_ID, ROOT)
            .add(Root.COLUMN_TITLE, TITLE)
            .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_IS_CHILD);
        return cursor;
    }

    @Override public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        if (!exists(documentId)) throw new FileNotFoundException(documentId);
        row(cursor, documentId);
        return cursor;
    }

    @Override public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(projection != null ? projection : DOCUMENT_COLUMNS);
        if (parentDocumentId.equals(ROOT)) {
            for (int folder = 0; folder < FOLDERS; folder++) row(cursor, ROOT + "/System " + folder);
        } else if (isFolder(parentDocumentId)) {
            for (int game = 0; game < GAMES; game++) row(cursor, parentDocumentId + "/Game " + game + ".gbc");
        } else {
            throw new FileNotFoundException(parentDocumentId);
        }
        return cursor;
    }

    @Override public boolean isChildDocument(String parentDocumentId, String documentId) {
        return documentId.startsWith(parentDocumentId + "/");
    }

    @Override public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (!documentId.endsWith(".gbc") || !exists(documentId)) throw new FileNotFoundException(documentId);
        return ParcelFileDescriptor.open(cartridgeFile(), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private static boolean isFolder(String id) {
        if (!id.startsWith(ROOT + "/System ")) return false;
        String rest = id.substring((ROOT + "/System ").length());
        if (rest.contains("/")) return false;
        try { int n = Integer.parseInt(rest); return n >= 0 && n < FOLDERS; } catch (NumberFormatException e) { return false; }
    }

    private static boolean exists(String id) {
        if (id.equals(ROOT) || isFolder(id)) return true;
        int slash = id.lastIndexOf('/');
        if (slash < 0 || !isFolder(id.substring(0, slash))) return false;
        String name = id.substring(slash + 1);
        if (!name.startsWith("Game ") || !name.endsWith(".gbc")) return false;
        try {
            int n = Integer.parseInt(name.substring(5, name.length() - 4));
            return n >= 0 && n < GAMES;
        } catch (NumberFormatException e) { return false; }
    }

    private static void row(MatrixCursor cursor, String id) {
        boolean file = id.endsWith(".gbc");
        cursor.newRow()
            .add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_MIME_TYPE, file ? "application/octet-stream" : Document.MIME_TYPE_DIR)
            .add(Document.COLUMN_DISPLAY_NAME, id.equals(ROOT) ? TITLE : id.substring(id.lastIndexOf('/') + 1))
            .add(Document.COLUMN_SIZE, file ? Long.valueOf(CARTRIDGE_BYTES) : null)
            .add(Document.COLUMN_LAST_MODIFIED, MODIFIED)
            .add(Document.COLUMN_FLAGS, 0);
    }

    /** One generated cartridge image shared by every game: a valid header with the title TEST. */
    private synchronized File cartridgeFile() throws FileNotFoundException {
        File file = new File(getContext().getCacheDir(), "scan-fixture.gbc");
        if (file.exists() && file.length() == CARTRIDGE_BYTES) return file;
        byte[] bytes = new byte[CARTRIDGE_BYTES];
        byte[] title = {'T', 'E', 'S', 'T'};
        System.arraycopy(title, 0, bytes, 0x134, title.length);
        bytes[0x143] = (byte) 0xC0;
        int sum = 0;
        for (int i = 0x134; i <= 0x14C; i++) sum = sum - (bytes[i] & 0xFF) - 1;
        bytes[0x14D] = (byte) sum;
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        } catch (IOException e) {
            throw new FileNotFoundException("fixture cartridge: " + e.getMessage());
        }
        return file;
    }
}
