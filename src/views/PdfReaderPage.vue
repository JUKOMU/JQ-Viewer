<template>
  <IonPage>
    <div
      ref="readerRoot"
      class="reader-root"
      :tabindex="isDesktopRuntime ? -1 : undefined"
      @click="onRootClick"
    >
      <Transition name="toolbar-slide">
        <ReaderTopToolbar
          v-if="toolbarVisible"
          :title="displayTitle"
          :show-desktop-controls="isDesktopRuntime"
          :is-fullscreen="isFullscreen"
          @click.stop="restoreReaderFocus"
          @back="goBack"
          @zoom-in="zoomIn"
          @zoom-out="zoomOut"
          @reset-zoom="resetZoom"
          @toggle-fullscreen="toggleFullscreen"
        />
      </Transition>

      <VerticalScrollView
        v-if="isVertical"
        ref="verticalViewRef"
        :image-map="imageMap"
        :failed-sort-orders="failedSortOrders"
        :failed-messages="failedMessages"
        :allow-retry="false"
        :retrying-sort-orders="retryingSortOrders"
        :total-count="totalCount"
        :current-index="currentIndex"
        :enable-mouse-controls="isDesktopRuntime"
        :width-percent="readerWidthPercent"
        @update:current-index="onPageChange"
        @request-range="onVerticalRequestRange"
        @image-error="onImageError"
        @interaction-start="autoPlay.pauseForInteraction"
        @interaction-end="autoPlay.resumeAfterInteraction"
        @geometry-change="autoPlay.resumeAfterGeometryChange"
      />
      <HorizontalPageView
        v-else
        ref="horizontalViewRef"
        :image-map="imageMap"
        :failed-sort-orders="failedSortOrders"
        :failed-messages="failedMessages"
        :allow-retry="false"
        :retrying-sort-orders="retryingSortOrders"
        :total-count="totalCount"
        :current-index="currentIndex"
        :enable-mouse-controls="isDesktopRuntime"
        :width-percent="readerWidthPercent"
        @update:current-index="onPageChange"
        @toggle-toolbar="toggleToolbar"
        @image-error="onImageError"
        @interaction-start="autoPlay.pauseForInteraction"
        @interaction-end="autoPlay.resumeAfterInteraction"
      />

      <ReaderAutoPlayButton
        :is-playing="autoPlay.isPlaying.value"
        :is-vertical="isVertical"
        :interval-seconds="autoPlay.intervalSeconds.value"
        :speed-adjustment-version="autoPlay.speedAdjustmentVersion.value"
        :disabled="totalCount === 0"
        @toggle="autoPlay.toggle"
      />

      <Transition name="toolbar-slide">
        <ReaderBottomToolbar
          v-if="toolbarVisible"
          :current="currentIndex + 1"
          :total="totalCount"
          @click.stop
          @open-settings="settingsPanelVisible = true"
          @update:current="onProgressDrag"
          @update:current-input="onProgressInput"
          @progress-drag-start="onDragStart"
          @progress-drag-end="onDragEnd"
        />
      </Transition>

      <ReaderSettingsPanel
        v-if="settingsPanelVisible"
        :is-vertical="isVertical"
        :width-percent="readerWidthPercent"
        @update:width-percent="widthPreview = $event"
        @save-width-percent="saveReaderWidth"
        @update:auto-play-interval="autoPlay.updateInterval"
        @close="settingsPanelVisible = false"
        @update:display-mode="onDisplayModeChange"
      />
    </div>
  </IonPage>
</template>

<script setup lang="ts">
import {
  computed,
  watch,
  inject,
  nextTick,
  onActivated,
  onDeactivated,
  onMounted,
  onUnmounted,
  ref,
} from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { IonPage } from '@ionic/vue'
import type { ListenerHandle } from '@/runtime/BackendEvents'
import { asFileRef } from '@/runtime/FileReferences'
import { normalizeRuntimeError, RuntimeError } from '@/runtime/errors'
import { getRuntime } from '@/runtime/runtimeContext'
import { JmcomicService, sanitizeError, showToast } from '@/services/JmcomicService'
import { SettingsStore } from '@/services/SettingsService'
import { HistoryService } from '@/services/HistoryService'
import { createLocalReaderSession, type LocalReaderSession } from '@/services/LocalReaderSession'
import {
  readerMetadataObjectKey,
  useReaderSnapshotMetadata,
  type ReaderMetadataUpdater,
} from '@/composables/useReaderSnapshotMetadata'
import * as pdfjsLib from 'pdfjs-dist'
import {
  buildPdfDocumentParams,
  fetchPdfArrayBuffer,
  PdfLoadError,
} from '@/services/PdfReaderService'
import ReaderTopToolbar from '@/components/reader/ReaderTopToolbar.vue'
import ReaderBottomToolbar from '@/components/reader/ReaderBottomToolbar.vue'
import VerticalScrollView from '@/components/reader/VerticalScrollView.vue'
import HorizontalPageView from '@/components/reader/HorizontalPageView.vue'
import ReaderSettingsPanel from '@/components/reader/ReaderSettingsPanel.vue'
import ReaderAutoPlayButton from '@/components/reader/ReaderAutoPlayButton.vue'
import { useDesktopReaderControls } from '@/composables/useDesktopReaderControls'
import { useReaderAutoPlay } from '@/composables/useReaderAutoPlay'
import { useReaderWidth } from '@/composables/useReaderWidth'

defineOptions({ name: 'PdfReaderPage' })

pdfjsLib.GlobalWorkerOptions.workerSrc = new URL(
  'pdfjs-dist/build/pdf.worker.min.mjs',
  import.meta.url,
).href

function getN(): number {
  return SettingsStore.getReaderPreloadPages()
}

const N_FAST = 50
const M = 50
const SPEED_THRESHOLD = 10
const EXPAND_EXPIRE_MS = 2000
const DRAG_PREVIEW_DELAY_MS = 500
const PDF_RENDER_CONCURRENCY = 2
const PDF_RENDER_DENSITY = 2
const NATIVE_PDF_MIN_RENDER_WIDTH = 1440
const NATIVE_PDF_MAX_RENDER_WIDTH = 2400
const READER_CONTENT_MAX_WIDTH = 720

const route = useRoute()
const router = useRouter()
const runtime = getRuntime()
const readerCapabilities = runtime.services.reader
const isDesktopRuntime = runtime.platform !== 'android'

