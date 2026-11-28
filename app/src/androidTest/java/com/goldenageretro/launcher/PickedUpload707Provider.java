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
import android.os.Binder;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Test-package process only: immutable generated data, actual read observations and no mutation/control endpoint. */
public final class PickedUpload707Provider extends DocumentsProvider {
    public static final String TITLE = "Goldenage Picked Upload 707";
    public static final String NAME = "picked-upload707-oversized.bin";
    public static final int SIZE = 65_537;
    public static final String ZERO_NAME = "picked-upload707-zero.bin";
    public static final String EXACT_NAME = "picked-upload707-exact.bin";
    public static final String UNKNOWN_NAME = "picked-upload707-unknown.bin";
    public static final int UNKNOWN_BYTE = 19;
    public static final String DRIFT_NAME = "picked-upload707-drift.bin";
    private static final String[] EXTRA_LEAVES = {"zero.bin", "exact.bin", "drift.bin"};
    private static final String[] EXTRA_NAMES = {ZERO_NAME, EXACT_NAME, DRIFT_NAME};
    private static final int[] EXTRA_SIZES = {0, 65_536, 65_536};
    private static final int MAX_OWNERS = 16;
    private static final int MAX_DESCRIPTORS = 16;
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,
        Root.COLUMN_TITLE, Root.COLUMN_FLAGS};
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_FLAGS};
    private final Object observations = new Object();
    private final Map<Integer, Counts> owners = new HashMap<>();
    private String epoch;
    private String rootId;
    private String fileId;
    private File fixture;
    private final Map<String, File> extras = new HashMap<>();
    private HandlerThread callbackThread;
    private Handler callbackHandler;
    private int active;
    private String unknownId;
    private final Map<Integer, PipeOwner> pipeOwners = new HashMap<>();
    private int pipeReservations;
    private int pipeIssued;
    private int pipeFailures;

    private static final class PipeOwner {
        long names;
        final List<PipeReceipt> receipts = new ArrayList<>();
    }
    private static final class PipeReceipt {
        final int ordinal;
        final long stat;
        final int initialUnread;
        final ParcelFileDescriptor.AutoCloseInputStream observer;
        PipeReceipt(int ordinal, long stat, int initialUnread, ParcelFileDescriptor.AutoCloseInputStream observer) {
            this.ordinal = ordinal; this.stat = stat; this.initialUnread = initialUnread; this.observer = observer;
        }
    }


    public static String authority() {
        return com.goldenageretro.launcher.test.BuildConfig.APPLICATION_ID + ".picked-upload707";
    }

    private static final class Counts {
        long queries;
        long opens;
        long sizes;
        long reads;
        long bytes;
        int active;
        long names;
        long completedReads;
        long lastReportedSize = -1;
        final Map<String, Counts> documents = new HashMap<>();
    }

    @Override public boolean onCreate() {
        epoch = UUID.randomUUID().toString();
        rootId = epoch + "/root";
        fileId = epoch + "/oversized.bin";
        unknownId = epoch + "/unknown.bin";
        try {
            File parent = getContext().getCacheDir().getCanonicalFile();
            File directory = new File(parent, "picked-upload707-" + epoch);
            if (!directory.mkdir() || !directory.getCanonicalFile().equals(directory.getAbsoluteFile())
                    || !directory.getCanonicalFile().getParentFile().equals(parent)) {
                throw new IOException("Cannot create contained new provider fixture");
            }
            fixture = new File(directory, NAME);
            if (!fixture.createNewFile() || !fixture.getCanonicalFile().equals(fixture.getAbsoluteFile())
                    || !fixture.getCanonicalFile().getParentFile().equals(directory)) {
                throw new IOException("Cannot create exclusive provider document");
            }
            try (FileOutputStream output = new FileOutputStream(fixture)) {
                byte[] scratch = new byte[8192];
                for (int offset = 0; offset < SIZE;) {
                    int count = Math.min(scratch.length, SIZE-offset);
                    for (int i = 0; i < count; i++) scratch[i] = valueAt(offset+i);
                    output.write(scratch, 0, count);
                    offset += count;
                }
            }
            if (fixture.length() != SIZE) throw new IOException("Provider fixture length mismatch");
            for (int index = 0; index < EXTRA_LEAVES.length; index++) {
                File extra = new File(directory, EXTRA_NAMES[index]);
                if (!extra.createNewFile() || !extra.getCanonicalFile().equals(extra.getAbsoluteFile())
                        || !extra.getCanonicalFile().getParentFile().equals(directory))
                    throw new IOException("Cannot create exclusive extra document");
                try (FileOutputStream output = new FileOutputStream(extra)) {
                    byte[] scratch = new byte[8192];
                    for (int offset = 0; offset < EXTRA_SIZES[index];) {
                        int count = Math.min(scratch.length, EXTRA_SIZES[index]-offset);
                        for (int i = 0; i < count; i++) scratch[i] = valueAt(offset+i);
                        output.write(scratch, 0, count);
                        offset += count;
                    }
                }
                if (extra.length() != EXTRA_SIZES[index]) throw new IOException("Extra fixture length mismatch");
                extras.put(epoch + "/" + EXTRA_LEAVES[index], extra);
            }
        } catch (IOException failure) {
            // Owned test-package retirement handles exceptional setup remnants; never touch another package's files.
            throw new IllegalStateException("707 provider setup", failure);
        }
        // Exactly one callback thread for this provider instance, retired by mandatory host test-package termination.
        callbackThread = new HandlerThread("picked-upload707-provider");
        callbackThread.start();
        callbackHandler = new Handler(callbackThread.getLooper());
        return true;
    }

    public static byte valueAt(long offset) { return (byte) ((offset * 17 + 19) % 251); }

    private Counts counts(int uid) throws FileNotFoundException {
        Counts found = owners.get(uid);
        if (found == null) {
            if (owners.size() >= MAX_OWNERS) throw new FileNotFoundException("707 owner limit");
            found = new Counts();
            owners.put(uid, found);
        }
        return found;
    }

    private Counts counts(int uid, String id) throws FileNotFoundException {
        Counts owner = counts(uid); // Global maximum16 UIDs also bounds every fixed-document observation.
        if (!extras.containsKey(id)) return owner;
        Counts document = owner.documents.get(id);
        if (document == null) { document = new Counts(); owner.documents.put(id, document); }
        return document;
    }

    private int extraIndex(String id) throws FileNotFoundException {
        for (int index = 0; index < EXTRA_LEAVES.length; index++)
            if (id.equals(epoch + "/" + EXTRA_LEAVES[index])) return index;
        throw new FileNotFoundException("707 extra document not owned");
    }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : cursor.getColumnNames()) {
            Object value = null;
            if (Root.COLUMN_ROOT_ID.equals(column)) value = "picked-upload707";
            else if (Root.COLUMN_DOCUMENT_ID.equals(column)) value = rootId;
            else if (Root.COLUMN_TITLE.equals(column)) value = TITLE;
            else if (Root.COLUMN_FLAGS.equals(column)) value = Root.FLAG_SUPPORTS_IS_CHILD;
            row.add(value);
        }
        return cursor;
    }

    @Override public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        if (unknownId.equals(documentId)) return queryUnknown(projection);
        requireId(documentId);
        int uid = Binder.getCallingUid();
        synchronized (observations) {
            Counts count = counts(uid, documentId);
            count.queries++;
            if (projection != null) for (String column : projection)
                if (Document.COLUMN_DISPLAY_NAME.equals(column)) { count.names++; break; }
            MatrixCursor cursor = new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
            addDocument(cursor, documentId, uid, count);
            return cursor;
        }
    }

    @Override public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        if (!rootId.equals(parentDocumentId)) throw new FileNotFoundException("707 parent not owned");
        int uid = Binder.getCallingUid();
        synchronized (observations) {
            Counts count = counts(uid);
            count.queries++;
            MatrixCursor cursor = new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
            addDocument(cursor, fileId, uid, count);
            for (String leaf : EXTRA_LEAVES) {
                String id = epoch + "/" + leaf;
                addDocument(cursor, id, uid, counts(uid, id));
            }
            addUnknownRow(cursor, null);
            return cursor;
        }
    }

    private void requireId(String id) throws FileNotFoundException {
        if (!rootId.equals(id) && !fileId.equals(id) && !extras.containsKey(id)) throw new FileNotFoundException("707 document not owned");
    }

    private void addDocument(MatrixCursor cursor, String id, int uid, Counts count) throws FileNotFoundException {
        MatrixCursor.RowBuilder row = cursor.newRow();
        boolean directory = rootId.equals(id);
        boolean extra = extras.containsKey(id);
        int index = extra ? extraIndex(id) : -1;
        for (String column : cursor.getColumnNames()) {
            Object value;
            if (Document.COLUMN_DOCUMENT_ID.equals(column)) value = id;
            else if (Document.COLUMN_DISPLAY_NAME.equals(column)) value = directory ? TITLE : extra ? EXTRA_NAMES[index] : NAME;
            else if (Document.COLUMN_MIME_TYPE.equals(column)) value = directory ? Document.MIME_TYPE_DIR : "application/octet-stream";
            else if (Document.COLUMN_SIZE.equals(column)) value = directory ? null : extra ? EXTRA_SIZES[index] : SIZE;
            else if (Document.COLUMN_FLAGS.equals(column)) value = 0;
            else if (Document.COLUMN_LAST_MODIFIED.equals(column)) value = 0L;
            else if ("epoch".equals(column)) value = epoch;
            else if ("querying_uid".equals(column)) value = uid;
            else if ("query_count".equals(column)) value = count.queries;
            else if ("descriptor_open_count".equals(column)) value = count.opens;
            else if ("get_size_count".equals(column)) value = count.sizes;
            else if ("read_count".equals(column)) value = count.reads;
            else if ("read_bytes".equals(column)) value = count.bytes;
            else if ("active_descriptor_count".equals(column)) value = count.active;
            else if ("total_active_descriptor_count".equals(column)) value = active;
            else if ("handler_alive".equals(column)) value = callbackThread.isAlive() ? 1 : 0;
            else if ("display_name_query_count".equals(column)) value = count.names;
            else if ("completed_read_count".equals(column)) value = count.completedReads;
            else if ("last_reported_size".equals(column)) value = count.lastReportedSize;
            else throw new FileNotFoundException("707 unsupported observation column");
            row.add(value);
        }
    }

    @Override public boolean isChildDocument(String parentDocumentId, String documentId) {
        return rootId.equals(parentDocumentId) && (fileId.equals(documentId) || extras.containsKey(documentId) || unknownId.equals(documentId));
    }

    private PipeOwner pipeOwner(int uid) throws FileNotFoundException {
        counts(uid); // Retain the original total UID limit without changing original counters.
        PipeOwner owner = pipeOwners.get(uid);
        if (owner == null) { owner = new PipeOwner(); pipeOwners.put(uid, owner); }
        return owner;
    }

    private Cursor queryUnknown(String[] projection) throws FileNotFoundException {
        final int uid = Binder.getCallingUid();
        final PipeOwner owner;
        final List<PipeReceipt> snapshot;
        final long names;
        final int retained;
        synchronized (observations) {
            if (pipeFailures != 0) throw new FileNotFoundException("707 pipe setup failed; provider retirement required");
            owner = pipeOwner(uid);
            if (projection != null) for (String column : projection)
                if (Document.COLUMN_DISPLAY_NAME.equals(column)) { owner.names++; break; }
            names = owner.names;
            snapshot = new ArrayList<>(owner.receipts);
            retained = pipeIssued;
        }
        JSONArray rows = new JSONArray();
        try {
            for (PipeReceipt receipt : snapshot) rows.put(new JSONArray().put(receipt.ordinal).put(receipt.stat)
                .put(receipt.initialUnread).put(receipt.observer.available()));
        } catch (IOException failure) {
            FileNotFoundException wrapped = new FileNotFoundException("707 pipe observation unavailable");
            wrapped.initCause(failure); throw wrapped;
        }
        synchronized (observations) {
            if (pipeFailures != 0 || pipeReservations != 0 || retained != pipeIssued || snapshot.size() != owner.receipts.size()
                    || names != owner.names) throw new FileNotFoundException("707 pipe observation changed concurrently");
        }
        MatrixCursor cursor = new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
        Object[] observed = {uid, names, snapshot.size(), retained, rows.toString()};
        addUnknownRow(cursor, observed);
        return cursor;
    }

    private void addUnknownRow(MatrixCursor cursor, Object[] observed) throws FileNotFoundException {
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : cursor.getColumnNames()) {
            Object value;
            if (Document.COLUMN_DOCUMENT_ID.equals(column)) value = unknownId;
            else if (Document.COLUMN_DISPLAY_NAME.equals(column)) value = UNKNOWN_NAME;
            else if (Document.COLUMN_MIME_TYPE.equals(column)) value = "application/octet-stream";
            else if (Document.COLUMN_SIZE.equals(column)) value = null;
            else if (Document.COLUMN_FLAGS.equals(column)) value = 0;
            else if (Document.COLUMN_LAST_MODIFIED.equals(column)) value = 0L;
            else if ("epoch".equals(column)) value = epoch;
            else if (observed != null && "querying_uid".equals(column)) value = observed[0];
            else if (observed != null && "pipe_name_queries".equals(column)) value = observed[1];
            else if (observed != null && "pipe_open_count".equals(column)) value = observed[2];
            else if (observed != null && "pipe_retained_count".equals(column)) value = observed[3];
            else if (observed != null && "pipe_receipts".equals(column)) value = observed[4];
            else throw new FileNotFoundException("707 unsupported pipe observation column");
            row.add(value);
        }
    }

    private ParcelFileDescriptor openUnknown(String mode, CancellationSignal signal) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("707 read-only unknown document required");
        if (signal != null) signal.throwIfCanceled();
        final int ownerUid = Binder.getCallingUid();
        final PipeOwner owner;
        synchronized (observations) {
            if (pipeFailures != 0 || pipeIssued + pipeReservations >= MAX_DESCRIPTORS)
                throw new FileNotFoundException("707 pipe setup failure or total opening limit");
            owner = pipeOwner(ownerUid); // Captured on Binder entry before the monitor, never a later observer thread.
            pipeReservations++;
        }
        ParcelFileDescriptor read = null;
        ParcelFileDescriptor write = null;
        ParcelFileDescriptor duplicate = null;
        ParcelFileDescriptor.AutoCloseInputStream observer = null;
        boolean committed = false;
        Throwable primary = null;
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            read = pipe[0]; write = pipe[1];
            try (ParcelFileDescriptor.AutoCloseOutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(write)) {
                write = null;
                output.write(UNKNOWN_BYTE); // One byte in a fresh empty pipe; no writer thread or refill.
            }
            duplicate = read.dup();
            long stat = duplicate.getStatSize();
            observer = new ParcelFileDescriptor.AutoCloseInputStream(duplicate);
            duplicate = null; // AutoCloseInputStream is now the only Java owner of the retained duplicate.
            int unread = observer.available();
            if (stat != -1 || unread != 1) throw new IOException("707 real unknown pipe precondition unavailable");
            if (signal != null) signal.throwIfCanceled();
            synchronized (observations) {
                owner.receipts.add(new PipeReceipt(owner.receipts.size() + 1, stat, unread, observer));
                observer = null;
                pipeIssued++;
                committed = true;
            }
            ParcelFileDescriptor result = read; read = null;
            return result;
        } catch (IOException | RuntimeException | Error failure) {
            primary = failure;
            if (failure instanceof Error) throw (Error) failure;
            if (failure instanceof RuntimeException) throw (RuntimeException) failure;
            FileNotFoundException wrapped = new FileNotFoundException("707 real unknown pipe setup failed");
            wrapped.initCause(failure); throw wrapped;
        } finally {
            synchronized (observations) {
                pipeReservations--;
                if (!committed) pipeFailures++; // No silent capacity loss or later PASS after failed setup.
            }
            Throwable cleanup = null;
            for (java.io.Closeable close : new java.io.Closeable[] {observer, duplicate, write, read}) {
                if (close != null) try { close.close(); } catch (IOException | RuntimeException | Error failure) {
                    if (cleanup == null) cleanup = failure; else cleanup.addSuppressed(failure);
                }
            }
            if (cleanup != null) {
                if (primary != null) primary.addSuppressed(cleanup);
                else {
                    synchronized (observations) { pipeFailures++; }
                    if (cleanup instanceof Error) throw (Error) cleanup;
                    if (cleanup instanceof RuntimeException) throw (RuntimeException) cleanup;
                    FileNotFoundException wrapped = new FileNotFoundException("707 pipe setup cleanup failed");
                    wrapped.initCause(cleanup); throw wrapped;
                }
            }
        }
    }

    @Override public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (unknownId.equals(documentId)) return openUnknown(mode, signal);
        if (extras.containsKey(documentId)) return openExtra(documentId, mode, signal);
        if (!fileId.equals(documentId) || !"r".equals(mode) || fixture.length() != SIZE)
            throw new FileNotFoundException("707 read-only owned document required");
        if (signal != null) signal.throwIfCanceled();
        // Capture on the Binder entry, never on the later callback Handler thread.
        final int ownerUid = Binder.getCallingUid();
        final Counts owner;
        synchronized (observations) {
            owner = counts(ownerUid);
            if (active >= MAX_DESCRIPTORS) throw new FileNotFoundException("707 descriptor limit");
            active++;
            owner.active++;
            owner.opens++;
        }
        final AtomicBoolean released = new AtomicBoolean();
        ProxyFileDescriptorCallback callback = new ProxyFileDescriptorCallback() {
            @Override public long onGetSize() {
                synchronized (observations) { owner.sizes++; }
                return SIZE;
            }
            @Override public int onRead(long offset, int size, byte[] data) throws ErrnoException {
                if (offset < 0 || size < 0 || size > data.length) throw new ErrnoException("707 read", OsConstants.EINVAL);
                int count = offset >= SIZE ? 0 : (int) Math.min((long) size, SIZE-offset);
                synchronized (observations) { owner.reads++; }
                for (int i = 0; i < count; i++) data[i] = valueAt(offset+i);
                synchronized (observations) { owner.bytes += count; }
                return count;
            }
            @Override public void onRelease() { release(owner, released); }
        };
        try {
            return getContext().getSystemService(StorageManager.class).openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY, callback, callbackHandler);
        } catch (IOException | RuntimeException failure) {
            release(owner, released);
            FileNotFoundException wrapped = new FileNotFoundException("707 proxy descriptor creation failed");
            wrapped.initCause(failure);
            throw wrapped;
        } catch (Error failure) {
            release(owner, released);
            throw failure;
        }
    }

    private void release(Counts owner, AtomicBoolean released) {
        if (released.compareAndSet(false, true)) synchronized (observations) { active--; owner.active--; }
    }

    private ParcelFileDescriptor openExtra(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        final int index = extraIndex(id);
        final int length = EXTRA_SIZES[index];
        if (!"r".equals(mode) || extras.get(id).length() != length)
            throw new FileNotFoundException("707 immutable extra read required");
        if (signal != null) signal.throwIfCanceled();
        final int uid = Binder.getCallingUid();
        final Counts owner;
        synchronized (observations) {
            owner = counts(uid, id);
            if (active >= MAX_DESCRIPTORS) throw new FileNotFoundException("707 descriptor limit");
            active++; owner.active++; owner.opens++;
        }
        final AtomicBoolean released = new AtomicBoolean();
        ProxyFileDescriptorCallback callback = new ProxyFileDescriptorCallback() {
            @Override public long onGetSize() {
                synchronized (observations) {
                    owner.sizes++;
                    long value = index == 2 && owner.completedReads > 0 ? length-1 : length;
                    owner.lastReportedSize = value;
                    return value;
                }
            }
            @Override public int onRead(long offset, int size, byte[] data) throws ErrnoException {
                if (offset < 0 || size < 0 || size > data.length) throw new ErrnoException("707 read", OsConstants.EINVAL);
                int count = offset >= length ? 0 : (int) Math.min((long) size, length-offset);
                synchronized (observations) { owner.reads++; }
                for (int i = 0; i < count; i++) data[i] = valueAt(offset+i);
                synchronized (observations) { owner.bytes += count; owner.completedReads++; }
                return count;
            }
            @Override public void onRelease() { release(owner, released); }
        };
        try {
            return getContext().getSystemService(StorageManager.class).openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY, callback, callbackHandler);
        } catch (IOException | RuntimeException failure) {
            release(owner, released);
            FileNotFoundException wrapped = new FileNotFoundException("707 extra proxy creation failed");
            wrapped.initCause(failure);
            throw wrapped;
        } catch (Error failure) { release(owner, released); throw failure; }
    }
}
