package io.github.jukomu.bridge.handler;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import io.github.jukomu.bridge.PluginCallSession;
import io.github.jukomu.feature.cbz.CbzDocumentService;
import io.github.jukomu.feature.download.data.DownloadStore;
import io.github.jukomu.feature.export.ExportJobValidator;
import io.github.jukomu.feature.export.ExportService;
import io.github.jukomu.feature.localfile.LocalFileOperationException;
import io.github.jukomu.feature.localfile.data.LocalFileRef;
import io.github.jukomu.feature.localfile.data.LocalFileRefResolver;
import io.github.jukomu.feature.localfile.data.LocalFileStore;
import io.github.jukomu.feature.localfile.management.LocalFileManagementService;
import io.github.jukomu.feature.localfile.management.PdfFileValidator;
import io.github.jukomu.feature.pdf.render.PdfPageCache;
import io.github.jukomu.feature.pdf.render.PdfPageResourceId;
import io.github.jukomu.feature.pdf.render.PdfPageSizing;
import io.github.jukomu.runtime.ServiceExecutors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * 公开PDF插件操作，并负责处理桥接相关的参数和响应。
 * 长时间运行的文件处理、渲染及导出命令采用由插件会话提供的执行器。
 */
public final class LocalFilePluginHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalFilePluginHandler.class);
    private static final String PDF_FOLDER_NOT_FOUND_MESSAGE = "PDF 文件夹不存在";
    private static final String PDF_FOLDER_PERMISSION_MESSAGE =
        "PDF 文件夹读取权限已失效，请重新选择文件夹";
    private static final String EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY =
        "com.android.externalstorage.documents";

    private final Context context;
    private final DownloadStore downloadDb;
    private final Executor pdfCommandExecutor;
    private final PluginCallSession callSession = new PluginCallSession();

    public LocalFilePluginHandler(Context context, DownloadStore downloadDb) {
        this(context, downloadDb, ServiceExecutors.fixed("pdf-command", 1));
    }

    public LocalFilePluginHandler(Context context, DownloadStore downloadDb,
                                  Executor pdfCommandExecutor) {
        this.context = context.getApplicationContext();
        this.downloadDb = downloadDb;
        this.pdfCommandExecutor = pdfCommandExecutor;
    }

    /**
     * Ends the plugin session and completes every queued or running PDF bridge call.
     */
    public void destroy() {
        callSession.close();
        if (pdfCommandExecutor instanceof ExecutorService) {
            ((ExecutorService) pdfCommandExecutor).shutdownNow();
        }
    }

    // ---- 文件扫描与导入 ----

    public void scanImportableFiles(PluginCall call) {
        final String operationId = newOperationId();
        final long startedAt = System.nanoTime();
        String folderRef = call.getString("folderRef");
        if (folderRef == null || folderRef.isEmpty()) {
            call.reject("folderRef is required");
            return;
        }
        final Set<String> requestedFormats = new HashSet<>();
        JSArray formats = call.getArray("formats");
        if (formats == null || formats.length() == 0) requestedFormats.add("pdf");
        else for (int index = 0; index < formats.length(); index++) {
            String format = formats.optString(index, "").toLowerCase();
            if (!"pdf".equals(format) && !"cbz".equals(format)) {
                call.reject("导入扫描仅支持 PDF 和 CBZ");
                return;
            }
            requestedFormats.add(format);
        }
        final LocalFileRef.Parsed parsed;
        try {
            parsed = LocalFileRef.parse(folderRef);
            if (parsed.kind != LocalFileRef.Kind.FOLDER) {
                call.reject("folderRef must be a folder reference");
                return;
            }
        } catch (IllegalArgumentException error) {
            call.reject("folderRef is invalid", error);
            return;
        }
        dispatchPdfCommand(call, trackedCall -> {
            if (parsed.provider == LocalFileRef.Provider.SAF) {
                scanImportableFilesViaSaf(trackedCall, Uri.parse(parsed.payload), requestedFormats,
                    operationId, startedAt);
            } else {
                scanImportableFilesViaFile(trackedCall, parsed.payload, requestedFormats,
                    operationId, startedAt);
            }
        });
    }

    private void scanImportableFilesViaSaf(PluginCall call, Uri treeUri,
                                           Set<String> requestedFormats, String operationId,
                                           long startedAt) {
        try {
            String rootId = DocumentsContract.isDocumentUri(context, treeUri)
                ? DocumentsContract.getDocumentId(treeUri) : DocumentsContract.getTreeDocumentId(treeUri);
            Uri root = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId);
            try (Cursor cursor = LocalFileRefResolver.queryDocument(context, root,
                DocumentsContract.Document.COLUMN_MIME_TYPE)) {
                if (!cursor.moveToFirst()) {
                    rejectWithCode(call, PDF_FOLDER_NOT_FOUND_MESSAGE,
                        LocalFileOperationException.NOT_FOUND, null);
                    logScan(operationId, "saf", "not_found", 0, startedAt, null);
                    return;
                }
                if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(0))) {
                    throw new java.io.IOException("引用不是目录");
                }
            }
            JSArray arr = new JSArray();
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId);
            try (Cursor cursor = LocalFileRefResolver.queryDocument(context, children,
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE)) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(1);
                    String format = importFormat(name);
                    if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2))
                        && requestedFormats.contains(format)) {
                        JSObject obj = new JSObject();
                        obj.put("format", format);
                        obj.put("fileName", name);
                        obj.put("fileRef", LocalFileRef.createSafFileRef(
                            DocumentsContract.buildDocumentUriUsingTree(treeUri,
                                cursor.getString(0)).toString()));
                        obj.put("displayPath", name);
                        arr.put(obj);
                    }
                }
            }
            JSObject ret = new JSObject();
            ret.put("files", arr);
            call.resolve(ret);
            logScan(operationId, "saf", "success", arr.length(), startedAt, null);
        } catch (SecurityException error) {
            rejectWithCode(call, PDF_FOLDER_PERMISSION_MESSAGE,
                LocalFileOperationException.PERMISSION_DENIED, error);
            logScan(operationId, "saf", "permission_denied", 0, startedAt, error);
        } catch (java.io.IOException | RuntimeException error) {
            call.reject("无法读取导入目录: " + error.getMessage(), error);
            logScan(operationId, "saf", "failed", 0, startedAt, error);
        }
    }

    private void scanImportableFilesViaFile(PluginCall call, String path,
                                            Set<String> requestedFormats, String operationId,
                                            long startedAt) {
        File dir = new File(path);
        try {
            if (!android.system.OsConstants.S_ISDIR(LocalFileRefResolver.stat(dir).st_mode)) {
                throw new java.io.IOException("引用不是目录");
            }
        } catch (java.io.FileNotFoundException missing) {
            rejectWithCode(call, PDF_FOLDER_NOT_FOUND_MESSAGE,
                LocalFileOperationException.NOT_FOUND, null);
            logScan(operationId, "path", "not_found", 0, startedAt, null);
            return;
        } catch (SecurityException denied) {
            rejectWithCode(call, PDF_FOLDER_PERMISSION_MESSAGE,
                LocalFileOperationException.PERMISSION_DENIED, denied);
            logScan(operationId, "path", "permission_denied", 0, startedAt, denied);
            return;
        } catch (java.io.IOException failure) {
            call.reject("无法读取导入目录: " + failure.getMessage(), failure);
            logScan(operationId, "path", "failed", 0, startedAt, failure);
            return;
        }
        if (!dir.canRead()) {
            rejectWithCode(call, PDF_FOLDER_PERMISSION_MESSAGE,
                LocalFileOperationException.PERMISSION_DENIED, null);
            logScan(operationId, "path", "permission_denied", 0, startedAt, null);
            return;
        }
        File[] importableFiles = dir.listFiles((d, name) ->
            requestedFormats.contains(importFormat(name)));
        if (importableFiles == null) {
            rejectWithCode(call, PDF_FOLDER_PERMISSION_MESSAGE,
                LocalFileOperationException.PERMISSION_DENIED, null);
            logScan(operationId, "path", "permission_denied", 0, startedAt, null);
            return;
        }
        JSArray arr = new JSArray();
        java.util.Arrays.sort(importableFiles,
            java.util.Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        for (File f : importableFiles) {
            if (!f.isFile()) continue;
            JSObject obj = new JSObject();
            obj.put("format", importFormat(f.getName()));
            obj.put("fileName", f.getName());
            try {
                obj.put("fileRef", LocalFileRef.createPathFileRef(f.getAbsolutePath()));
            } catch (Exception error) {
                continue;
            }
            obj.put("displayPath", f.getAbsolutePath());
            arr.put(obj);
        }
        JSObject ret = new JSObject();
        ret.put("files", arr);
        call.resolve(ret);
        logScan(operationId, "path", "success", arr.length(), startedAt, null);
    }

    private static String importFormat(String name) {
        String lower = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".pdf")) return "pdf";
        if (lower.endsWith(".cbz")) return "cbz";
        return "";
    }

    public void importLocalFiles(PluginCall call) {
        final String operationId = newOperationId();
        final long startedAt = System.nanoTime();
        JSArray items = call.getArray("items");
        if (items == null || items.length() == 0) {
            call.reject("items is required and must not be empty");
            return;
        }
        dispatchPdfCommand(call, trackedCall -> {
            int imported = 0;
            int skipped = 0;
            int duplicateCount = 0;
            int errorCount = 0;
            LocalFileManagementService service = LocalFileManagementService.getInstance(context);
            for (int i = 0; i < items.length(); i++) {
                long itemStartedAt = System.nanoTime();
                try {
                    JSONObject item = items.getJSONObject(i);
                    JSONObject result = service.importLocalFile(item, operationId);
                    if ("imported".equals(result.optString("result"))) imported++;
                    else {
                        skipped++;
                        duplicateCount++;
                    }
                    logImportItem(operationId, i, item, result.optString("result"),
                        result.optLong("id", -1L), itemStartedAt, null);
                } catch (Exception error) {
                    if (!isExpectedImportFailure(error)) {
                        LOGGER.error("event=local_file_import_batch phase=complete operationId={} "
                                + "itemIndex={} result=failed errorCode={} durationMs={} errorClass={}",
                            operationId, i, errorCode(error), elapsedMs(startedAt),
                            error.getClass().getSimpleName());
                        trackedCall.reject(error.getMessage() == null
                            ? "本地文件导入失败" : error.getMessage(), error);
                        return;
                    }
                    skipped++;
                    errorCount++;
                    JSONObject item = items.optJSONObject(i);
                    logImportItem(operationId, i, item, "invalid", -1L, itemStartedAt, error);
                }
            }
            JSObject ret = new JSObject();
            ret.put("imported", imported);
            ret.put("skipped", skipped);
            ret.put("duplicateCount", duplicateCount);
            ret.put("errorCount", errorCount);
            trackedCall.resolve(ret);
            LOGGER.info("event=local_file_import_batch phase=complete operationId={} "
                    + "itemCount={} imported={} duplicates={} skipped={} failed={} result=success "
                    + "durationMs={}", operationId, items.length(), imported, duplicateCount,
                skipped, errorCount, elapsedMs(startedAt));
        });
    }

    // ---- PDF 文件库 ----

    public void getImportedLocalFiles(PluginCall call) {
        JSONArray files = LocalFileStore.getInstance(context)
            .getAllFiles(null, LocalFileStore.SOURCE_IMPORTED);
        JSObject ret = new JSObject();
        ret.put("files", files);
        call.resolve(ret);
    }

    public void updateLocalEpisodeType(PluginCall call) {
        String albumId = call.getString("albumId");
        Boolean isSingleEpisode = call.getBoolean("isSingleEpisode");
        if (albumId == null || albumId.isEmpty() || isSingleEpisode == null) {
            call.reject("albumId and isSingleEpisode are required");
            return;
        }
        int updatedDownloads = downloadDb.updateAlbumEpisodeType(albumId, isSingleEpisode);
        int updatedLocalFiles = LocalFileStore.getInstance(context)
            .updateAlbumEpisodeType(albumId, isSingleEpisode);
        JSObject ret = new JSObject();
        ret.put("success", true);
        ret.put("updatedDownloads", updatedDownloads);
        ret.put("updatedLocalFiles", updatedLocalFiles);
        call.resolve(ret);
    }

    public void deleteImportedLocalFile(PluginCall call) {
        removeLocalFileFromLibrary(call);
    }


    public void getLocalFiles(PluginCall call) {
        try {
            JSArray requestedFormats = call.getArray("formats");
            List<String> formats = null;
            if (requestedFormats != null) {
                formats = new ArrayList<>();
                for (int index = 0; index < requestedFormats.length(); index++) {
                    String format = requestedFormats.optString(index, "");
                    if (!"pdf".equals(format) && !"cbz".equals(format) && !"zip".equals(format)) {
                        throw new IllegalArgumentException("formats必须只包含pdf、cbz或zip");
                    }
                    formats.add(format);
                }
                if (formats.isEmpty()) throw new IllegalArgumentException("formats不能为空");
            }
            JSONObject result = LocalFileManagementService.getInstance(context).getFiles(
                formats, call.getString("sourceType"), call.getString("availability"),
                optionalLong(call, "fileId"), call.getString("albumId"),
                call.getString("chapterId"), call.getString("folderId"),
                call.getString("query"), call.getString("cursor"),
                call.getInt("limit", 50));
            call.resolve(JSObject.fromJSONObject(result));
        } catch (Exception error) {
            call.reject(error.getMessage(), error);
        }
    }

    private static Long optionalLong(PluginCall call, String key) throws Exception {
        JSONObject data = call.getData();
        if (!data.has(key) || data.isNull(key)) return null;
        Object value = data.get(key);
        if (!(value instanceof Number)) throw new IllegalArgumentException(key + "必须是整数");
        return ((Number) value).longValue();
    }

    public void refreshLocalFileAvailability(PluginCall call) {
        final String operationId = newOperationId();
        final long startedAt = System.nanoTime();
        JSArray ids = call.getArray("ids");
        if (ids == null) {
            call.reject("ids is required");
            return;
        }
        dispatchPdfCommand(call, trackedCall -> {
            try {
                JSObject result = new JSObject();
                result.put("files", LocalFileManagementService.getInstance(context)
                    .refreshFileAvailability(ids, operationId));
                trackedCall.resolve(result);
                LOGGER.info("event=local_file_refresh_batch_bridge phase=complete operationId={} "
                        + "requestedCount={} result=success durationMs={}", operationId,
                    ids.length(), elapsedMs(startedAt));
            } catch (Exception error) {
                LOGGER.error("event=local_file_refresh_batch_bridge phase=complete operationId={} "
                        + "requestedCount={} result=failed errorCode={} durationMs={} errorClass={}", operationId,
                    ids.length(), errorCode(error), elapsedMs(startedAt),
                    error.getClass().getSimpleName());
                trackedCall.reject(error.getMessage(), error);
            }
        });
    }

    public void inspectLocalFileForDeletion(PluginCall call) {
        int id = call.getInt("id", -1);
        if (id < 0) {
            call.reject("id is required");
            return;
        }
        dispatchPdfCommand(call, trackedCall -> {
            try {
                trackedCall.resolve(JSObject.fromJSONObject(LocalFileManagementService.getInstance(context)
                    .inspectFileForDeletion(id)));
            } catch (LocalFileOperationException error) {
                rejectPdfOperation(trackedCall, error);
            } catch (Exception error) {
                trackedCall.reject(error.getMessage(), error);
            }
        });
    }

    public void verifyLocalFile(PluginCall call) {
        final String operationId = newOperationId();
        final long startedAt = System.nanoTime();
        int id = call.getInt("id", -1);
        if (id < 0) {
            call.reject("id is required");
            return;
        }
        dispatchPdfCommand(call, trackedCall -> {
            try {
                trackedCall.resolve(JSObject.fromJSONObject(
                    LocalFileManagementService.getInstance(context).verifyFile(id, operationId)));
                LOGGER.info("event=local_file_verify_bridge phase=complete operationId={} fileId={} "
                    + "result=success durationMs={}", operationId, id, elapsedMs(startedAt));
            } catch (Exception error) {
                LOGGER.error("event=local_file_verify_bridge phase=complete operationId={} fileId={} "
                        + "result=failed errorCode={} durationMs={} errorClass={}", operationId, id,
                    errorCode(error), elapsedMs(startedAt), error.getClass().getSimpleName());
                trackedCall.reject(error.getMessage(), error);
            }
        });
    }

    public void removeLocalFileFromLibrary(PluginCall call) {
        final String operationId = newOperationId();
        final long startedAt = System.nanoTime();
        int id = call.getInt("id", -1);
        if (id < 0) {
            call.reject("id is required");
            return;
        }
        JSObject result = new JSObject();
        try {
            result.put("success", LocalFileManagementService.getInstance(context).removeFromLibrary(id));
        } catch (LocalFileOperationException error) {
            rejectPdfOperation(call, error);
            return;
        }
        call.resolve(result);
        LOGGER.info("event=local_file_delete phase=complete operationId={} fileId={} "
                + "result=library_removed physicalDelete=false recordDelete={} durationMs={}",
            operationId, id, result.optBoolean("success"), elapsedMs(startedAt));
    }

    public void deleteLocalFile(PluginCall call) {
        final String operationId = newOperationId();
        final long startedAt = System.nanoTime();
        int id = call.getInt("id", -1);
        if (id < 0) {
            call.reject("id is required");
            return;
        }
        dispatchPdfCommand(call, trackedCall -> {
            try {
                trackedCall.resolve(JSObject.fromJSONObject(
                    LocalFileManagementService.getInstance(context).deleteFile(id, operationId)));
                LOGGER.info("event=local_file_delete_bridge phase=complete operationId={} fileId={} "
                    + "result=success durationMs={}", operationId, id, elapsedMs(startedAt));
            } catch (LocalFileOperationException error) {
                LOGGER.warn("event=local_file_delete_bridge phase=complete operationId={} fileId={} "
                        + "result=failed errorCode={} durationMs={} errorClass={}", operationId, id,
                    error.code, elapsedMs(startedAt), error.getClass().getSimpleName());
                rejectPdfOperation(trackedCall, error);
            } catch (Exception error) {
                LOGGER.error("event=local_file_delete_bridge phase=complete operationId={} fileId={} "
                        + "result=failed errorCode={} durationMs={} errorClass={}", operationId, id,
                    errorCode(error), elapsedMs(startedAt), error.getClass().getSimpleName());
                trackedCall.reject(error.getMessage(), error);
            }
        });
    }

    public void getLocalFileManagementState(PluginCall call) {
        try {
            call.resolve(JSObject.fromJSONObject(
                ExportService.getInstance(context).getManagementState()));
        } catch (Exception error) {
            call.reject(error.getMessage(), error);
        }
    }

    public void acknowledgeLocalFileDatabaseReset(PluginCall call) {
        JSObject result = new JSObject();
        result.put("acknowledged", LocalFileStore.getInstance(context).acknowledgeDatabaseReset());
        call.resolve(result);
    }

    // ---- 打开与渲染 ----

    public void openLocalFile(PluginCall call) {
        final String operationId = newOperationId();
        final long startedAt = System.nanoTime();
        String fileRef = call.getString("fileRef");
        if (fileRef == null || fileRef.isEmpty()) {
            call.reject("fileRef is required");
            return;
        }
        try {
            Uri uri;
            LocalFileRef.Parsed parsed = LocalFileRef.parse(fileRef);
            if (parsed.kind != LocalFileRef.Kind.FILE) throw new IllegalArgumentException("需要文件引用");
            if (parsed.provider == LocalFileRef.Provider.SAF) {
                uri = LocalFileRefResolver.uri(fileRef);
            } else {
                File file = LocalFileRefResolver.pathFile(fileRef);
                if (!android.system.OsConstants.S_ISREG(LocalFileRefResolver.stat(file).st_mode)) {
                    throw new java.io.IOException("引用不是普通文件");
                }
                uri = FileProvider.getUriForFile(
                    context,
                    context.getPackageName() + ".fileprovider",
                    file);
            }
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/pdf");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            JSObject ret = new JSObject();
            ret.put("success", true);
            call.resolve(ret);
            LOGGER.info("event=local_file_open phase=complete operationId={} provider={} "
                    + "fileRefHash={} result=started durationMs={}", operationId,
                parsed.provider.name().toLowerCase(), refHash(fileRef), elapsedMs(startedAt));
        } catch (Exception e) {
            LOGGER.warn("event=local_file_open phase=complete operationId={} provider={} "
                    + "fileRefHash={} result=failed errorCode={} durationMs={} errorClass={}", operationId,
                provider(fileRef), refHash(fileRef), errorCode(e), elapsedMs(startedAt),
                e.getClass().getSimpleName());
            call.reject("无法打开 PDF: " + e.getMessage());
        }
    }

    public void openLocalFileFolder(PluginCall call) {
        String fileRef = call.getString("fileRef");
        if (fileRef == null || fileRef.isEmpty()) {
            call.reject("fileRef is required");
            return;
        }
        try {
            Uri folderUri = resolvePdfFolderUri(fileRef);
            boolean canGrantUri = LocalFileRef.parse(fileRef).provider == LocalFileRef.Provider.SAF
                || (context.getPackageName() + ".fileprovider")
                .equals(folderUri.getAuthority());
            context.startActivity(createPdfFolderIntent(folderUri, canGrantUri));

            JSObject result = new JSObject();
            result.put("success", true);
            call.resolve(result);
        } catch (Exception error) {
            LOGGER.error("打开 PDF 所在文件夹失败", error);
            call.reject(error instanceof java.io.IOException
                ? "无法定位所在目录" : "系统文件管理器无法打开该目录", error);
        }
    }

    private Intent createPdfFolderIntent(Uri folderUri, boolean canGrantUri) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(folderUri, DocumentsContract.Document.MIME_TYPE_DIR);
        intent.addFlags(pdfFolderGrantFlags(canGrantUri));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    public static int pdfFolderGrantFlags(boolean canGrantUri) {
        return canGrantUri
            ? Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            : 0;
    }

    private Uri resolvePdfFolderUri(String fileRef) throws Exception {
        LocalFileRef.Parsed parsed = LocalFileRef.parse(fileRef);
        if (parsed.kind != LocalFileRef.Kind.FILE) throw new IllegalArgumentException("需要文件引用");
        if (parsed.provider == LocalFileRef.Provider.SAF) {
            Uri fileUri = LocalFileRefResolver.uri(fileRef);
            return LocalFileRefResolver.parentDocumentUri(context, fileUri);
        }

        File file = LocalFileRefResolver.pathFile(fileRef);
        File parent = file.getCanonicalFile().getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new java.io.FileNotFoundException("Parent folder not found: " + fileRef);
        }

        String parentPath = parent.getCanonicalPath();
        String primaryPath = android.os.Environment.getExternalStorageDirectory().getCanonicalPath();
        if (parentPath.equals(primaryPath) || parentPath.startsWith(primaryPath + File.separator)) {
            String relativePath = parentPath.substring(primaryPath.length()).replace(File.separatorChar, '/');
            if (relativePath.startsWith("/")) relativePath = relativePath.substring(1);
            String documentId = relativePath.isEmpty() ? "primary:" : "primary:" + relativePath;
            return DocumentsContract.buildDocumentUri(
                EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, documentId);
        }

        return FileProvider.getUriForFile(
            context, context.getPackageName() + ".fileprovider", parent);
    }

    public void getPdfInfo(PluginCall call) {
        String fileRef = call.getString("fileRef");
        if (fileRef == null || fileRef.isEmpty()) {
            call.reject("fileRef is required");
            return;
        }

        dispatchPdfCommand(call,
            trackedCall -> getPdfInfoOnExecutor(trackedCall, fileRef));
    }

    private void getPdfInfoOnExecutor(PluginCall call, String fileRef) {
        ParcelFileDescriptor pfd = null;
        PdfRenderer renderer = null;
        try {
            pfd = openLocalFileDescriptor(fileRef);
            renderer = new PdfRenderer(pfd);
            JSObject ret = new JSObject();
            ret.put("pageCount", renderer.getPageCount());
            // 旧通知只携带 fileRef，文件名由持有引用的平台提供。
            File file = LocalFileRefResolver.pathFile(fileRef);
            if (file != null) {
                ret.put("fileName", file.getName());
            } else {
                try (Cursor cursor = LocalFileRefResolver.queryDocument(context,
                    LocalFileRefResolver.uri(fileRef), DocumentsContract.Document.COLUMN_DISPLAY_NAME)) {
                    if (cursor.moveToFirst()) ret.put("fileName", cursor.getString(0));
                } catch (java.io.IOException | RuntimeException error) {
                    // 页数已由渲染器读出，文档提供方的可选显示名可以缺省。
                    LOGGER.warn("SAF 文件名查询失败，仅返回 PDF 页数", error);
                }
            }
            call.resolve(ret);
        } catch (FileNotFoundException error) {
            call.reject("PDF 信息读取失败: " + error.getMessage(),
                LocalFileOperationException.NOT_FOUND, error);
        } catch (SecurityException error) {
            call.reject("PDF 信息读取失败: " + error.getMessage(),
                LocalFileOperationException.PERMISSION_DENIED, error);
        } catch (Exception e) {
            call.reject("PDF 信息读取失败: " + e.getMessage(), e);
        } finally {
            if (renderer != null) {
                try {
                    renderer.close();
                } catch (Exception ignored) {
                }
            }
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Exception ignored) {

                }
            }
        }
    }

    public void renderPdfPage(PluginCall call) {
        String fileRef = call.getString("fileRef");
        int pageNumber = call.getInt("page", 1);
        int targetWidth = call.getInt("targetWidth", 1080);
        if (fileRef == null || fileRef.isEmpty()) {
            call.reject("fileRef is required");
            return;
        }
        if (pageNumber < 1) {
            call.reject("page out of range");
            return;
        }

        dispatchPdfCommand(call, trackedCall ->
            renderPdfPageOnExecutor(trackedCall, fileRef, pageNumber, targetWidth));
    }

    public void getCbzInfo(PluginCall call) {
        String fileRef = call.getString("fileRef");
        if (fileRef == null || fileRef.isEmpty()) {
            call.reject("fileRef is required");
            return;
        }
        dispatchPdfCommand(call, trackedCall -> {
            try {
                CbzDocumentService.Info info = CbzDocumentService.getInstance(context)
                    .getInfo(fileRef);
                JSObject result = new JSObject();
                result.put("pageCount", info.pageCount);
                result.put("title", info.title);
                result.put("series", info.series);
                result.put("number", info.number);
                result.put("authors", info.authors);
                result.put("web", info.web);
                result.put("coverPage", info.coverPage);
                result.put("metadataWarning", info.metadataWarning);
                trackedCall.resolve(result);
            } catch (CbzDocumentService.CbzException error) {
                trackedCall.reject(error.getMessage(), error.code, error);
            } catch (Exception error) {
                trackedCall.reject(error.getMessage(), error);
            }
        });
    }

    /**
     * PDF 页面渲染和磁盘资源写入统一在单线程 executor 中执行。
     */
    private void renderPdfPageOnExecutor(PluginCall call, String fileRef,
                                         int pageNumber, int targetWidth) {
        final PdfPageCache pageCache;
        try {
            pageCache = PdfPageCache.getInstance(context);
        } catch (Exception error) {
            call.reject("PDF 页面渲染失败: " + error.getMessage(), error);
            return;
        }
        PdfPageCache.SourceStamp sourceStamp;
        try {
            sourceStamp = pageCache.getSourceStamp(fileRef);
        } catch (FileNotFoundException error) {
            rejectWithCode(call, "PDF 页面渲染失败: " + error.getMessage(),
                LocalFileOperationException.NOT_FOUND, error);
            return;
        } catch (SecurityException error) {
            rejectWithCode(call, "PDF 页面渲染失败: " + error.getMessage(),
                LocalFileOperationException.PERMISSION_DENIED, error);
            return;
        } catch (Exception error) {
            call.reject("PDF 页面渲染失败: " + error.getMessage(), error);
            return;
        }

        final String resourceId;
        try {
            resourceId = PdfPageResourceId.create(
                fileRef, pageNumber, targetWidth, sourceStamp.length, sourceStamp.lastModified);
        } catch (Exception error) {
            call.reject("PDF 页面渲染失败: " + error.getMessage(), error);
            return;
        }

        if (pageCache.hasPage(resourceId)) {
            JSObject result = new JSObject();
            result.put("resourceUrl", pageCache.resourceUrl(resourceId));
            call.resolve(result);
            return;
        }

        ParcelFileDescriptor pfd = null;
        PdfRenderer renderer = null;
        PdfRenderer.Page rendererPage = null;
        Bitmap bitmap = null;
        try {
            pfd = openLocalFileDescriptor(fileRef);
            renderer = new PdfRenderer(pfd);
            int pageCount = renderer.getPageCount();
            if (pageNumber < 1 || pageNumber > pageCount) {
                call.reject("page out of range");
                return;
            }

            rendererPage = renderer.openPage(pageNumber - 1);
            PdfPageSizing.Size size = PdfPageSizing.calculate(
                targetWidth, rendererPage.getWidth(), rendererPage.getHeight());
            bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.WHITE);
            rendererPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            pageCache.writePngAtomically(resourceId, bitmap);

            JSObject result = new JSObject();
            result.put("resourceUrl", pageCache.resourceUrl(resourceId));
            call.resolve(result);
        } catch (FileNotFoundException error) {
            rejectWithCode(call, "PDF 页面渲染失败: " + error.getMessage(),
                LocalFileOperationException.NOT_FOUND, error);
        } catch (SecurityException error) {
            rejectWithCode(call, "PDF 页面渲染失败: " + error.getMessage(),
                LocalFileOperationException.PERMISSION_DENIED, error);
        } catch (OutOfMemoryError error) {
            call.reject("PDF 页面渲染失败: " + error.getMessage(),
                new RuntimeException("PDF 页面资源不足", error));
        } catch (Exception e) {
            call.reject("PDF 页面渲染失败: " + e.getMessage(), e);
        } finally {
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
            if (rendererPage != null) {
                try {
                    rendererPage.close();
                } catch (Exception ignored) {
                }
            }
            if (renderer != null) {
                try {
                    renderer.close();
                } catch (Exception ignored) {
                }
            }
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private ParcelFileDescriptor openLocalFileDescriptor(String fileRef) throws Exception {
        return LocalFileRefResolver.openReadDescriptor(context, fileRef);
    }

    // ---- 导出任务 ----

    public void exportBatch(PluginCall call) {
        try {
            JSArray tasksJson = call.getArray("tasks");
            if (tasksJson == null || tasksJson.length() == 0) {
                call.reject("tasks is required and must not be empty");
                return;
            }

            List<ExportService.ExportJob> jobs = new ArrayList<>();
            for (int i = 0; i < tasksJson.length(); i++) {
                try {
                    JSONObject t = tasksJson.getJSONObject(i);
                    String format = t.optString("format", "pdf").trim().toLowerCase();
                    if (!"pdf".equals(format) && !"cbz".equals(format) && !"zip".equals(format)) {
                        throw new IllegalArgumentException("format必须是pdf、cbz或zip");
                    }
                    ExportService.ExportJob job = new ExportService.ExportJob();
                    job.format = format;
                    job.mode = t.optString("mode", "chapter").trim();
                    job.albumId = t.optString("albumId", "");
                    job.chapterId = t.optString("chapterId", "");
                    job.chapterTitle = job.chapterId;
                    job.targetFolderRef = t.optString("targetFolderRef", "");
                    job.targetName = t.optString("targetName", "");
                    job.displayPath = t.optString("displayPath", "");
                    job.useOriginal = t.optBoolean("useOriginal", true);
                    double cr = t.optDouble("compressionRatio", 1.0);
                    job.compressionRatio = (float) Math.max(0.1, Math.min(1.0, cr));
                    job.splitPages = Math.max(0, t.optInt("splitPages", 0));
                    job.overwriteTargets = exportOverwriteTargets(t.optJSONArray("overwriteTargets"));
                    // 清理和保留入口选项必须随原生任务一起持久化。
                    job.deleteSourceAfterExport = t.optBoolean("deleteSourceAfterExport", false);
                    job.retainDownloadEntry = t.optBoolean("retainDownloadEntry", false);

                    if ("merged".equals(job.mode)) {
                        JSONArray chaptersJson = t.optJSONArray("chapters");
                        if (chaptersJson != null) {
                            job.chapters = new ArrayList<>();
                            for (int j = 0; j < chaptersJson.length(); j++) {
                                JSONObject c = chaptersJson.getJSONObject(j);
                                ExportService.ExportChapter chapter =
                                    new ExportService.ExportChapter();
                                chapter.albumId = c.optString("albumId", "");
                                chapter.chapterId = c.optString("chapterId", "");
                                chapter.chapterTitle = chapter.chapterId;
                                job.chapters.add(chapter);
                            }
                        }
                    }

                    ExportJobValidator.validate(job);
                    jobs.add(job);
                } catch (Exception e) {
                    throw new IllegalArgumentException("tasks[" + i + "] 无效: " + e.getMessage(), e);
                }
            }

            dispatchPdfCommand(call, trackedCall -> {
                try {
                    ExportService pdfService = ExportService.getInstance(context);
                    trackedCall.resolve(JSObject.fromJSONObject(pdfService.submitExport(jobs)));
                } catch (Exception error) {
                    trackedCall.reject(error.getMessage(), error);
                }
            });
        } catch (Exception e) {
            call.reject(e.getMessage(), e);
        }
    }

    public void getExportTasks(PluginCall call) {
        try {
            call.resolve(JSObject.fromJSONObject(ExportService.getInstance(context)
                .getExportTasksPage(call.getString("format"), call.getString("status"), call.getString("cursor"),
                    call.getInt("limit", 50))));
        } catch (Exception error) {
            call.reject(error.getMessage(), error);
        }
    }

    public void getExportTask(PluginCall call) {
        String exportId = call.getString("exportId");
        JSONObject task = exportId == null ? null
            : ExportService.getInstance(context).getExportTask(exportId);
        if (task == null) {
            rejectWithCode(call, "导出任务不存在", LocalFileOperationException.NOT_FOUND, null);
            return;
        }
        try {
            call.resolve(JSObject.fromJSONObject(task));
        } catch (Exception error) {
            call.reject(error.getMessage(), error);
        }
    }

    public void cancelExport(PluginCall call) {
        String exportId = call.getString("exportId");
        JSONObject task = exportId == null ? null
            : ExportService.getInstance(context).cancelExport(exportId);
        if (task == null) {
            rejectWithCode(call, "导出任务不存在", LocalFileOperationException.NOT_FOUND, null);
            return;
        }
        try {
            call.resolve(JSObject.fromJSONObject(task));
        } catch (Exception error) {
            call.reject(error.getMessage(), error);
        }
    }

    public void retryExport(PluginCall call) {
        String exportId = call.getString("exportId");
        if (exportId == null || exportId.isEmpty()) {
            call.reject("exportId is required");
            return;
        }
        dispatchPdfCommand(call, trackedCall -> {
            try {
                trackedCall.resolve(JSObject.fromJSONObject(ExportService.getInstance(context)
                    .retryExport(exportId, exportOverwriteTargets(call.getArray("overwriteTargets")))));
            } catch (LocalFileOperationException error) {
                rejectPdfOperation(trackedCall, error);
            } catch (Exception error) {
                trackedCall.reject(error.getMessage(), error);
            }
        });
    }

    /**
     * 只有预检返回的具体目标可匹配本次覆盖授权。
     */
    private static Set<String> exportOverwriteTargets(JSONArray request) throws JSONException {
        if (request == null) return Collections.emptySet();
        Set<String> targets = new HashSet<>();
        for (int index = 0; index < request.length(); index++) {
            targets.add(request.getString(index));
        }
        return targets;
    }

    public void deleteExportTask(PluginCall call) {
        String exportId = call.getString("exportId");
        if (exportId == null || exportId.isEmpty()) {
            call.reject("exportId is required");
            return;
        }
        dispatchPdfCommand(call, trackedCall -> {
            try {
                JSObject result = new JSObject();
                result.put("success", ExportService.getInstance(context)
                    .deleteExportTask(exportId));
                trackedCall.resolve(result);
            } catch (Exception error) {
                trackedCall.reject(error.getMessage(), error);
            }
        });
    }


    private void dispatchPdfCommand(PluginCall call, Consumer<PluginCall> command) {
        callSession.submit(pdfCommandExecutor, call, command);
    }

    private static boolean isExpectedImportFailure(Exception error) {
        return error instanceof JSONException
            || error instanceof IllegalArgumentException
            || error instanceof PdfFileValidator.ValidationException
            || error instanceof CbzDocumentService.CbzException;
    }

    private static void logScan(String operationId, String provider, String result, int count,
                                long startedAt, Throwable error) {
        String message = "event=local_file_scan phase=complete operationId=" + operationId
            + " provider=" + provider + " result=" + result + " candidateCount=" + count
            + " durationMs=" + elapsedMs(startedAt)
            + (error == null ? "" : " errorCode=" + errorCode(error));
        if (error == null) LOGGER.info(message);
        else LOGGER.warn(message + " errorClass=" + error.getClass().getSimpleName());
    }

    private static void logImportItem(String operationId, int itemIndex, JSONObject item,
                                      String result, long fileId, long startedAt,
                                      Throwable error) {
        String fileRef = item == null ? null : item.optString("fileRef", null);
        String format = item == null ? "unknown" : item.optString("format", "pdf");
        String message = "event=local_file_import_item phase=bridge operationId=" + operationId
            + " itemIndex=" + itemIndex + " format=" + format + " provider=" + provider(fileRef)
            + " fileRefHash=" + refHash(fileRef) + " result=" + result
            + (fileId < 0 ? "" : " fileId=" + fileId)
            + " durationMs=" + elapsedMs(startedAt)
            + (error == null ? "" : " errorCode=" + errorCode(error));
        if (error == null) LOGGER.info(message);
        else LOGGER.warn(message + " errorClass=" + error.getClass().getSimpleName());
    }

    private static String newOperationId() {
        return UUID.randomUUID().toString();
    }

    private static long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000L;
    }

    private static String provider(String fileRef) {
        if (fileRef == null) return "unknown";
        try {
            return LocalFileRef.parse(fileRef).provider.name().toLowerCase();
        } catch (RuntimeException ignored) {
            return "unknown";
        }
    }

    private static String refHash(String fileRef) {
        if (fileRef == null) return "unknown";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(fileRef.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(16);
            for (int index = 0; index < 8; index++) {
                result.append(String.format("%02x", digest[index]));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            return Integer.toHexString(fileRef.hashCode());
        }
    }

    private static String errorCode(Throwable error) {
        if (error instanceof PdfFileValidator.ValidationException) {
            return ((PdfFileValidator.ValidationException) error).code;
        }
        if (error instanceof CbzDocumentService.CbzException) {
            return ((CbzDocumentService.CbzException) error).code;
        }
        if (error instanceof LocalFileOperationException) {
            return ((LocalFileOperationException) error).code;
        }
        if (error instanceof IllegalArgumentException) return "INVALID_ARGUMENT";
        if (error instanceof SecurityException) return "PERMISSION_DENIED";
        if (error instanceof JSONException) return "INVALID_JSON";
        return error == null ? "UNKNOWN" : error.getClass().getSimpleName();
    }

    private static void rejectWithCode(PluginCall call, String message, String code,
                                       Exception cause) {
        call.reject(message, code, cause);
    }

    private static void rejectPdfOperation(PluginCall call, LocalFileOperationException error) {
        rejectWithCode(call, error.getMessage(), error.code, error);
    }
}