const updateReaderCurrentPage = inject<(page: number) => void>('updateReaderCurrentPage', () => {})
const resetReaderMetadata = useReaderSnapshotMetadata()

// ---- 路由参数 ----
// 路由通过 fileRef 传入平台文件引用，而不是可直接拼接的绝对路径。
const fileRef = asFileRef((route.query.fileRef as string) || '')
const readerObjectKey = readerMetadataObjectKey(route)
const fileTitle = ref('')
const displayTitle = computed(() => (route.query.title as string) || fileTitle.value || 'PDF')
let disposed = false
const albumId = computed(() => (route.query.albumId as string) || '')
const chapterId = computed(() => (route.query.chapterId as string) || albumId.value)
const historyChapterId = computed(() =>
  route.query.readingContext === 'file' ? (route.query.chapterId as string) || '' : chapterId.value,
)
const albumTitle = computed(() => (route.query.albumTitle as string) || '')
const authors = computed(() => (route.query.authors as string) || '')
const coverUrl = computed(() => (route.query.coverUrl as string) || '')
const fileId = computed(() => Number(route.query.fileId) || 0)

// ---- 核心状态 ----
const isVertical = ref(SettingsStore.getReaderDisplayMode() === 'vertical')
const { readerWidthPercent, widthPreview, saveReaderWidth } = useReaderWidth()
const currentIndex = ref(0)
const totalCount = ref(0)
const imageMap = ref<Map<number, string>>(new Map())
const failedSortOrders = ref<Set<number>>(new Set())
const failedMessages = ref<Map<number, string>>(new Map())
const retryingSortOrders = ref<Set<number>>(new Set())
const toolbarVisible = ref(false)
const isDragProgress = ref(false)
const settingsPanelVisible = ref(false)
const readerRoot = ref<HTMLElement | null>(null)
const TOOLBAR_TAP_DELAY_MS = 280
const TOOLBAR_DOUBLE_TAP_DIST = 30
let toolbarTapTimer: ReturnType<typeof setTimeout> | null = null
let lastToolbarTapTime = 0
let lastToolbarTapX = 0
let lastToolbarTapY = 0

let volumeKeyListenerHandle: ListenerHandle | null = null
let readerRuntimeActive = false
let pdfDoc: pdfjsLib.PDFDocumentProxy | null = null
const pdfDocsByRef = new Map<string, pdfjsLib.PDFDocumentProxy>()
let nativePdfMode = false
const renderedPages = new Map<number, string>()
const renderedPageGenerations = new Map<number, number>()
const nativeImageFailureStates = new Map<number, { generation: number; attempts: number }>()
const renderTasks = new Map<number, pdfjsLib.RenderTask>()
const pendingRenderQueue = new Set<number>()
const pageRenderGenerations = new Map<number, number>()
const pendingRenderPriorities = new Map<number, number>()
const activeRenderingPages = new Set<number>()
let lastWindowCenter = -1
let expandDirection: 'forward' | 'backward' | null = null
let lastScrollTime = 0
let lastScrollIndex = -1
let revertTimer: ReturnType<typeof setTimeout> | null = null
let renderGeneration = 0
let lastNativeRenderFailureToastGeneration: number | null = null
let activeRenderRange: { start: number; end: number; center: number } | null = null
let pendingSeekIndex: number | null = null
let dragPreviewTimer: ReturnType<typeof setTimeout> | null = null
let activeRenderCount = 0
let renderTargetWidth = 0
let renderResizeObserver: ResizeObserver | null = null
let readerSession: LocalReaderSession | null = null

const verticalViewRef = ref<InstanceType<typeof VerticalScrollView> | null>(null)
const horizontalViewRef = ref<InstanceType<typeof HorizontalPageView> | null>(null)

const getRenderContainer = (vertical = isVertical.value): HTMLElement | null => {
  const view = (vertical ? verticalViewRef.value : horizontalViewRef.value) as {
    $el?: Element | null
  } | null
  const element = view?.$el as HTMLElement | null | undefined
  if (!element || typeof element.clientWidth !== 'number') return null
  return element
}

const getReaderContentWidth = (vertical = isVertical.value): number => {
  const measuredWidth = getRenderContainer(vertical)?.clientWidth ?? 0
  const viewportWidth = typeof window !== 'undefined' ? window.innerWidth || 360 : 360
  const width = measuredWidth > 0 ? measuredWidth : viewportWidth
  if (readerWidthPercent.value !== null && readerWidthPercent.value > 0) {
    return Math.max(1, (width * readerWidthPercent.value) / 100)
  }
  return Math.max(1, vertical ? Math.min(width, READER_CONTENT_MAX_WIDTH) : width)
}

const getRenderTargetWidth = (
  vertical = isVertical.value,
  useNativeRenderer = nativePdfMode,
): number => {
  const contentWidth = getReaderContentWidth(vertical)
  if (!useNativeRenderer) return Math.max(1, Math.ceil(contentWidth * PDF_RENDER_DENSITY))

  const pixelRatio = Math.max(typeof window !== 'undefined' ? window.devicePixelRatio || 1 : 1, 3)
  return Math.min(
    NATIVE_PDF_MAX_RENDER_WIDTH,
    Math.max(NATIVE_PDF_MIN_RENDER_WIDTH, Math.ceil(contentWidth * pixelRatio)),
  )
}

// ---- 工具栏 ----
const syncReaderFullscreen = (reportFailure = false) => {
  if (isDesktopRuntime || !readerRuntimeActive || !readerCapabilities.fullscreen.available) {
    return
  }
  JmcomicService.setReaderFullscreen(!toolbarVisible.value).catch((error) => {
    if (reportFailure) {
      void showToast(sanitizeError(error, '切换全屏失败'), 'danger')
    }
  })
}

const setToolbarVisible = (visible: boolean, reportFullscreenFailure = false) => {
  toolbarVisible.value = visible
  syncReaderFullscreen(reportFullscreenFailure)
}

const toggleToolbar = () => {
  setToolbarVisible(!toolbarVisible.value, true)
}

const restoreReaderFocus = (event: MouseEvent) => {
  if (event.detail === 0) return
  if (isDesktopRuntime) readerRoot.value?.focus({ preventScroll: true })
}

const onDragStart = () => {
  isDragProgress.value = true
}

