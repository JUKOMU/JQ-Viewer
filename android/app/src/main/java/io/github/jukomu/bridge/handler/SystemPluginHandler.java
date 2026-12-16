package io.github.jukomu.bridge.handler;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import androidx.annotation.NonNull;
import androidx.documentfile.provider.DocumentFile;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import io.github.jukomu.bridge.PluginCallSession;
import io.github.jukomu.feature.localfile.data.LocalFileRef;
import io.github.jukomu.feature.localfile.data.LocalFileRefResolver;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import io.github.jukomu.platform.logging.ApplicationLogging;
import io.github.jukomu.platform.permission.PermissionService;
import io.github.jukomu.platform.permission.PermissionState;
import io.github.jukomu.runtime.ReadingApiRoutes;
import io.github.jukomu.runtime.ServiceExecutors;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static android.app.Activity.RESULT_OK;

/**
 * 负责网络探活、系统权限、文件选择、OCR 和文件状态查询的 Bridge 调用。
 *
 * <p>网络监听和 OCR 线程属于当前插件会话，调用 {@link #destroy()} 后停止接收新任务。
 */
public final class SystemPluginHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(SystemPluginHandler.class);

    /**
     * 封装可持久化 URI 权限操作，默认实现直接调用 ContentResolver。
     */
    @FunctionalInterface
    public interface PersistableUriPermission {
        void take(Uri uri, int flags);
    }

    private static final long PROBE_DEBOUNCE_MS = 2000;
    private static final int REQUEST_PICK_IMAGE = 1001;
    private static final int REQUEST_PICK_FOLDER = 1002;
    private static final String SESSION_ENDED_MESSAGE =
        PluginCallSession.SESSION_ENDED_MESSAGE;

    private final Context context;
    private final Supplier<Activity> activitySupplier;
    private final PermissionService permissionService;
    private final Supplier<JmApiClient> clientSupplier;
    private final Consumer<JSObject> networkProbeConsumer;
    private final BiConsumer<String, Integer> permissionRequester;
    private final PersistableUriPermission persistableUriPermission;
    private final Executor ocrExecutor;
    private final Executor fileOperationExecutor;
    private final PluginCallSession backgroundCallSession = new PluginCallSession();
    private final Object probeLock = new Object();
    private final Object permissionLock = new Object();
    private final Object ocrLock = new Object();
    private final Object folderLock = new Object();

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private ScheduledExecutorService domainProbeExecutor;
    private ScheduledFuture<?> pendingProbe;
    private PluginCall pendingPermissionCall;
    private PluginCall pendingNotificationPermissionCall;
    private volatile PluginCall pendingOcrCall;
    private volatile PluginCall pendingFolderCall;
    private volatile boolean destroyed;

    public SystemPluginHandler(Context context, Supplier<Activity> activitySupplier,
                               PermissionService permissionService,
                               Supplier<JmApiClient> clientSupplier,
                               Consumer<JSObject> networkProbeConsumer,
                               BiConsumer<String, Integer> permissionRequester) {
        this(context, activitySupplier, permissionService, clientSupplier,
            networkProbeConsumer, permissionRequester,
            (uri, flags) -> context.getContentResolver()
                .takePersistableUriPermission(uri, flags),
            ServiceExecutors.fixed("ocr", 1),
            ServiceExecutors.fixed("file-operation", 1));
    }

    public SystemPluginHandler(Context context, Supplier<Activity> activitySupplier,
                               PermissionService permissionService,
                               Supplier<JmApiClient> clientSupplier,
                               Consumer<JSObject> networkProbeConsumer,
                               BiConsumer<String, Integer> permissionRequester,
                               PersistableUriPermission persistableUriPermission) {
        this(context, activitySupplier, permissionService, clientSupplier,
            networkProbeConsumer, permissionRequester, persistableUriPermission,
            ServiceExecutors.fixed("ocr", 1),
            ServiceExecutors.fixed("file-operation", 1));
    }

    public SystemPluginHandler(Context context, Supplier<Activity> activitySupplier,
                               PermissionService permissionService,
                               Supplier<JmApiClient> clientSupplier,
                               Consumer<JSObject> networkProbeConsumer,
                               BiConsumer<String, Integer> permissionRequester,
                               PersistableUriPermission persistableUriPermission,
                               Executor ocrExecutor,
                               Executor fileOperationExecutor) {
        this.context = context;
        this.activitySupplier = activitySupplier;
        this.permissionService = permissionService;
        this.clientSupplier = clientSupplier;
        this.networkProbeConsumer = networkProbeConsumer;
        this.permissionRequester = permissionRequester;
        this.persistableUriPermission = persistableUriPermission;
        this.ocrExecutor = ocrExecutor;
        this.fileOperationExecutor = fileOperationExecutor;
    }

    /**
     * 注册默认网络变化监听，并创建域名探活调度器。
     */
    public void registerNetworkCallback() {
        synchronized (probeLock) {
            if (destroyed) {
                return;
            }
        }
        connectivityManager = (ConnectivityManager) context.getSystemService(
            Context.CONNECTIVITY_SERVICE);
        if (connectivityManager == null) {
            LOGGER.warn("ConnectivityManager 不可用，跳过网络监听");
            return;
        }

        domainProbeExecutor = ServiceExecutors.scheduled("domain-probe", 1);

        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                JSObject event = new JSObject();
                event.put("phase", "network_changed");
                event.put("message", "网络已切换，即将重新探活");
                event.put("timestamp", System.currentTimeMillis());
                publishNetworkEvent(event);
                scheduleDomainProbe("网络变化");
            }

            @Override
            public void onLost(@NonNull Network network) {
                JSObject event = new JSObject();
                event.put("phase", "network_lost");
                event.put("message", "网络已断开");
                event.put("timestamp", System.currentTimeMillis());
                publishNetworkEvent(event);
            }
        };

        synchronized (probeLock) {
            if (destroyed) {
                domainProbeExecutor.shutdownNow();
                return;
            }
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
            LOGGER.info("网络变化监听已注册");
        }
    }

    /**
     * 取消网络监听和待执行探活任务，并关闭会话线程。
     */
    public void destroy() {
        synchronized (probeLock) {
            if (destroyed) {
                return;
            }
            destroyed = true;
            if (pendingProbe != null) {
                pendingProbe.cancel(false);
                pendingProbe = null;
            }
        }

        PluginCall permissionCall;
        PluginCall notificationPermissionCall;
        synchronized (permissionLock) {
            permissionCall = pendingPermissionCall;
            pendingPermissionCall = null;
            notificationPermissionCall = pendingNotificationPermissionCall;
            pendingNotificationPermissionCall = null;
        }
        PluginCall ocrCall;
        synchronized (ocrLock) {
            ocrCall = pendingOcrCall;
            pendingOcrCall = null;
        }
        PluginCall folderCall;
        synchronized (folderLock) {
            folderCall = pendingFolderCall;
            pendingFolderCall = null;
        }
        rejectPendingCall(permissionCall);
        rejectPendingCall(notificationPermissionCall);
        rejectPendingCall(ocrCall);
        rejectPendingCall(folderCall);
        backgroundCallSession.close();

        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (IllegalArgumentException error) {
                LOGGER.debug("取消注册网络回调失败", error);
            }
        }
        if (domainProbeExecutor != null) {
            domainProbeExecutor.shutdownNow();
        }
        shutdownExecutor(ocrExecutor);
        shutdownExecutor(fileOperationExecutor);
    }

    /**
     * 返回当前客户端记录的域名可达状态。
     */
    public void getDomainStates(PluginCall call) {
        try {
            JmApiClient client = clientSupplier.get();
            if (client == null) {
                call.reject("client 尚未初始化");
                return;
            }
            Map<String, Integer> states = ReadingApiRoutes.of(client).states();

            JSObject result = new JSObject();
            int alive = 0;
            JSONArray domains = new JSONArray();
            for (Map.Entry<String, Integer> entry : states.entrySet()) {
                JSONObject domain = new JSONObject();
                domain.put("domain", entry.getKey());
                boolean reachable = isDomainReachable(entry.getValue());
                domain.put("reachable", reachable);
                domain.put("latencyMs", Math.max(0, entry.getValue()));
                domain.put("timedOut", entry.getValue() == ReadingApiRoutes.TIMED_OUT);
                if (reachable) {
                    alive++;
                }
                domains.put(domain);
            }
            boolean allDeadFallback = !states.isEmpty() && alive == 0;

            result.put("domains", domains);
            result.put("alive", alive);
            result.put("total", states.size());
            result.put("allDeadFallback", allDeadFallback);
            call.resolve(result);
        } catch (Exception error) {
            LOGGER.error("获取域名状态失败", error);
            call.reject("获取域名状态失败，请稍后重试");
        }
    }

    /**
     * 将一次域名重新探活任务加入去抖调度队列。
     */
    public void reprobeDomains(PluginCall call) {
        scheduleDomainProbe("手动请求");
        call.resolve();
    }

    /**
     * 以章节探测结果返回域名延迟。
     */
    public void measureLatency(PluginCall call) {
        try {
            JmApiClient client = clientSupplier.get();
            if (client == null) {
                call.reject("client 尚未初始化");
                return;
            }
            Map<String, Integer> latency = ReadingApiRoutes.of(client).refresh();

            JSObject result = new JSObject();
            JSONArray items = new JSONArray();
            for (Map.Entry<String, Integer> entry : latency.entrySet()) {
                JSONObject item = new JSONObject();
                item.put("domain", entry.getKey());
                int latencyMs = entry.getValue();
                item.put("reachable", latencyMs >= 0);
                item.put("latencyMs", Math.max(0, latencyMs));
                item.put("timedOut", latencyMs == ReadingApiRoutes.TIMED_OUT);
                items.put(item);
            }
            result.put("results", items);
            call.resolve(result);
        } catch (Exception error) {
            LOGGER.error("测速失败", error);
            call.reject("测速失败，请稍后重试");
        }
    }

    /**
     * 返回网络客户端是否已经初始化。
     */
    public void getInitStatus(PluginCall call) {
        JSObject result = new JSObject();
        result.put("complete", clientSupplier.get() != null);
        call.resolve(result);
    }

    /**
     * 根据 Android API 版本检查或请求公开存储所需权限。
     */
    public void requestManageStorage(PluginCall call) {
        if (destroyed) {
            call.reject(SESSION_ENDED_MESSAGE);
            return;
        }
        PermissionState state = permissionService.checkState(context);
        JSObject result = permissionResult(state);

        if (state.apiLevel >= Build.VERSION_CODES.R) {
            if (!state.granted) {
                try {
                    permissionService.openSystemSettings(context);
                } catch (Exception error) {
                    call.reject("无法打开存储权限设置页: " + error.getMessage());
                    return;
                }
            }
            call.resolve(result);
        } else if (state.apiLevel >= Build.VERSION_CODES.Q) {
            call.resolve(result);
        } else if (state.apiLevel >= Build.VERSION_CODES.M) {
            if (!state.granted) {
                synchronized (permissionLock) {
                    if (destroyed) {
                        call.reject(SESSION_ENDED_MESSAGE);
                        return;
                    }
                    if (pendingPermissionCall != null) {
                        call.reject("权限请求正在进行中，请先完成上一个请求。");
                        return;
                    }
                    pendingPermissionCall = call;
                    call.setKeepAlive(true);
                    permissionRequester.accept(
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                        PermissionService.REQUEST_WRITE_STORAGE);
                }
                return;
            }
            call.resolve(result);
        } else {
            call.resolve(result);
        }
    }

    /**
     * 处理存储权限和通知权限请求结果。
     */
    public void handlePermissionResult(int requestCode, String[] permissions,
                                       int[] grantResults) {
        if (destroyed) {
            return;
        }
        if (requestCode == PermissionService.REQUEST_WRITE_STORAGE) {
            PluginCall call;
            synchronized (permissionLock) {
                call = pendingPermissionCall;
                pendingPermissionCall = null;
            }
            if (call != null) {
                PermissionState state = permissionService.interpretResult(grantResults);
                call.resolve(permissionResult(state));
            } else {
                boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
                LOGGER.info("启动时存储权限请求结果: granted=" + granted);
            }
        } else if (requestCode == PermissionService.REQUEST_POST_NOTIFICATIONS) {
            boolean granted = permissionService.interpretNotificationResult(grantResults);
            PluginCall call;
            synchronized (permissionLock) {
                call = pendingNotificationPermissionCall;
                pendingNotificationPermissionCall = null;
            }
            if (call != null) {
                JSObject result = new JSObject();
                result.put("granted", granted);
                call.resolve(result);
            } else {
                LOGGER.info("通知权限请求结果: granted=" + granted);
            }
        }
    }

    /**
     * 启动系统图片选择器，并在 Activity Result 到达后执行 OCR。
     */
    public void pickImageAndOcr(PluginCall call) {
        synchronized (ocrLock) {
            if (destroyed) {
                call.reject(SESSION_ENDED_MESSAGE);
                return;
            }
            if (pendingOcrCall != null) {
                call.reject("另一个 OCR 请求正在进行中");
                return;
            }
            pendingOcrCall = call;
            Intent intent = new Intent(
                Intent.ACTION_PICK,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
            try {
                activitySupplier.get().startActivityForResult(intent, REQUEST_PICK_IMAGE);
            } catch (Exception error) {
                pendingOcrCall = null;
                call.reject(error.getMessage(), error);
            }
        }
    }

    /**
     * 启动系统目录选择器，并请求持久化读写 URI 权限。
     */
    public void pickFolder(PluginCall call) {
        synchronized (folderLock) {
            if (destroyed) {
                call.reject(SESSION_ENDED_MESSAGE);
                return;
            }
            if (pendingFolderCall != null) {
                call.reject("另一个文件夹选择请求正在进行中");
                return;
            }
            pendingFolderCall = call;
            try {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                activitySupplier.get().startActivityForResult(intent, REQUEST_PICK_FOLDER);
            } catch (Exception error) {
                pendingFolderCall = null;
                call.reject(error.getMessage(), error);
            }
        }
    }

    /**
     * 处理图片选择和目录选择的 Activity Result。
     */
    public void handleActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_PICK_FOLDER) {
            handleFolderResult(resultCode, data);
            return;
        }
        if (requestCode != REQUEST_PICK_IMAGE) {
            return;
        }

        PluginCall call;
        synchronized (ocrLock) {
            if (pendingOcrCall == null) {
                return;
            }
            call = pendingOcrCall;
            pendingOcrCall = null;
        }

        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            JSObject result = new JSObject();
            result.put("text", "");
            result.put("error", "");
            call.resolve(result);
            return;
        }

        backgroundCallSession.submit(
            ocrExecutor, call, trackedCall -> recognizeText(trackedCall, data));
    }

    /**
     * 返回通知权限当前是否可用。
     */
    public void checkNotificationPermission(PluginCall call) {
        JSObject result = new JSObject();
        result.put("granted", permissionService.checkNotificationPermission(context));
        call.resolve(result);
    }

    /**
     * 在 Android 13 及以上请求通知权限。
     */
    public void requestNotificationPermission(PluginCall call) {
        if (destroyed) {
            call.reject(SESSION_ENDED_MESSAGE);
            return;
        }
        if (permissionService.checkNotificationPermission(context)) {
            JSObject result = new JSObject();
            result.put("granted", true);
            call.resolve(result);
            return;
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            JSObject result = new JSObject();
            result.put("granted", false);
            call.resolve(result);
            return;
        }

        synchronized (permissionLock) {
            if (destroyed) {
                call.reject(SESSION_ENDED_MESSAGE);
                return;
            }
            if (pendingNotificationPermissionCall != null) {
                call.reject("通知权限请求正在进行中，请先完成上一个请求。");
                return;
            }

            pendingNotificationPermissionCall = call;
            call.setKeepAlive(true);
            permissionRequester.accept(
                Manifest.permission.POST_NOTIFICATIONS,
                PermissionService.REQUEST_POST_NOTIFICATIONS);
        }
    }

    /**
     * 打开当前应用的系统通知设置页。
     */
    public void openNotificationSettings(PluginCall call) {
        try {
            permissionService.openNotificationSettings(context);
            JSObject result = new JSObject();
            result.put("opened", true);
            call.resolve(result);
        } catch (RuntimeException error) {
            LOGGER.warn("打开通知设置失败", error);
            call.reject("无法打开通知设置页: " + error.getMessage());
        }
    }

    /**
     * 返回给定文件引用中当前可访问的条目。
     */
    public void checkFilesExist(PluginCall call) {
        JSArray fileRefs = call.getArray("fileRefs");
        if (fileRefs == null) {
            call.reject("fileRefs is required");
            return;
        }
        backgroundCallSession.submit(fileOperationExecutor, call,
            trackedCall -> checkFilesExistOnExecutor(trackedCall, fileRefs));
    }

    public void listLogFiles(PluginCall call) {
        backgroundCallSession.submit(fileOperationExecutor, call, trackedCall -> {
            try {
                JSArray files = new JSArray();
                for (ApplicationLogging.LogFile file : ApplicationLogging.listFiles(context)) {
                    JSObject item = new JSObject();
                    item.put("fileName", file.fileName());
                    item.put("updatedAt", file.updatedAt());
                    item.put("sizeBytes", file.sizeBytes());
                    item.put("current", file.current());
                    files.put(item);
                }
                JSObject result = new JSObject();
                result.put("files", files);
                trackedCall.resolve(result);
            } catch (Exception error) {
                trackedCall.reject("列出日志文件失败", error);
            }
        });
    }

    public void exportLogFiles(PluginCall call) {
        String folderRef = call.getString("folderRef");
        JSArray fileNames = call.getArray("fileNames");
        if (folderRef == null || fileNames == null || fileNames.length() == 0) {
            call.reject("folderRef和fileNames不能为空");
            return;
        }
        backgroundCallSession.submit(fileOperationExecutor, call, trackedCall -> {
            try {
                LocalFileRef.Parsed folder = LocalFileRef.parse(folderRef);
                if (folder.kind != LocalFileRef.Kind.FOLDER) throw new IllegalArgumentException("导出目标必须是目录");
                DocumentFile documentFolder = LocalFileRefResolver.documentFile(context, folderRef);
                Path pathFolder = LocalFileRefResolver.pathFile(folderRef) == null
                    ? null : LocalFileRefResolver.pathFile(folderRef).toPath();
                if (documentFolder == null && (pathFolder == null || !Files.readAttributes(
                    pathFolder, java.nio.file.attribute.BasicFileAttributes.class).isDirectory())) {
                    throw new IllegalArgumentException("导出目录不存在");
                }
                JSArray exported = new JSArray();
                JSArray skipped = new JSArray();
                JSArray failed = new JSArray();
                Path sourceDirectory = ApplicationLogging.logsDirectory(context).toFile()
                    .getCanonicalFile().toPath();
                boolean sameDirectory = pathFolder != null
                    && sourceDirectory.equals(pathFolder.toFile().getCanonicalFile().toPath());
                for (int index = 0; index < fileNames.length(); index++) {
                    String fileName = fileNames.getString(index);
                    try {
                        Path source = ApplicationLogging.resolveLogFile(context, fileName);
                        if (!Files.readAttributes(source, java.nio.file.attribute.BasicFileAttributes.class)
                            .isRegularFile()) throw new java.io.IOException("日志源不是普通文件");
                        if (sameDirectory) {
                            skipped.put(fileName);
                        } else if (documentFolder != null) {
                            DocumentFile target = LocalFileRefResolver.findChild(context, documentFolder, fileName);
                            if (target != null) {
                                try (android.database.Cursor cursor = LocalFileRefResolver.queryDocument(
                                    context, target.getUri(), android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE)) {
                                    if (!cursor.moveToFirst() || cursor.isNull(0)
                                        || cursor.getString(0).isEmpty()
                                        || android.provider.DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(0))) {
                                        throw new java.io.IOException("日志导出目标不是普通文件");
                                    }
                                }
                                if (!android.provider.DocumentsContract.deleteDocument(
                                    context.getContentResolver(), target.getUri())) {
                                    throw new java.io.IOException("无法删除已有日志文件");
                                }
                            }
                            target = documentFolder.createFile("text/plain", fileName);
                            if (target == null) throw new java.io.IOException("无法创建导出文件");
                            try (InputStream input = Files.newInputStream(source);
                                 OutputStream output = context.getContentResolver().openOutputStream(target.getUri())) {
                                if (output == null) throw new java.io.IOException("无法写入导出文件");
                                input.transferTo(output);
                            } catch (Exception failure) {
                                try {
                                    if (!android.provider.DocumentsContract.deleteDocument(
                                        context.getContentResolver(), target.getUri())) {
                                        throw new java.io.IOException("无法清理未完成的日志文件");
                                    }
                                } catch (Exception cleanupFailure) {
                                    failure.addSuppressed(cleanupFailure);
                                }
                                throw failure;
                            }
                            exported.put(fileName);
                        } else if (pathFolder != null) {
                            Path target = pathFolder.resolve(fileName);
                            try {
                                if (!Files.readAttributes(target, java.nio.file.attribute.BasicFileAttributes.class,
                                    java.nio.file.LinkOption.NOFOLLOW_LINKS).isRegularFile()) {
                                    throw new java.io.IOException("日志导出目标不是普通文件");
                                }
                            } catch (java.io.IOException missing) {
                                if (!Files.notExists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                                    throw missing;
                                }
                            }
                            try (InputStream input = Files.newInputStream(source)) {
                                OutputStream created = Files.newOutputStream(target,
                                    java.nio.file.StandardOpenOption.CREATE,
                                    java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                                    java.nio.file.StandardOpenOption.WRITE,
                                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
                                try (OutputStream output = created) {
                                    input.transferTo(output);
                                } catch (Exception failure) {
                                    try {
                                        Files.deleteIfExists(target);
                                    } catch (Exception cleanupFailure) {
                                        failure.addSuppressed(cleanupFailure);
                                    }
                                    throw failure;
                                }
                            }
                            exported.put(fileName);
                        } else {
                            throw new IllegalArgumentException("导出目录引用无效");
                        }
                    } catch (Exception error) {
                        JSObject item = new JSObject();
                        item.put("fileName", fileName);
                        String message = error.getMessage() == null ? "导出失败" : error.getMessage();
                        for (Throwable cleanupFailure : error.getSuppressed()) {
                            message += "; 清理失败: " + cleanupFailure.getMessage();
                        }
                        item.put("message", message);
                        failed.put(item);
                    }
                }
                JSObject result = new JSObject();
                result.put("exported", exported);
                result.put("skipped", skipped);
                result.put("failed", failed);
                trackedCall.resolve(result);
            } catch (Exception error) {
                trackedCall.reject("导出日志失败", error);
            }
        });
    }

    private void checkFilesExistOnExecutor(PluginCall call, JSArray fileRefs) {
        try {
            if (destroyed) {
                call.reject(SESSION_ENDED_MESSAGE);
                return;
            }
            JSArray existing = new JSArray();
            for (int index = 0; index < fileRefs.length(); index++) {
                String fileRef = fileRefs.getString(index);
                if (fileRef != null && LocalFileRef.parse(fileRef).kind == LocalFileRef.Kind.FILE
                    && LocalFileRefResolver.exists(context, fileRef)) {
                    existing.put(fileRef);
                }
            }
            JSObject result = new JSObject();
            result.put("existingFileRefs", existing);
            call.resolve(result);
        } catch (Exception error) {
            call.reject(error.getMessage(), error);
        }
    }

    /**
     * 返回默认外部存储目录的 folder:path ref 与展示路径。
     */
    public void getExternalStoragePath(PluginCall call) {
        JSObject result = new JSObject();
        String path = Environment.getExternalStorageDirectory().getAbsolutePath();
        try {
            result.put("folderRef", LocalFileRef.createPathFolderRef(path));
        } catch (Exception error) {
            call.reject("无法创建默认 PDF 文件夹引用", error);
            return;
        }
        result.put("displayPath", path);
        result.put("provider", "path");
        call.resolve(result);
    }

    private void scheduleDomainProbe(String trigger) {
        synchronized (probeLock) {
            if (destroyed || domainProbeExecutor == null) {
                return;
            }
            JmApiClient client = clientSupplier.get();
            if (client == null) {
                return;
            }
            if (pendingProbe != null) {
                boolean cancelled = pendingProbe.cancel(false);
                if (cancelled) {
                    LOGGER.info("{}触发域名探活，已覆盖上一轮待执行任务", trigger);
                } else {
                    LOGGER.info("{}触发域名探活，上一轮任务已开始执行，已加入新任务", trigger);
                }
            } else {
                LOGGER.info("{}触发域名探活，已加入去抖队列", trigger);
            }
            ScheduledFuture<?>[] scheduledTask = new ScheduledFuture<?>[1];
            scheduledTask[0] = domainProbeExecutor.schedule(
                () -> {
                    synchronized (probeLock) {
                        if (pendingProbe == scheduledTask[0]) {
                            pendingProbe = null;
                        }
                    }
                    probeDomains(client, trigger);
                },
                PROBE_DEBOUNCE_MS,
                TimeUnit.MILLISECONDS);
            pendingProbe = scheduledTask[0];
        }
    }

    private void probeDomains(JmApiClient client, String trigger) {
        try {
            JSObject startEvent = new JSObject();
            startEvent.put("phase", "probing");
            startEvent.put("message", "正在探测域名连通性...");
            startEvent.put("timestamp", System.currentTimeMillis());
            publishNetworkEvent(startEvent);

            LOGGER.info("开始域名探活，触发来源={}", trigger);
            ReadingApiRoutes.of(client).refresh();

            publishDomainProbeResult(client);
        } catch (Exception error) {
            LOGGER.warn("域名重新探活失败", error);
            JSObject errorEvent = new JSObject();
            errorEvent.put("phase", "error");
            String message = error.getMessage();
            errorEvent.put("message", "探活异常" + (message != null ? " · " + message : ""));
            errorEvent.put("timestamp", System.currentTimeMillis());
            publishNetworkEvent(errorEvent);
        }
    }

    private void publishDomainProbeResult(JmApiClient client) {
        try {
            Map<String, Integer> states = ReadingApiRoutes.of(client).states();
            JSONObject result = new JSONObject();
            result.put("phase", "result");
            int alive = 0;
            JSONArray domains = new JSONArray();
            for (Map.Entry<String, Integer> entry : states.entrySet()) {
                JSONObject domain = new JSONObject();
                domain.put("domain", entry.getKey());
                domain.put("reachable", isDomainReachable(entry.getValue()));
                domain.put("latencyMs", Math.max(0, entry.getValue()));
                domain.put("timedOut", entry.getValue() == ReadingApiRoutes.TIMED_OUT);
                if (domain.getBoolean("reachable")) {
                    alive++;
                }
                domains.put(domain);
            }
            boolean allDeadFallback = !states.isEmpty() && alive == 0;
            result.put("allDeadFallback", allDeadFallback);
            result.put("domains", domains);
            result.put("alive", alive);
            result.put("total", states.size());
            result.put("timestamp", System.currentTimeMillis());
            result.put(
                "message",
                "探活完成 · " + alive + "/" + states.size() + " 可用，"
                    + states.values().stream().filter(value -> value == ReadingApiRoutes.TIMED_OUT).count() + " 超时");
            LOGGER.info("域名探活完成: {}/{} 个域名可达", alive, states.size());
            publishNetworkEvent(JSObject.fromJSONObject(result));
        } catch (Exception ignored) {
            JSObject result = new JSObject();
            result.put("phase", "result");
            result.put("message", "探活完成");
            result.put("timestamp", System.currentTimeMillis());
            publishNetworkEvent(result);
        }
    }

    private void publishNetworkEvent(JSObject event) {
        synchronized (probeLock) {
            if (!destroyed) {
                networkProbeConsumer.accept(event);
            }
        }
    }

    private static boolean isDomainReachable(Integer state) {
        return state != null && state >= 0 && state < (Integer.MAX_VALUE / 2);
    }

    private void recognizeText(PluginCall call, Intent data) {
        try {
            InputImage inputImage = InputImage.fromFilePath(context, data.getData());
            TextRecognizer recognizer = TextRecognition.getClient(
                new ChineseTextRecognizerOptions.Builder().build());

            CountDownLatch latch = new CountDownLatch(1);
            Text[] resultHolder = new Text[1];
            Exception[] errorHolder = new Exception[1];

            recognizer.process(inputImage)
                .addOnSuccessListener(text -> {
                    resultHolder[0] = text;
                    latch.countDown();
                })
                .addOnFailureListener(error -> {
                    errorHolder[0] = error;
                    latch.countDown();
                });

            boolean completed = latch.await(30, TimeUnit.SECONDS);
            recognizer.close();

            JSObject result = new JSObject();
            if (!completed) {
                result.put("text", "");
                result.put("error", "识别超时，请重试");
            } else if (errorHolder[0] != null) {
                result.put("text", "");
                LOGGER.error("OCR识别失败", errorHolder[0]);
                result.put("error", "识别失败，请重试");
            } else if (resultHolder[0] != null) {
                result.put("text", resultHolder[0].getText());
                result.put("error", "");
            } else {
                result.put("text", "");
                result.put("error", "未识别到文字");
            }
            call.resolve(result);
        } catch (Exception error) {
            JSObject result = new JSObject();
            result.put("text", "");
            LOGGER.error("OCR调用失败", error);
            result.put("error", "识别失败，请重试");
            call.resolve(result);
        }
    }

    private void handleFolderResult(int resultCode, Intent data) {
        PluginCall call;
        synchronized (folderLock) {
            if (pendingFolderCall == null) {
                return;
            }
            call = pendingFolderCall;
            pendingFolderCall = null;
        }

        JSObject result = new JSObject();
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            result.put("folderRef", "");
            result.put("displayPath", "");
            result.put("provider", "saf");
            result.put("cancelled", true);
            call.resolve(result);
            return;
        }

        Uri treeUri = data.getData();
        try {
            persistableUriPermission.take(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception error) {
            LOGGER.warn("takePersistableUriPermission failed", error);
            call.reject("无法持久化文件夹权限", error);
            return;
        }

        String path = treeUriToPath(treeUri);
        result.put("folderRef", LocalFileRef.createSafFolderRef(treeUri.toString()));
        result.put("displayPath", path != null ? path : treeUri.toString());
        result.put("provider", "saf");
        result.put("cancelled", false);
        call.resolve(result);
    }

    private static String treeUriToPath(Uri treeUri) {
        if (treeUri == null) {
            return null;
        }
        String documentId;
        try {
            documentId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (Exception error) {
            String uriPath = treeUri.getPath();
            if (uriPath == null) {
                return null;
            }
            String[] parts = uriPath.split("/tree/", 2);
            if (parts.length < 2) {
                return null;
            }
            documentId = parts[1];
        }
        if (documentId == null) {
            return null;
        }

        String[] parts = documentId.split(":", 2);
        if (parts.length < 2) {
            return null;
        }
        String volume = parts[0];
        String subPath = parts[1];
        if (subPath.startsWith("/")) {
            subPath = subPath.substring(1);
        }

        if ("primary".equals(volume)) {
            return Environment.getExternalStorageDirectory().getAbsolutePath()
                + "/" + subPath;
        }
        return "/storage/" + volume + "/" + subPath;
    }

    private static JSObject permissionResult(PermissionState state) {
        JSObject result = new JSObject();
        result.put("apiLevel", state.apiLevel);
        result.put("permissionType", state.permissionType);
        result.put("granted", state.granted);
        return result;
    }

    private static void rejectPendingCall(PluginCall call) {
        if (call == null) {
            return;
        }
        call.setKeepAlive(false);
        call.reject(SESSION_ENDED_MESSAGE);
    }

    private static void shutdownExecutor(Executor executor) {
        if (executor instanceof ExecutorService) {
            ((ExecutorService) executor).shutdownNow();
        }
    }

}
