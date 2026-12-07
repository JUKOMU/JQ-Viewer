package io.github.jukomu.feature.download.storage;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Environment;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import io.github.jukomu.feature.download.data.DownloadStore;
import io.github.jukomu.util.JsonUtils;
import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 下载文件存储管理（单例）。
 * <p>
 * 目录结构（私有）：{filesDir}/downloads/{albumId}/{chapterId}/
 * 目录结构（公开）：{PICTURES}/JQViewer/{albumId}/{chapterId}/
 * - meta.json: 备份元数据副本
 * - *.jpg: 图片文件（库 downloadPhoto 直接写入）
 * <p>
 * 维护两个内存索引：
 * - chapterIdToAlbumId: 快速通过 photoId 找到对应 albumId
 * - sortOrderToFilename: 快速通过 (albumId, chapterId, sortOrder) 找到文件名
 */
public class FileStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(FileStore.class);
    private static final String META_FILE = "meta.json";
    private static FileStore instance;

    private File baseDir;
    private final Map<String, String> chapterIdToAlbumId = new HashMap<>();
    private final Map<String, String> sortOrderToFilename = new HashMap<>(); // key: "aid_cid_so"
    private long cachedTotalBytes = 0;

    public static synchronized FileStore getInstance() {
        if (instance == null) {
            instance = new FileStore();
        }
        return instance;
    }

    private FileStore() {
    }

    // ---- 初始化 ----

    public void init(Context context, DownloadStore db, boolean usePublicDir) {
        if (usePublicDir) {
            this.baseDir = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "JQViewer");
        } else {
            this.baseDir = new File(context.getFilesDir(), "downloads");
        }
        if (!baseDir.exists()) {
            baseDir.mkdirs();
        }
        // 从 DB 构建内存索引
        buildIndices(db);
    }

    public File getBaseDir() {
        return baseDir;
    }

    /**
     * 切换后续下载和读取使用的根目录。
     */
    public void switchBaseDir(File baseDir) {
        this.baseDir = baseDir;
    }

    private void buildIndices(DownloadStore db) {
        chapterIdToAlbumId.clear();
        sortOrderToFilename.clear();

        // 文件索引需要全部已完成任务，不能使用页面的 50 条分页结果。
        List<JSONObject> tasks = db.getCompletedTasks();
        for (JSONObject task : tasks) {
            try {
                String taskId = task.getString("taskId");
                String albumId = task.getString("albumId");
                String chapterId = task.getString("chapterId");
                String status = task.getString("status");

                if (!"completed".equals(status)) continue;

                chapterIdToAlbumId.put(chapterId, albumId);

                List<JSONObject> images = db.getImages(taskId);
                for (JSONObject img : images) {
                    int sortOrder = img.getInt("sortOrder");
                    String filename = img.getString("filename");
                    String key = makeSortKey(albumId, chapterId, sortOrder);
                    sortOrderToFilename.put(key, filename);
                }
            } catch (Exception e) {
                LOGGER.debug("跳过无效下载任务记录", e);
            }
        }
        LOGGER.info("Indices built: " + chapterIdToAlbumId.size()
            + " chapters, " + sortOrderToFilename.size() + " images");
    }

    // ---- 目录/文件操作 ----

    public static void validateChapterIds(String albumId, String chapterId) {
        validatePathSegment("albumId", albumId);
        validatePathSegment("chapterId", chapterId);
    }

    public File getChapterDir(String albumId, String chapterId) {
        validateChapterIds(albumId, chapterId);
        return new File(baseDir, albumId + File.separator + chapterId);
    }

    public File ensureChapterDir(String albumId, String chapterId) {
        File dir = getChapterDir(albumId, chapterId);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    @SuppressLint("NewApi")
    public void saveMeta(String albumId, String chapterId, JSONObject metaJson)
        throws IOException {
        File dir = ensureChapterDir(albumId, chapterId);
        File target = new File(dir, META_FILE);
        File temp = new File(dir, META_FILE + ".tmp");
        final byte[] bytes;
        try {
            bytes = metaJson.toString(2).getBytes(StandardCharsets.UTF_8);
        } catch (JSONException error) {
            throw new IOException("meta.json 序列化失败", error);
        }

        try {
            Files.write(temp.toPath(), bytes);
            try {
                Files.move(temp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException error) {
                Files.move(temp.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            try {
                Files.deleteIfExists(temp.toPath());
            } catch (IOException cleanupError) {
                error.addSuppressed(cleanupError);
            }
            throw error;
        }
    }

    @SuppressLint("NewApi")
    public JSONObject readMeta(String albumId, String chapterId)
        throws IOException, JSONException {
        File metaFile = new File(getChapterDir(albumId, chapterId), META_FILE);
        if (!metaFile.isFile()) {
            throw new FileNotFoundException(metaFile.getPath());
        }

        byte[] bytes = Files.readAllBytes(metaFile.toPath());
        return JsonUtils.parseJsonObject(bytes);
    }

    public File getExpectedImageFile(String albumId, String chapterId,
                                     String expectedFilename) {
        if (expectedFilename == null || expectedFilename.trim().isEmpty()) {
            return null;
        }

        try {
            return resolveImageFile(
                getChapterDir(albumId, chapterId),
                expectedFilename);
        } catch (IOException error) {
            LOGGER.warn("预期图片文件查询失败", error);
            return null;
        }
    }

    @SuppressLint("NewApi")
    byte[] getImageBytes(String albumId, String chapterId, int sortOrder) {
        File imageFile = getImageFile(albumId, chapterId, sortOrder);
        if (imageFile == null) return null;

        try {
            return readImageBytes(imageFile);
        } catch (IOException e) {
            LOGGER.error("Failed to read image: " + imageFile.getPath(), e);
            return null;
        }
    }

    private File getImageFile(String albumId, String chapterId, int sortOrder) {
        String key = makeSortKey(albumId, chapterId, sortOrder);
        String filename = sortOrderToFilename.get(key);
        if (filename == null) return null;

        try {
            return resolveImageFile(getChapterDir(albumId, chapterId), filename);
        } catch (IOException e) {
            LOGGER.warn("图片路径校验失败", e);
            return null;
        }
    }

    static File resolveImageFile(File chapterDir, String filename) throws IOException {
        if (new File(filename).isAbsolute()) return null;
        File canonicalChapterDir = chapterDir.getCanonicalFile();
        File canonicalImageFile = new File(canonicalChapterDir, filename).getCanonicalFile();
        String chapterPrefix = canonicalChapterDir.getPath() + File.separator;
        if (!canonicalImageFile.getPath().startsWith(chapterPrefix)) return null;
        return canonicalImageFile.isFile() ? canonicalImageFile : null;
    }

    public byte[] getImageBytesByPhotoId(String photoId, int sortOrder) {
        String albumId = chapterIdToAlbumId.get(photoId);
        if (albumId == null) return null;
        return getImageBytes(albumId, photoId, sortOrder);
    }

    /**
     * 返回已下载图片文件，供调用方在分配 byte[] 前按文件长度执行内存准入。
     */
    public File getImageFileByPhotoId(String photoId, int sortOrder) {
        String albumId = chapterIdToAlbumId.get(photoId);
        if (albumId == null) return null;
        return getImageFile(albumId, photoId, sortOrder);
    }

    public byte[] readImageBytes(File imageFile) throws IOException {
        try (FileInputStream input = new FileInputStream(imageFile)) {
            int length = checkedImageLength(input.getChannel().size());
            byte[] data = new byte[length];
            int offset = 0;
            while (offset < length) {
                int count = input.read(data, offset, length - offset);
                if (count < 0) {
                    throw new EOFException("图片文件在读取期间被截断: " + imageFile.getPath());
                }
                offset += count;
            }
            if (input.read() != -1) {
                throw new IOException("图片文件在读取期间增长: " + imageFile.getPath());
            }
            return data;
        }
    }

    static int checkedImageLength(long length) throws IOException {
        if (length <= 0L) throw new IOException("图片文件为空");
        if (length > Integer.MAX_VALUE) throw new IOException("图片文件过大");
        return (int) length;
    }

    public Integer getFirstImageSortOrder(String albumId, String chapterId) {
        Integer minSo = null;
        String prefix = albumId + "_" + chapterId + "_";
        for (String key : sortOrderToFilename.keySet()) {
            if (key.startsWith(prefix)) {
                try {
                    int so = Integer.parseInt(key.substring(prefix.length()));
                    if (minSo == null || so < minSo) {
                        minSo = so;
                    }
                } catch (NumberFormatException e) {
                    LOGGER.debug("解析排序序号失败", e);
                }
            }
        }
        return minSo;
    }

    public File[] listImageFiles(String albumId, String chapterId) {
        File dir = getChapterDir(albumId, chapterId);
        if (!dir.isDirectory()) return new File[0];
        return dir.listFiles((d, name) -> !name.equals(META_FILE) && !name.endsWith(".tmp"));
    }

    /**
     * 已完成下载只清理图片清单和备份元数据，保留同目录中的导出文件。
     */
    public void deleteDownloadedImages(String albumId, String chapterId, List<JSONObject> images) {
        for (JSONObject image : images) {
            File file = getExpectedImageFile(albumId, chapterId, image.optString("filename"));
            if (file != null && file.exists() && !file.delete()) {
                throw new IllegalStateException("无法删除下载图片");
            }
        }
        File dir = getChapterDir(albumId, chapterId);
        File metadata = new File(dir, META_FILE);
        if (metadata.exists() && !metadata.delete()) {
            throw new IllegalStateException("无法删除下载元数据");
        }
        chapterIdToAlbumId.remove(chapterId);
        String prefix = albumId + "_" + chapterId + "_";
        sortOrderToFilename.keySet().removeIf(key -> key.startsWith(prefix));
        String[] remaining = dir.list();
        if (remaining != null && remaining.length == 0) deleteChapter(albumId, chapterId);
    }

    public void deleteChapter(String albumId, String chapterId) {
        File dir = getChapterDir(albumId, chapterId);
        deleteRecursive(dir);
        // 清理内存索引
        chapterIdToAlbumId.remove(chapterId);
        String prefix = albumId + "_" + chapterId + "_";
        sortOrderToFilename.keySet().removeIf(k -> k.startsWith(prefix));
        // 清理父目录（如果为空）
        File parentDir = new File(baseDir, albumId);
        String[] remaining = parentDir.list();
        if (remaining != null && remaining.length == 0) {
            parentDir.delete();
        }
    }

    public long getTotalUsedBytes() {
        cachedTotalBytes = dirSize(baseDir);
        return cachedTotalBytes;
    }

    // ---- 索引刷新 ----

    public void refreshMappings(String albumId, String chapterId, DownloadStore db) {
        List<JSONObject> images = db.getImages(albumId + "_" + chapterId);
        chapterIdToAlbumId.put(chapterId, albumId);
        for (JSONObject img : images) {
            try {
                int sortOrder = img.getInt("sortOrder");
                String filename = img.getString("filename");
                String key = makeSortKey(albumId, chapterId, sortOrder);
                sortOrderToFilename.put(key, filename);
            } catch (Exception e) {
                LOGGER.debug("跳过无效图片映射记录", e);
            }
        }
    }

    // ---- 空间查询 ----

    public long getAvailableBytes() {
        return baseDir.getFreeSpace();
    }

    public long getTotalBytes() {
        return baseDir.getTotalSpace();
    }

    // ---- 工具方法 ----

    private static String makeSortKey(String albumId, String chapterId, int sortOrder) {
        return albumId + "_" + chapterId + "_" + sortOrder;
    }

    private static long dirSize(File dir) {
        long size = 0;
        if (dir == null || !dir.isDirectory()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        for (File f : files) {
            if (f.isFile()) {
                size += f.length();
            } else if (f.isDirectory()) {
                size += dirSize(f);
            }
        }
        return size;
    }

    private static void deleteRecursive(File dir) {
        try {
            android.system.StructStat stat =
                io.github.jukomu.feature.localfile.data.LocalFileRefResolver.lstat(dir);
            if (android.system.OsConstants.S_ISDIR(stat.st_mode)) {
                File[] files = dir.listFiles();
                if (files == null) throw new IOException("无法读取下载目录: " + dir);
                for (File f : files) {
                    deleteRecursive(f);
                }
            }
            // 使用系统 errno，避免旧 Android 的 desugared Files.delete 静默失败。
            Os.remove(dir.getAbsolutePath());
        } catch (java.io.FileNotFoundException missing) {
            // 只有系统明确报告缺失才允许继续清理记录。
        } catch (ErrnoException error) {
            if (error.errno != OsConstants.ENOENT && error.errno != OsConstants.ENOTDIR) {
                throw new IllegalStateException("删除下载文件失败: " + dir, error);
            }
        } catch (IOException error) {
            throw new IllegalStateException("删除下载文件失败: " + dir, error);
        }
    }

    private static void validatePathSegment(String fieldName, String value) {
        if (value == null || value.trim().isEmpty()
            || ".".equals(value) || "..".equals(value)
            || value.indexOf('/') >= 0 || value.indexOf('\\') >= 0
            || new File(value).isAbsolute()) {
            throw new IllegalArgumentException(fieldName + " 必须是非空的单个路径段");
        }
    }
}