const onDragEnd = () => {
  isDragProgress.value = false
  if (dragPreviewTimer) {
    clearTimeout(dragPreviewTimer)
    dragPreviewTimer = null
  }
  if (pendingSeekIndex !== null) {
    goToIndex(pendingSeekIndex, 'slider')
  }
}

const clearToolbarTapTimer = () => {
  if (!toolbarTapTimer) return
  clearTimeout(toolbarTapTimer)
  toolbarTapTimer = null
}

// 纵向模式由页面根层区分单击与双击；横向模式由 HorizontalPageView 自行处理
const onRootClick = (ev: MouseEvent) => {
  if (!isVertical.value) return
  if (settingsPanelVisible.value) return

  const now = Date.now()
  const tapDist = Math.abs(ev.clientX - lastToolbarTapX) + Math.abs(ev.clientY - lastToolbarTapY)
  const isDoubleTap =
    toolbarTapTimer &&
    now - lastToolbarTapTime < TOOLBAR_TAP_DELAY_MS &&
    tapDist < TOOLBAR_DOUBLE_TAP_DIST

  if (isDoubleTap) {
    clearToolbarTapTimer()
  } else {
    if (toolbarTapTimer) {
      clearToolbarTapTimer()
      toggleToolbar()
    }
    toolbarTapTimer = setTimeout(() => {
      toolbarTapTimer = null
      if (isVertical.value && !settingsPanelVisible.value) toggleToolbar()
    }, TOOLBAR_TAP_DELAY_MS)
  }

  lastToolbarTapTime = now
  lastToolbarTapX = ev.clientX
  lastToolbarTapY = ev.clientY
}

// ---- 显示模式切换 ----
const onDisplayModeChange = (vertical: boolean) => {
  const targetIndex = currentIndex.value
  isVertical.value = vertical
  syncReaderState()
  nextTick(() => {
    requestAnimationFrame(() => {
      bindRenderResizeObserver()
      const { increased } = updateRenderTargetWidth()
      if (increased) invalidateActiveRenderWindow()
      goToIndex(targetIndex, 'mode')
    })
  })
}

const syncReaderState = () => {
  if (!readerCapabilities.hostState.available) return
  JmcomicService.setReaderState(true, isVertical.value).catch((error) => {
    void showToast(sanitizeError(error, '同步阅读器宿主状态失败'), 'danger')
  })
}

// ---- 阅读器设置 ----
const applyReaderSettings = () => {
  const orientation = SettingsStore.getReaderScreenOrientation()
  if (readerCapabilities.orientation.available && orientation !== 'auto') {
    JmcomicService.setReaderScreenOrientation(orientation).catch((error) => {
      void showToast(sanitizeError(error, '应用屏幕方向失败'), 'danger')
    })
  }
  const brightness = SettingsStore.getReaderBrightness()
  if (readerCapabilities.brightness.available && brightness >= 0) {
    JmcomicService.setReaderBrightness(brightness).catch((error) => {
      void showToast(sanitizeError(error, '应用阅读亮度失败'), 'danger')
    })
  }
  if (readerCapabilities.keepAwake.available && SettingsStore.getReaderKeepScreenOn()) {
    JmcomicService.setReaderKeepScreenOn(true).catch((error) => {
      void showToast(sanitizeError(error, '启用屏幕常亮失败'), 'danger')
    })
  }
  syncReaderFullscreen()
}

const restoreSystemState = () => {
  if (readerCapabilities.brightness.available) {
    JmcomicService.setReaderBrightness(-1).catch(() => {})
  }
  if (readerCapabilities.orientation.available) {
    JmcomicService.setReaderScreenOrientation('auto').catch(() => {})
  }
  if (readerCapabilities.keepAwake.available) {
    JmcomicService.setReaderKeepScreenOn(false).catch(() => {})
  }
  if (readerCapabilities.fullscreen.available) {
    JmcomicService.setReaderFullscreen(false).catch(() => {})
  }
  if (readerCapabilities.hostState.available) {
    JmcomicService.setReaderState(false, false).catch(() => {})
  }
}

// ---- 音量键与桌面方向键共用动作 ----
const handleVolumeDirection = (direction: 'up' | 'down') => {
  if (autoPlay.handleVolumeDirection(direction)) return true
  if (isVertical.value) {
    const scrollAmount = window.innerHeight / 3
    const el = verticalViewRef.value
    if (el && 'containerRef' in el) {
      const container = (el as { containerRef: HTMLElement | null }).containerRef
      if (container) {
        container.scrollBy({
          top: direction === 'up' ? -scrollAmount : scrollAmount,
          behavior: 'smooth',
        })
        return true
      }
    }
    return false
  }

  if (direction === 'up' && currentIndex.value > 0) {
    goToIndex(currentIndex.value - 1, 'volume')
    return true
  }
  if (direction === 'down' && currentIndex.value < totalCount.value - 1) {
    goToIndex(currentIndex.value + 1, 'volume')
    return true
  }
  return false
}

const setupVolumeKeyListener = async () => {
  if (volumeKeyListenerHandle || !readerCapabilities.volumeKeys.available) return
  volumeKeyListenerHandle = await JmcomicService.addVolumeKeyListener(handleVolumeDirection)
}

const activateReaderRuntime = () => {
  if (readerRuntimeActive) return
  readerRuntimeActive = true
  if (readerCapabilities.hostState.available) {
    JmcomicService.setReaderState(true, isVertical.value).catch((error) => {
      void showToast(sanitizeError(error, '同步阅读器宿主状态失败'), 'danger')
    })
  }
  applyReaderSettings()
  setupVolumeKeyListener().catch(() => {})
}

const deactivateReaderRuntime = () => {
  if (!readerRuntimeActive) return
  readerRuntimeActive = false
  clearToolbarTapTimer()
  volumeKeyListenerHandle?.remove()
  volumeKeyListenerHandle = null
  restoreSystemState()
}

// ---- 渲染分辨率 ----
const calcBaseScale = (
  viewport: pdfjsLib.PageViewport,
  contentWidth = getReaderContentWidth(),
): number => {
  let scale = (contentWidth / viewport.width) * PDF_RENDER_DENSITY
  const maxScale = (contentWidth * 2.5) / viewport.width
  if (scale > maxScale) scale = maxScale
  return scale
}

