import type { ExportTarget, FileDescriptor, FileRef } from '@/runtime/FileReferences'

// --- 用户相关 ---

export interface UserInfo {
  uid: string
  username: string
  email: string
  emailVerified: boolean
  avatarUrl: string
  firstName: string
  gender: string
  message: string
  level: number
  levelName: string
  nextLevelExp: number
  currentExp: number
  expPercent: number
  coin: number
  albumFavorites: number
  maxAlbumFavorites: number
}

/** 用户个人资料 */
export interface UserProfile {
  username: string
  email: string
  nickname: string
  birthday: string
  city: string
  country: string
  occupation: string
  aboutMe: string
  website: string
}

/** 当前活动的日号记录。未到的日期和当天尚未签到都可能为 null。 */
export interface DailyCheckInStatus {
  dailyId: number
  eventName: string
  days: { date: string; signed: boolean | null }[]
}

/** 仅表示本次成功签到所得，服务端未提供的奖励保留为空。 */
export interface DailyCheckInReceipt {
  coin: number | null
  exp: number | null
}

// --- 搜索 ---

export interface SearchQuery {
  keyword?: string
  category?: string
  orderBy: string
  time: string
  searchMainTag: number
  page?: number
}

export interface SearchResultItem {
  id: string
  title: string
  coverUrl: string
  authors: string[]
  tags: string[]
}

export interface SearchResult {
  currentPage: number
  totalItems: number
  totalPages: number
  content: SearchResultItem[]
}

// --- 详情页类型 ---

export interface CategoryMeta {
  id: string
  title: string
}

export interface PhotoMeta {
  id: string
  title: string
  sortOrder: number
}

export interface ImageInfo {
  photoId: string
  scrambleId: string
  filename: string
  url: string
  queryParams: string
  sortOrder: number
}

export interface PhotoDetail {
  id: string
  title: string
  albumId: string
  sortOrder: number
  author: string
  tags: string[]
  images: ImageInfo[]
  isSingleEpisode?: boolean
}

export interface AlbumDetail {
  id: string
  title: string
  description: string
  addTime: string
  pageCount: number
  likes: string
  views: string
  commentCount: number
  image: string
  category: CategoryMeta | null
  subCategory: CategoryMeta | null
  authors: string[]
  works: string[]
  actors: string[]
  tags: string[]
  relatedAlbums: AlbumMeta[]
  photoMetas: PhotoMeta[]
  seriesId: string
  isSingleEpisode?: boolean
  isFavorite: boolean
  isLiked: boolean
  price: string
  purchased: string
}

export interface AlbumMeta {
  id: string
  title: string
  coverUrl: string
  authors: string[]
  tags: string[]
  description: string
  image: string
  category: CategoryMeta | null
  subCategory: CategoryMeta | null
}

export interface CommentItem {
  commentId: string
  userId: string
  username: string
  nickname: string
  content: string
  postDate: string
  photo: string
  expinfo: string
  aid: string
  name: string
  likes: number
  voteUp: number
  voteDown: number
  replys: CommentItem[]
}

export interface CommentList {
  total: number
  list: CommentItem[]
}

export interface ForumQuery {
  albumId: string
  page: number
}

// --- 图片预加载与缓存 ---

export interface PreloadResult {
  cached: number[] // sortOrders already in cache
  pending: number[] // sortOrders being downloaded
}

export interface CacheCapacityInfo {
  capacityMb: number
  usedMb: number
  requestedMb?: number
  effectiveMb?: number
  maxHeapMb?: number
  safeRatio?: number
  pressureLevel?: string
  temporaryClamp?: boolean
  limitReason?: string
  memoryCapacityMb?: number
  memoryUsedMb?: number
  diskCapacityMb?: number
  diskUsedMb?: number
  diskReserveMb?: number
}

export interface ImageCacheEntry {
  photoId: string
  sortOrder: number
  type: 'image' | 'thumb'
  sizeBytes: number
  mimeType: string
}

