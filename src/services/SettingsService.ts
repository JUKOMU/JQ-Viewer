/**
 * 应用设置服务（平台后端持久化 + 内存缓存）。
 * 应用挂载后调用 initSettings() 从 DB 加载通用设置，
 * 页面读取内存缓存，设置服务和页面通过 JmcomicService 持久化修改。
 */
import { JmcomicService } from './JmcomicService'
import { shallowRef } from 'vue'
import { getPendingReaderSettingSave, persistReaderSettingValue } from './ReaderSettingPersistence'

let settingsLoaded = false
let settingsLoading: Promise<void> | null = null

// ---- 同步缓存（启动时由 initSettings 填充） ----
let cachedReaderPreloadPages = 15
let cachedPreloadConcurrency = 6
let cachedDownloadConcurrency = 6
let cachedDownloadPublic = false
let cachedCacheCapacityMb = 256
let cachedOcrEnabled = true
let cachedReaderDisplayMode = 'vertical'
let cachedReaderScreenOrientation = 'auto'
let cachedReaderBrightness = -1
let cachedReaderKeepScreenOn = true
let cachedReaderVolumeNavigation = false
let cachedReaderAutoShowToolbarAtEnd = true
let cachedReaderAutoPlayInterval = 10
let cachedReaderWidthPercent: number | null = null
let confirmedReaderWidthPercent: number | null = null
let cachedApiRouteMode: 'auto' | 'manual' = 'auto'
let cachedApiRouteDomain = ''
const imageRoute = shallowRef<{ mode: 'auto' | 'manual'; host: string }>({ mode: 'auto', host: '' })
let albumCoverHost = ''
let imageRouteRevision = 0
let appliedImageRouteRevision = 0
let confirmedPreloadConcurrency = 6
let confirmedDownloadConcurrency = 6
let preloadConcurrencySaveVersion = 0
let downloadConcurrencySaveVersion = 0
let autoPlayIntervalWriteVersion = 0
let preloadConcurrencySaveQueue: Promise<void> = Promise.resolve()
let downloadConcurrencySaveQueue: Promise<void> = Promise.resolve()

// 首次读取期间仅推迟远程 JM 封面。本地资源和页面可以直接显示。
export const initialImageRouteRead = shallowRef<Promise<void>>()

export function initImageRoute() {
  initialImageRouteRead.value = refreshImageRouteSettings()
    .catch((error) => console.warn('读取首选图片线路失败，使用封面原地址', error))
    .finally(() => {
      initialImageRouteRead.value = undefined
    })
}

/** 测速完成与实际应用线路是两个动作，读取已生效的设置。 */
export async function refreshImageRouteSettings() {
  const revision = ++imageRouteRevision
  try {
    const route = await JmcomicService.getImageRoutePreference()
    if (revision < appliedImageRouteRevision) return
    appliedImageRouteRevision = revision
    albumCoverHost = route.albumCoverHost
    imageRoute.value = { mode: route.imageRouteMode, host: route.imageRouteHost }
  } catch (error) {
    if (revision >= appliedImageRouteRevision) throw error
  }
}

/** 请求期间若已收到更新，按后端当前偏好确认结果，避免旧响应撤销其他页面的切线。 */
export async function applyImageRoutePreference(mode: 'auto' | 'manual', host: string) {
  const revision = appliedImageRouteRevision
  await JmcomicService.applyImageRoute({ mode, host })
  if (revision === appliedImageRouteRevision) SettingsStore.setImageRoute(mode, host)
  else await refreshImageRouteSettings()
}