// ---- PDF 页面渲染 ----
const renderPageToBlob = async (pageNum: number): Promise<string | null> => {
  const pageFileRef = asFileRef(readerSession?.fileRefForPage(pageNum) || fileRef)
  const physicalPage = readerSession?.physicalPage(pageNum) ?? pageNum
  if (nativePdfMode) {
    const renderer = getRuntime().resources.renderPdfPage
    if (!renderer.available) {
      throw new RuntimeError('unavailable', '当前平台不支持原生 PDF 页面渲染')
    }
    const targetWidth = getRenderTargetWidth(isVertical.value, true)
    return await renderer.api.getUrl({ file: pageFileRef, page: physicalPage, targetWidth })
  }

  const pageDocument = pdfDocsByRef.get(String(pageFileRef))
  if (!pageDocument) return null
  let page: pdfjsLib.PDFPageProxy | null = null
  try {
    page = await pageDocument.getPage(physicalPage)
    const scale = calcBaseScale(page.getViewport({ scale: 1 }), getReaderContentWidth())
    const viewport = page.getViewport({ scale })

    const canvas = document.createElement('canvas')
    canvas.width = viewport.width
    canvas.height = viewport.height

    const task = page.render({ canvas, viewport })
    renderTasks.set(pageNum, task)
    await task.promise
    if (renderTasks.get(pageNum) === task) {
      renderTasks.delete(pageNum)
    }

    const blob = await new Promise<Blob | null>((resolve) =>
      canvas.toBlob((b) => resolve(b), 'image/png'),
    )
    if (!blob) return null
    return URL.createObjectURL(blob)
  } catch {
    return null
  } finally {
    renderTasks.delete(pageNum)
    page?.cleanup()
  }
}

const releaseRenderedUrl = (url: string) => {
  if (url.startsWith('blob:')) URL.revokeObjectURL(url)
}

const setFailedSortOrder = (sortOrder: number, failed: boolean, message = '') => {
  const nextFailed = new Set(failedSortOrders.value)
  const nextMessages = new Map(failedMessages.value)
  if (failed) {
    nextFailed.add(sortOrder)
    nextMessages.set(sortOrder, message || '图片加载失败')
  } else {
    nextFailed.delete(sortOrder)
    nextMessages.delete(sortOrder)
  }
  failedSortOrders.value = nextFailed
  failedMessages.value = nextMessages
}

const setRetryingSortOrder = (sortOrder: number, retrying: boolean) => {
  const next = new Set(retryingSortOrders.value)
  if (retrying) next.add(sortOrder)
  else next.delete(sortOrder)
  retryingSortOrders.value = next
}

const markNativeRenderFailure = (pageNum: number, generation: number, error: unknown) => {
  if (!nativePdfMode || generation !== pageRenderGenerations.get(pageNum)) return

  const runtimeError = normalizeRuntimeError(error, 'PDF 页面渲染失败')
  const message =
    runtimeError.code === 'not-found' || runtimeError.code === 'permission-denied'
      ? runtimeError.message || 'PDF 文件读取失败'
      : 'PDF 页面渲染失败'

  pageRenderGenerations.delete(pageNum)
  renderedPageGenerations.delete(pageNum)
  if (renderedPages.get(pageNum) === '') {
    renderedPages.delete(pageNum)
    imageMap.value.delete(pageNum)
  }
  setRetryingSortOrder(pageNum, false)
  setFailedSortOrder(pageNum, true, message)
  applyImageMap()

  if (lastNativeRenderFailureToastGeneration !== generation) {
    lastNativeRenderFailureToastGeneration = generation
    void showToast(message, 'danger')
  }
}

const clearNativeImageFailures = () => {
  nativeImageFailureStates.clear()
  lastNativeRenderFailureToastGeneration = null
  failedSortOrders.value = new Set()
  failedMessages.value = new Map()
  retryingSortOrders.value = new Set()
}

const isNativePdfPageUrl = (url: string): boolean => {
  try {
    const parsed = new URL(url)
    return (
      parsed.protocol === 'https:' &&
      parsed.host === 'jqviewer.local' &&
      /^\/pdf-page\/[0-9a-f]{64}\.png$/.test(parsed.pathname)
    )
  } catch {
    return false
  }
}

const onImageError = (sortOrder: number, failedUrl: string) => {
  if (!nativePdfMode || !isNativePdfPageUrl(failedUrl)) return
  if (
    sortOrder < 1 ||
    sortOrder > totalCount.value ||
    imageMap.value.get(sortOrder) !== failedUrl ||
    renderedPages.get(sortOrder) !== failedUrl
  )
    return

  const generation = renderedPageGenerations.get(sortOrder) ?? renderGeneration
  const previous = nativeImageFailureStates.get(sortOrder)
  const attempts = previous?.generation === generation ? previous.attempts + 1 : 1
  nativeImageFailureStates.set(sortOrder, { generation, attempts })
  renderedPageGenerations.delete(sortOrder)
  renderedPages.delete(sortOrder)
  imageMap.value.delete(sortOrder)

  if (attempts >= 2) {
    setRetryingSortOrder(sortOrder, false)
    setFailedSortOrder(sortOrder, true, 'PDF 页面渲染失败')
    applyImageMap()
    void showToast('PDF 页面渲染失败', 'danger')
    return
  }

  setFailedSortOrder(sortOrder, false)
  setRetryingSortOrder(sortOrder, true)
  renderedPages.set(sortOrder, '')
  applyImageMap()
  startRenderPage(sortOrder, generation, 0)
}

const cancelRenderTasksOutside = (keepSet: Set<number>) => {
  for (const pageNum of activeRenderingPages) {
    if (keepSet.has(pageNum)) continue
    pageRenderGenerations.delete(pageNum)
    renderedPageGenerations.delete(pageNum)
    pendingRenderPriorities.delete(pageNum)
    if (renderedPages.get(pageNum) === '') {
      renderedPages.delete(pageNum)
      imageMap.value.delete(pageNum)
    }
  }

  for (const pageNum of pendingRenderQueue) {
    if (keepSet.has(pageNum)) continue
    pendingRenderQueue.delete(pageNum)
    pageRenderGenerations.delete(pageNum)
    renderedPageGenerations.delete(pageNum)
    pendingRenderPriorities.delete(pageNum)
    if (renderedPages.get(pageNum) === '') {
      renderedPages.delete(pageNum)
      imageMap.value.delete(pageNum)
    }
  }

  for (const [pageNum, task] of renderTasks) {
    if (keepSet.has(pageNum)) continue
    task.cancel()
    renderTasks.delete(pageNum)
    pageRenderGenerations.delete(pageNum)
    renderedPageGenerations.delete(pageNum)
    if (renderedPages.get(pageNum) === '') {
      renderedPages.delete(pageNum)
      imageMap.value.delete(pageNum)
    }
  }
}