export interface AllSettings {
  readerPreloadPages: number
  preloadConcurrency: number
  downloadConcurrency: number
  downloadPublic: boolean
  cacheCapacityMb: number
  cacheRequestedMb?: number
  cacheEffectiveMb?: number
  cacheMaxHeapMb?: number
  cacheTemporaryClamp?: boolean
  cacheLimitReason?: string
  cacheMemoryCapacityMb?: number
  cacheMemoryUsedMb?: number
  cacheDiskCapacityMb?: number
  cacheDiskUsedMb?: number
  cacheDiskReserveMb?: number
  ocrEnabled: boolean
  readerDisplayMode: string
  readerScreenOrientation: string
  readerBrightness: number
  readerKeepScreenOn: boolean
  readerVolumeNavigation: boolean
  readerAutoShowToolbarAtEnd?: boolean
  readerAutoPlayInterval?: number
  readerWidthPercent?: number
  apiRouteMode?: 'auto' | 'manual'
  apiRouteDomain?: string
  imageRouteMode?: 'auto' | 'manual'
  imageRouteHost?: string
}

export interface ImageRoutePreference {
  imageRouteMode: 'auto' | 'manual'
  imageRouteHost: string
  /** 当前封面首选 Host，尚未优选时由后端提供内置首项。 */
  albumCoverHost: string
}

// --- 设置页：文件搬迁 ---

export interface RelocationProgress {
  current: number // 已完成文件数
  total: number // 文件总数
  phase: 'copying' | 'verifying' | 'deleting' | 'scanning'
  currentFile?: string // 当前文件名，如 "albumId/chapterId/05.jpg"
}

// --- 收藏夹类型 ---

export interface FavoriteQuery {
  folderId: string // 收藏夹ID，"0"=全部
  page: number
  keyword?: string // 收藏夹内搜索关键词
}

export interface FavoriteResult {
  folderName: string
  folderId: string
  currentPage: number
  totalItems: number
  totalPages: number
  content: SearchResultItem[]
  folderList: Record<string, string> // id -> name
}

/** 收藏夹文件夹条目（在线/离线通用） */
export interface FolderEntry {
  id: string
  name: string
  count: number
}

/** 离线"全部"收藏夹虚拟 ID */
export const OFFLINE_ALL_FOLDER_ID = 'offline_all'

// --- 收藏夹管理 ---

export type FavoriteFolderManageType = 'add' | 'edit' | 'move' | 'del'

export interface FavoriteFolderManageOptions {
  type: FavoriteFolderManageType
  folderId: string
  folderName?: string
  albumId?: string
}

export interface FavoriteFolderManageResult {
  status: string // "ok" on success
  msg: string
}

// --- 离线收藏夹 ---

export interface OfflineFolderInfo {
  folderId: string
  name: string
  count: number
}

export interface OfflineFavoritesResult {
  totalItems: number
  totalPages: number
  currentPage: number
  content: SearchResultItem[]
}

// --- 下载类型 ---

/** 构建下载任务 ID */
export function makeTaskId(albumId: string, chapterId: string): string {
  return albumId + '_' + chapterId
}

export type DownloadStatus =
  | 'queued'
  | 'downloading'
  | 'paused'
  | 'verifying'
  | 'completed'
  | 'failed'
  | 'cancelled'

export interface DownloadTask {
  taskId: string // "albumId_chapterId"
  albumId: string
  chapterId: string
  albumTitle: string
  chapterTitle: string
  coverUrl: string
  author?: string
  authors?: string[]
  tags?: string[]
  firstImageSortOrder?: number
  chapterSortOrder?: number
  isSingleEpisode?: boolean
  totalPages: number
  downloadedPages: number
  status: DownloadStatus
  createdAt: number
  completedAt?: number
  error?: string
  speed?: number
  downloadedBytes?: number
  totalSize?: number
  retainedExports?: RetainedDownloadExport[]
  retainedExportCandidates?: RetainedExportCandidate[]
  retainedFileStatus?: LocalFileRecord['availability']
}

export interface RetainedDownloadExport {
  exportId: string
  format: 'pdf' | 'cbz'
  fileId: number
  fileRef: FileRef
  startPage: number
  pageCount: number
}

/** 已清理原图的保留项来源，包括已从文件库删除的分卷。 */
export interface RetainedExportCandidate extends Omit<RetainedDownloadExport, 'fileId'> {
  fileId?: number | null
  availability: LocalFileRecord['availability']
}

export interface CompletedGroup {
  type: 'single' | 'multi'
  albumId: string
  albumTitle: string
  coverUrl: string
  chapters: CompletedEntry[]
  totalSize: number
}

export interface CompletedDownloadGroup {
  type: 'single' | 'multi'
  albumId: string
  albumTitle: string
  coverUrl: string
  author?: string
  isSingleEpisode?: boolean
  chapters: DownloadTask[]
  totalSize: number
  completedAt?: number
}

