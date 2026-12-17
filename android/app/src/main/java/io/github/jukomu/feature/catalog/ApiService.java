package io.github.jukomu.feature.catalog;

import io.github.jukomu.jmcomic.api.enums.*;
import io.github.jukomu.jmcomic.api.model.*;
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient;
import io.github.jukomu.runtime.ImageHostOptimizer;
import io.github.jukomu.runtime.ReadingApiRoutes;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * API 服务——搜索、详情、评论、收藏等远程 API 调用。
 * 纯业务逻辑，不依赖 Capacitor API。
 */
public class ApiService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ApiService.class);
    private static final String SEARCH_COVER_SIZE = "_3x4";
    private static final long API_TIMEOUT_MINUTES = 5;
    private static final AtomicLong REQUEST_SEQUENCE = new AtomicLong();

    private final JmApiClient client;
    private final ReadingApiRoutes readingRoutes;
    private final AtomicLong authSequence = new AtomicLong();
    private long successfulLogin;
    private volatile String authenticatedUid;
    private final ExecutorService apiExecutor;
    private final ScheduledExecutorService timeoutExecutor;

    public ApiService(JmApiClient client, ExecutorService apiExecutor,
                      ScheduledExecutorService timeoutExecutor) {
        this.client = client;
        this.readingRoutes = ReadingApiRoutes.of(client);
        this.apiExecutor = apiExecutor;
        this.timeoutExecutor = timeoutExecutor;
    }

    /**
     * 当前客户端的阅读线路管理器，外部提供的普通客户端可为空。
     */
    public ReadingApiRoutes getReadingRoutes() {
        return readingRoutes;
    }

    private String albumCoverUrl(String albumId) {
        return client.getAlbumCoverUrl(albumId, ImageHostOptimizer.coverHost(), SEARCH_COVER_SIZE);
    }

    // ---- 异步执行基础设施 ----

    @FunctionalInterface
    private interface ApiTask {
        JSONObject execute() throws Exception;
    }

    /**
     * 桥接登录的截止时间只结束调用；已启动的 JM 客户端登录仍须报告最终会话状态。
     */
    public interface LoginCallback extends ApiCallback {
        void onTimeout(String message);

        /**
         * JM 客户端登录成功时 failure 为 null；此通知只用于处理会话。
         */
        void onResultAfterTimeout(Exception failure);
    }

    private enum TaskState {QUEUED, RUNNING, FINISHED, TIMED_OUT}

    private void runAsync(String operation, ApiTask task, ApiCallback callback) {
        runAsync(operation, task, callback, true);
    }

    private void runAsync(String operation, ApiTask task, ApiCallback callback, boolean prepareRoute) {
        long attempt = authSequence.get();
        runTask(operation, () -> {
            if (attempt != authSequence.get()) throw new IllegalStateException("认证状态已变化");
            if (prepareRoute && readingRoutes != null) readingRoutes.prepareForRequest();
            if (attempt != authSequence.get()) throw new IllegalStateException("认证状态已变化");
            return task.execute();
        }, callback);
    }

    private void runTask(String operation, ApiTask task, ApiCallback callback) {
        String requestId = operation + "-" + REQUEST_SEQUENCE.incrementAndGet();
        long startedAt = System.nanoTime();
        LOGGER.info("API request started operation={} requestId={}", operation, requestId);
        var state = new AtomicReference<>(TaskState.QUEUED);
        var future = new FutureTask<Void>(() -> {
            if (!state.compareAndSet(TaskState.QUEUED, TaskState.RUNNING)) return;
            JSONObject result;
            try {
                result = task.execute();
            } catch (Exception e) {
                LOGGER.warn("API request failed operation={} requestId={} elapsedMs={} errorType={}",
                    operation, requestId, elapsedMillis(startedAt), errorType(e));
                if (state.getAndSet(TaskState.FINISHED) != TaskState.TIMED_OUT) {
                    callback.onError(e.getMessage(), e);
                } else if (callback instanceof LoginCallback login) {
                    login.onResultAfterTimeout(e);
                }
                return;
            }
            LOGGER.info("API request succeeded operation={} requestId={} elapsedMs={}",
                operation, requestId, elapsedMillis(startedAt));
            if (state.getAndSet(TaskState.FINISHED) != TaskState.TIMED_OUT) {
                callback.onSuccess(result);
            } else if (callback instanceof LoginCallback login) {
                login.onResultAfterTimeout(null);
            }
        }, null);
        // 先注册截止时间，调度器拒绝任务时 JM 客户端登录尚未开始。
        var deadline = timeoutExecutor.schedule(() -> {
            TaskState previous = state.getAndUpdate(value -> value == TaskState.FINISHED ? value : TaskState.TIMED_OUT);
            if (previous != TaskState.QUEUED && previous != TaskState.RUNNING) return;
            future.cancel(true);
            LOGGER.warn("API request timed out operation={} requestId={} elapsedMs={} timeoutMinutes={}",
                operation, requestId, elapsedMillis(startedAt), API_TIMEOUT_MINUTES);
            String message = "API call timeout (" + API_TIMEOUT_MINUTES + " minutes)";
            if (previous == TaskState.RUNNING && callback instanceof LoginCallback login) {
                login.onTimeout(message);
            } else {
                callback.onError(message, null);
            }
        }, API_TIMEOUT_MINUTES, TimeUnit.MINUTES);
        try {
            apiExecutor.execute(future);
        } catch (RejectedExecutionException rejected) {
            deadline.cancel(false);
            if (state.compareAndSet(TaskState.QUEUED, TaskState.FINISHED)) throw rejected;
        }
    }

    private static long elapsedMillis(long startedAt) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
    }

    private static String errorType(Exception error) {
        return error == null ? "unknown" : error.getClass().getSimpleName();
    }

    private void reportImmediateFailure(String operation, ApiCallback callback, Exception error) {
        String requestId = operation + "-" + REQUEST_SEQUENCE.incrementAndGet();
        LOGGER.info("API request started operation={} requestId={}", operation, requestId);
        LOGGER.warn("API request failed operation={} requestId={} elapsedMs=0 errorType={}",
            operation, requestId, errorType(error));
        callback.onError(error.getMessage(), error);
    }

    // ---- API 方法 ----

    public void search(String keyword, String category, String orderBy, String time,
                       int searchMainTag, int page, ApiCallback callback) {
        try {
            SearchQuery query = buildQuery(keyword, category, orderBy, time, searchMainTag, page);
            runAsync("search", () -> toSearchPage(client.search(query)), callback);
        } catch (Exception e) {
            reportImmediateFailure("search", callback, e);
        }
    }

    public void categories(String keyword, String category, String orderBy, String time,
                           int searchMainTag, int page, ApiCallback callback) {
        try {
            SearchQuery query = buildQuery(keyword, category, orderBy, time, searchMainTag, page);
            runAsync("categories", () -> toSearchPage(client.getCategories(query)), callback);
        } catch (Exception e) {
            reportImmediateFailure("categories", callback, e);
        }
    }

    public void getAlbum(String id, ApiCallback callback) {
        try {
            runAsync("getAlbum", () -> {
                JmAlbum album = ReadingApiRoutes.getAlbum(client, id);
                return toAlbumObject(album);
            }, callback, false);
        } catch (Exception e) {
            reportImmediateFailure("getAlbum", callback, e);
        }
    }

    public void getPhoto(String id, ApiCallback callback) {
        try {
            runAsync("getPhoto", () -> toPhotoObject(ReadingApiRoutes.getPhoto(client, id)), callback, false);
        } catch (Exception e) {
            reportImmediateFailure("getPhoto", callback, e);
        }
    }

    public void getComments(String albumId, int page, ApiCallback callback) {
        try {
            ForumQuery query = ForumQuery.album(albumId).mode(ForumMode.ALL).page(page).build();
            runAsync("getComments", () -> toCommentListObject(client.getComments(query)), callback);
        } catch (Exception e) {
            reportImmediateFailure("getComments", callback, e);
        }
    }

    public void toggleAlbumLike(String id, ApiCallback callback) {
        try {
            runAsync("toggleAlbumLike", () -> {
                client.toggleAlbumLike(id);
                JSONObject ret = new JSONObject();
                ret.put("success", true);
                return ret;
            }, callback);
        } catch (Exception e) {
            reportImmediateFailure("toggleAlbumLike", callback, e);
        }
    }

    public void getFavorites(int folderId, int page, ApiCallback callback) {
        try {
            FavoriteQuery query = new FavoriteQuery.Builder()
                .folderId(folderId)
                .page(page)
                .build();
            runAsync("getFavorites", () -> toFavoritePage(client.getFavorites(query)), callback);
        } catch (Exception e) {
            reportImmediateFailure("getFavorites", callback, e);
        }
    }

    public void toggleAlbumFavorite(String id, String folderId, ApiCallback callback) {
        try {
            runAsync("toggleAlbumFavorite", () -> {
                client.toggleAlbumFavorite(id, folderId);
                JSONObject ret = new JSONObject();
                ret.put("success", true);
                return ret;
            }, callback);
        } catch (Exception e) {
            reportImmediateFailure("toggleAlbumFavorite", callback, e);
        }
    }

    public void manageFavoriteFolder(String type, String folderId,
                                     String folderName, String albumId,
                                     ApiCallback callback) {
        try {
            FavoriteFolderType folderType = findFavoriteFolderType(type);
            runAsync("manageFavoriteFolder", () -> {
                JmFavoriteFolderResult result = client.manageFavoriteFolder(
                    folderType, folderId, folderName, albumId);
                JSONObject ret = new JSONObject();
                ret.put("status", result.getStatus());
                ret.put("msg", result.getMsg());
                return ret;
            }, callback);
        } catch (Exception e) {
            reportImmediateFailure("manageFavoriteFolder", callback, e);
        }
    }

    // ---- 用户认证 ----

    /**
     * 应用放弃已提交的登录时立即撤销本地 JM 会话，后续请求使用空 Cookie 容器。
     */
    public void discardLoginSession() {
        clearAuthenticatedUid();
        client.setCookies(List.of());
    }

    /** 本地会话清除后，排队中的签到不能继续使用旧身份。 */
    public void clearAuthenticatedUid() {
        authenticatedUid = null;
    }

    public void login(String username, String password, ApiCallback callback) {
        long attempt = authSequence.incrementAndGet();
        try {
            runTask("login", () -> loginOnCurrentThread(username, password, attempt), callback);
        } catch (Exception e) {
            reportImmediateFailure("login", callback, e);
        }
    }

    private synchronized JSONObject loginOnCurrentThread(String username, String password, long attempt)
        throws JSONException {
        if (attempt != authSequence.get()) throw new IllegalStateException("认证状态已变化");
        if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException("登录已取消");
        JmUserInfo user;
        boolean accepted;
        try {
            user = client.login(username, password);
        } finally {
            // 换线期间退出时，必须在阅读请求解除等待前清除 JM 刚写入的会话。
            accepted = attempt == authSequence.get();
            if (!accepted) client.logout();
        }
        if (!accepted) throw new IllegalStateException("认证状态已变化");
        successfulLogin = attempt;
        authenticatedUid = user.getUid();
        return toUserInfoObject(user);
    }

    public void logout(ApiCallback callback) {
        long attempt = authSequence.incrementAndGet();
        clearAuthenticatedUid();
        try {
            runTask("logout", () -> {
                synchronized (this) {
                    if (successfulLogin < attempt) client.logout();
                }
                JSONObject ret = new JSONObject();
                ret.put("success", true);
                return ret;
            }, callback);
        } catch (Exception e) {
            reportImmediateFailure("logout", callback, e);
        }
    }

    /**
     * 未指定活动 ID 时只查询月历。与登录及远端注销使用同一把锁，
     * 在实际发起请求前核对本次登录的身份，拒绝跨会话调用。
     */
    public void dailyCheckIn(String expectedUid, Integer dailyId, ApiCallback callback) {
        long attempt = authSequence.get();
        String operation = dailyId == null ? "getDailyCheckInStatus" : "doDailyCheckIn";
        runTask(operation, () -> {
            synchronized (this) {
                // 先核对身份再准备线路，避免为已失效的签到触发续登。
                if (attempt != authSequence.get()) throw new CancellationException("认证状态已变化");
                String uid = authenticatedUid;
                if (uid == null) throw new SecurityException("请先登录");
                if (!uid.equals(expectedUid)) throw new CancellationException("登录账号已变化");
                if (readingRoutes != null) readingRoutes.prepareForRequest();
                if (attempt != authSequence.get()) throw new CancellationException("认证状态已变化");
                JSONObject result = new JSONObject();
                if (dailyId == null) {
                    var status = client.getDailyCheckInStatus(uid);
                    JSONArray days = new JSONArray();
                    for (var group : status.record()) {
                        for (var day : group) {
                            days.put(new JSONObject()
                                .put("date", day.date())
                                .put("signed", day.signed() == null ? JSONObject.NULL : day.signed()));
                        }
                    }
                    result.put("dailyId", status.dailyId());
                    result.put("eventName", status.eventName());
                    result.put("days", days);
                } else {
                    var receipt = client.doDailyCheckin(uid, dailyId);
                    result.put("coin", receipt.coin() == null ? JSONObject.NULL : receipt.coin());
                    result.put("exp", receipt.exp() == null ? JSONObject.NULL : receipt.exp());
                }
                if (attempt != authSequence.get()) throw new CancellationException("认证状态已变化");
                return result;
            }
        }, callback);
    }

    // ---- 查询构建 ----

    private SearchQuery buildQuery(String keyword, String category, String orderBy,
                                   String time, int searchMainTag, int page) {
        return new SearchQuery.Builder()
            .text(keyword == null ? "" : keyword)
            .category(findCategory(category))
            .orderBy(findOrderBy(orderBy))
            .time(findTimeOption(time))
            .mainTag(findSearchMainTag(searchMainTag))
            .page(page)
            .build();
    }

    // ---- Enum 查找 ----

    private Category findCategory(String value) {
        for (Category c : Category.values()) {
            if (c.getValue().equals(value)) return c;
        }
        return Category.ALL;
    }

    private OrderBy findOrderBy(String value) {
        for (OrderBy o : OrderBy.values()) {
            if (o.getValue().equals(value)) return o;
        }
        return OrderBy.LATEST;
    }

    private TimeOption findTimeOption(String value) {
        for (TimeOption t : TimeOption.values()) {
            if (t.getValue().equals(value)) return t;
        }
        return TimeOption.ALL;
    }

    private FavoriteFolderType findFavoriteFolderType(String value) {
        for (FavoriteFolderType t : FavoriteFolderType.values()) {
            if (t.getValue().equals(value)) return t;
        }
        throw new IllegalArgumentException("Unknown FavoriteFolderType: " + value);
    }

    private SearchMainTag findSearchMainTag(Integer value) {
        for (SearchMainTag tag : SearchMainTag.values()) {
            if (tag.getValue() == value) return tag;
        }
        return SearchMainTag.SITE_SEARCH;
    }

    // ---- 数据转换 (返回 org.json.JSONObject/JSONArray) ----

    private JSONObject toSearchPage(JmSearchPage page) throws JSONException {
        JSONObject ret = new JSONObject();
        ret.put("currentPage", page.getCurrentPage());
        ret.put("totalItems", page.getTotalItems());
        ret.put("totalPages", page.getTotalPages());

        JSONArray content = new JSONArray();
        List<JmAlbumMeta> items = page.getContent();
        for (JmAlbumMeta item : items) {
            JSONObject row = new JSONObject();
            row.put("id", item.getId());
            row.put("title", item.getTitle());
            row.put("coverUrl", albumCoverUrl(item.getId()));
            row.put("authors", new JSONArray(item.getAuthors()));
            row.put("tags", new JSONArray(item.getTags()));
            content.put(row);
        }
        ret.put("content", content);
        return ret;
    }

    private JSONObject toFavoritePage(JmFavoritePage page) throws JSONException {
        JSONObject ret = new JSONObject();
        ret.put("folderName", page.getFolderName());
        ret.put("folderId", page.getFolderId());
        ret.put("currentPage", page.getCurrentPage());
        ret.put("totalItems", page.getTotalItems());
        ret.put("totalPages", page.getTotalPages());

        JSONArray content = new JSONArray();
        List<JmAlbumMeta> items = page.getContent();
        for (JmAlbumMeta item : items) {
            JSONObject row = new JSONObject();
            row.put("id", item.getId());
            row.put("title", item.getTitle());
            row.put("coverUrl", albumCoverUrl(item.getId()));
            row.put("authors", new JSONArray(item.getAuthors()));
            row.put("tags", new JSONArray(item.getTags()));
            content.put(row);
        }
        ret.put("content", content);

        JSONObject folderList = new JSONObject();
        Map<String, String> folders = page.getFolderList();
        if (folders != null) {
            for (Map.Entry<String, String> entry : folders.entrySet()) {
                folderList.put(entry.getKey(), entry.getValue());
            }
        }
        ret.put("folderList", folderList);
        return ret;
    }

    private JSONObject toAlbumObject(JmAlbum album) throws JSONException {
        JSONObject ret = new JSONObject();
        ret.put("id", album.getId());
        ret.put("title", album.getTitle());
        ret.put("description", album.getDescription());
        ret.put("addTime", album.getAddTime());
        ret.put("pageCount", album.getPageCount());
        ret.put("likes", album.getLikes());
        ret.put("views", album.getViews());
        ret.put("commentCount", album.getCommentCount());
        ret.put("image", albumCoverUrl(album.getId()));
        ret.put("category", toCategoryMetaObject(album.getCategory()));
        ret.put("subCategory", toCategoryMetaObject(album.getSubCategory()));
        ret.put("authors", new JSONArray(album.getAuthors()));
        ret.put("works", new JSONArray(album.getWorks()));
        ret.put("actors", new JSONArray(album.getActors()));
        ret.put("tags", new JSONArray(album.getTags()));
        ret.put("relatedAlbums", toAlbumMetaArray(album.getRelatedAlbums()));
        ret.put("photoMetas", toPhotoMetaArray(album.getPhotoMetas()));
        ret.put("seriesId", album.getSeriesId());
        ret.put("isSingleEpisode", album.isSingleAlbum());
        ret.put("isFavorite", album.isFavorite());
        ret.put("isLiked", album.isLiked());
        ret.put("price", album.getPrice());
        ret.put("purchased", album.getPurchased());
        return ret;
    }

    private JSONObject toPhotoObject(JmPhoto photo) throws JSONException {
        JSONObject ret = new JSONObject();
        ret.put("id", photo.getId());
        ret.put("title", photo.getTitle());
        ret.put("albumId", photo.getAlbumId());
        ret.put("sortOrder", photo.getSortOrder());
        ret.put("author", photo.getAuthor());
        ret.put("tags", new JSONArray(photo.getTags()));
        ret.put("images", toImageArray(photo.getImages()));
        ret.put("isSingleEpisode", photo.isSingleAlbum());
        return ret;
    }

    private JSONObject toCommentListObject(JmCommentList commentList) throws JSONException {
        JSONObject ret = new JSONObject();
        ret.put("total", commentList.getTotal());
        JSONArray list = new JSONArray();
        for (JmComment comment : commentList.getList()) {
            list.put(toCommentObject(comment));
        }
        ret.put("list", list);
        return ret;
    }

    private JSONObject toCommentObject(JmComment comment) throws JSONException {
        JSONObject ret = new JSONObject();
        ret.put("commentId", comment.getCommentId());
        ret.put("userId", comment.getUserId());
        ret.put("username", comment.getUsername());
        ret.put("nickname", comment.getNickname());
        ret.put("content", comment.getContent());
        ret.put("postDate", comment.getPostDate());
        ret.put("photo", comment.getPhoto());
        ret.put("expinfo", comment.getExpinfo());
        ret.put("aid", comment.getAid());
        ret.put("name", comment.getName());
        ret.put("likes", comment.getLikes());
        ret.put("voteUp", comment.getVoteUp());
        ret.put("voteDown", comment.getVoteDown());
        JSONArray replys = new JSONArray();
        if (comment.getReplys() != null) {
            for (JmComment reply : comment.getReplys()) {
                replys.put(toCommentObject(reply));
            }
        }
        ret.put("replys", replys);
        return ret;
    }

    private JSONObject toCategoryMetaObject(JmCategoryMeta meta) throws JSONException {
        if (meta == null) return null;
        JSONObject ret = new JSONObject();
        ret.put("id", meta.getId());
        ret.put("title", meta.getTitle());
        return ret;
    }

    private JSONArray toAlbumMetaArray(List<JmAlbumMeta> metas) throws JSONException {
        JSONArray arr = new JSONArray();
        if (metas == null) return arr;
        for (JmAlbumMeta meta : metas) {
            JSONObject row = new JSONObject();
            row.put("id", meta.getId());
            row.put("title", meta.getTitle());
            row.put("coverUrl", albumCoverUrl(meta.getId()));
            row.put("authors", new JSONArray(meta.getAuthors()));
            row.put("tags", new JSONArray(meta.getTags()));
            row.put("description", meta.getDescription());
            row.put("image", meta.getImage());
            row.put("category", toCategoryMetaObject(meta.getCategory()));
            row.put("subCategory", toCategoryMetaObject(meta.getSubCategory()));
            arr.put(row);
        }
        return arr;
    }

    private JSONArray toPhotoMetaArray(List<JmPhotoMeta> metas) throws JSONException {
        JSONArray arr = new JSONArray();
        if (metas == null) return arr;
        for (JmPhotoMeta meta : metas) {
            JSONObject row = new JSONObject();
            row.put("id", meta.getId());
            row.put("title", meta.getTitle());
            row.put("sortOrder", meta.getSortOrder());
            arr.put(row);
        }
        return arr;
    }

    private JSONArray toImageArray(List<JmImage> images) throws JSONException {
        JSONArray arr = new JSONArray();
        if (images == null) return arr;
        for (JmImage img : images) {
            JSONObject row = new JSONObject();
            row.put("photoId", img.getPhotoId());
            row.put("scrambleId", img.scrambleId());
            row.put("filename", img.getFilename());
            row.put("url", img.getUrl());
            row.put("queryParams", img.getQueryParams());
            row.put("sortOrder", img.getSortOrder());
            arr.put(row);
        }
        return arr;
    }

    private JSONObject toUserInfoObject(JmUserInfo userInfo) throws JSONException {
        JSONObject ret = new JSONObject();
        ret.put("uid", userInfo.getUid());
        ret.put("username", userInfo.getUsername());
        ret.put("email", userInfo.getEmail() != null ? userInfo.getEmail() : "");
        ret.put("emailVerified", userInfo.isEmailVerified());
        ret.put("avatarUrl", userInfo.getPhotoUrl() != null ? userInfo.getPhotoUrl() : "");
        ret.put("firstName", userInfo.getFirstName() != null ? userInfo.getFirstName() : "");
        ret.put("gender", userInfo.getGender() != null ? userInfo.getGender() : "");
        ret.put("message", userInfo.getMessage() != null ? userInfo.getMessage() : "");
        ret.put("level", userInfo.getLevel());
        ret.put("levelName", userInfo.getLevelName() != null ? userInfo.getLevelName() : "");
        ret.put("nextLevelExp", userInfo.getNextLevelExp());
        ret.put("currentExp", userInfo.getCurrentExp());
        ret.put("expPercent", userInfo.getExpPercent());
        ret.put("coin", userInfo.getCoin());
        ret.put("albumFavorites", userInfo.getAlbumFavorites());
        ret.put("maxAlbumFavorites", userInfo.getMaxAlbumFavorites());
        return ret;
    }

    /**
     * 获取用户个人资料
     */
    public void getUserProfile(String uid, ApiCallback callback) {
        try {
            runAsync("getUserProfile", () -> {
                JmUserProfile profile = client.getUserProfile(uid);
                return toUserProfileObject(profile);
            }, callback);
        } catch (Exception e) {
            reportImmediateFailure("getUserProfile", callback, e);
        }
    }

    private JSONObject toUserProfileObject(JmUserProfile profile) throws JSONException {
        JSONObject ret = new JSONObject();
        ret.put("username", profile.username() != null ? profile.username() : "");
        ret.put("email", profile.email() != null ? profile.email() : "");
        ret.put("nickname", profile.nickname() != null ? profile.nickname() : "");
        ret.put("birthday", profile.birthday() != null ? profile.birthday() : "");
        ret.put("city", profile.city() != null ? profile.city() : "");
        ret.put("country", profile.country() != null ? profile.country() : "");
        ret.put("occupation", profile.occupation() != null ? profile.occupation() : "");
        ret.put("aboutMe", profile.aboutMe() != null ? profile.aboutMe() : "");
        ret.put("website", profile.website() != null ? profile.website() : "");
        return ret;
    }
}