const cancelAllRenderTasks = () => {
  pendingRenderQueue.clear()
  pageRenderGenerations.clear()
  renderedPageGenerations.clear()
  pendingRenderPriorities.clear()
  for (const [pageNum, task] of renderTasks) {
    task.cancel()
    if (renderedPages.get(pageNum) === '') {
      renderedPages.delete(pageNum)
      imageMap.value.delete(pageNum)
    }
  }
  renderTasks.clear()
}

const calcRenderPriority = (pageNum: number, center: number): number => {
  const currentPage = center + 1
  if (pageNum === currentPage) return 0
  const distance = Math.abs(pageNum - currentPage)
  if (pageNum > currentPage && distance <= 2) return distance
  if (pageNum < currentPage && distance === 1) return 3
  return distance * 10 + (pageNum > currentPage ? 0 : 1)
}

const takeNextPendingRenderPage = (): number | undefined => {
  let nextPage: number | undefined
  let nextPriority = Number.POSITIVE_INFINITY
  for (const pageNum of pendingRenderQueue) {
    const priority = pendingRenderPriorities.get(pageNum) ?? Number.POSITIVE_INFINITY
    if (priority < nextPriority) {
      nextPage = pageNum
      nextPriority = priority
    }
  }
  if (nextPage !== undefined) {
    pendingRenderQueue.delete(nextPage)
    pendingRenderPriorities.delete(nextPage)
  }
  return nextPage
}

const startRenderPage = (
  pageNum: number,
  generation: number,
  priority = Number.POSITIVE_INFINITY,
) => {
  if (activeRenderingPages.has(pageNum)) {
    if (!pageRenderGenerations.has(pageNum)) {
      pageRenderGenerations.set(pageNum, generation)
      pendingRenderPriorities.set(pageNum, priority)
    }
    return
  }
  pageRenderGenerations.set(pageNum, generation)
  if (renderTasks.has(pageNum)) return
  const currentPriority = pendingRenderPriorities.get(pageNum)
  if (currentPriority === undefined || priority < currentPriority) {
    pendingRenderPriorities.set(pageNum, priority)
  }
  pendingRenderQueue.add(pageNum)
  scheduleRenderQueue()
}

const scheduleRenderQueue = () => {
  while (activeRenderCount < PDF_RENDER_CONCURRENCY && pendingRenderQueue.size > 0) {
    const pageNum = takeNextPendingRenderPage()
    if (pageNum === undefined) break
    const generation = pageRenderGenerations.get(pageNum)
    if (generation === undefined || renderedPages.get(pageNum) !== '') continue

    activeRenderCount++
    activeRenderingPages.add(pageNum)
    renderPageToBlob(pageNum)
      .then((url) => {
        if (generation !== pageRenderGenerations.get(pageNum)) {
          if (url) releaseRenderedUrl(url)
          return
        }

        pageRenderGenerations.delete(pageNum)
        if (url) {
          renderedPageGenerations.set(pageNum, generation)
          renderedPages.set(pageNum, url)
          imageMap.value.set(pageNum, url)
          setRetryingSortOrder(pageNum, false)
          applyImageMap()
          return
        }
        if (renderedPages.get(pageNum) === '') {
          renderedPageGenerations.delete(pageNum)
          renderedPages.delete(pageNum)
          imageMap.value.delete(pageNum)
          applyImageMap()
        }
        setRetryingSortOrder(pageNum, false)
      })
      .catch((error) => {
        markNativeRenderFailure(pageNum, generation, error)
      })
      .finally(() => {
        activeRenderingPages.delete(pageNum)
        activeRenderCount = Math.max(0, activeRenderCount - 1)
        // 旧请求占用该页时，新尺寸只能先登记；旧请求结束后再按已登记的优先级入队。
        const latestGeneration = pageRenderGenerations.get(pageNum)
        if (
          latestGeneration !== undefined &&
          latestGeneration !== generation &&
          renderedPages.get(pageNum) === ''
        ) {
          pendingRenderQueue.add(pageNum)
        }
        scheduleRenderQueue()
      })
  }
}

// ---- 窗口管理 ----
const calcWindow = (center: number): number[] => {
  const result: number[] = []
  let start: number, end: number
  if (expandDirection === 'forward') {
    start = Math.max(0, center - getN())
    end = Math.min(totalCount.value, center + N_FAST + 1)
  } else if (expandDirection === 'backward') {
    start = Math.max(0, center - N_FAST)
    end = Math.min(totalCount.value, center + getN() + 1)
  } else {
    start = Math.max(0, center - getN())
    end = Math.min(totalCount.value, center + getN() + 1)
  }
  for (let i = start; i < end; i++) {
    result.push(i + 1)
  }
  return result
}

const applyImageMap = () => {
  imageMap.value = new Map(imageMap.value)
}

const clampIndex = (index: number) => {
  if (totalCount.value <= 0) return 0
  return Math.min(totalCount.value - 1, Math.max(0, index))
}

const updateRenderTargetWidth = () => {
  const next = getRenderTargetWidth()
  const previous = renderTargetWidth
  renderTargetWidth = next
  return { previous, next, increased: previous > 0 && next > previous }
}

const getActiveRenderWindow = (center: number) => {
  const windowOrders = new Set(calcWindow(center))
  if (isVertical.value && activeRenderRange) {
    for (let i = activeRenderRange.start; i < activeRenderRange.end; i++) {
      if (i >= 0 && i < totalCount.value) windowOrders.add(i + 1)
    }
  }
  return windowOrders
}