export type DownloadTaskPageStatus = 'active' | 'completed' | 'failed'
export type DownloadTaskSort = 'time' | 'title' | 'id' | 'author'
export type DownloadTaskSortDirection = 'asc' | 'desc'

export interface DownloadTaskPageQuery {
  status: DownloadTaskPageStatus
  sort: DownloadTaskSort
  direction: DownloadTaskSortDirection
  cursor?: string
  limit?: number
  search?: string
}

export interface DownloadTasksPageResult<T = DownloadTask | CompletedDownloadGroup> {
  items: T[]
  nextCursor: string | null
  previousCursor: string | null
  totalCount: number
  usedBytes: number
  availableBytes: number
  totalBytes: number
}

export interface DownloadTaskStatusResult {
  statuses: Array<{ chapterId: string; status: DownloadStatus }>
}

export interface DownloadActiveProgress {
  taskId: string
  albumId: string
  chapterId: string
  downloadedPages: number
  totalPages: number
  status: DownloadStatus
  downloadedBytes?: number
  totalSize?: number
}

export interface DownloadProgressEvent {
  taskId: string
  albumId: string
  chapterId: string
  downloadedPages: number
  totalPages: number
  status: DownloadStatus
  error?: string
  speed: number
  downloadedBytes?: number
  totalSize?: number
}

// --- 网络探活事件 ---

/**
 * getDomainStates() 返回的当前域名状态快照。
 */
export interface DomainStates {
  domains: DomainState[]
  alive: number
  total: number
  allDeadFallback: boolean
}

export interface ClientStateSnapshot {
  state: 'unavailable' | 'initializing' | 'ready'
  reason?: 'no_network' | 'initialization_failed'
  timestamp: number
}

/**
 * 网络与线路恢复事件。由 Android/Desktop 通过 networkProbe 通道推送。
 * - 网络探活阶段：network_changed|network_lost|probing|error 仅含 message + timestamp；
 *   result|network_restored 额外含 domains、alive、total、allDeadFallback。
 * - 线路认证恢复阶段：route_auth_started|route_auth_succeeded|route_auth_failed 仅含 message + timestamp；
 * - 图片线路阶段：image_route_probing|image_route_progress|image_route_result|image_route_error，
 *   progress 携带当前 Host 和已完成 Host 结果。
 */
export interface NetworkProbeEvent {
  phase:
    | 'network_changed'
    | 'network_lost'
    | 'network_restored'
    | 'route_auth_started'
    | 'route_auth_succeeded'
    | 'route_auth_failed'
    | 'image_route_probing'
    | 'image_route_progress'
    | 'image_route_result'
    | 'image_route_applied'
    | 'image_route_error'
    | 'image_route_status'
    | 'probing'
    | 'result'
    | 'error'
  message: string
  timestamp: number
  domains?: DomainState[]
  alive?: number
  total?: number
  allDeadFallback?: boolean
  runId?: number
  revision?: number
  running?: boolean
  currentHosts?: string[]
  selectedHost?: string | null
  imageRouteMode?: 'auto' | 'manual'
  error?: string
  hosts?: {
    host: string
    available: boolean
    elapsedMs: number
    bytes: number
    bytesPerSecond: number
    error?: string
  }[]
}

// --- 应用内更新 ---

export interface UpdateManifest {
  tag: string
  versionName: string
  versionCode: number
  packageName: string
  apkName: string
  sizeBytes: number
  sha256: string
  signingCertificateSha256: string
  releaseNotes: string
  sources: {
    github: string
    gitee: string
  }
  desktopArtifact?: {
    name: string
    platform: 'windows' | 'linux'
    architecture: 'x64' | 'arm64'
    compatibleArchitectures: Array<'x64' | 'arm64'>
    packageType: 'installer' | 'portable'
    packageFormat: 'exe' | 'zip' | 'deb' | 'rpm' | 'tar.gz'
    sizeBytes: number
    sha256: string
    sources: {
      github: string
      gitee: string
    }
  }
}

export type UpdatePhase =
  | 'idle'
  | 'racing'
  | 'selected'
  | 'verifying'
  | 'ready_to_install'
  | 'install_permission_required'
  | 'installing'
  | 'failed'
  | 'cancelled'
  | 'up_to_date'
  | 'update_available'

export interface UpdateProgressEvent {
  revision: number
  phase: UpdatePhase
  source: string
  githubBytes: number
  giteeBytes: number
  totalBytes: number
  speedBytesPerSecond: number
  error: string
}

// --- 网络测速 ---