/** 加载通用设置（幂等）。 */
export function initSettings(): Promise<void> {
  if (settingsLoaded) return Promise.resolve()
  if (settingsLoading) return settingsLoading
  const loading = (async () => {
    try {
      const startAutoPlayIntervalWriteVersion = autoPlayIntervalWriteVersion
      const savingWidth = getPendingReaderSettingSave('widthPercent')
      if (savingWidth) await savingWidth
      const all = await JmcomicService.getAllSettings()
      cachedReaderPreloadPages = all.readerPreloadPages
      cachedPreloadConcurrency = all.preloadConcurrency
      cachedDownloadConcurrency = all.downloadConcurrency
      confirmedPreloadConcurrency = all.preloadConcurrency
      confirmedDownloadConcurrency = all.downloadConcurrency
      cachedDownloadPublic = all.downloadPublic
      cachedCacheCapacityMb = all.cacheRequestedMb ?? all.cacheCapacityMb
      cachedOcrEnabled = all.ocrEnabled
      cachedReaderDisplayMode = all.readerDisplayMode || 'vertical'
      cachedReaderScreenOrientation = all.readerScreenOrientation || 'auto'
      cachedReaderBrightness = all.readerBrightness ?? -1
      cachedReaderKeepScreenOn = all.readerKeepScreenOn ?? true
      cachedReaderVolumeNavigation = all.readerVolumeNavigation ?? false
      cachedReaderAutoShowToolbarAtEnd = all.readerAutoShowToolbarAtEnd ?? true
      if (autoPlayIntervalWriteVersion === startAutoPlayIntervalWriteVersion) {
        cachedReaderAutoPlayInterval = all.readerAutoPlayInterval ?? 10
      }
      cachedReaderWidthPercent = normalizeReaderWidthPercent(all.readerWidthPercent)
      confirmedReaderWidthPercent = cachedReaderWidthPercent
      cachedApiRouteMode = all.apiRouteMode === 'manual' ? 'manual' : 'auto'
      cachedApiRouteDomain = all.apiRouteDomain ?? ''
      settingsLoaded = true
    } catch (e) {
      // 使用默认值（已在缓存变量中预设）
      console.warn('[SettingsService] initSettings failed, using defaults:', e)
    } finally {
      settingsLoading = null
    }
  })()
  settingsLoading = loading
  return loading
}

export const SettingsStore = {
  getReaderWidthPercent(): number | null {
    return cachedReaderWidthPercent
  },
  getApiRouteMode(): 'auto' | 'manual' {
    return cachedApiRouteMode
  },
  getApiRouteDomain(): string {
    return cachedApiRouteDomain
  },
  setApiRoute(mode: 'auto' | 'manual', domain: string) {
    cachedApiRouteMode = mode
    cachedApiRouteDomain = domain
  },
  getImageRouteMode(): 'auto' | 'manual' {
    return imageRoute.value.mode
  },
  getImageRouteHost(): string {
    return imageRoute.value.host
  },
  getAlbumCoverHost(): string {
    return albumCoverHost
  },
  setImageRoute(mode: 'auto' | 'manual', host: string) {
    appliedImageRouteRevision = ++imageRouteRevision
    albumCoverHost = host
    imageRoute.value = { mode, host }
  },

  // ---- 阅读：预加载页数 ----
  getReaderPreloadPages(): number {
    return cachedReaderPreloadPages
  },
  setReaderPreloadPages(n: number) {
    cachedReaderPreloadPages = n
  },

  // ---- 阅读：预加载并发数 ----
  getPreloadConcurrency(): number {
    return cachedPreloadConcurrency
  },
  setPreloadConcurrency(n: number) {
    cachedPreloadConcurrency = n
  },

  // ---- 下载：并发数 ----
  getDownloadConcurrency(): number {
    return cachedDownloadConcurrency
  },
  setDownloadConcurrency(n: number) {
    cachedDownloadConcurrency = n
  },

  // ---- 下载：是否公开 ----
  getDownloadPublic(): boolean {
    return cachedDownloadPublic
  },
  setDownloadPublic(open: boolean) {
    cachedDownloadPublic = open
  },

  // ---- 缓存容量 ----
  getCacheCapacityMb(): number {
    return cachedCacheCapacityMb
  },
  setCacheCapacityMb(mb: number) {
    cachedCacheCapacityMb = mb
  },

  // ---- OCR 图片解析 ----
  getOcrEnabled(): boolean {
    return cachedOcrEnabled
  },
  setOcrEnabled(enabled: boolean) {
    cachedOcrEnabled = enabled
  },

  // ---- 阅读器：显示模式 ----
  getReaderDisplayMode(): string {
    return cachedReaderDisplayMode
  },
  setReaderDisplayMode(mode: string) {
    cachedReaderDisplayMode = mode
  },

  // ---- 阅读器：屏幕方向 ----
  getReaderScreenOrientation(): string {
    return cachedReaderScreenOrientation
  },
  setReaderScreenOrientation(orientation: string) {
    cachedReaderScreenOrientation = orientation
  },

  // ---- 阅读器：亮度 ----
  getReaderBrightness(): number {
    return cachedReaderBrightness
  },
  setReaderBrightness(brightness: number) {
    cachedReaderBrightness = brightness
  },

  // ---- 阅读器：防止熄屏 ----
  getReaderKeepScreenOn(): boolean {
    return cachedReaderKeepScreenOn
  },
  setReaderKeepScreenOn(enabled: boolean) {
    cachedReaderKeepScreenOn = enabled
  },

  // ---- 阅读器：音量键翻页 ----
  getReaderVolumeNavigation(): boolean {
    return cachedReaderVolumeNavigation
  },
  setReaderVolumeNavigation(enabled: boolean) {
    cachedReaderVolumeNavigation = enabled
  },

  // ---- 阅读器：阅读结束时展开工具栏 ----
  getReaderAutoShowToolbarAtEnd(): boolean {
    return cachedReaderAutoShowToolbarAtEnd
  },
  setReaderAutoShowToolbarAtEnd(enabled: boolean) {
    cachedReaderAutoShowToolbarAtEnd = enabled
  },

  getReaderAutoPlayInterval(): number {
    return cachedReaderAutoPlayInterval
  },
  setReaderAutoPlayInterval(seconds: number) {
    autoPlayIntervalWriteVersion++
    cachedReaderAutoPlayInterval = seconds
  },
}