const invalidateActiveRenderWindow = () => {
  clearNativeImageFailures()
  const activePages = getActiveRenderWindow(currentIndex.value)
  for (const pageNum of activePages) {
    // 让已在途的旧 renderer 结果只能走过期分支，不能覆盖新的尺寸批次。
    pageRenderGenerations.delete(pageNum)
    pendingRenderPriorities.delete(pageNum)
    pendingRenderQueue.delete(pageNum)
    renderedPageGenerations.delete(pageNum)

    const url = renderedPages.get(pageNum)
    if (url) releaseRenderedUrl(url)
    renderedPages.delete(pageNum)
    imageMap.value.delete(pageNum)
  }
  applyImageMap()
}

const refreshRenderTargetWidth = () => {
  if (!readerRuntimeActive) return
  const { increased } = updateRenderTargetWidth()
  if (!increased || (!pdfDoc && !nativePdfMode)) return
  invalidateActiveRenderWindow()
  updateWindow(currentIndex.value)
}

watch(readerWidthPercent, refreshRenderTargetWidth)

const bindRenderResizeObserver = () => {
  renderResizeObserver?.disconnect()
  renderResizeObserver = null

  const element = getRenderContainer()
  if (renderTargetWidth <= 0) renderTargetWidth = getRenderTargetWidth()
  if (!element || typeof ResizeObserver === 'undefined') return

  renderResizeObserver = new ResizeObserver(refreshRenderTargetWidth)
  renderResizeObserver.observe(element)
}

const hasPendingInRange = (center: number, dir: 'forward' | 'backward'): boolean => {
  let checkStart: number, checkEnd: number
  if (dir === 'forward') {
    checkStart = center + getN() + 1
    checkEnd = Math.min(totalCount.value, center + N_FAST + 1)
  } else {
    checkStart = Math.max(0, center - N_FAST)
    checkEnd = center - getN()
  }
  for (let i = checkStart; i < checkEnd; i++) {
    if (!renderedPages.has(i + 1)) return true
  }
  return false
}

const updateWindow = (center: number) => {
  if (!pdfDoc && !nativePdfMode) return
  const generation = ++renderGeneration
  // 每个新的页面批次都重新开始资源失败计数，避免旧 URL 的失败状态污染新批次。
  clearNativeImageFailures()
  const windowOrders = getActiveRenderWindow(center)

  // 清理窗口外页面
  const cleanBackward = expandDirection === 'backward' ? N_FAST : Math.floor(M / 2)
  const cleanForward = expandDirection === 'forward' ? N_FAST : Math.floor(M / 2)
  const cacheMin = Math.max(0, center - cleanBackward)
  const cacheMax = Math.min(totalCount.value, center + cleanForward + 1)
  const cacheSet = new Set<number>()
  for (let i = cacheMin; i < cacheMax; i++) cacheSet.add(i + 1)
  if (activeRenderRange) {
    for (let i = activeRenderRange.start; i < activeRenderRange.end; i++) {
      if (i >= 0 && i < totalCount.value) cacheSet.add(i + 1)
    }
  }
  for (const so of calcWindow(currentIndex.value)) cacheSet.add(so)
  for (const so of windowOrders) cacheSet.add(so)

  cancelRenderTasksOutside(cacheSet)

  const toRender: number[] = []
  for (const so of windowOrders) {
    if (!renderedPages.has(so)) {
      toRender.push(so)
      renderedPages.set(so, '') // 占位防重复请求
    } else if (renderedPages.get(so) === '') {
      startRenderPage(so, generation, calcRenderPriority(so, center))
    }
  }

  // 异步渲染窗口内页面
  toRender.sort((a, b) => calcRenderPriority(a, center) - calcRenderPriority(b, center))
  for (const pageNum of toRender) {
    startRenderPage(pageNum, generation, calcRenderPriority(pageNum, center))
  }

  for (const [so, url] of renderedPages) {
    if (!cacheSet.has(so)) {
      if (url) releaseRenderedUrl(url)
      renderedPageGenerations.delete(so)
      renderedPages.delete(so)
      imageMap.value.delete(so)
    }
  }
  applyImageMap()
}

const renderDragPreviewPage = (center: number) => {
  if (!pdfDoc && !nativePdfMode) return
  const pageNum = center + 1
  if (pageNum < 1 || pageNum > totalCount.value || renderedPages.has(pageNum)) return
  renderedPages.set(pageNum, '')
  startRenderPage(pageNum, renderGeneration, 0)
}

const scheduleDragPreviewRender = (index: number) => {
  pendingSeekIndex = clampIndex(index)
  if (dragPreviewTimer) return
  dragPreviewTimer = setTimeout(() => {
    dragPreviewTimer = null
    if (!isDragProgress.value || pendingSeekIndex === null) return
    renderDragPreviewPage(pendingSeekIndex)
  }, DRAG_PREVIEW_DELAY_MS)
}

const onVerticalRequestRange = (range: { start: number; end: number; center: number }) => {
  activeRenderRange = {
    start: Math.max(0, range.start),
    end: Math.min(totalCount.value, range.end),
    center: clampIndex(range.center),
  }
  if (isDragProgress.value) return
  lastWindowCenter = activeRenderRange.center
  updateWindow(activeRenderRange.center)
}

// ---- 页码变更 ----
type PageChangeSource = 'scroll' | 'slider' | 'slider-input' | 'mode' | 'volume' | 'route'

const updateScrollVelocity = (index: number) => {
  const now = performance.now()
  if (lastScrollIndex >= 0) {
    const deltaSec = (now - lastScrollTime) / 1000
    if (deltaSec > 0) {
      const speed = Math.abs(index - lastScrollIndex) / deltaSec
      if (speed >= SPEED_THRESHOLD) {
        const dir: 'forward' | 'backward' = index > lastScrollIndex ? 'forward' : 'backward'
        if (!hasPendingInRange(index, dir)) {
          expandDirection = dir
        }
        if (revertTimer) clearTimeout(revertTimer)
        revertTimer = setTimeout(() => {
          expandDirection = null
          updateWindow(index)
        }, EXPAND_EXPIRE_MS)
      }
    }
  }
  lastScrollTime = now
  lastScrollIndex = index
}

const moveReaderViewToIndex = (index: number) => {
  if (isVertical.value) {
    verticalViewRef.value?.scrollToIndex(index)
  } else {
    horizontalViewRef.value?.scrollToIndex(index)
  }
}

