package io.github.jukomu.bridge;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Arrays;

/** 模拟通过 DocumentsContract 管理文档、通过 URI 读写成品的提供方。 */
public final class FixtureDocumentsProvider extends ContentProvider {
    public static final String AUTHORITY = "io.github.jukomu.test.documents";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        if ("children".equals(uri.getLastPathSegment())) {
            return queryChildDocuments(DocumentsContract.getDocumentId(uri), projection, order);
        }
        return queryDocument(DocumentsContract.getDocumentId(uri), projection);
    }

    public Cursor queryDocument(String id, String[] projection) {
        if (id.startsWith("query-failed")) throw new IllegalStateException("fixture query failed");
        if (id.startsWith("null-query")) return null;
        String[] columns = projection == null ? new String[]{
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE} : projection;
        MatrixCursor cursor = new MatrixCursor(columns);
        if (id.equals("export-book") && !exportFile().exists()) return cursor;
        if (id.startsWith("missing") || deleted(id).exists()) return cursor;
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : columns) {
            switch (column) {
                case DocumentsContract.Document.COLUMN_DOCUMENT_ID: row.add(id); break;
                case DocumentsContract.Document.COLUMN_DISPLAY_NAME: row.add("export-book".equals(id) ? "saved.pdf" : "fixture.pdf"); break;
                case DocumentsContract.Document.COLUMN_MIME_TYPE:
                    row.add("root".equals(id) || "opaque-parent".equals(id) || "export-root".equals(id)
                        ? DocumentsContract.Document.MIME_TYPE_DIR : "application/pdf"); break;
                case DocumentsContract.Document.COLUMN_FLAGS:
                    row.add(DocumentsContract.Document.FLAG_SUPPORTS_DELETE); break;
                default: row.add(0L);
            }
        }
        return cursor;
    }

    public Cursor queryChildDocuments(String parent, String[] projection, String sortOrder) {
        if ("export-root".equals(parent)) return queryDocument("export-book", projection);
        if (parent.startsWith("query-failed")) {
            throw new IllegalStateException("fixture query failed");
        }
        MatrixCursor cursor = new MatrixCursor(projection == null
            ? new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID} : projection);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "application/pdf";
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Uri uri = extras.getParcelable("uri");
        String id = DocumentsContract.getDocumentId(uri);
        if ("android:createDocument".equals(method) && "export-root".equals(id)) {
            Bundle result = new Bundle();
            result.putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, "export-book"));
            return result;
        }
        if ("android:deleteDocument".equals(method)) {
            if ("export-book".equals(id)) {
                if (exportFile().exists() && !exportFile().delete()) throw new IllegalStateException("delete failed");
                return new Bundle();
            }
            deleteDocument(id);
            return new Bundle();
        }
        if ("android:findDocumentPath".equals(method)
            && android.os.Build.VERSION.SDK_INT >= 26) {
            if (id.startsWith("unknown")) throw new UnsupportedOperationException("no path");
            Bundle result = new Bundle();
            result.putParcelable("result", new DocumentsContract.Path(null,
                Arrays.asList("root", "opaque-parent", id)));
            return result;
        }
        throw new UnsupportedOperationException(method);
    }

    private File exportFile() {
        return new File(getContext().getCacheDir(), "fixture-export-book.pdf");
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"export-book".equals(DocumentsContract.getDocumentId(uri))) throw new FileNotFoundException(uri.toString());
        return ParcelFileDescriptor.open(exportFile(), ParcelFileDescriptor.parseMode(mode));
    }

    private void deleteDocument(String id) {
        if (id.startsWith("denied")) throw new SecurityException("fixture deletion denied");
        try {
            if (!deleted(id).createNewFile()) throw new IOException("already deleted");
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException("use DocumentsContract.deleteDocument");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    private File deleted(String id) {
        return new File(getContext().getCacheDir(), "deleted-" + id);
    }
}