/** 旧版后端的域名快照只提供可达性。 */
export interface DomainState {
  domain: string
  reachable: boolean
  latencyMs?: number
  timedOut?: boolean
}

/** 章节响应校验成功后才使用耗时，超时表示可用性未知。 */
export interface LatencyResult {
  domain: string
  reachable?: boolean
  latencyMs: number
  timedOut: boolean
}

// --- 历史记录 ---

export type BrowseHistoryGroupKey =
  | 'today'
  | 'yesterday'
  | 'thisWeek'
  | 'thisMonth'
  | 'lastThreeMonths'
  | 'lastSixMonths'
  | 'thisYear'
  | 'earlier'

export interface BrowseHistoryRange {
  key: BrowseHistoryGroupKey
  startInclusive: number | null
  endExclusive: number | null
}

export type BrowseHistoryGroupCounts = Record<BrowseHistoryGroupKey, number>

export interface BrowseHistoryOverview {
  totalCount: number
  groupCounts: BrowseHistoryGroupCounts
}

export interface HistoryPageResult<T> {
  items: T[]
  totalCount: number
}

/** 浏览历史条目 */
export interface BrowseHistoryItem {
  id: number
  albumId: string
  albumTitle: string
  coverUrl: string
  authors: string
  chapterId: string
  chapterTitle: string
  fileId?: number
  timestamp: number
}

/** 解析历史条目 */
export interface ParseHistoryItem {
  id: number
  text: string
  timestamp: number
  mode: 'single-mode' | 'batch-mode'
}

/** 章节阅读进度：独立于浏览历史和 App 路由恢复。 */
export interface ReadingProgressItem {
  albumId: string
  chapterId: string
  page: number
  totalPages: number
  updatedAt: number
}

export interface FileReadingProgressItem {
  fileId: number
  page: number
  totalPages: number
  updatedAt: number
}

// --- 本地文件与导出 ---

export type ExportFormat = 'pdf' | 'cbz' | 'zip'

export type ExportMode = 'chapter' | 'merged'

export interface ExportTaskChapter {
  albumId: string
  chapterId: string
  chapterTitle: string
  sortOrder: number
  expectedPageCount?: number
}

export interface ExportTaskVolume {
  volumeIndex: number
  startPage: number
  endPage: number
  expectedPageCount: number
  actualPageCount: number
  targetName: string
  outputFile?: FileDescriptor
  displayPath: string
  status: string
  fileSize: number
  completedAt?: number
}

export interface ExportTask {
  format: ExportFormat
  mode: ExportMode
  albumId: string
  chapterId?: string
  chapters?: Pick<ExportTaskChapter, 'albumId' | 'chapterId'>[]
  target: ExportTarget // 平台持有的导出目录引用与相对路径，不承载展示给用户的绝对路径
  displayPath: string // 仅用于预览、确认和展示
  useOriginal: boolean
  compressionRatio: number // 0.1~1.0
  splitPages: number // 0=不分卷, >0=每卷页数
  overwriteTargets?: string[]
  deleteSourceAfterExport: boolean
  retainDownloadEntry: boolean
}

export type ExportStatus =
  | 'queued'
  | 'running'
  | 'cancelling'
  | 'cancelled'
  | 'completed'
  | 'partial'
  | 'failed'
  | 'interrupted'

export interface ExportProgressEvent {
  exportId: string
  batchId: string
  format: ExportFormat
  status: ExportStatus
  phase: string
  currentPage: number
  totalPages: number
  currentVolume: number
  totalVolumes: number
  snapshotRevision: number
  errorCode?: string
  errorMessage?: string
}

export interface ExportTaskRecord extends ExportProgressEvent {
  mode: ExportMode
  albumId: string
  albumTitle: string
  coverUrl: string
  authors: string
  isSingleEpisode?: boolean
  chapterId?: string
  displayTitle: string
  chapters?: ExportTaskChapter[]
  volumes?: ExportTaskVolume[]
  outputFile?: FileDescriptor // 实际导出文件的平台引用与展示信息
  displayPath?: string // 仅用于展示；作为授权凭据回传时改用 outputFile.ref
  allowOverwrite: boolean
  useOriginal: boolean
  compressionRatio: number
  splitPages: number
  deleteSourceAfterExport: boolean
  retainDownloadEntry: boolean
  cancelRequested: boolean
  createdAt: number
  startedAt?: number
  updatedAt: number
  completedAt?: number
}

export type ExportSubmissionTaskResult = Partial<ExportTaskRecord> & {
  accepted: boolean
  errorCode?: string
  errorMessage?: string
  conflicts?: ExportOverwriteConflict[]
}