const goToIndex = (index: number, source: PageChangeSource) => {
  if (index < 0 || index >= totalCount.value) return
  const next = clampIndex(index)
  currentIndex.value = next
  updateReaderCurrentPage(next + 1)
  readerSession?.recordPage(next + 1)

  if (source === 'slider-input') {
    scheduleDragPreviewRender(next)
    moveReaderViewToIndex(next)
    return
  }

  pendingSeekIndex = null
  if (dragPreviewTimer) {
    clearTimeout(dragPreviewTimer)
    dragPreviewTimer = null
  }

  if (source === 'scroll') {
    updateScrollVelocity(next)
    const threshold = isVertical.value ? 3 : 1
    if (Math.abs(next - lastWindowCenter) >= threshold) {
      lastWindowCenter = next
      updateWindow(next)
    }
    return
  }

  if (revertTimer) {
    clearTimeout(revertTimer)
    revertTimer = null
  }
  expandDirection = null

  lastWindowCenter = next
  if (source === 'slider') {
    cancelAllRenderTasks()
  }
  updateWindow(next)

  moveReaderViewToIndex(next)
}

const autoPlay = useReaderAutoPlay({
  isVertical,
  currentIndex,
  totalCount,
  startScroll: (seconds) => verticalViewRef.value!.startAutoScroll(seconds),
  cancelScroll: () => verticalViewRef.value?.cancelAutoScroll(),
  goToIndex: (index) => goToIndex(index, 'volume'),
})

const { isFullscreen, toggleFullscreen } = useDesktopReaderControls({
  enabled: isDesktopRuntime,
  isActive: () => readerRuntimeActive,
  isVertical,
  currentIndex,
  totalCount,
  fullscreenAvailable: readerCapabilities.fullscreen.available,
  onPreviousPage: () => goToIndex(currentIndex.value - 1, 'volume'),
  onNextPage: () => goToIndex(currentIndex.value + 1, 'volume'),
  onVolumeDirection: handleVolumeDirection,
  onDirectionKey: autoPlay.handleDirectionKey,
  onSpaceKey: autoPlay.handleSpaceKey,
  setFullscreen: (enabled) => JmcomicService.setReaderFullscreen(enabled),
  onFullscreenError: (error) => {
    void showToast(sanitizeError(error, '切换全屏失败'), 'danger')
  },
})

const zoomIn = () => {
  if (isVertical.value) verticalViewRef.value?.zoomIn()
  else horizontalViewRef.value?.zoomIn()
}

const zoomOut = () => {
  if (isVertical.value) verticalViewRef.value?.zoomOut()
  else horizontalViewRef.value?.zoomOut()
}

const resetZoom = () => {
  if (isVertical.value) verticalViewRef.value?.resetZoom(true)
  else horizontalViewRef.value?.resetZoom()
}

const onPageChange = (index: number) => {
  const changed = index !== currentIndex.value
  goToIndex(index, 'scroll')
  if (changed && !isVertical.value) autoPlay.resetAfterHorizontalPageChange()
}

const onProgressDrag = (page1Based: number) => {
  goToIndex(page1Based - 1, 'slider')
}

const onProgressInput = (page1Based: number) => {
  if (!isDragProgress.value) return
  goToIndex(page1Based - 1, 'slider-input')
}

// ---- 浏览历史 ----
const recordBrowseHistory = (updateMetadata: ReaderMetadataUpdater) => {
  const aId = albumId.value
  const cId = historyChapterId.value
  const aTitle = albumTitle.value
  const aCover = coverUrl.value
  const aAuthors = authors.value
  const cTitle = displayTitle.value
  const session = readerSession!
  const saveCover = (cover: string) => {
    if (cover) {
      updateMetadata({ coverUrl: cover })
      return
    }
    const renderer = runtime.resources.renderPdfPage
    if (!renderer.available) return
    // 章节逻辑第一页映射到对应分卷与物理页，小尺寸封面随快照保存。
    void renderer.api
      .getUrl({
        file: asFileRef(session.fileRefForPage(1)),
        page: session.physicalPage(1),
        targetWidth: 360,
      })
      .then((thumbnailUrl) => {
        updateMetadata({ thumbnailUrl })
      })
      .catch((error) => {
        console.warn('[PdfReaderPage] 读取快照封面失败', error)
      })
  }
  if (!aId) {
    saveCover(aCover)
    return
  }

  JmcomicService.getAlbum(aId)
    .then((album) => {
      saveCover(aCover || album.image)
      HistoryService.recordBrowse({
        albumId: aId,
        albumTitle: album.title || aTitle,
        coverUrl: album.image || aCover,
        authors: (album.authors ?? []).join(' / ') || aAuthors,
        chapterId: cId,
        chapterTitle: cTitle,
        ...(fileId.value > 0 ? { fileId: fileId.value } : {}),
      })
    })
    .catch(() => {
      saveCover(aCover)
      HistoryService.recordBrowse({
        albumId: aId,
        albumTitle: aTitle || cTitle,
        coverUrl: aCover,
        authors: aAuthors,
        chapterId: cId,
        chapterTitle: cTitle,
        ...(fileId.value > 0 ? { fileId: fileId.value } : {}),
      })
    })
}

const releasePdfDocuments = () => {
  for (const document of pdfDocsByRef.values()) void document.destroy()
  pdfDocsByRef.clear()
  pdfDoc = null
}

const loadPdfDocument = async () => {
  clearNativeImageFailures()
  const retainedVolumes = JSON.parse(String(route.query.retainedVolumes ?? '[]')) as {
    fileRef: string
  }[]
  const volumeRefs = retainedVolumes.length
    ? retainedVolumes.map((volume) => asFileRef(volume.fileRef))
    : [fileRef]
  try {
    for (const volumeRef of volumeRefs) {
      const arrayBuffer = await fetchPdfArrayBuffer(volumeRef)
      if (disposed || readerObjectKey !== readerMetadataObjectKey(route)) return 0
      const document = await pdfjsLib.getDocument(buildPdfDocumentParams(arrayBuffer)).promise
      if (disposed || readerObjectKey !== readerMetadataObjectKey(route)) {
        void document.destroy()
        return 0
      }
      pdfDocsByRef.set(String(volumeRef), document)
    }
    pdfDoc = pdfDocsByRef.get(String(fileRef)) ?? pdfDocsByRef.values().next().value ?? null
    nativePdfMode = false
    return [...pdfDocsByRef.values()].reduce((total, document) => total + document.numPages, 0)
  } catch (e) {
    if (disposed || readerObjectKey !== readerMetadataObjectKey(route)) return 0
    console.warn('[PdfReaderPage] pdf.js failed, using native renderer fallback', e)
    releasePdfDocuments()
    const renderer = getRuntime().resources.renderPdfPage
    if (!renderer.available) {
      throw new RuntimeError('unavailable', '当前平台不支持原生 PDF 页面渲染')
    }
    const pageCounts = await Promise.all(
      volumeRefs.map((volumeRef) => JmcomicService.getPdfInfo(volumeRef)),
    )
    if (disposed || readerObjectKey !== readerMetadataObjectKey(route)) return 0
    fileTitle.value = pageCounts[0].fileName || ''
    nativePdfMode = true
    return pageCounts.reduce((total, info) => total + info.pageCount, 0)
  }
}

