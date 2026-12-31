package com.audiopile.app.data.storage;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Lists one library folder with a single provider query that also returns every file's details.
 * {@code DocumentFile} asks the provider again for each name, size and date, which is slow in large folders.
 */
final class FolderListing {
    private static final String[] COLUMNS = {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};

    private FolderListing() {}

    /** One child of the folder. Size and modified time are 0 when the provider does not report them. */
    record Item(Uri uri, String name, String mime, long size, long modified, boolean writable) {
        boolean isFolder() { return Document.MIME_TYPE_DIR.equals(mime); }
        boolean isFile() { return !mime.isEmpty() && !isFolder(); }
    }

    /**
     * Returns the named children of the folder in provider order.
     * A failed listing throws, so callers never mistake an unreachable folder for an empty one.
     */
    static List<Item> read(ContentResolver resolver, Uri folder) throws IOException {
        try {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                    folder, DocumentsContract.getDocumentId(folder));
            try (Cursor cursor = resolver.query(children, COLUMNS, null, null, null)) {
                if (cursor == null) throw new IOException("Unable to list a library folder.");
                List<Item> items = new ArrayList<>(cursor.getCount());
                while (cursor.moveToNext()) {
                    String id = text(cursor, Document.COLUMN_DOCUMENT_ID);
                    String name = text(cursor, Document.COLUMN_DISPLAY_NAME);
                    if (id.isEmpty() || name.isEmpty()) continue;
                    String mime = text(cursor, Document.COLUMN_MIME_TYPE);
                    long flags = number(cursor, Document.COLUMN_FLAGS);
                    boolean writable = !mime.isEmpty()
                            && (flags & (Document.FLAG_SUPPORTS_WRITE | Document.FLAG_SUPPORTS_DELETE)) != 0;
                    items.add(new Item(DocumentsContract.buildDocumentUriUsingTree(folder, id), name, mime,
                            number(cursor, Document.COLUMN_SIZE), number(cursor, Document.COLUMN_LAST_MODIFIED),
                            writable));
                }
                return items;
            }
        } catch (SecurityException | IllegalArgumentException | IllegalStateException
                | UnsupportedOperationException failure) {
            throw new IOException("Unable to list a library folder.", failure);
        }
    }

    /** Reads a text column, giving "" when the provider omits the column or the value. */
    private static String text(Cursor cursor, String column) {
        int index = cursor.getColumnIndex(column);
        String value = index < 0 ? null : cursor.getString(index);
        return value == null ? "" : value;
    }

    /** Reads a numeric column, giving 0 when the provider omits the column or the value. */
    private static long number(Cursor cursor, String column) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? 0 : cursor.getLong(index);
    }
}