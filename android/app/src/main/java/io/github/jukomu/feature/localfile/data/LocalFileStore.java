package io.github.jukomu.feature.localfile.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Stores local files and the persistent single-threaded export queue.
 */
public class LocalFileStore extends SQLiteOpenHelper {

    private static final String DB_NAME = "jq_pdf_import.db";
    private static final int DB_VERSION = 13;

    public static final String SOURCE_IMPORTED = "imported";
    public static final String SOURCE_EXPORTED = "exported";
    public static final String OWNERSHIP_EXTERNAL = "external_reference";
    public static final String OWNERSHIP_APP_CREATED = "app_created";

    static final String TABLE_FILES = "local_files";
    static final String TABLE_FILE_CHAPTERS = "local_file_chapters";
    static final String TABLE_TASKS = "export_tasks";
    static final String TABLE_CHAPTERS = "export_task_chapters";
    static final String TABLE_VOLUMES = "export_task_volumes";
    static final String TABLE_META = "local_file_store_meta";

    private static LocalFileStore instance;

    public static synchronized LocalFileStore getInstance(Context context) {
        if (instance == null) instance = new LocalFileStore(context.getApplicationContext());
        return instance;
    }

    public static synchronized void clearInstanceForTest() {
        if (instance != null) {
            instance.close();
            instance = null;
        }
    }