export async function persistReaderAutoPlayInterval(seconds: number): Promise<void> {
  await initSettings()
  const operation = persistReaderSettingValue(
    'autoPlayInterval',
    seconds,
    SettingsStore.getReaderAutoPlayInterval(),
    () => JmcomicService.setReaderAutoPlayInterval(seconds),
  )
  SettingsStore.setReaderAutoPlayInterval(seconds)
  try {
    await operation.promise
  } catch (error) {
    if (operation.isLatest()) {
      SettingsStore.setReaderAutoPlayInterval(operation.getConfirmedValue())
    }
    throw error
  }
}

/** 串行保存显示宽度，并在最新一次保存失败时恢复已确认的值。 */
export async function persistReaderWidthPercent(value: number | null): Promise<void> {
  if (settingsLoading) await settingsLoading
  const operation = persistReaderSettingValue(
    'widthPercent',
    value,
    cachedReaderWidthPercent,
    async () => {
      const result = await JmcomicService.setReaderWidthPercent(value)
      if (!result.success) throw new Error('保存显示宽度失败')
      confirmedReaderWidthPercent = value
    },
  )
  cachedReaderWidthPercent = value
  try {
    await operation.promise
  } catch (error) {
    if (operation.isLatest()) {
      cachedReaderWidthPercent = confirmedReaderWidthPercent
    }
    throw error
  }
}

function normalizeReaderWidthPercent(value: unknown): number | null {
  if (value === null || value === undefined || value === '') return null
  const normalized = Number(value)
  return Number.isFinite(normalized) && normalized >= 0 && normalized <= 100 ? normalized : null
}

export function persistPreloadConcurrency(n: number): Promise<void> {
  const version = ++preloadConcurrencySaveVersion
  cachedPreloadConcurrency = n
  const operation = preloadConcurrencySaveQueue
    .then(async () => {
      const result = await JmcomicService.setPreloadConcurrency(n)
      if (!result.success) throw new Error('保存失败')
      confirmedPreloadConcurrency = n
      if (version === preloadConcurrencySaveVersion) cachedPreloadConcurrency = n
    })
    .catch((error) => {
      if (version === preloadConcurrencySaveVersion) {
        cachedPreloadConcurrency = confirmedPreloadConcurrency
      }
      throw error
    })
  preloadConcurrencySaveQueue = operation.catch(() => undefined)
  return operation
}

export function persistDownloadConcurrency(n: number): Promise<void> {
  const version = ++downloadConcurrencySaveVersion
  cachedDownloadConcurrency = n
  const operation = downloadConcurrencySaveQueue
    .then(async () => {
      const result = await JmcomicService.setDownloadConcurrency(n)
      if (!result.success) throw new Error('保存失败')
      confirmedDownloadConcurrency = n
      if (version === downloadConcurrencySaveVersion) cachedDownloadConcurrency = n
    })
    .catch((error) => {
      if (version === downloadConcurrencySaveVersion) {
        cachedDownloadConcurrency = confirmedDownloadConcurrency
      }
      throw error
    })
  downloadConcurrencySaveQueue = operation.catch(() => undefined)
  return operation
}