export interface ExportOverwriteConflict {
  volumeIndex: number
  target: string
  displayPath: string
}

export interface ExportRetryConflict {
  exportId: string
  conflicts: ExportOverwriteConflict[]
}

export type ExportRetryResult = ExportTaskRecord | ExportRetryConflict

export interface ExportBatchResult {
  tasks: ExportSubmissionTaskResult[]
}

export interface LocalFileManagementState {
  recoveryState: 'ready'
  databaseResetInfo?: {
    pending: boolean
    resetAt?: number
    fromVersion?: number
    reason?: string
    migratedCount?: number
    skippedCount?: number
    exportHistoryCleared?: boolean
    exportFolderReset?: boolean
  }
}

// --- 本地文件导入 ---

/** scanImportableFiles 返回的单个文件条目。 */
export interface LocalFileScanItem {
  format: ExportFormat
  ref: FileRef // 平台持有的文件引用，用于后续导入/校验/打开
  fileName: string
  displayPath: string // 仅用于展示与文件名解析
  cbzInfo?: CbzDocumentInfo
  scanError?: string
}

export interface CbzDocumentInfo {
  pageCount: number
  title?: string
  series?: string
  number?: string
  authors?: string
  web?: string
  coverPage: number
  metadataWarning?: string
}

export interface LocalFileChapter {
  sequence: number
  albumId: string
  chapterId: string
  chapterTitle: string
  sortOrder: number
  startPage: number
  endPage: number
  pageCount: number
}

/** 本地文件记录（从数据库返回）。 */
export interface LocalFileRecord {
  id: number
  format: ExportFormat
  fileRef: FileRef // 打开/定位文件时使用的平台引用
  displayPath: string // 仅用于展示与复制路径
  fileName: string
  sourceType: 'imported' | 'exported'
  ownership: 'external_reference' | 'app_created'
  chapterLinkStatus: 'resolved' | 'unresolved' | 'multi_chapter'
  albumId: string
  albumTitle: string
  coverUrl: string
  authors: string
  chapterId?: string
  chapterTitle: string
  chapterSortOrder: number
  chapters: LocalFileChapter[]
  isSingleEpisode?: boolean
  createdAt: number
  folderId?: string
  fileSize: number
  pageCount: number
  availability: 'unknown' | 'available' | 'missing' | 'inaccessible' | 'invalid'
  verificationStatus: 'unverified' | 'valid' | 'corrupt' | 'page_mismatch'
  verificationError?: string
  updatedAt: number
  verifiedAt?: number
}

export interface LocalFileStorageDeleteResult {
  result: 'deleted' | 'already_missing'
  id: number
  sourceType: LocalFileRecord['sourceType']
  ownership: LocalFileRecord['ownership']
  file: FileDescriptor
}

/** importLocalFiles 调用的导入项 */
export interface ImportLocalFileItem {
  format: ExportFormat
  fileRef: FileRef // 平台持有的文件引用
  displayPath: string // 仅用于展示
  fileName: string
  albumId: string
  albumTitle: string
  coverUrl: string
  authors: string
  chapterId: string
  chapterTitle: string
  chapterSortOrder: number
  isSingleEpisode?: boolean
  folderId?: string
}

export interface ImportLocalFilesResult {
  imported: number
  skipped: number
  duplicateCount: number
  errorCount: number
  results?: Array<{
    result: string
    file?: FileDescriptor
    id?: number
  }>
}

export interface ImportedLocalFilesResult {
  files: LocalFileRecord[]
}

// --- 已完成区统一展示类型 ---

/**
 * 下载页面"已完成"区域的统一展示类型。
 * 图片下载（DownloadTask）和 PDF 导入各自映射为此类型，下游组件只接触 CompletedEntry。
 */
export interface CompletedEntry {
  albumId: string
  albumTitle: string
  coverUrl: string
  chapterId: string // download: chapterId; local-file: 内部唯一 key
  displayId?: string // chapterId 不是用户可见 ID 时的展示兜底
  chapterTitle: string // download: chapterTitle; local-file: fileName
  chapterSortOrder: number
  isSingleEpisode?: boolean
  authors: string
  createdAt: number
  completedAt: number
  totalSize: number // download: totalSize; local-file: 0
  source: 'download' | 'local-file'
  downloadTask?: DownloadTask // source='download' 时的原始数据
  localFileData?: LocalFileRecord // source='local-file' 时的原始数据
}
