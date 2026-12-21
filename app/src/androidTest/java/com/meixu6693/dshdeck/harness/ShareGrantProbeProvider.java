package com.meixu6693.dshdeck.harness;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

public final class ShareGrantProbeProvider extends ContentProvider {
    static final long SIZE = 17L << 20;

    static Uri uri(String pkg, String id) {
        return new Uri.Builder().scheme("content").authority("sharegrant." + pkg).appendPath(id).build();
    }

    static File fixture(Context context, Uri uri) {
        String id = uri.getLastPathSegment();
        if (uri.getPathSegments().size() != 1 || id == null || !id.matches("[a-f0-9]{32}-(one|two)")) {
            throw new IllegalArgumentException("Invalid share fixture");
        }
        return new File(context.getCacheDir(), "report-" + id + ".data");
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) { return "application/octet-stream"; }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        File file = fixture(getContext(), uri);
        MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        cursor.addRow(new Object[]{file.getName(), SIZE});
        return cursor;
    }

    @Override public synchronized ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read-only fixture");
        File file = fixture(getContext(), uri);
        if (!file.isFile()) {
            try (RandomAccessFile output = new RandomAccessFile(file, "rw")) {
                byte[] marker = file.getName().getBytes(StandardCharsets.UTF_8);
                output.setLength(SIZE);
                output.write(marker);
                output.seek(SIZE - marker.length);
                output.write(marker);
            } catch (IOException failure) {
                file.delete();
                throw new FileNotFoundException("Cannot create share fixture");
            }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