    private LocalFileStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        createSchema(db);
        writeResetMeta(db, false, 0, null, 0, 0, false, false);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion >= 1 && oldVersion < 9 && newVersion == 13) {
            rebuildLegacyDatabase(db, oldVersion);
            return;
        }
        if (oldVersion == 9 && newVersion == 13) {
            migrateV9ToV11(db);
            return;
        }
        if (oldVersion == 10 && newVersion == 13) {
            migrateV10ToV11(db);
            return;
        }
        if (oldVersion == 11 && newVersion == 13) {
            migrateV11ToV12(db);
            migrateV12ToV13(db);
            return;
        }
        if (oldVersion == 12 && newVersion == 13) {
            migrateV12ToV13(db);
            return;
        }
        throw new IllegalStateException(
            "Unsupported local file database upgrade: " + oldVersion + " -> " + newVersion);
    }

    /**
     * Pre-v9 management records are reset; referenced files are never accessed.
     */
    private static void rebuildLegacyDatabase(SQLiteDatabase db, int oldVersion) {
        db.execSQL("DROP TABLE IF EXISTS pdf_export_chapters");
        db.execSQL("DROP TABLE IF EXISTS pdf_export_volumes");
        db.execSQL("DROP TABLE IF EXISTS pdf_export_path_locks");
        db.execSQL("DROP TABLE IF EXISTS pdf_files");
        db.execSQL("DROP TABLE IF EXISTS pdf_export_tasks");
        db.execSQL("DROP TABLE IF EXISTS pdf_store_meta");
        db.execSQL("DROP TABLE IF EXISTS imported_pdfs");
        db.execSQL("DROP TABLE IF EXISTS imported_pdfs_new");
        db.execSQL("DROP TABLE IF EXISTS pdf_files_new");
        createSchema(db);
        writeResetMeta(db, true, oldVersion, "SCHEMA_REBUILD_V11", 0, 0, true, true);
    }

    /**
     * Upgrade the released v9 locator schema without touching the referenced files.
     */
    private static void migrateV9ToV11(SQLiteDatabase db) {
        createSchema(db);
        int[] counts = copyV9Files(db, "pdf_files", false);
        if (tableExists(db, "imported_pdfs")) {
            int[] imported = copyV9Files(db, "imported_pdfs", true);
            counts[0] += imported[0];
            counts[1] += imported[1];
        }
        db.execSQL("DROP TABLE IF EXISTS pdf_export_chapters");
        db.execSQL("DROP TABLE IF EXISTS pdf_export_volumes");
        db.execSQL("DROP TABLE IF EXISTS pdf_export_path_locks");
        db.execSQL("DROP TABLE IF EXISTS pdf_export_tasks");
        db.execSQL("DROP TABLE pdf_files");
        db.execSQL("DROP TABLE IF EXISTS imported_pdfs");
        db.execSQL("DROP TABLE IF EXISTS pdf_store_meta");
        writeResetMeta(db, true, 9, "FILE_REF_MIGRATION_V11", counts[0], counts[1], true, true);
    }

    private static int[] copyV9Files(SQLiteDatabase db, String source, boolean imported) {
        int migrated = 0;
        int skipped = 0;
        try (Cursor cursor = db.query(source, null, null, null, null, null, "id ASC")) {
            while (cursor.moveToNext()) {
                String locator = cursorString(cursor, "file_path");
                String fileRef;
                try {
                    fileRef = LocalFileRef.fromLegacyFileLocatorForMigration(locator);
                } catch (IllegalArgumentException error) {
                    skipped++;
                    continue;
                }
                ContentValues values = new ContentValues();
                values.put("format", "pdf");
                values.put("file_ref", fileRef);
                values.put("display_path", locator);
                values.put("file_name", emptyToFallback(cursorString(cursor, "file_name"),
                    LocalFileRef.fileName(fileRef)));
                values.put("source_type", imported ? SOURCE_IMPORTED : cursorString(cursor, "source_type"));
                values.put("ownership", imported ? OWNERSHIP_EXTERNAL : cursorString(cursor, "ownership"));
                String chapterId = cursorString(cursor, "chapter_id");
                values.put("chapter_link_status", imported
                    ? (chapterId.trim().isEmpty() ? "unresolved" : "resolved")
                    : cursorString(cursor, "chapter_link_status"));
                values.put("album_id", cursorString(cursor, "album_id"));
                values.put("album_title", cursorString(cursor, "album_title"));
                values.put("cover_url", cursorString(cursor, "cover_url"));
                values.put("authors", cursorString(cursor, "authors"));
                values.put("is_single_episode", cursorInt(cursor, "is_single_episode"));
                putLegacyNullable(values, cursor, "folder_id");
                values.put("file_size", cursorLong(cursor, "file_size"));
                values.put("page_count", cursorInt(cursor, "page_count"));
                values.put("availability", emptyToFallback(cursorString(cursor, "availability"), "unknown"));
                values.put("verification_status", emptyToFallback(
                    cursorString(cursor, "verification_status"), "unverified"));
                putLegacyNullable(values, cursor, "verification_error");
                values.put("created_at", cursorLong(cursor, "created_at"));
                values.put("updated_at", cursorLong(cursor, "updated_at"));
                putLegacyNullable(values, cursor, "verified_at");
                long fileId = db.insertWithOnConflict(TABLE_FILES, null, values,
                    SQLiteDatabase.CONFLICT_IGNORE);
                if (fileId == -1L) {
                    skipped++;
                    continue;
                }
                if (!chapterId.trim().isEmpty()) {
                    int pageCount = cursorInt(cursor, "page_count");
                    insertFileChapter(db, fileId, 0, cursorString(cursor, "album_id"),
                        chapterId, cursorString(cursor, "chapter_title"),
                        cursorInt(cursor, "chapter_sort_order"), 1, pageCount, pageCount);
                }
                migrated++;
            }
        }
        return new int[]{migrated, skipped};
    }

    private static boolean tableExists(SQLiteDatabase db, String table) {
        try (Cursor cursor = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
            new String[]{table})) {
            return cursor.moveToFirst();
        }
    }

    private static String cursorString(Cursor cursor, String column) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? "" : cursor.getString(index);
    }

    private static int cursorInt(Cursor cursor, String column) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? 0 : cursor.getInt(index);
    }

    private static long cursorLong(Cursor cursor, String column) {
        int index = cursor.getColumnIndex(column);
        return index < 0 || cursor.isNull(index) ? 0L : cursor.getLong(index);
    }

    private static void putLegacyNullable(ContentValues values, Cursor cursor, String column) {
        int index = cursor.getColumnIndex(column);
        if (index < 0 || cursor.isNull(index)) values.putNull(column);
        else values.put(column, cursor.getString(index));
    }

    @Override
    public void onDowngrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException(
            "Local file database downgrade is unsupported: " + oldVersion + " -> " + newVersion);
    }

    private static void createSchema(SQLiteDatabase db) {
        createFilesTable(db, TABLE_FILES);
        createFileChaptersTable(db);
        createTasksTable(db);
        createChaptersTable(db);
        createVolumesTable(db);
        createMetaTable(db);

        db.execSQL("CREATE INDEX idx_local_files_format_source_created ON " + TABLE_FILES
            + "(format, source_type, created_at DESC, id DESC)");
        db.execSQL("CREATE INDEX idx_local_files_availability_updated ON " + TABLE_FILES
            + "(availability, updated_at DESC, id DESC)");
        db.execSQL("CREATE INDEX idx_local_file_chapters_album ON " + TABLE_FILE_CHAPTERS
            + "(album_id, sort_order, file_id, sequence)");
        db.execSQL("CREATE INDEX idx_export_tasks_format_status_updated ON " + TABLE_TASKS
            + "(format, status, updated_at DESC, export_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_export_tasks_retained_status_updated ON " + TABLE_TASKS
            + "(retain_download_entry,status,updated_at DESC,export_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_export_task_chapters_chapter ON " + TABLE_CHAPTERS
            + "(album_id,chapter_id,export_id,sequence)");
    }

    private static void createFilesTable(SQLiteDatabase db, String table) {
        db.execSQL("CREATE TABLE " + table + " ("
            + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + "format TEXT NOT NULL CHECK(format IN ('pdf','cbz','zip')),"
            + "file_ref TEXT NOT NULL UNIQUE,"
            + "display_path TEXT NOT NULL DEFAULT '',"
            + "file_name TEXT NOT NULL,"
            + "source_type TEXT NOT NULL CHECK(source_type IN ('imported','exported')),"
            + "ownership TEXT NOT NULL CHECK(ownership IN ('external_reference','app_created')),"
            + "chapter_link_status TEXT NOT NULL "
            + "CHECK(chapter_link_status IN ('resolved','unresolved','multi_chapter')),"
            + "album_id TEXT NOT NULL,"
            + "album_title TEXT NOT NULL DEFAULT '',"
            + "cover_url TEXT NOT NULL DEFAULT '',"
            + "authors TEXT NOT NULL DEFAULT '',"
            + "is_single_episode INTEGER NOT NULL DEFAULT -1 CHECK(is_single_episode IN (-1,0,1)),"
            + "folder_id TEXT,"
            + "file_size INTEGER NOT NULL DEFAULT 0,"
            + "page_count INTEGER NOT NULL DEFAULT 0,"
            + "availability TEXT NOT NULL DEFAULT 'unknown' "
            + "CHECK(availability IN ('unknown','available','missing','inaccessible','invalid')),"
            + "verification_status TEXT NOT NULL DEFAULT 'unverified' "
            + "CHECK(verification_status IN ('unverified','valid','corrupt','page_mismatch')),"
            + "verification_error TEXT,"
            + "created_at INTEGER NOT NULL,"
            + "updated_at INTEGER NOT NULL,"
            + "verified_at INTEGER,"
            + "CHECK(format <> 'zip' OR source_type='exported')"
            + ")");
    }

    private static void createFileChaptersTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_FILE_CHAPTERS + " ("
            + "file_id INTEGER NOT NULL,"
            + "sequence INTEGER NOT NULL,"
            + "album_id TEXT NOT NULL,"
            + "chapter_id TEXT NOT NULL,"
            + "chapter_title TEXT NOT NULL DEFAULT '',"
            + "sort_order INTEGER NOT NULL DEFAULT 0,"
            + "start_page INTEGER NOT NULL DEFAULT 1,"
            + "end_page INTEGER NOT NULL DEFAULT 0,"
            + "page_count INTEGER NOT NULL DEFAULT 0,"
            + "PRIMARY KEY(file_id, sequence),"
            + "FOREIGN KEY(file_id) REFERENCES " + TABLE_FILES + "(id) ON DELETE CASCADE"
            + ")");
    }

    private static void createTasksTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_TASKS + " ("
            + "export_id TEXT PRIMARY KEY,"
            + "batch_id TEXT NOT NULL,"
            + "format TEXT NOT NULL CHECK(format IN ('pdf','cbz','zip')),"
            + "mode TEXT NOT NULL CHECK(mode IN ('chapter','merged')),"
            + "album_id TEXT NOT NULL,"
            + "album_title TEXT NOT NULL DEFAULT '',"
            + "cover_url TEXT NOT NULL DEFAULT '',"
            + "authors TEXT NOT NULL DEFAULT '',"
            + "is_single_episode INTEGER NOT NULL DEFAULT -1 CHECK(is_single_episode IN (-1,0,1)),"
            + "chapter_id TEXT,"
            + "display_title TEXT NOT NULL,"
            + "target_folder_ref TEXT NOT NULL,"
            + "target_name TEXT NOT NULL,"
            + "display_path TEXT NOT NULL DEFAULT '',"
            + "allow_overwrite INTEGER NOT NULL DEFAULT 0 CHECK(allow_overwrite IN (0,1)),"
            + "use_original INTEGER NOT NULL CHECK(use_original IN (0,1)),"
            + "compression_ratio REAL NOT NULL,"
            + "split_pages INTEGER NOT NULL DEFAULT 0,"
            + "delete_source_after_export INTEGER NOT NULL DEFAULT 0 CHECK(delete_source_after_export IN (0,1)),"
            + "retain_download_entry INTEGER NOT NULL DEFAULT 0 "
            + "CHECK(retain_download_entry IN (0,1) AND "
            + "(retain_download_entry=0 OR delete_source_after_export=1)),"
            + "status TEXT NOT NULL,"
            + "phase TEXT NOT NULL,"
            + "current_page INTEGER NOT NULL DEFAULT 0,"
            + "total_pages INTEGER NOT NULL DEFAULT 0,"
            + "current_volume INTEGER NOT NULL DEFAULT 0,"
            + "total_volumes INTEGER NOT NULL DEFAULT 0,"
            + "snapshot_revision INTEGER NOT NULL DEFAULT 0,"
            + "cancel_requested INTEGER NOT NULL DEFAULT 0 CHECK(cancel_requested IN (0,1)),"
            + "error_code TEXT,"
            + "error_message TEXT,"
            + "created_at INTEGER NOT NULL,"
            + "started_at INTEGER,"
            + "updated_at INTEGER NOT NULL,"
            + "completed_at INTEGER"
            + ")");
    }

    private static void createChaptersTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_CHAPTERS + " ("
            + "export_id TEXT NOT NULL,"
            + "sequence INTEGER NOT NULL,"
            + "album_id TEXT NOT NULL,"
            + "chapter_id TEXT NOT NULL,"
            + "chapter_title TEXT NOT NULL DEFAULT '',"
            + "sort_order INTEGER NOT NULL DEFAULT 0,"
            + "expected_page_count INTEGER NOT NULL DEFAULT 0,"
            + "source_cleanup_status TEXT NOT NULL DEFAULT 'not_attempted' "
            + "CHECK(source_cleanup_status IN ('not_attempted','deleted','failed')) ,"
            + "PRIMARY KEY(export_id, sequence),"
            + "FOREIGN KEY(export_id) REFERENCES " + TABLE_TASKS
            + "(export_id) ON DELETE CASCADE"
            + ")");
    }

    private static void createVolumesTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_VOLUMES + " ("
            + "export_id TEXT NOT NULL,"
            + "volume_index INTEGER NOT NULL,"
            + "start_page INTEGER NOT NULL,"
            + "end_page INTEGER NOT NULL,"
            + "expected_page_count INTEGER NOT NULL,"
            + "actual_page_count INTEGER NOT NULL DEFAULT 0,"
            + "target_name TEXT NOT NULL,"
            + "output_file_ref TEXT,"
            + "display_path TEXT NOT NULL DEFAULT '',"
            + "temp_path TEXT NOT NULL,"
            + "work_dir TEXT NOT NULL,"
            + "status TEXT NOT NULL DEFAULT 'pending',"
            + "file_size INTEGER NOT NULL DEFAULT 0,"
            + "updated_at INTEGER NOT NULL,"
            + "completed_at INTEGER,"
            + "PRIMARY KEY(export_id, volume_index),"
            + "FOREIGN KEY(export_id) REFERENCES " + TABLE_TASKS
            + "(export_id) ON DELETE CASCADE"
            + ")");
    }

    private static void createMetaTable(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_META + " ("
            + "id INTEGER PRIMARY KEY CHECK(id=1),"
            + "reset_notice_pending INTEGER NOT NULL DEFAULT 0 CHECK(reset_notice_pending IN (0,1)),"
            + "last_reset_at INTEGER,"
            + "reset_from_version INTEGER,"
            + "reset_reason TEXT,"
            + "migrated_count INTEGER NOT NULL DEFAULT 0,"
            + "skipped_count INTEGER NOT NULL DEFAULT 0,"
            + "export_history_cleared INTEGER NOT NULL DEFAULT 0 CHECK(export_history_cleared IN (0,1)),"
            + "export_folder_reset INTEGER NOT NULL DEFAULT 0 CHECK(export_folder_reset IN (0,1)),"
            + "updated_at INTEGER NOT NULL"
            + ")");
    }

    private static void migrateV10ToV11(SQLiteDatabase db) {
        createSchema(db);
        int fileCount = countRows(db, "pdf_files");
        int taskCount = countRows(db, "pdf_export_tasks");
        int chapterCount = countRows(db, "pdf_export_chapters");
        int volumeCount = countRows(db, "pdf_export_volumes");

        db.execSQL("INSERT INTO " + TABLE_FILES + "(id,format,file_ref,display_path,file_name,"
            + "source_type,ownership,chapter_link_status,album_id,album_title,cover_url,authors,"
            + "is_single_episode,folder_id,file_size,page_count,availability,verification_status,"
            + "verification_error,created_at,updated_at,verified_at) "
            + "SELECT id,'pdf',file_ref,display_path,file_name,source_type,ownership,"
            + "chapter_link_status,album_id,album_title,cover_url,authors,is_single_episode,folder_id,"
            + "file_size,page_count,availability,verification_status,verification_error,created_at,"
            + "updated_at,verified_at FROM pdf_files");
        db.execSQL("INSERT INTO " + TABLE_FILE_CHAPTERS + "(file_id,sequence,album_id,chapter_id,"
            + "chapter_title,sort_order,start_page,end_page,page_count) "
            + "SELECT id,0,album_id,chapter_id,chapter_title,chapter_sort_order,1,page_count,page_count "
            + "FROM pdf_files WHERE chapter_id IS NOT NULL AND TRIM(chapter_id)<>''");
        db.execSQL("INSERT INTO " + TABLE_TASKS + "(export_id,batch_id,format,mode,album_id,"
            + "album_title,cover_url,authors,is_single_episode,chapter_id,display_title,target_folder_ref,"
            + "target_name,display_path,allow_overwrite,use_original,compression_ratio,split_pages,status,"
            + "phase,current_page,total_pages,current_volume,total_volumes,snapshot_revision,cancel_requested,"
            + "error_code,error_message,created_at,started_at,updated_at,completed_at) "
            + "SELECT export_id,batch_id,'pdf',mode,album_id,"
            + "album_title,cover_url,authors,is_single_episode,chapter_id,display_title,target_folder_ref,"
            + "target_name,display_path,allow_overwrite,use_original,compression_ratio,split_pages,status,"
            + "phase,current_page,total_pages,current_volume,total_volumes,snapshot_revision,cancel_requested,"
            + "error_code,error_message,created_at,started_at,updated_at,completed_at FROM pdf_export_tasks");
        db.execSQL("INSERT INTO " + TABLE_CHAPTERS
            + "(export_id,sequence,album_id,chapter_id,chapter_title,sort_order,expected_page_count) "
            + "SELECT export_id,sequence,album_id,chapter_id,chapter_title,sort_order,expected_page_count "
            + "FROM pdf_export_chapters");
        db.execSQL("INSERT INTO " + TABLE_VOLUMES + " SELECT * FROM pdf_export_volumes");

        rebuildExportedFileChapters(db);
        requireCount(db, TABLE_FILES, fileCount);
        requireCount(db, TABLE_TASKS, taskCount);
        requireCount(db, TABLE_CHAPTERS, chapterCount);
        requireCount(db, TABLE_VOLUMES, volumeCount);

        db.execSQL("DROP TABLE pdf_export_chapters");
        db.execSQL("DROP TABLE pdf_export_volumes");
        db.execSQL("DROP TABLE pdf_export_tasks");
        db.execSQL("DROP TABLE pdf_files");
        db.execSQL("DROP TABLE IF EXISTS pdf_store_meta");
        db.execSQL("DROP TABLE IF EXISTS pdf_export_path_locks");
        writeResetMeta(db, false, 0, null, fileCount, 0, false, false);
    }

    private static void migrateV11ToV12(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE " + TABLE_TASKS
            + " ADD COLUMN delete_source_after_export INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE " + TABLE_TASKS
            + " ADD COLUMN retain_download_entry INTEGER NOT NULL DEFAULT 0 "
            + "CHECK(retain_download_entry IN (0,1) AND "
            + "(retain_download_entry=0 OR delete_source_after_export=1))");
        db.execSQL("CREATE INDEX idx_export_tasks_retained_status_updated ON " + TABLE_TASKS
            + "(retain_download_entry,status,updated_at DESC,export_id)");
        db.execSQL("CREATE INDEX idx_export_task_chapters_chapter ON " + TABLE_CHAPTERS
            + "(album_id,chapter_id,export_id,sequence)");
    }

    private static void migrateV12ToV13(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE " + TABLE_CHAPTERS
            + " ADD COLUMN source_cleanup_status TEXT NOT NULL DEFAULT 'not_attempted' "
            + "CHECK(source_cleanup_status IN ('not_attempted','deleted','failed'))");
    }

    private static void rebuildExportedFileChapters(SQLiteDatabase db) {
        String sql = "SELECT f.id,v.export_id,v.start_page,v.end_page FROM " + TABLE_FILES
            + " f JOIN " + TABLE_VOLUMES + " v ON v.output_file_ref=f.file_ref "
            + "WHERE f.format='pdf' AND f.source_type='exported'";
        try (Cursor volumes = db.rawQuery(sql, null)) {
            while (volumes.moveToNext()) {
                long fileId = getLong(volumes, "id");
                int volumeStart = getInt(volumes, "start_page");
                int volumeEnd = getInt(volumes, "end_page");
                db.delete(TABLE_FILE_CHAPTERS, "file_id=?",
                    new String[]{String.valueOf(fileId)});
                int chapterStart = 0;
                int sequence = 0;
                try (Cursor chapters = db.query(TABLE_CHAPTERS, null, "export_id=?",
                    new String[]{getString(volumes, "export_id")}, null, null, "sequence ASC")) {
                    while (chapters.moveToNext()) {
                        int chapterEnd = chapterStart + getInt(chapters, "expected_page_count");
                        int overlapStart = Math.max(volumeStart, chapterStart);
                        int overlapEnd = Math.min(volumeEnd, chapterEnd);
                        if (overlapStart < overlapEnd) {
                            insertFileChapter(db, fileId, sequence++,
                                getString(chapters, "album_id"), getString(chapters, "chapter_id"),
                                getString(chapters, "chapter_title"), getInt(chapters, "sort_order"),
                                overlapStart - volumeStart + 1, overlapEnd - volumeStart,
                                overlapEnd - overlapStart);
                        }
                        chapterStart = chapterEnd;
                    }
                }
                ContentValues values = new ContentValues();
                values.put("chapter_link_status", sequence > 1 ? "multi_chapter"
                    : sequence == 1 ? "resolved" : "unresolved");
                db.update(TABLE_FILES, values, "id=?", new String[]{String.valueOf(fileId)});
            }
        }
    }

    private static void insertFileChapter(SQLiteDatabase db, long fileId, int sequence,
                                          String albumId, String chapterId, String chapterTitle,
                                          int sortOrder, int startPage, int endPage, int pageCount) {
        ContentValues values = new ContentValues();
        values.put("file_id", fileId);
        values.put("sequence", sequence);
        values.put("album_id", albumId == null ? "" : albumId);
        values.put("chapter_id", chapterId);
        values.put("chapter_title", chapterTitle == null ? "" : chapterTitle);
        values.put("sort_order", sortOrder);
        values.put("start_page", Math.max(1, startPage));
        values.put("end_page", Math.max(0, endPage));
        values.put("page_count", Math.max(0, pageCount));
        db.insertOrThrow(TABLE_FILE_CHAPTERS, null, values);
    }

    private static int countRows(SQLiteDatabase db, String table) {
        try (Cursor cursor = db.rawQuery("SELECT COUNT(*) FROM " + table, null)) {
            if (!cursor.moveToFirst()) throw new IllegalStateException("Unable to count " + table);
            return cursor.getInt(0);
        }
    }

    private static void requireCount(SQLiteDatabase db, String table, int expected) {
        int actual = countRows(db, table);
        if (actual != expected) {
            throw new IllegalStateException("Migration row count mismatch for " + table
                + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void writeResetMeta(SQLiteDatabase db, boolean pending,
                                       int fromVersion, String reason, int migrated,
                                       int skipped, boolean historyCleared,
                                       boolean folderReset) {
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put("id", 1);
        values.put("reset_notice_pending", pending ? 1 : 0);
        if (pending) {
            values.put("last_reset_at", now);
            values.put("reset_from_version", fromVersion);
            values.put("reset_reason", reason);
        }
        values.put("migrated_count", migrated);
        values.put("skipped_count", skipped);
        values.put("export_history_cleared", historyCleared ? 1 : 0);
        values.put("export_folder_reset", folderReset ? 1 : 0);
        values.put("updated_at", now);
        db.insertOrThrow(TABLE_META, null, values);
    }

    public long insertImportedFile(String format, String fileRef, String displayPath,
                                   String fileName, String albumId, String albumTitle,
                                   String coverUrl, String authors, String chapterId,
                                   String chapterTitle, int chapterSortOrder, int singleEpisode,
                                   long createdAt, String folderId, long fileSize,
                                   int pageCount) throws IOException {
        requireFileRef(fileRef);
        return upsertFile(format, fileRef, displayPath, fileName, SOURCE_IMPORTED,
            OWNERSHIP_EXTERNAL, albumId, albumTitle, coverUrl, authors, chapterId,
            chapterTitle, chapterSortOrder, singleEpisode, folderId, fileSize, pageCount,
            createdAt, false, false);
    }

    public long registerExportedFile(String format, String fileRef, String displayPath,
                                     String fileName, String mode, String albumId,
                                     String albumTitle, String coverUrl, String authors,
                                     String chapterId, String chapterTitle, int chapterSortOrder,
                                     int singleEpisode, long fileSize, int pageCount) throws IOException {
        requireFileRef(fileRef);
        return upsertFile(format, fileRef, displayPath, fileName, SOURCE_EXPORTED,
            OWNERSHIP_APP_CREATED, albumId, albumTitle, coverUrl, authors,
            "merged".equals(mode) ? null : chapterId, chapterTitle, chapterSortOrder,
            singleEpisode, null, fileSize, pageCount, System.currentTimeMillis(), true,
            "merged".equals(mode));
    }

    private long upsertFile(String format, String fileRef, String displayPath, String fileName,
                            String sourceType, String ownership, String albumId,
                            String albumTitle, String coverUrl, String authors,
                            String chapterId, String chapterTitle, int chapterSortOrder,
                            int singleEpisode, String folderId, long fileSize, int pageCount,
                            long createdAt, boolean replaceMetadata, boolean multiChapter) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            long fileId = upsertFileInTransaction(db, format, fileRef, displayPath, fileName,
                sourceType, ownership, albumId, albumTitle, coverUrl, authors, chapterId,
                chapterTitle, chapterSortOrder, singleEpisode, folderId, fileSize, pageCount,
                createdAt, replaceMetadata, multiChapter);
            db.setTransactionSuccessful();
            return fileId;
        } finally {
            db.endTransaction();
        }
    }

    private long upsertFileInTransaction(
        SQLiteDatabase db, String format, String fileRef, String displayPath, String fileName,
        String sourceType, String ownership, String albumId, String albumTitle,
        String coverUrl, String authors, String chapterId, String chapterTitle,
        int chapterSortOrder, int singleEpisode, String folderId, long fileSize, int pageCount,
        long createdAt, boolean replaceMetadata, boolean multiChapter
    ) {
        JSONObject existing = getFileByRefExact(fileRef);
        if (existing != null && !replaceMetadata) return -1L;
        if (!isFileFormat(format)) {
            throw new IllegalArgumentException("format必须是pdf、cbz或zip");
        }
        if ("zip".equals(format) && !SOURCE_EXPORTED.equals(sourceType)) {
            throw new IllegalArgumentException("ZIP 仅支持导出文件");
        }
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put("format", format);
        values.put("file_ref", fileRef);
        values.put("display_path", displayPath == null ? "" : displayPath);
        values.put("file_name", emptyToFallback(fileName, LocalFileRef.fileName(fileRef)));
        values.put("source_type", sourceType);
        values.put("ownership", ownership);
        values.put("chapter_link_status", multiChapter
            ? "multi_chapter" : (emptyToNull(chapterId) == null ? "unresolved" : "resolved"));
        values.put("album_id", albumId == null ? "" : albumId);
        values.put("album_title", albumTitle == null ? "" : albumTitle);
        values.put("cover_url", coverUrl == null ? "" : coverUrl);
        values.put("authors", authors == null ? "" : authors);
        values.put("is_single_episode", singleEpisode);
        if (folderId == null || folderId.isEmpty()) values.putNull("folder_id");
        else values.put("folder_id", folderId);
        values.put("file_size", Math.max(0L, fileSize));
        values.put("page_count", Math.max(0, pageCount));
        values.put("availability", "available");
        values.put("verification_status", "valid");
        values.putNull("verification_error");
        values.put("updated_at", now);
        values.put("verified_at", now);
        long fileId;
        if (existing == null) {
            values.put("created_at", createdAt > 0L ? createdAt : now);
            fileId = db.insertOrThrow(TABLE_FILES, null, values);
        } else {
            fileId = existing.optLong("id");
            db.update(TABLE_FILES, values, "id = ?", new String[]{String.valueOf(fileId)});
        }
        db.delete(TABLE_FILE_CHAPTERS, "file_id=?", new String[]{String.valueOf(fileId)});
        if (emptyToNull(chapterId) != null) {
            insertFileChapter(db, fileId, 0, albumId, chapterId, chapterTitle,
                chapterSortOrder, 1, pageCount, pageCount);
        }
        return fileId;
    }

    public JSONArray getAllFiles() {
        return getAllFiles(null, null);
    }

    public JSONArray getAllFiles(String format, String sourceType) {
        JSONArray files = new JSONArray();
        String cursor = null;
        do {
            JSONObject page = getFilesPage(format == null ? null : List.of(format), sourceType,
                null, null, null, null, null, null, cursor, 100);
            JSONArray pageFiles = page.optJSONArray("files");
            if (pageFiles != null) {
                for (int index = 0; index < pageFiles.length(); index++) {
                    files.put(pageFiles.optJSONObject(index));
                }
            }
            cursor = page.isNull("nextCursor") ? null : page.optString("nextCursor", null);
        } while (cursor != null);
        return files;
    }

    public JSONObject getFilesPage(List<String> formats, String sourceType, String availability,
                                   Long fileId, String albumId, String chapterId,
                                   String folderId, String query, String cursor, int requestedLimit) {
        int limit = Math.max(1, Math.min(100, requestedLimit));
        CursorPosition position = CursorPosition.parse(cursor);
        List<String> clauses = new ArrayList<>();
        List<String> args = new ArrayList<>();
        if (formats != null && !formats.isEmpty()) {
            clauses.add("format IN (" + String.join(",", java.util.Collections.nCopies(
                formats.size(), "?")) + ")");
            args.addAll(formats);
        }
        if (sourceType != null && !sourceType.isEmpty()) {
            clauses.add("source_type = ?");
            args.add(sourceType);
        }
        if (availability != null && !availability.isEmpty()) {
            if ("problem".equals(availability)) clauses.add("availability <> 'available'");
            else {
                clauses.add("availability = ?");
                args.add(availability);
            }
        }
        if (fileId != null) {
            clauses.add("id = ?");
            args.add(String.valueOf(fileId));
        }
        if ((albumId != null && !albumId.isEmpty())
            || (chapterId != null && !chapterId.isEmpty())) {
            List<String> chapterClauses = new ArrayList<>();
            chapterClauses.add("chapter.file_id = " + TABLE_FILES + ".id");
            if (albumId != null && !albumId.isEmpty()) {
                chapterClauses.add("chapter.album_id = ?");
                args.add(albumId);
            }
            if (chapterId != null && !chapterId.isEmpty()) {
                chapterClauses.add("chapter.chapter_id = ?");
                args.add(chapterId);
            }
            clauses.add("EXISTS (SELECT 1 FROM " + TABLE_FILE_CHAPTERS + " chapter WHERE "
                + String.join(" AND ", chapterClauses) + ")");
        }
        if (folderId != null && !folderId.isEmpty()) {
            clauses.add("folder_id = ?");
            args.add(folderId);
        }
        if (query != null && !query.trim().isEmpty()) {
            clauses.add("(album_title LIKE ? OR file_name LIKE ? OR album_id LIKE ?)");
            String pattern = "%" + query.trim() + "%";
            args.add(pattern);
            args.add(pattern);
            args.add(pattern);
        }
        if (position != null) {
            clauses.add("(updated_at < ? OR (updated_at = ? AND id < ?))");
            args.add(String.valueOf(position.timestamp));
            args.add(String.valueOf(position.timestamp));
            args.add(position.id);
        }
        JSONArray files = new JSONArray();
        String nextCursor = null;
        try (Cursor result = getReadableDatabase().query(TABLE_FILES, null,
            joinClauses(clauses), args.toArray(new String[0]), null, null,
            "updated_at DESC, id DESC", String.valueOf(limit + 1))) {
            while (result.moveToNext() && files.length() < limit) files.put(cursorToFileJson(result));
            if (!result.isAfterLast()) {
                JSONObject last = files.optJSONObject(files.length() - 1);
                nextCursor = CursorPosition.encode(last.optLong("updatedAt"),
                    String.valueOf(last.optLong("id")));
            }
        }
        return page("files", files, nextCursor);
    }

    public JSONObject getFile(long id) {
        try (Cursor cursor = getReadableDatabase().query(TABLE_FILES, null, "id = ?",
            new String[]{String.valueOf(id)}, null, null, null, "1")) {
            return cursor.moveToFirst() ? cursorToFileJson(cursor) : null;
        }
    }

    public JSONObject getFileByRef(String fileRef) {
        requireFileRef(fileRef);
        return getFileByRefExact(fileRef);
    }

    private static void requireFileRef(String fileRef) {
        LocalFileRef.Parsed parsed = LocalFileRef.parse(fileRef);
        if (parsed.kind != LocalFileRef.Kind.FILE) {
            throw new IllegalArgumentException("需要文件引用");
        }
    }

    private JSONObject getFileByRefExact(String fileRef) {
        try (Cursor cursor = getReadableDatabase().query(TABLE_FILES, null, "file_ref = ?",
            new String[]{fileRef}, null, null, null, "1")) {
            return cursor.moveToFirst() ? cursorToFileJson(cursor) : null;
        }
    }

    public boolean removeFileFromLibrary(long id) {
        return getWritableDatabase().delete(TABLE_FILES, "id = ?",
            new String[]{String.valueOf(id)}) > 0;
    }

    public JSONObject updateFileVerification(long id, String availability,
                                             String verificationStatus, String errorMessage, long fileSize, int pageCount) {
        ContentValues values = new ContentValues();
        values.put("availability", availability);
        values.put("verification_status", verificationStatus);
        if (errorMessage == null) values.putNull("verification_error");
        else values.put("verification_error", errorMessage);
        if (fileSize >= 0L) values.put("file_size", fileSize);
        if (pageCount >= 0) values.put("page_count", pageCount);
        long now = System.currentTimeMillis();
        values.put("updated_at", now);
        values.put("verified_at", now);
        getWritableDatabase().update(TABLE_FILES, values, "id = ?",
            new String[]{String.valueOf(id)});
        return getFile(id);
    }

    public JSONObject updateFileMetadata(long id, JSONObject metadata) {
        ContentValues values = new ContentValues();
        putOptionalText(values, metadata, "albumId", "album_id");
        putOptionalText(values, metadata, "albumTitle", "album_title");
        putOptionalText(values, metadata, "coverUrl", "cover_url");
        putOptionalText(values, metadata, "authors", "authors");
        if (metadata.has("isSingleEpisode")) {
            values.put("is_single_episode", metadata.optBoolean("isSingleEpisode") ? 1 : 0);
        }
        values.put("updated_at", System.currentTimeMillis());
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.update(TABLE_FILES, values, "id = ?", new String[]{String.valueOf(id)});
            if (metadata.has("chapterId") || metadata.has("chapterTitle")
                || metadata.has("chapterSortOrder")) {
                JSONObject current = getFile(id);
                String chapterId = metadata.has("chapterId")
                    ? emptyToNull(metadata.optString("chapterId", null))
                    : emptyToNull(current == null ? null : current.optString("chapterId", null));
                db.delete(TABLE_FILE_CHAPTERS, "file_id=?", new String[]{String.valueOf(id)});
                if (chapterId != null) {
                    insertFileChapter(db, id, 0,
                        current == null ? "" : current.optString("albumId"), chapterId,
                        metadata.has("chapterTitle") ? metadata.optString("chapterTitle", "")
                            : current == null ? "" : current.optString("chapterTitle"),
                        metadata.has("chapterSortOrder") ? metadata.optInt("chapterSortOrder")
                            : current == null ? 0 : current.optInt("chapterSortOrder"),
                        1, current == null ? 0 : current.optInt("pageCount"),
                        current == null ? 0 : current.optInt("pageCount"));
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return getFile(id);
    }

    public int updateAlbumEpisodeType(String albumId, boolean singleEpisode) {
        ContentValues values = new ContentValues();
        values.put("is_single_episode", singleEpisode ? 1 : 0);
        values.put("updated_at", System.currentTimeMillis());
        return getWritableDatabase().update(TABLE_FILES, values, "album_id = ?",
            new String[]{albumId});
    }

    public void reserveExport(JSONObject task, JSONArray chapters, JSONArray volumes)
        throws Exception {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            long now = System.currentTimeMillis();
            String exportId = task.getString("exportId");
            ContentValues taskValues = new ContentValues();
            taskValues.put("export_id", exportId);
            taskValues.put("batch_id", task.optString("batchId", exportId));
            String format = task.optString("format", "pdf");
            if (!isFileFormat(format)) {
                throw new IllegalArgumentException("format必须是pdf、cbz或zip");
            }
            taskValues.put("format", format);
            taskValues.put("mode", task.getString("mode"));
            taskValues.put("album_id", task.getString("albumId"));
            taskValues.put("album_title", task.optString("albumTitle", ""));
            taskValues.put("cover_url", task.optString("coverUrl", ""));
            taskValues.put("authors", task.optString("authors", ""));
            taskValues.put("is_single_episode", task.has("isSingleEpisode")
                ? (task.optBoolean("isSingleEpisode") ? 1 : 0) : -1);
            if (emptyToNull(task.optString("chapterId", null)) == null) {
                taskValues.putNull("chapter_id");
            } else taskValues.put("chapter_id", task.optString("chapterId"));
            taskValues.put("display_title", task.getString("displayTitle"));
            String targetFolderRef = task.getString("targetFolderRef");
            LocalFileRef.Parsed target = LocalFileRef.parse(targetFolderRef);
            if (target.kind != LocalFileRef.Kind.FOLDER) {
                throw new IllegalArgumentException("导出目标必须是目录引用");
            }
            taskValues.put("target_folder_ref", targetFolderRef);
            taskValues.put("target_name", task.getString("targetName"));
            taskValues.put("display_path", task.optString("displayPath", ""));
            taskValues.put("allow_overwrite", task.optBoolean("allowOverwrite") ? 1 : 0);
            taskValues.put("use_original", task.optBoolean("useOriginal", true) ? 1 : 0);
            taskValues.put("compression_ratio", task.optDouble("compressionRatio", 1D));
            taskValues.put("split_pages", Math.max(0, task.optInt("splitPages")));
            boolean deleteSource = !"zip".equals(format)
                && task.optBoolean("deleteSourceAfterExport");
            boolean retainEntry = deleteSource && task.optBoolean("retainDownloadEntry");
            taskValues.put("delete_source_after_export", deleteSource ? 1 : 0);
            taskValues.put("retain_download_entry", retainEntry ? 1 : 0);
            taskValues.put("status", task.optString("status", "queued"));
            taskValues.put("phase", task.optString("phase", "queued"));
            taskValues.put("total_pages", task.optInt("totalPages"));
            taskValues.put("total_volumes", volumes.length());
            taskValues.put("created_at", task.optLong("createdAt", now));
            taskValues.put("updated_at", now);
            db.insertOrThrow(TABLE_TASKS, null, taskValues);

            for (int index = 0; index < chapters.length(); index++) {
                JSONObject chapter = chapters.getJSONObject(index);
                ContentValues values = new ContentValues();
                values.put("export_id", exportId);
                values.put("sequence", chapter.optInt("sequence", index));
                values.put("album_id", chapter.getString("albumId"));
                values.put("chapter_id", chapter.getString("chapterId"));
                values.put("chapter_title", chapter.optString("chapterTitle", ""));
                values.put("sort_order", chapter.optInt("sortOrder"));
                values.put("expected_page_count", chapter.optInt("expectedPageCount"));
                db.insertOrThrow(TABLE_CHAPTERS, null, values);
            }
            for (int index = 0; index < volumes.length(); index++) {
                JSONObject volume = volumes.getJSONObject(index);
                ContentValues values = new ContentValues();
                values.put("export_id", exportId);
                values.put("volume_index", volume.getInt("volumeIndex"));
                values.put("start_page", volume.getInt("startPage"));
                values.put("end_page", volume.getInt("endPage"));
                values.put("expected_page_count", volume.getInt("expectedPageCount"));
                values.put("target_name", volume.getString("targetName"));
                if (volume.has("outputFileRef") && !volume.isNull("outputFileRef")) {
                    values.put("output_file_ref", volume.getString("outputFileRef"));
                } else {
                    values.putNull("output_file_ref");
                }
                values.put("display_path", volume.optString("displayPath", ""));
                values.put("temp_path", volume.getString("tempPath"));
                values.put("work_dir", volume.getString("workDir"));
                values.put("status", "pending");
                values.put("updated_at", now);
                db.insertOrThrow(TABLE_VOLUMES, null, values);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public JSONObject getExportTask(String exportId) {
        try (Cursor cursor = getReadableDatabase().query(TABLE_TASKS, null, "export_id = ?",
            new String[]{exportId}, null, null, null, "1")) {
            return cursor.moveToFirst() ? cursorToTaskJson(cursor) : null;
        }
    }

    /**
     * 查找章节最近一次完整且可用的保留导出分卷。
     */
    public JSONArray findRetainedExportsForChapter(String albumId, String chapterId) {
        return findRetainedExportsForChapter(albumId, chapterId, -1L);
    }

    /**
     * 排除待移除文件后，仍须满足整章分卷完整性。
     */
    public JSONArray findRetainedExportsForChapter(String albumId, String chapterId, long excludedFileId) {
        String sql = "SELECT t.export_id,t.format,f.id AS file_id,f.file_ref,c.start_page,c.page_count "
            + "FROM " + TABLE_TASKS + " t JOIN " + TABLE_CHAPTERS + " ec ON ec.export_id=t.export_id "
            + "JOIN " + TABLE_VOLUMES + " v ON v.export_id=t.export_id AND v.status='completed' "
            + "JOIN " + TABLE_FILES + " f ON f.file_ref=v.output_file_ref "
            + "JOIN " + TABLE_FILE_CHAPTERS + " c ON c.file_id=f.id AND c.album_id=ec.album_id "
            + "AND c.chapter_id=ec.chapter_id WHERE t.retain_download_entry=1 "
            + "AND t.status='completed' AND t.format IN ('pdf','cbz') AND f.availability='available' AND f.id<>? "
            + "AND ec.expected_page_count=(SELECT COALESCE(SUM(c2.page_count),0) FROM "
            + TABLE_VOLUMES + " v2 JOIN " + TABLE_FILES + " f2 ON f2.file_ref=v2.output_file_ref "
            + "JOIN " + TABLE_FILE_CHAPTERS + " c2 ON c2.file_id=f2.id "
            + "WHERE v2.export_id=t.export_id AND v2.status='completed' "
            + "AND f2.availability='available' AND f2.id<>? AND c2.album_id=ec.album_id AND c2.chapter_id=ec.chapter_id) "
            + "AND ec.album_id=? AND ec.chapter_id=? ORDER BY t.updated_at DESC,t.export_id DESC,v.volume_index";
        JSONArray result = new JSONArray();
        try (Cursor cursor = getReadableDatabase().rawQuery(sql, new String[]{
            String.valueOf(excludedFileId), String.valueOf(excludedFileId), albumId, chapterId})) {
            String exportId = null;
            while (cursor.moveToNext()) {
                String currentExportId = getString(cursor, "export_id");
                if (exportId == null) exportId = currentExportId;
                if (!exportId.equals(currentExportId)) break;
                JSONObject volume = new JSONObject();
                volume.put("exportId", currentExportId);
                volume.put("format", getString(cursor, "format"));
                volume.put("fileId", getLong(cursor, "file_id"));
                volume.put("fileRef", getString(cursor, "file_ref"));
                volume.put("startPage", getInt(cursor, "start_page"));
                volume.put("pageCount", getInt(cursor, "page_count"));
                result.put(volume);
            }
            return result;
        } catch (org.json.JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    /**
     * 从导出快照还原分卷交集，文件库记录删除后仍可诊断缺失来源。
     */
    public JSONArray retainedExportCandidates(String albumId, String chapterId) {
        // 旧版 SQLite 在 CTE 联表中可能返回带表名前缀的列名，显式别名固定游标读取契约。
        String sql = "WITH chapters AS (SELECT ec.export_id AS export_id,"
            + "ec.expected_page_count AS expected_page_count,(SELECT COALESCE(SUM(p.expected_page_count),0) "
            + "FROM export_task_chapters p WHERE p.export_id=ec.export_id AND p.sequence<ec.sequence) AS first_page "
            + "FROM export_task_chapters ec WHERE ec.album_id=? AND ec.chapter_id=?) "
            + "SELECT t.export_id AS export_id,t.format AS format,f.id AS file_id,"
            + "v.output_file_ref AS output_file_ref,v.start_page AS start_page,v.end_page AS end_page,"
            + "ec.first_page AS first_page,ec.expected_page_count AS expected_page_count,"
            + "COALESCE(f.availability,'missing') AS availability "
            + "FROM chapters ec JOIN export_tasks t ON t.export_id=ec.export_id "
            + "JOIN export_task_volumes v ON v.export_id=t.export_id AND v.status='completed' "
            + "LEFT JOIN local_files f ON f.file_ref=v.output_file_ref "
            + "WHERE t.retain_download_entry=1 AND t.status='completed' AND t.format IN ('pdf','cbz') "
            + "AND v.end_page>ec.first_page AND v.start_page<ec.first_page+ec.expected_page_count "
            + "ORDER BY t.updated_at DESC,t.export_id DESC,v.volume_index";
        JSONArray result = new JSONArray();
        try (Cursor cursor = getReadableDatabase().rawQuery(sql, new String[]{albumId, chapterId})) {
            while (cursor.moveToNext()) {
                int first = Math.max(getInt(cursor, "first_page"), getInt(cursor, "start_page"));
                int last = Math.min(getInt(cursor, "first_page") + getInt(cursor, "expected_page_count"),
                    getInt(cursor, "end_page"));
                JSONObject volume = new JSONObject();
                volume.put("exportId", getString(cursor, "export_id"));
                volume.put("format", getString(cursor, "format"));
                if (!cursor.isNull(cursor.getColumnIndexOrThrow("file_id"))) {
                    volume.put("fileId", getLong(cursor, "file_id"));
                }
                volume.put("fileRef", getString(cursor, "output_file_ref"));
                volume.put("startPage", first - getInt(cursor, "start_page") + 1);
                volume.put("pageCount", last - first);
                volume.put("availability", getString(cursor, "availability"));
                result.put(volume);
            }
            return result;
        } catch (org.json.JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    /**
     * 查找章节当前使用的第一个可用保留导出分卷。
     */
    public JSONObject findRetainedExportForChapter(String albumId, String chapterId) {
        JSONArray exports = findRetainedExportsForChapter(albumId, chapterId);
        return exports.optJSONObject(0);
    }

    /**
     * 根据最近已完成的保留导出判断原图清理状态，失败和活动任务不覆盖该状态。
     */
    public boolean isSourceDeletedAfterExport(String albumId, String chapterId) {
        String sql = "SELECT t.delete_source_after_export,t.retain_download_entry,t.status,"
            + "ec.source_cleanup_status "
            + "FROM " + TABLE_TASKS + " t JOIN " + TABLE_CHAPTERS + " ec ON ec.export_id=t.export_id "
            + "WHERE ec.album_id=? AND ec.chapter_id=? AND t.format IN ('pdf','cbz') "
            + "AND t.retain_download_entry=1 AND t.status='completed' "
            + "ORDER BY t.updated_at DESC,t.export_id DESC LIMIT 1";
        try (Cursor cursor = getReadableDatabase().rawQuery(sql, new String[]{albumId, chapterId})) {
            if (!cursor.moveToFirst()) return false;
            return getInt(cursor, "delete_source_after_export") == 1
                && getInt(cursor, "retain_download_entry") == 1
                && "completed".equals(getString(cursor, "status"))
                && "deleted".equals(getString(cursor, "source_cleanup_status"));
        }
    }

    /**
     * 判断导出任务是否仍关联可用的保留下载文件。
     */
    public boolean hasRetainedExportForTask(String exportId) {
        String sql = "SELECT 1 FROM " + TABLE_TASKS + " t JOIN " + TABLE_VOLUMES
            + " v ON v.export_id=t.export_id JOIN " + TABLE_FILES
            + " f ON f.file_ref=v.output_file_ref WHERE t.export_id=? "
            + "AND t.status='completed' AND t.retain_download_entry=1 "
            + "AND v.status='completed' AND f.availability='available' LIMIT 1";
        try (Cursor cursor = getReadableDatabase().rawQuery(sql, new String[]{exportId})) {
            return cursor.moveToFirst();
        }
    }

    /**
     * 更新导出章节对应原下载目录的清理结果。
     */
    public void updateSourceCleanup(String exportId, String albumId, String chapterId, String status) {
        ContentValues values = new ContentValues();
        values.put("source_cleanup_status", status);
        getWritableDatabase().update(TABLE_CHAPTERS, values,
            "export_id=? AND album_id=? AND chapter_id=?",
            new String[]{exportId, albumId, chapterId});
    }

    /**
     * 下载重新建立后清除该章节之前的原文件清理状态。
     */
    public void invalidateSourceCleanup(String albumId, String chapterId) {
        ContentValues values = new ContentValues();
        values.put("source_cleanup_status", "not_attempted");
        getWritableDatabase().update(TABLE_CHAPTERS, values,
            "album_id=? AND chapter_id=?", new String[]{albumId, chapterId});
    }

    /**
     * 返回指定导出文件关联的保留下载章节。
     */
    public JSONArray getRetainedChaptersForFile(long fileId) {
        JSONArray chapters = new JSONArray();
        String sql = "SELECT DISTINCT c.album_id,c.chapter_id FROM " + TABLE_FILE_CHAPTERS
            + " c JOIN " + TABLE_FILES + " f ON f.id=c.file_id JOIN " + TABLE_TASKS
            + " t ON t.retain_download_entry=1 AND t.status='completed' JOIN " + TABLE_CHAPTERS
            + " ec ON ec.export_id=t.export_id AND ec.album_id=c.album_id AND ec.chapter_id=c.chapter_id "
            + "JOIN " + TABLE_VOLUMES + " v ON v.export_id=t.export_id AND v.output_file_ref=f.file_ref "
            + "WHERE f.id=? AND f.format IN ('pdf','cbz') AND f.source_type='exported'";
        try (Cursor cursor = getReadableDatabase().rawQuery(sql, new String[]{String.valueOf(fileId)})) {
            while (cursor.moveToNext()) {
                JSONObject chapter = new JSONObject();
                chapter.put("albumId", getString(cursor, "album_id"));
                chapter.put("chapterId", getString(cursor, "chapter_id"));
                chapters.put(chapter);
            }
            return chapters;
        } catch (org.json.JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    public JSONArray getAllExportTasks() {
        JSONArray tasks = new JSONArray();
        try (Cursor cursor = getReadableDatabase().query(TABLE_TASKS, null, null, null,
            null, null, "updated_at DESC, export_id DESC")) {
            while (cursor.moveToNext()) tasks.put(cursorToTaskJson(cursor));
        }
        return tasks;
    }

    public JSONObject getExportTasksPage(
        String format, String status, String cursor, int requestedLimit
    ) {
        int limit = Math.max(1, Math.min(100, requestedLimit));
        CursorPosition position = CursorPosition.parse(cursor);
        List<String> clauses = new ArrayList<>();
        List<String> args = new ArrayList<>();
        if (format != null && !format.isEmpty()) {
            clauses.add("format = ?");
            args.add(format);
        }
        if (status != null && !status.isEmpty()) {
            clauses.add("status = ?");
            args.add(status);
        }
        if (position != null) {
            clauses.add("(updated_at < ? OR (updated_at = ? AND export_id < ?))");
            args.add(String.valueOf(position.timestamp));
            args.add(String.valueOf(position.timestamp));
            args.add(position.id);
        }
        JSONArray tasks = new JSONArray();
        String nextCursor = null;
        try (Cursor result = getReadableDatabase().query(TABLE_TASKS, null,
            joinClauses(clauses), args.toArray(new String[0]), null, null,
            "updated_at DESC, export_id DESC", String.valueOf(limit + 1))) {
            while (result.moveToNext() && tasks.length() < limit) tasks.put(cursorToTaskJson(result));
            if (!result.isAfterLast()) {
                JSONObject last = tasks.optJSONObject(tasks.length() - 1);
                nextCursor = CursorPosition.encode(last.optLong("updatedAt"),
                    last.optString("exportId"));
            }
        }
        return page("tasks", tasks, nextCursor);
    }

    public JSONArray getExportChapters(String exportId) {
        JSONArray chapters = new JSONArray();
        try (Cursor cursor = getReadableDatabase().query(TABLE_CHAPTERS, null,
            "export_id = ?", new String[]{exportId}, null, null, "sequence ASC")) {
            while (cursor.moveToNext()) {
                JSONObject chapter = new JSONObject();
                try {
                    chapter.put("sequence", getInt(cursor, "sequence"));
                    chapter.put("albumId", getString(cursor, "album_id"));
                    chapter.put("chapterId", getString(cursor, "chapter_id"));
                    chapter.put("chapterTitle", getString(cursor, "chapter_title"));
                    chapter.put("sortOrder", getInt(cursor, "sort_order"));
                    chapter.put("expectedPageCount", getInt(cursor, "expected_page_count"));
                } catch (Exception error) {
                    throw new IllegalStateException(error);
                }
                chapters.put(chapter);
            }
        }
        return chapters;
    }

    public JSONArray getExportVolumes(String exportId) {
        JSONArray volumes = new JSONArray();
        try (Cursor cursor = getReadableDatabase().query(TABLE_VOLUMES, null,
            "export_id = ?", new String[]{exportId}, null, null, "volume_index ASC")) {
            while (cursor.moveToNext()) volumes.put(cursorToVolumeJson(cursor));
        }
        return volumes;
    }

    public JSONObject getExportVolume(String exportId, int volumeIndex) {
        try (Cursor cursor = getReadableDatabase().query(TABLE_VOLUMES, null,
            "export_id = ? AND volume_index = ?",
            new String[]{exportId, String.valueOf(volumeIndex)}, null, null, null, "1")) {
            return cursor.moveToFirst() ? cursorToVolumeJson(cursor) : null;
        }
    }

    public boolean prepareExportRetry(String exportId, boolean allowOverwrite, JSONArray volumes)
        throws org.json.JSONException {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues task = new ContentValues();
            task.put("status", "queued");
            task.put("phase", "queued");
            task.put("allow_overwrite", allowOverwrite ? 1 : 0);
            task.put("cancel_requested", 0);
            task.put("current_page", 0);
            task.put("current_volume", 0);
            task.putNull("error_code");
            task.putNull("error_message");
            task.putNull("started_at");
            task.putNull("completed_at");
            task.put("updated_at", System.currentTimeMillis());
            int updated = db.update(TABLE_TASKS, task,
                "export_id = ? AND status IN ('completed','failed','cancelled','partial','interrupted')",
                new String[]{exportId});
            if (updated != 1) return false;
            ContentValues volume = new ContentValues();
            volume.put("status", "pending");
            volume.put("actual_page_count", 0);
            volume.put("file_size", 0);
            volume.putNull("completed_at");
            volume.put("updated_at", System.currentTimeMillis());
            for (int index = 0; index < volumes.length(); index++) {
                JSONObject paths = volumes.getJSONObject(index);
                volume.put("temp_path", paths.getString("tempPath"));
                volume.put("work_dir", paths.getString("workDir"));
                db.update(TABLE_VOLUMES, volume, "export_id = ? AND volume_index = ?",
                    new String[]{exportId, String.valueOf(paths.getInt("volumeIndex"))});
            }
            incrementSnapshotRevision(db, exportId);
            db.setTransactionSuccessful();
            return true;
        } finally {
            db.endTransaction();
        }
    }

    public boolean claimQueuedExport(String exportId) {
        ContentValues values = new ContentValues();
        long now = System.currentTimeMillis();
        values.put("status", "running");
        values.put("phase", "preparing");
        values.put("started_at", now);
        values.put("updated_at", now);
        int updated = getWritableDatabase().update(TABLE_TASKS, values,
            "export_id = ? AND status = 'queued'", new String[]{exportId});
        if (updated == 1) incrementSnapshotRevision(getWritableDatabase(), exportId);
        return updated == 1;
    }

    public JSONObject requestExportCancel(String exportId) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            JSONObject task = getExportTask(exportId);
            if (task == null) return null;
            String status = task.optString("status");
            ContentValues values = new ContentValues();
            if ("queued".equals(status)) {
                values.put("status", "cancelled");
                values.put("phase", "cancelled");
                values.put("completed_at", System.currentTimeMillis());
            } else if ("running".equals(status)) {
                values.put("status", "cancelling");
                values.put("phase", "cancelling");
                values.put("cancel_requested", 1);
            }
            if (values.size() > 0) {
                values.put("updated_at", System.currentTimeMillis());
                db.update(TABLE_TASKS, values, "export_id = ? AND status = ?",
                    new String[]{exportId, status});
                incrementSnapshotRevision(db, exportId);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return getExportTask(exportId);
    }

    public boolean isCancelRequested(String exportId) {
        JSONObject task = getExportTask(exportId);
        return task != null && (task.optBoolean("cancelRequested")
            || "cancelled".equals(task.optString("status"))
            || "cancelling".equals(task.optString("status")));
    }

    public JSONObject updateExportProgress(String exportId, String status, String phase,
                                           int currentPage, int totalPages, int currentVolume, int totalVolumes,
                                           String errorCode, String errorMessage) {
        ContentValues values = new ContentValues();
        long now = System.currentTimeMillis();
        values.put("status", status);
        values.put("phase", phase);
        values.put("current_page", currentPage);
        values.put("total_pages", totalPages);
        values.put("current_volume", currentVolume);
        values.put("total_volumes", totalVolumes);
        if (errorCode == null) values.putNull("error_code");
        else values.put("error_code", errorCode);
        if (errorMessage == null) values.putNull("error_message");
        else values.put("error_message", errorMessage);
        if (isTerminalExportStatus(status)) values.put("completed_at", now);
        values.put("updated_at", now);
        String where = "export_id = ?";
        if ("running".equals(status)) where += " AND status = 'running'";
        int updated = getWritableDatabase().update(TABLE_TASKS, values, where,
            new String[]{exportId});
        if (updated == 1) incrementSnapshotRevision(getWritableDatabase(), exportId);
        return getExportTask(exportId);
    }

    public void markVolumeWriting(String exportId, int volumeIndex) {
        ContentValues values = new ContentValues();
        values.put("status", "writing");
        values.put("updated_at", System.currentTimeMillis());
        updateVolumeOrThrow(exportId, volumeIndex, values);
    }

    public void markVolumeOutcome(String exportId, int volumeIndex, String status) {
        if (volumeIndex <= 0) return;
        JSONObject volume = getExportVolume(exportId, volumeIndex);
        if (volume == null || "completed".equals(volume.optString("status"))) return;
        ContentValues values = new ContentValues();
        values.put("status", status);
        values.put("updated_at", System.currentTimeMillis());
        updateVolumeOrThrow(exportId, volumeIndex, values);
    }

    public void completeVolumeAndRegisterFile(String exportId, int volumeIndex,
                                              String outputFileRef, String displayPath,
                                              String targetName, long fileSize, int pageCount, String mode, String albumId,
                                              String albumTitle, String coverUrl, String authors, String chapterId,
                                              String chapterTitle, int chapterSortOrder, int singleEpisode) throws IOException {
        requireFileRef(outputFileRef);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            JSONObject task = getExportTask(exportId);
            JSONObject volume = getExportVolume(exportId, volumeIndex);
            if (task == null || volume == null) {
                throw new IllegalStateException(
                    "导出任务或分卷不存在: " + exportId + "/" + volumeIndex);
            }
            ContentValues values = new ContentValues();
            long now = System.currentTimeMillis();
            values.put("status", "completed");
            values.put("actual_page_count", pageCount);
            values.put("file_size", fileSize);
            values.put("output_file_ref", outputFileRef);
            values.put("target_name", targetName);
            values.put("display_path", displayPath == null ? "" : displayPath);
            values.put("updated_at", now);
            values.put("completed_at", now);
            updateVolumeOrThrow(db, exportId, volumeIndex, values);
            long fileId = upsertFileInTransaction(
                db, task.optString("format"), outputFileRef, displayPath,
                targetName.substring(targetName.lastIndexOf('/') + 1),
                SOURCE_EXPORTED, OWNERSHIP_APP_CREATED, albumId, albumTitle, coverUrl, authors,
                "merged".equals(mode) ? null : chapterId, chapterTitle, chapterSortOrder,
                singleEpisode, null, fileSize, pageCount, now, true, "merged".equals(mode));
            db.delete(TABLE_FILE_CHAPTERS, "file_id=?", new String[]{String.valueOf(fileId)});
            JSONArray chapters = getExportChapters(exportId);
            int chapterStart = 0;
            int sequence = 0;
            int volumeStart = volume.optInt("startPage");
            int volumeEnd = volume.optInt("endPage");
            for (int index = 0; index < chapters.length(); index++) {
                JSONObject current = chapters.optJSONObject(index);
                if (current == null) continue;
                int chapterEnd = chapterStart + current.optInt("expectedPageCount");
                int overlapStart = Math.max(volumeStart, chapterStart);
                int overlapEnd = Math.min(volumeEnd, chapterEnd);
                if (overlapStart < overlapEnd) {
                    insertFileChapter(db, fileId, sequence++, current.optString("albumId"),
                        current.optString("chapterId"), current.optString("chapterTitle"),
                        current.optInt("sortOrder"), overlapStart - volumeStart + 1,
                        overlapEnd - volumeStart, overlapEnd - overlapStart);
                }
                chapterStart = chapterEnd;
            }
            ContentValues linkStatus = new ContentValues();
            linkStatus.put("chapter_link_status", sequence > 1 ? "multi_chapter"
                : sequence == 1 ? "resolved" : "unresolved");
            db.update(TABLE_FILES, linkStatus, "id=?", new String[]{String.valueOf(fileId)});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public int countCompletedVolumes(String exportId) {
        try (Cursor cursor = getReadableDatabase().rawQuery(
            "SELECT COUNT(*) FROM " + TABLE_VOLUMES
                + " WHERE export_id = ? AND status = 'completed'",
            new String[]{exportId})) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    public int markActiveTasksInterrupted() {
        ContentValues values = new ContentValues();
        long now = System.currentTimeMillis();
        values.put("status", "interrupted");
        values.put("phase", "interrupted");
        values.put("error_code", "PROCESS_INTERRUPTED");
        values.put("error_message", "应用上次运行期间中断，可重新导出");
        values.put("completed_at", now);
        values.put("updated_at", now);
        return getWritableDatabase().update(TABLE_TASKS, values,
            "status IN ('queued','running','cancelling')", null);
    }

    public boolean deleteExportTask(String exportId) {
        return getWritableDatabase().delete(TABLE_TASKS,
            "export_id = ? AND status IN ('completed','failed','cancelled','partial','interrupted')",
            new String[]{exportId}) == 1;
    }

    public JSONObject getManagementState() {
        JSONObject result = new JSONObject();
        try {
            result.put("recoveryState", "ready");
            try (Cursor cursor = getReadableDatabase().query(TABLE_META, null, "id = 1",
                null, null, null, null, "1")) {
                if (cursor.moveToFirst()) {
                    JSONObject reset = new JSONObject();
                    reset.put("pending", getInt(cursor, "reset_notice_pending") == 1);
                    putNullableLong(reset, "resetAt", cursor, "last_reset_at");
                    putNullableInt(reset, "fromVersion", cursor, "reset_from_version");
                    putNullableString(reset, "reason", cursor, "reset_reason");
                    reset.put("migratedCount", getInt(cursor, "migrated_count"));
                    reset.put("skippedCount", getInt(cursor, "skipped_count"));
                    reset.put("exportHistoryCleared",
                        getInt(cursor, "export_history_cleared") == 1);
                    reset.put("exportFolderReset", getInt(cursor, "export_folder_reset") == 1);
                    result.put("databaseResetInfo", reset);
                }
            }
        } catch (Exception error) {
            throw new IllegalStateException("无法读取本地文件管理状态", error);
        }
        return result;
    }

    public boolean acknowledgeDatabaseReset() {
        ContentValues values = new ContentValues();
        values.put("reset_notice_pending", 0);
        values.put("updated_at", System.currentTimeMillis());
        return getWritableDatabase().update(TABLE_META, values,
            "id = 1 AND reset_notice_pending = 1", null) > 0;
    }

    public long countFiles() {
        try (Cursor cursor = getReadableDatabase().rawQuery(
            "SELECT COUNT(*) FROM " + TABLE_FILES, null)) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0L;
        }
    }

    private void updateVolumeOrThrow(String exportId, int volumeIndex, ContentValues values) {
        updateVolumeOrThrow(getWritableDatabase(), exportId, volumeIndex, values);
    }

    private static void updateVolumeOrThrow(SQLiteDatabase db, String exportId,
                                            int volumeIndex, ContentValues values) {
        int updated = db.update(TABLE_VOLUMES, values,
            "export_id = ? AND volume_index = ?",
            new String[]{exportId, String.valueOf(volumeIndex)});
        if (updated != 1) {
            throw new IllegalStateException("导出分卷记录不存在: " + exportId + "/" + volumeIndex);
        }
    }

    private static void incrementSnapshotRevision(SQLiteDatabase db, String exportId) {
        db.execSQL("UPDATE " + TABLE_TASKS
                + " SET snapshot_revision = snapshot_revision + 1 WHERE export_id = ?",
            new Object[]{exportId});
    }

    public static boolean isTerminalExportStatus(String status) {
        return "completed".equals(status) || "failed".equals(status)
            || "cancelled".equals(status) || "partial".equals(status)
            || "interrupted".equals(status);
    }

    private JSONObject cursorToFileJson(Cursor cursor) {
        JSONObject result = new JSONObject();
        try {
            result.put("id", getLong(cursor, "id"));
            result.put("format", getString(cursor, "format"));
            result.put("fileRef", getString(cursor, "file_ref"));
            result.put("displayPath", getString(cursor, "display_path"));
            result.put("fileName", getString(cursor, "file_name"));
            result.put("sourceType", getString(cursor, "source_type"));
            result.put("ownership", getString(cursor, "ownership"));
            result.put("chapterLinkStatus", getString(cursor, "chapter_link_status"));
            result.put("albumId", getString(cursor, "album_id"));
            result.put("albumTitle", getString(cursor, "album_title"));
            result.put("coverUrl", getString(cursor, "cover_url"));
            result.put("authors", getString(cursor, "authors"));
            JSONArray chapters = getFileChapters(getLong(cursor, "id"));
            result.put("chapters", chapters);
            JSONObject first = chapters.optJSONObject(0);
            if (first != null) {
                result.put("chapterId", first.optString("chapterId"));
                result.put("chapterTitle", first.optString("chapterTitle"));
                result.put("chapterSortOrder", first.optInt("sortOrder"));
            } else {
                result.put("chapterTitle", "");
                result.put("chapterSortOrder", 0);
            }
            int singleEpisode = getInt(cursor, "is_single_episode");
            if (singleEpisode >= 0) result.put("isSingleEpisode", singleEpisode == 1);
            putNullableString(result, "folderId", cursor, "folder_id");
            result.put("fileSize", getLong(cursor, "file_size"));
            result.put("pageCount", getInt(cursor, "page_count"));
            result.put("availability", getString(cursor, "availability"));
            result.put("verificationStatus", getString(cursor, "verification_status"));
            putNullableString(result, "verificationError", cursor, "verification_error");
            result.put("createdAt", getLong(cursor, "created_at"));
            result.put("updatedAt", getLong(cursor, "updated_at"));
            putNullableLong(result, "verifiedAt", cursor, "verified_at");
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
        return result;
    }

    private static JSONObject cursorToTaskJson(Cursor cursor) {
        JSONObject result = new JSONObject();
        try {
            result.put("exportId", getString(cursor, "export_id"));
            result.put("batchId", getString(cursor, "batch_id"));
            result.put("format", getString(cursor, "format"));
            result.put("mode", getString(cursor, "mode"));
            result.put("albumId", getString(cursor, "album_id"));
            result.put("albumTitle", getString(cursor, "album_title"));
            result.put("coverUrl", getString(cursor, "cover_url"));
            result.put("authors", getString(cursor, "authors"));
            int singleEpisode = getInt(cursor, "is_single_episode");
            if (singleEpisode >= 0) result.put("isSingleEpisode", singleEpisode == 1);
            putNullableString(result, "chapterId", cursor, "chapter_id");
            result.put("displayTitle", getString(cursor, "display_title"));
            result.put("targetFolderRef", getString(cursor, "target_folder_ref"));
            result.put("targetName", getString(cursor, "target_name"));
            result.put("displayPath", getString(cursor, "display_path"));
            result.put("allowOverwrite", getInt(cursor, "allow_overwrite") == 1);
            result.put("useOriginal", getInt(cursor, "use_original") == 1);
            result.put("compressionRatio", cursor.getDouble(
                cursor.getColumnIndexOrThrow("compression_ratio")));
            result.put("splitPages", getInt(cursor, "split_pages"));
            result.put("deleteSourceAfterExport", getInt(cursor, "delete_source_after_export") == 1);
            result.put("retainDownloadEntry", getInt(cursor, "retain_download_entry") == 1);
            result.put("status", getString(cursor, "status"));
            result.put("phase", getString(cursor, "phase"));
            result.put("currentPage", getInt(cursor, "current_page"));
            result.put("totalPages", getInt(cursor, "total_pages"));
            result.put("currentVolume", getInt(cursor, "current_volume"));
            result.put("totalVolumes", getInt(cursor, "total_volumes"));
            result.put("snapshotRevision", getLong(cursor, "snapshot_revision"));
            result.put("cancelRequested", getInt(cursor, "cancel_requested") == 1);
            putNullableString(result, "errorCode", cursor, "error_code");
            putNullableString(result, "errorMessage", cursor, "error_message");
            result.put("createdAt", getLong(cursor, "created_at"));
            putNullableLong(result, "startedAt", cursor, "started_at");
            result.put("updatedAt", getLong(cursor, "updated_at"));
            putNullableLong(result, "completedAt", cursor, "completed_at");
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
        return result;
    }

    private JSONArray getFileChapters(long fileId) {
        JSONArray chapters = new JSONArray();
        try (Cursor cursor = getReadableDatabase().query(TABLE_FILE_CHAPTERS, null,
            "file_id=?", new String[]{String.valueOf(fileId)}, null, null, "sequence ASC")) {
            while (cursor.moveToNext()) {
                JSONObject chapter = new JSONObject();
                try {
                    chapter.put("sequence", getInt(cursor, "sequence"));
                    chapter.put("albumId", getString(cursor, "album_id"));
                    chapter.put("chapterId", getString(cursor, "chapter_id"));
                    chapter.put("chapterTitle", getString(cursor, "chapter_title"));
                    chapter.put("sortOrder", getInt(cursor, "sort_order"));
                    chapter.put("startPage", getInt(cursor, "start_page"));
                    chapter.put("endPage", getInt(cursor, "end_page"));
                    chapter.put("pageCount", getInt(cursor, "page_count"));
                } catch (Exception error) {
                    throw new IllegalStateException(error);
                }
                chapters.put(chapter);
            }
        }
        return chapters;
    }

    private static JSONObject cursorToVolumeJson(Cursor cursor) {
        JSONObject result = new JSONObject();
        try {
            result.put("exportId", getString(cursor, "export_id"));
            result.put("volumeIndex", getInt(cursor, "volume_index"));
            result.put("startPage", getInt(cursor, "start_page"));
            result.put("endPage", getInt(cursor, "end_page"));
            result.put("expectedPageCount", getInt(cursor, "expected_page_count"));
            result.put("actualPageCount", getInt(cursor, "actual_page_count"));
            result.put("targetName", getString(cursor, "target_name"));
            putNullableString(result, "outputFileRef", cursor, "output_file_ref");
            result.put("displayPath", getString(cursor, "display_path"));
            result.put("tempPath", getString(cursor, "temp_path"));
            result.put("workDir", getString(cursor, "work_dir"));
            result.put("status", getString(cursor, "status"));
            result.put("fileSize", getLong(cursor, "file_size"));
            result.put("updatedAt", getLong(cursor, "updated_at"));
            putNullableLong(result, "completedAt", cursor, "completed_at");
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
        return result;
    }

    private static JSONObject page(String key, JSONArray values, String nextCursor) {
        JSONObject result = new JSONObject();
        try {
            result.put(key, values);
            result.put("nextCursor", nextCursor == null ? JSONObject.NULL : nextCursor);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
        return result;
    }

    private static void putOptionalText(ContentValues values, JSONObject source,
                                        String jsonKey, String column) {
        if (!source.has(jsonKey)) return;
        if (source.isNull(jsonKey)) values.putNull(column);
        else values.put(column, source.optString(jsonKey, ""));
    }

    private static String emptyToFallback(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value;
    }

    private static String emptyToNull(String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static boolean isFileFormat(String format) {
        return "pdf".equals(format) || "cbz".equals(format) || "zip".equals(format);
    }

    private static String joinClauses(List<String> clauses) {
        return clauses.isEmpty() ? null : String.join(" AND ", clauses);
    }

    private static String getString(Cursor cursor, String column) {
        return cursor.getString(cursor.getColumnIndexOrThrow(column));
    }

    private static int getInt(Cursor cursor, String column) {
        return cursor.getInt(cursor.getColumnIndexOrThrow(column));
    }

    private static long getLong(Cursor cursor, String column) {
        return cursor.getLong(cursor.getColumnIndexOrThrow(column));
    }

    private static void putNullableString(JSONObject result, String key,
                                          Cursor cursor, String column) throws Exception {
        int index = cursor.getColumnIndexOrThrow(column);
        if (!cursor.isNull(index)) result.put(key, cursor.getString(index));
    }

    private static void putNullableInt(JSONObject result, String key,
                                       Cursor cursor, String column) throws Exception {
        int index = cursor.getColumnIndexOrThrow(column);
        if (!cursor.isNull(index)) result.put(key, cursor.getInt(index));
    }

    private static void putNullableLong(JSONObject result, String key,
                                        Cursor cursor, String column) throws Exception {
        int index = cursor.getColumnIndexOrThrow(column);
        if (!cursor.isNull(index)) result.put(key, cursor.getLong(index));
    }

    private static final class CursorPosition {
        final long timestamp;
        final String id;

        CursorPosition(long timestamp, String id) {
            this.timestamp = timestamp;
            this.id = id;
        }

        static CursorPosition parse(String cursor) {
            if (cursor == null || cursor.trim().isEmpty()) return null;
            try {
                String value = new String(Base64.decode(cursor,
                    Base64.URL_SAFE | Base64.NO_WRAP), StandardCharsets.UTF_8);
                int separator = value.indexOf(':');
                if (separator <= 0 || separator == value.length() - 1) {
                    throw new IllegalArgumentException();
                }
                return new CursorPosition(Long.parseLong(value.substring(0, separator)),
                    value.substring(separator + 1));
            } catch (Exception error) {
                throw new IllegalArgumentException("FILE_LIST_CURSOR_INVALID: cursor 无效", error);
            }
        }

        static String encode(long timestamp, String id) {
            String value = timestamp + ":" + id;
            return Base64.encodeToString(value.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        }
    }
}