// ---- 返回 ----
const goBack = () => {
  if (window.history.length > 1) {
    router.back()
  } else {
    void router.push('/home')
  }
}

// ---- 生命周期 ----
// 首次挂载和缓存页激活共用加载流程，同一会话只初始化一次。
let loading = false
const loadReader = async () => {
  if (loading || readerSession) return
  loading = true
  try {
    const total = await loadPdfDocument()
    if (disposed || readerObjectKey !== readerMetadataObjectKey(route)) return
    if (total <= 0) throw new Error('PDF 页数异常')
    const updateMetadata = resetReaderMetadata()
    if (route.query.title) updateMetadata({ title: route.query.title as string })
    if (coverUrl.value) updateMetadata({ coverUrl: coverUrl.value })
    if (!route.query.title) {
      if (fileTitle.value) {
        updateMetadata({ title: fileTitle.value })
      } else {
        void JmcomicService.getPdfInfo(fileRef)
          .then((info) => {
            if (disposed || readerObjectKey !== readerMetadataObjectKey(route)) return
            if (info.fileName) {
              fileTitle.value = info.fileName
              updateMetadata({ title: info.fileName })
            }
          })
          .catch((error) => {
            console.warn('[PdfReaderPage] 读取文件名失败', error)
          })
      }
    }
    // pdf.js 失败后可能切换到 native renderer；以实际 renderer 的限制重新建立基线。
    renderTargetWidth = getRenderTargetWidth()
    readerSession = createLocalReaderSession(route.query, total)
    const initialPage = readerSession.initialPage(route.query.page)
    const initIndex = Math.min(
      Math.max(initialPage - 1, 0),
      Math.max(0, readerSession.totalPages - 1),
    )
    currentIndex.value = initIndex
    totalCount.value = readerSession.totalPages
    updateReaderCurrentPage(initIndex + 1)
    readerSession.recordPage(initIndex + 1)
    setToolbarVisible(true)

    updateWindow(initIndex)

    nextTick(() => {
      if (isVertical.value) {
        verticalViewRef.value?.scrollToIndex(initIndex)
      }
    })

    recordBrowseHistory(updateMetadata)
  } catch (e: any) {
    if (disposed || readerObjectKey !== readerMetadataObjectKey(route)) return
    if (e instanceof PdfLoadError) {
      await showToast(sanitizeError(e, 'PDF 文件读取失败'), 'danger')
    } else if (e instanceof TypeError && e.message === 'Failed to fetch') {
      await showToast('PDF 文件读取失败，请重新导入', 'danger')
    } else {
      const runtimeError = normalizeRuntimeError(e)
      if (runtimeError.code === 'unavailable') {
        await showToast(sanitizeError(runtimeError, '当前平台不支持原生 PDF 页面渲染'), 'danger')
      } else if (runtimeError.code === 'not-found') {
        await showToast(sanitizeError(runtimeError, 'PDF 文件不存在或已移动'), 'danger')
      } else if (runtimeError.code === 'permission-denied') {
        await showToast('PDF 文件读取权限已失效，请重新导入', 'danger')
      } else if (/password/i.test(runtimeError.message)) {
        await showToast('此 PDF 已加密，无法打开', 'danger')
      } else {
        await showToast('PDF 文件无法打开，可能已损坏', 'danger')
      }
    }
    router.back()
  } finally {
    loading = false
    // 中断的合订本可能已打开部分分卷，重试前释放这些文档。
    if (!readerSession) releasePdfDocuments()
  }
}

onMounted(async () => {
  if (!fileRef) {
    await showToast('缺少文件路径', 'danger')
    router.back()
    return
  }
  activateReaderRuntime()
  clearNativeImageFailures()
  bindRenderResizeObserver()
  activeRenderRange = null
  pendingSeekIndex = null
  if (dragPreviewTimer) {
    clearTimeout(dragPreviewTimer)
    dragPreviewTimer = null
  }
  await loadReader()
})

onActivated(() => {
  activateReaderRuntime()
  clearNativeImageFailures()
  if (!readerSession && fileRef) return loadReader()
  nextTick(() => {
    refreshRenderTargetWidth()
    goToIndex(currentIndex.value, 'route')
  })
})

onDeactivated(() => {
  deactivateReaderRuntime()
})

onUnmounted(() => {
  disposed = true
  clearToolbarTapTimer()
  deactivateReaderRuntime()
  renderResizeObserver?.disconnect()
  renderResizeObserver = null
  if (revertTimer) clearTimeout(revertTimer)
  if (dragPreviewTimer) clearTimeout(dragPreviewTimer)
  cancelAllRenderTasks()
  clearNativeImageFailures()

  for (const url of renderedPages.values()) {
    if (url) releaseRenderedUrl(url)
  }
  renderedPages.clear()

  releasePdfDocuments()
})
</script>

<style scoped>
.reader-root {
  position: relative;
  width: 100%;
  height: 100%;
  background: var(--jq-reader-canvas);
  overflow: hidden;
}

.toolbar-slide-enter-active,
.toolbar-slide-leave-active {
  transition:
    opacity 0.22s ease,
    transform 0.22s ease;
}

.toolbar-slide-enter-from,
.toolbar-slide-leave-to {
  opacity: 0;
}

:deep(.top-toolbar).toolbar-slide-enter-from,
:deep(.top-toolbar).toolbar-slide-leave-to {
  transform: translateY(-100%);
}

:deep(.bottom-toolbar).toolbar-slide-enter-from,
:deep(.bottom-toolbar).toolbar-slide-leave-to {
  transform: translateY(100%);
}
</style>
