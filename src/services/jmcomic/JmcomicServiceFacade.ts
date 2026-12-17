import type {
  BrowseHistoryRange,
  BrowseHistoryItem,
  ClientStateSnapshot,
  DownloadProgressEvent,
  FavoriteQuery,
  ForumQuery,
  ImageInfo,
  ImportLocalFileItem,
  NetworkProbeEvent,
  ExportTask,
  ExportFormat,
  ExportProgressEvent,
  ExportStatus,
  LocalFileRecord,
  RelocationProgress,
  SearchQuery,
  SearchResultItem,
  UpdateProgressEvent,
} from '../JmcomicTypes'
import type {
  ImageFailedEvent,
  ImageReadyEvent,
  JmcomicClient,
  JmcomicListenerHandle,
} from './JmcomicClient'
import { createActiveFacadeClient } from '@/runtime/facadeClient'
import type { FileRef, FolderRef } from '@/runtime/FileReferences'
import { getRuntime } from '@/runtime/runtimeContext'
import { NotificationPermissionService } from '@/services/NotificationPermissionService'

/** 惰性 facade client：页面沿用旧 JmcomicClient 接口，底层由当前 runtime 端口动态提供。 */
const native: JmcomicClient = createActiveFacadeClient(getRuntime)

export const JmcomicService = {
  /** Desktop 事件流重连后重新读取页面权威状态；Android 无需提供该能力。 */
  addStateInvalidatedListener(handler: () => void): Promise<JmcomicListenerHandle | null> {
    const subscribe = getRuntime().events.onStateInvalidated
    return subscribe ? subscribe(handler) : Promise.resolve(null)
  },

  search(query: SearchQuery) {
    return native.search({ query })
  },
  categories(query: SearchQuery) {
    return native.categories({ query })
  },
  getAlbum(id: string) {
    return native.getAlbum({ id })
  },
  getPhoto(id: string) {
    return native.getPhoto({ id })
  },
  getComments(query: ForumQuery) {
    return native.getComments(query)
  },
  toggleAlbumLike(id: string) {
    return native.toggleAlbumLike({ id })
  },
  favorites(query: FavoriteQuery) {
    return native.getFavorites({ query })
  },
  toggleAlbumFavorite(id: string, folderId: string = '0') {
    return native.toggleAlbumFavorite({ id, folderId })
  },

  favoriteToFolder(id: string, folderId: string = '0') {
    return (async () => {
      const moveToFolder = async () => {
        const result = await native.manageFavoriteFolder({ type: 'move', folderId, albumId: id })
        if (result.status !== 'ok') {
          throw new Error(result.msg || '移动到在线收藏夹失败')
        }
      }

      const current = await native.getAlbum({ id })
      if (current.isFavorite) {
        if (folderId !== '0') await moveToFolder()
        return { success: true }
      }

      await native.toggleAlbumFavorite({ id, folderId: '0' })
      if (folderId !== '0') {
        try {
          await moveToFolder()
        } catch (error) {
          const reconciled = await native.getAlbum({ id })
          if (!reconciled.isFavorite) throw error
          await moveToFolder()
        }
      }
      return { success: true }
    })()
  },

  manageFavoriteFolder(
    type: string,
    folderId: string = '0',
    folderName: string = '',
    albumId: string = '',
  ) {
    return native.manageFavoriteFolder({ type, folderId, folderName, albumId })
  },

  /** 登录；rememberMe 控制安全凭据是否在成功后保存。 */
  login(username: string, password: string, rememberMe = true) {
    return native.login({ username, password, rememberMe })
  },

  /** 登出 */
  logout() {
    return native.logout()
  },

  /** 检查本地登录态（不涉及网络） */
  checkLoginState() {
    return native.checkLoginState()
  },

  /** 自动登录（使用保存的凭据，重启时调用） */
  autoLogin() {
    return native.autoLogin()
  },

  /** 获取用户个人资料 */
  getUserProfile(uid: string) {
    return native.getUserProfile({ uid })
  },

  /** 读取当前登录账号的签到活动与本月记录。 */
  getDailyCheckInStatus(uid: string) {
    return native.getDailyCheckInStatus({ uid })
  },

  /** 仅在用户手动确认时提交当前活动的签到。 */
  doDailyCheckIn(uid: string, dailyId: number) {
    return native.doDailyCheckIn({ uid, dailyId })
  },

  /**
   * 将图片预加载请求提交到平台图片服务。
   * @param photoId 章节 ID
   * @param images 图片元数据列表
   * @param type "image" 加载原图，"thumb" 加载缩略图
   * @returns {cached: 已在缓存中的 sortOrder[], pending: 正在下载中的 sortOrder[]}
   */
  preloadImages(
    photoId: string,
    images: ImageInfo[],
    type: 'image' | 'thumb' = 'image',
    options: { replacePending?: boolean; sessionId?: string; priority?: number } = {},
  ) {
    return native.preloadImages({
      photoId,
      images,
      type,
      replacePending: options.replacePending,
      sessionId: options.sessionId,
      priority: options.priority,
    })
  },

  cancelPreload(sessionId: string) {
    return native.cancelPreload({ sessionId })
  },

  /** 使用最新图片元数据绕过本地来源和旧缓存重试单页。 */
  retryImage(photoId: string, image: ImageInfo) {
    return native.retryImage({ photoId, image })
  },

  /** 设置图片缓存容量（MB），供设置页调用 */
  setCacheCapacity(mb: number) {
    return native.setCacheCapacity({ mb })
  },

  /** 查询缓存容量状态，供设置页展示 */
  getCacheCapacityInfo() {
    return native.getCacheCapacityInfo()
  },

  /** 查询当前进程内图片缓存条目 */
  getImageCacheContents() {
    return native.getImageCacheContents()
  },

  /** 清空全部图片缓存 */
  clearImageCache() {
    return native.clearImageCache()
  },

  /** 设置下载并发数（1-12） */
  setDownloadConcurrency(n: number) {
    return native.setDownloadConcurrency({ n })
  },

  /** 切换平台下载位置：Android 公开目录或 Desktop 自定义目录 */
  setDownloadPublic(open: boolean) {
    return native.setDownloadPublic({ open })
  },

  /** 查询当前下载位置状态 */
  getDownloadPublic() {
    return native.getDownloadPublic()
  },

  /** 请求"所有文件访问权限"（公开下载需要） */
  requestManageStorage() {
    return native.requestManageStorage()
  },

  /** 获取全部设置（启动时一次性加载） */
  getAllSettings() {
    return native.getAllSettings()
  },

  getImageRoutePreference() {
    return native.getImageRoutePreference()
  },

  /** 持久化阅读器预加载页数 */
  setReaderPreloadPages(n: number) {
    return native.setReaderPreloadPages({ n })
  },

  /** 持久化 OCR 开关 */
  setOcrEnabled(enabled: boolean) {
    return native.setOcrEnabled({ enabled })
  },

  /** 持久化预加载并发数（下次启动生效） */
  setPreloadConcurrency(n: number) {
    return native.setPreloadConcurrency({ n })
  },

  /**
   * 注册图片就绪监听。
   * @param photoId 当前章节 ID，仅接收此章节的事件
   * @param handler 每张图片下载完成时调用
   * @param options 可选图片类型过滤；不传时保持兼容，接收该章节的全部图片事件
   */
  addImageReadyListener(
    photoId: string,
    handler: (sortOrder: number, sessionId: string) => void,
    options: { type?: 'image' | 'thumb' } = {},
  ): Promise<JmcomicListenerHandle> {
    return native.addListener('imageReady', (data: ImageReadyEvent) => {
      if (data.photoId === photoId && (!options.type || data.type === options.type)) {
        handler(data.sortOrder, data.sessionId)
      }
    })
  },

  /** 注册图片预载失败监听。 */
  addImageFailedListener(
    photoId: string,
    handler: (sortOrder: number, sessionId: string) => void,
    options: { type?: 'image' | 'thumb' } = {},
  ): Promise<JmcomicListenerHandle> {
    return native.addListener('imageFailed', (data: ImageFailedEvent) => {
      if (data.photoId === photoId && (!options.type || data.type === options.type)) {
        handler(data.sortOrder, data.sessionId)
      }
    })
  },

  /**
   * 注册网络探活事件监听。
   */
  addNetworkProbeListener(
    handler: (data: NetworkProbeEvent) => void,
  ): Promise<JmcomicListenerHandle> {
    return native.addListener('networkProbe', handler)
  },

  addClientStateListener(
    handler: (data: ClientStateSnapshot) => void,
  ): Promise<JmcomicListenerHandle> {
    return Promise.resolve().then(() => native.addListener('clientStateChanged', handler))
  },

  /** 读取 domainManager 中已有的域名连通性状态（同步返回，不触发探活） */
  getDomainStates() {
    return native.getDomainStates()
  },

  getUsedDomain() {
    return native.getUsedDomain()
  },

  applyApiRoute(options: { mode: 'auto' | 'manual'; domain?: string }) {
    return native.applyApiRoute(options)
  },

  setApiRoutePreference(options: { mode: 'auto' | 'manual'; domain?: string }) {
    return native.setApiRoutePreference(options)
  },

  /** 手动触发域名重新探活（结果通过 networkProbe 事件推送） */
  reprobeDomains() {
    return native.reprobeDomains()
  },

  /** 并行探测候选线路，返回通过章节校验的请求耗时及各线路状态。 */
  measureLatency() {
    return native.measureLatency()
  },

  /** 仅重测指定线路的章节请求。 */
  measureDomainLatency(domain: string) {
    return native.measureDomainLatency({ domain })
  },

  measureImageHosts() {
    return native.measureImageHosts()
  },

  measureImageHost(host: string) {
    return native.measureImageHost({ host })
  },

  getImageRouteCandidates() {
    return native.getImageRouteCandidates()
  },

  getImageRouteStatus() {
    return native.getImageRouteStatus()
  },

  applyImageRoute(options: { mode: 'auto' | 'manual'; host: string }) {
    return native.setImageRoutePreference(options)
  },

  /** 查询客户端预热是否完成 */
  getInitStatus() {
    return native.getInitStatus()
  },

  getClientState() {
    return native.getClientState()
  },

  // ---- 下载相关 ----

  /**
   * 提交章节下载任务。
   * @returns 返回 taskId（albumId_chapterId）
   */
  async downloadChapter(
    albumId: string,
    chapterId: string,
    albumTitle: string,
    chapterTitle: string,
    coverUrl: string,
  ) {
    await NotificationPermissionService.ensureDownloadPermission()
    return native.downloadChapter({ albumId, chapterId, albumTitle, chapterTitle, coverUrl })
  },

  getDownloadTasksPage(options: Parameters<typeof native.getDownloadTasksPage>[0]) {
    return native.getDownloadTasksPage(options)
  },

  getCompletedDownloadAlbumIds(albumIds: string[]) {
    return native.getCompletedDownloadAlbumIds({ albumIds })
  },

  getDownloadTaskStatuses(albumId: string) {
    return native.getDownloadTaskStatuses({ albumId })
  },

  getCompletedDownloadChapters(albumId: string) {
    return native.getCompletedDownloadChapters({ albumId })
  },

  getActiveDownloadProgress() {
    return native.getActiveDownloadProgress()
  },

  getDownloadedResourceKeys(items: Array<{ albumId: string; chapterId: string }>) {
    return native.getDownloadedResourceKeys({ items })
  },

  clearDownloadTasks(status: 'completed' | 'failed') {
    return native.clearDownloadTasks({ status })
  },

  /** 取消/删除下载任务 */
  cancelDownload(taskId: string) {
    return native.cancelDownload({ taskId })
  },

  /** 暂停下载任务 */
  pauseDownload(taskId: string) {
    return native.pauseDownload({ taskId })
  },

  /** 恢复已暂停的下载任务 */
  resumeDownload(taskId: string) {
    return native.resumeDownload({ taskId })
  },

  /** 删除已下载的章节（文件 + 记录） */
  deleteDownloaded(albumId: string, chapterId: string) {
    return native.deleteDownloaded({ albumId, chapterId })
  },

  removeRetainedDownload(albumId: string, chapterId: string) {
    return native.removeRetainedDownload({ albumId, chapterId })
  },

  /** 获取离线下载的章节详情（用于离线阅读） */
  getDownloadedPhoto(albumId: string, chapterId: string) {
    return native.getDownloadedPhoto({ albumId, chapterId })
  },

  /**
   * 注册下载进度监听。
   * @param handler 进度更新回调
   */
  addDownloadProgressListener(
    handler: (data: DownloadProgressEvent) => void,
  ): Promise<JmcomicListenerHandle> {
    return native.addListener('downloadProgress', handler)
  },

  addLaunchRouteListener(
    handler: (data: { route: string }) => void,
  ): Promise<JmcomicListenerHandle> {
    return native.addListener('launchRoute', handler)
  },

  addUpdateProgressListener(
    handler: (data: UpdateProgressEvent) => void,
  ): Promise<JmcomicListenerHandle> {
    return native.addListener('updateProgress', handler)
  },

  /**
   * 注册文件搬迁进度监听。
   * @param handler 进度更新回调
   */
  addRelocationProgressListener(
    handler: (data: RelocationProgress) => void,
  ): Promise<JmcomicListenerHandle> {
    return native.addListener('relocationProgress', handler)
  },

  // ========== 浏览历史 ==========

  getBrowseHistory(
    limit: number,
    offset: number = 0,
    range?: Pick<BrowseHistoryRange, 'startInclusive' | 'endExclusive'>,
  ) {
    return native.getBrowseHistory({
      limit,
      offset,
      ...(range ? { startInclusive: range.startInclusive, endExclusive: range.endExclusive } : {}),
    })
  },
  getBrowseHistoryOverview(ranges: readonly BrowseHistoryRange[]) {
    return native.getBrowseHistoryOverview({ ranges })
  },
  recordBrowse(item: Omit<BrowseHistoryItem, 'id' | 'timestamp'>) {
    return native.recordBrowse(item)
  },
  clearBrowseHistory() {
    return native.clearBrowseHistory()
  },

  deleteBrowseItem(id: number) {
    return native.deleteBrowseItem({ id })
  },

  // ========== 解析历史 ==========

  getParseHistory(limit: number, offset: number = 0) {
    return native.getParseHistory({ limit, offset })
  },
  addParseHistory(text: string, mode: string) {
    return native.addParseHistory({ text, mode })
  },
  clearParseHistory() {
    return native.clearParseHistory()
  },

  deleteParseItem(id: number) {
    return native.deleteParseItem({ id })
  },

  // ========== 离线收藏夹 ==========

  getOfflineFolders() {
    return native.getOfflineFolders()
  },
  createOfflineFolder(name: string) {
    return native.createOfflineFolder({ name })
  },
  renameOfflineFolder(folderId: string, name: string) {
    return native.renameOfflineFolder({ folderId, name })
  },
  deleteOfflineFolder(folderId: string) {
    return native.deleteOfflineFolder({ folderId })
  },
  addOfflineFavorite(folderId: string, item: SearchResultItem) {
    return native.addOfflineFavorite({ folderId, item })
  },
  removeOfflineFavorite(folderId: string, albumId: string) {
    return native.removeOfflineFavorite({ folderId, albumId })
  },
  getOfflineFavorites(folderId: string, keyword?: string, page: number = 1, pageSize: number = 20) {
    return native.getOfflineFavorites({ folderId, keyword, page, pageSize })
  },
  getAllOfflineFavorites(folderId: string) {
    return native.getAllOfflineFavorites({ folderId })
  },
  getOfflineFavoritesTotalCount() {
    return native.getOfflineFavoritesTotalCount()
  },
  getAllOfflineFavoritesMerged() {
    return native.getAllOfflineFavoritesMerged()
  },
  moveAllOfflineFavorites(sourceId: string, targetId: string) {
    return native.moveAllOfflineFavorites({ sourceId, targetId })
  },
  copyOfflineFolder(sourceId: string, name: string) {
    return native.copyOfflineFolder({ sourceId, name })
  },
  addOfflineFavoritesBatch(folderId: string, items: SearchResultItem[]) {
    return native.addOfflineFavoritesBatch({ folderId, items })
  },
  mergeOfflineAllToFolder(targetId: string) {
    return native.mergeOfflineAllToFolder({ targetId })
  },

  saveOfflineBackup(key: string, items: SearchResultItem[]) {
    return native.saveOfflineBackup({ key, items })
  },
  loadOfflineBackup(key: string) {
    return native.loadOfflineBackup({ key })
  },
  deleteOfflineBackup(key: string) {
    return native.deleteOfflineBackup({ key })
  },
  listOfflineBackupKeys() {
    return native.listOfflineBackupKeys()
  },

  // ========== OCR ==========

  pickImageAndOcr() {
    return native.pickImageAndOcr()
  },

  // ========== 文件导出 ==========

  exportBatch(tasks: ExportTask[]) {
    return getRuntime().services.localFiles.exportBatch({ tasks })
  },

  pickFolder(purpose: 'local-file-root' | 'export' | 'download' = 'local-file-root') {
    return getRuntime().services.files.pickFolder(purpose)
  },

  // ========== PDF 导入 ==========

  scanImportableFiles(folder: FolderRef, formats: ExportFormat[] = ['pdf']) {
    return getRuntime().services.files.scanImportableFiles(folder, formats)
  },

  importLocalFiles(items: ImportLocalFileItem[]) {
    return getRuntime().services.localFiles.importLocalFiles(items)
  },

  getImportedLocalFiles() {
    return getRuntime().services.localFiles.getImportedLocalFiles()
  },

  getLocalFiles(options: {
    formats?: ExportFormat[]
    sourceType?: 'imported' | 'exported'
    availability?: LocalFileRecord['availability'] | 'problem'
    fileId?: number
    albumId?: string
    chapterId?: string
    folderId?: string
    query?: string
    cursor?: string
    limit: number
  }) {
    return getRuntime().services.localFiles.getLocalFiles(options)
  },

  refreshLocalFileAvailability(ids: number[]) {
    return getRuntime().services.localFiles.refreshLocalFileAvailability(ids)
  },

  inspectLocalFileForDeletion(id: number) {
    return getRuntime().services.localFiles.inspectLocalFileForDeletion(id)
  },

  verifyLocalFile(id: number) {
    return getRuntime().services.localFiles.verifyLocalFile(id)
  },

  removeLocalFileFromLibrary(id: number) {
    return getRuntime().services.localFiles.removeLocalFileFromLibrary(id)
  },

  deleteLocalFile(id: number) {
    return getRuntime().services.localFiles.deleteLocalFile(id)
  },

  getLocalFileManagementState() {
    return getRuntime().services.localFiles.getLocalFileManagementState()
  },

  acknowledgeLocalFileDatabaseReset() {
    return getRuntime().services.localFiles.acknowledgeLocalFileDatabaseReset()
  },

  getExportTasks(options: {
    format?: ExportFormat
    status?: ExportStatus
    cursor?: string
    limit: number
  }) {
    return getRuntime().services.localFiles.getExportTasks(options)
  },

  getExportTask(exportId: string) {
    return getRuntime().services.localFiles.getExportTask(exportId)
  },

  cancelExport(exportId: string) {
    return getRuntime().services.localFiles.cancelExport(exportId)
  },

  retryExport(exportId: string, overwriteTargets?: string[]) {
    return getRuntime().services.localFiles.retryExport(exportId, overwriteTargets)
  },

  deleteExportTask(exportId: string) {
    return getRuntime().services.localFiles.deleteExportTask(exportId)
  },

  addExportProgressListener(handler: (event: ExportProgressEvent) => void) {
    return getRuntime().services.localFiles.onProgress(handler)
  },

  updateLocalEpisodeType(albumId: string, isSingleEpisode: boolean) {
    return getRuntime().services.localFiles.updateLocalEpisodeType(albumId, isSingleEpisode)
  },

  deleteImportedLocalFile(id: number) {
    return getRuntime().services.localFiles.deleteImportedLocalFile(id)
  },

  openLocalFile(file: FileRef) {
    return getRuntime().services.localFiles.openLocalFile(file)
  },

  openLocalFileFolder(file: FileRef) {
    return getRuntime().services.localFiles.openLocalFileFolder(file)
  },

  getPdfInfo(file: FileRef) {
    return getRuntime().services.localFiles.getPdfInfo(file)
  },

  getCbzInfo(file: FileRef) {
    return getRuntime().services.localFiles.getCbzInfo(file)
  },

  checkFilesExist(files: FileRef[]) {
    return getRuntime().services.files.checkFilesExist(files)
  },

  getExternalStoragePath() {
    return getRuntime()
      .services.files.getDefaultFolder('export')
      .then((folder) => ({
        folderRef: String(folder.ref),
        displayPath: folder.displayPath,
        provider: String(folder.ref).startsWith('folder:saf:')
          ? ('saf' as const)
          : ('path' as const),
      }))
  },

  checkNotificationPermission() {
    return native.checkNotificationPermission()
  },

  requestNotificationPermission() {
    return native.requestNotificationPermission()
  },

  openNotificationSettings() {
    return native.openNotificationSettings()
  },

  // ========== 应用内更新 ==========

  checkUpdate() {
    return native.checkUpdate()
  },

  startUpdate() {
    return native.startUpdate()
  },

  cancelUpdate() {
    return native.cancelUpdate()
  },

  getUpdateState() {
    return native.getUpdateState()
  },

  installUpdate() {
    return native.installUpdate()
  },

  requestInstallPermission() {
    return native.requestInstallPermission()
  },

  consumeLaunchRoute() {
    return native.consumeLaunchRoute()
  },

  // ========== 阅读器设置 ==========

  setReaderDisplayMode(mode: string) {
    return native.setReaderDisplayMode({ mode })
  },

  setReaderWidthPercent(value: number | null) {
    return native.setReaderWidthPercent({ value })
  },
  setReaderScreenOrientation(orientation: string) {
    return native.setReaderScreenOrientation({ orientation })
  },
  setReaderBrightness(brightness: number) {
    return native.setReaderBrightness({ brightness })
  },
  setReaderKeepScreenOn(enabled: boolean) {
    return native.setReaderKeepScreenOn({ enabled })
  },
  setReaderFullscreen(enabled: boolean) {
    return native.setReaderFullscreen({ enabled })
  },
  setReaderVolumeNavigation(enabled: boolean) {
    return native.setReaderVolumeNavigation({ enabled })
  },
  setReaderAutoShowToolbarAtEnd(enabled: boolean) {
    return native.setReaderAutoShowToolbarAtEnd({ enabled })
  },

  setReaderAutoPlayInterval(seconds: number) {
    return native.setReaderAutoPlayInterval({ seconds })
  },

  // ========== 阅读器状态 ==========

  setReaderState(isActive: boolean, isVertical: boolean) {
    return native.setReaderState({ isActive, isVertical })
  },

  addVolumeKeyListener(
    handler: (direction: 'up' | 'down') => void,
  ): Promise<JmcomicListenerHandle> {
    return native.addListener('volumeKey', (data: { direction: 'up' | 'down' }) => {
      handler(data.direction)
    })
  },
}
