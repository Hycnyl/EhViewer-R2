// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.spider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Objects;

/** A test-only SAF provider. Its separate APK process has only the Android SDK on its classpath. */
public final class SpiderInfoTestProvider extends ContentProvider {
    public static final String AUTHORITY = "com.hippo.ehviewer.test.spiderinfo";
    private static final String ROOT_ID = "root";
    private static final String URI_EXTRA = "uri";
    private static final String BINARY_TYPE = "application/octet-stream";

    private volatile boolean interrupted;
    private volatile String pipeDocument;

    @Override
    public boolean onCreate() {
        return true;
    }

    private File root() {
        return new File(Objects.requireNonNull(getContext()).getCacheDir(), "spider-info-saf");
    }

    private File resolve(Uri uri) {
        String id = DocumentsContract.getDocumentId(uri);
        if (ROOT_ID.equals(id)) {
            return root();
        }
        if (!id.startsWith(ROOT_ID + "/")) {
            throw new IllegalArgumentException("Unknown fixture document");
        }
        File file = root();
        for (String name : id.substring(ROOT_ID.length() + 1).split("/", -1)) {
            file = child(file, name);
        }
        return file;
    }

    private File child(File parent, String name) {
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0) {
            throw new IllegalArgumentException("Invalid fixture name");
        }
        return new File(parent, name);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        String[] columns = projection != null ? projection : new String[]{Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED};
        MatrixCursor cursor = new MatrixCursor(columns);
        File file = resolve(uri);
        String id = DocumentsContract.getDocumentId(uri);
        if ("children".equals(uri.getLastPathSegment())) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) addRow(cursor, columns, child, id + "/" + child.getName());
            }
        } else if (file.exists()) {
            addRow(cursor, columns, file, id);
        }
        return cursor;
    }

    private void addRow(MatrixCursor cursor, String[] columns, File file, String id) {
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : columns) {
            row.add(switch (column) {
                case Document.COLUMN_MIME_TYPE -> file.isDirectory() ? Document.MIME_TYPE_DIR : BINARY_TYPE;
                case Document.COLUMN_DISPLAY_NAME -> file.getName();
                case Document.COLUMN_LAST_MODIFIED -> file.lastModified();
                case Document.COLUMN_DOCUMENT_ID -> id;
                case Document.COLUMN_SIZE -> file.length();
                default -> null;
            });
        }
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolve(uri);
        if (interrupted && file.getName().equals(".ehviewer") && mode.indexOf('w') >= 0) {
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(new byte[]{0, 1});
            } catch (IOException error) {
                throw new IllegalStateException("Could not truncate the fixture", error);
            }
            throw new FileNotFoundException("Test storage interrupted after truncation");
        }
        if ("r".equals(mode) && DocumentsContract.getDocumentId(uri).equals(pipeDocument)) {
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                new Thread(() -> {
                    try (FileInputStream input = new FileInputStream(file);
                         ParcelFileDescriptor.AutoCloseOutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                        byte[] buffer = new byte[8192];
                        int count;
                        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                    } catch (IOException ignored) {
                        // A reader is allowed to stop before the end of an archive.
                    }
                }, "cbz-saf-fixture").start();
                return pipe[0];
            } catch (IOException error) {
                FileNotFoundException failure = new FileNotFoundException("Could not pipe the fixture archive");
                failure.initCause(error);
                throw failure;
            }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    @SuppressWarnings("deprecation")
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle response = new Bundle();
        switch (method) {
            case "reset" -> reset();
            case "interrupt" -> interrupted = true;
            case "resume" -> interrupted = false;
            case "pipeDocument" -> pipeDocument = arg;
            case "android:createDocument" -> {
                Bundle request = Objects.requireNonNull(extras);
                Uri parent = Objects.requireNonNull(request.getParcelable(URI_EXTRA));
                String name = Objects.requireNonNull(request.getString(Document.COLUMN_DISPLAY_NAME));
                File file = child(resolve(parent), name);
                try {
                    boolean directory = Document.MIME_TYPE_DIR.equals(request.getString(Document.COLUMN_MIME_TYPE));
                    if (!(directory ? file.mkdir() : file.createNewFile())) {
                        throw new IllegalStateException("Could not create the fixture");
                    }
                } catch (IOException error) {
                    throw new IllegalStateException("Could not create the fixture", error);
                }
                String id = DocumentsContract.getDocumentId(parent) + "/" + name;
                response.putParcelable(URI_EXTRA, DocumentsContract.buildDocumentUriUsingTree(parent, id));
            }
            case "android:deleteDocument" -> {
                Bundle request = Objects.requireNonNull(extras);
                File file = resolve(Objects.requireNonNull(request.getParcelable(URI_EXTRA)));
                if (file.equals(root()) || !file.exists()) {
                    throw new IllegalArgumentException("Unknown fixture document");
                }
                deleteFixture(file);
            }
            default -> throw new UnsupportedOperationException(method);
        }
        return response;
    }

    private void reset() {
        interrupted = false;
        pipeDocument = null;
        File directory = root();
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IllegalStateException("Could not prepare the fixture directory");
        }
        for (File file : Objects.requireNonNull(directory.listFiles())) deleteFixture(file);
    }

    private void deleteFixture(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteFixture(child);
        }
        if (!file.delete()) throw new IllegalStateException("Could not delete the fixture");
    }

    @Override
    public String getType(Uri uri) {
        return BINARY_TYPE;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
