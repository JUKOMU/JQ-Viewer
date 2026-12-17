<template>
  <IonPage>
    <IonContent ref="contentRef" :scroll-events="true" @ion-scroll="handleScroll">
      <div class="detail-page-container">
        <div class="detail-layout">
          <!-- 区域 A：封面头部 -->
          <AlbumHeader
            ref="headerRef"
            :cover-url="coverUrl"
            :title="albumTitle"
            :authors="albumAuthors"
            :description="albumDetail?.description ?? ''"
            :page-count="selectedChapterPageCount"
            :loading="loading"
            :chapter-loading="chapterLoading"
            :source-menu-open="sourceMenuOpen"
            :image-available="selectedChapterHasDownload"
            :cbz-available="Boolean(selectedChapterCbz)"
            :pdf-available="Boolean(selectedChapterPdf)"
            @back="goBack"
            @start-reading="startReading"
            @toggle-source-menu="toggleSourceMenu"
            @select-source="openReaderBySource"
          />

          <div ref="tabGestureRef" class="tab-gesture-area">
            <!-- 区域 B：Tab 栏 -->
            <div
              ref="tabBarRef"
              class="tab-bar"
              :class="{ sticky: tabBarSticky, swiping: tabSwipeActive, settling: tabSwipeSettling }"
              :style="tabBarStyle"
            >
              <div class="tab-active-indicator" />
              <button
                v-for="(tab, index) in tabs"
                :key="tab.key"
                type="button"
                class="tab-btn"
                :class="{ active: activeTab === tab.key }"
                :style="getTabButtonStyle(index)"
                @click="switchTab(tab.key)"
              >
                {{ tab.label }}
              </button>
            </div>

            <!-- 区域 C：Tab 内容 -->
            <div
              ref="tabContentRef"
              class="tab-content"
              :class="{ swiping: tabSwipeActive, settling: tabSwipeSettling }"
              :style="tabContentStyle"
            >
              <div
                v-for="(tab, index) in tabs"
                :key="tab.key"
                :ref="(el) => setTabPanelRef(tab.key, el)"
                class="tab-panel"
                :class="{ current: activeTab === tab.key }"
                :style="getTabPanelStyle(index)"
              >
                <AlbumInfoTab
                  v-if="tab.key === 'info'"
                  :album="albumDetail"
                  :action-busy="actionBusy"
                  :download-status="selectedChapterDownloadStatus"
                  :image-available="selectedChapterHasDownload"
                  :cbz-available="Boolean(selectedChapterCbz)"
                  :pdf-available="Boolean(selectedChapterPdf)"
                  @toggle-like="handleToggleLike"
                  @toggle-favorite="handleToggleFavorite"
                  @download="handleDownload"
                  @navigate-album="onNavigateAlbum"
                />
                <AlbumChaptersTab
                  v-else-if="tab.key === 'chapters'"
                  :photo-metas="albumDetail?.photoMetas ?? []"
                  :selected-chapter-id="selectedChapterId"
                  :loading="loading"
                  :show-actions="showChapterActions"
                  :chapter-download-statuses="chapterDownloadStatuses"
                  :chapter-cbz-statuses="chapterCbzStatuses"
                  :chapter-pdf-statuses="chapterPdfStatuses"
                  @select-chapter="selectChapter"
                  @download-chapter="onDownloadChapter"
                  @dismiss-actions="showChapterActions = false"
                  @batch-download="onBatchDownload"
                />
                <AlbumPreviewTab
                  v-else-if="tab.key === 'preview'"
                  :ref="setPreviewTabRef"
                  :slots="previewSlots"
                  :total-count="previewImageTotal"
                  :visible-count="previewDisplayCount"
                  :all-visible="previewAllVisible"
                  :auto-load="previewAutoLoad"
                  :loading="previewLoading"
                  :loading-more="previewLoadingMore"
                  :loaded-count="previewLoadedCount"
                  empty-text="请先选择章节"
                  @load-more="loadMorePreview"
                  @open-reader="onOpenReader"
                />
                <AlbumCommentsTab
                  v-else-if="tab.key === 'comments'"
                  :comments="comments"
                  :loading="commentsLoading"
                  :has-more="hasMoreComments"
                  :total="totalComments"
                />
              </div>
            </div>
          </div>
        </div>

        <div class="bottom-spacer" />
      </div>
    </IonContent>

    <FavoriteFolderPicker
      v-model="showFolderPicker"
      :online-folders="pickerOnlineFolders"
      :offline-folders="pickerOfflineFolders"
      :online-folder-counts="onlineFolderCounts"
      :online-has-successful-data="onlineFolderHasSuccessfulData"
      :online-loading="onlineFolderLoading"
      :online-refreshing="onlineFolderRefreshing"
      :online-error-message="onlineFolderErrorMessage"
      :hide-online="!isLoggedIn"
      @select="onPickerSelect"
      @add-folder="onPickerAddFolder"
      @retry-online="refreshOnlineFolderData"
    />
  </IonPage>
</template>

<script setup lang="ts">
defineOptions({ name: 'AlbumDetailPage' })

import {
  type ComponentPublicInstance,
  computed,
  nextTick,
  onActivated,
  onDeactivated,
  onMounted,
  onUnmounted,
  reactive,
  ref,
  watch,
} from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { createGesture, type Gesture, IonContent, IonPage } from '@ionic/vue'
import { createAppAlert } from '@/services/AppAlertService'
import type { ListenerHandle } from '@/runtime/BackendEvents'
import { watchDownloadProgress } from '@/services/jmcomic/watchDownloadProgress'
import { getRuntime } from '@/runtime/runtimeContext'
import { getImageUrl, JmcomicService, sanitizeError, showToast } from '@/services/JmcomicService'
import { buildPdfDocumentParams, fetchPdfArrayBuffer } from '@/services/PdfReaderService'
import * as pdfjsLib from 'pdfjs-dist'
import type {
  AlbumDetail,
  AlbumMeta,
  CommentItem,
  FolderEntry,
  PhotoDetail,
  PreloadResult,
} from '@/services/JmcomicTypes'
import { makeTaskId } from '@/services/JmcomicTypes'
import { OfflineDownloadService } from '@/services/OfflineDownloadService'
import { OfflineFavoriteService } from '@/services/OfflineFavoriteService'
import { HistoryService } from '@/services/HistoryService'
import {
  ChapterSourceService,
  type ChapterSourceKind,
  type ChapterSourceSummary,
  type LocalChapterSource,
} from '@/services/ChapterSourceService'
import { useAuth } from '@/composables/useAuth'
import { useFavoriteFolderStore } from '@/composables/favoriteFolderStore'
import { invalidateFavoritePageCache } from '@/composables/favoritePageCache'
import { openLeftMenu, setLeftMenuGestureEnabled } from '@/composables/useSideMenuState'
import { type PreviewImageSlotSetter, usePreviewBatches } from '@/composables/usePreviewBatches'
import { getPreviewGridItemWidth } from '@/utils/previewGrid'
import AlbumHeader from '@/components/album/AlbumHeader.vue'
import AlbumInfoTab from '@/components/album/AlbumInfoTab.vue'
import AlbumChaptersTab from '@/components/album/AlbumChaptersTab.vue'
import AlbumPreviewTab from '@/components/album/AlbumPreviewTab.vue'
import AlbumCommentsTab from '@/components/album/AlbumCommentsTab.vue'
import FavoriteFolderPicker from '@/components/favorite/FavoriteFolderPicker.vue'

pdfjsLib.GlobalWorkerOptions.workerSrc = new URL(
  'pdfjs-dist/build/pdf.worker.min.mjs',
  import.meta.url,
).href

const route = useRoute()
const router = useRouter()
const runtime = getRuntime()

// ---- 路由数据 ----
const albumId = computed(() => route.params.id as string)
const requestedChapterId = computed(() =>
  typeof route.query.chapterId === 'string' ? route.query.chapterId.trim() : '',
)
let detailStateAlbumId = albumId.value
let albumLoadGeneration = 0
let activeAlbumLoadKey = ''
let chapterLoadGeneration = 0
const coverUrl = computed(() => albumDetail.value?.image || (route.query.coverUrl as string) || '')
const albumTitle = computed(() => albumDetail.value?.title || (route.query.title as string) || '')
const albumAuthors = computed(() => {
  if (albumDetail.value?.authors?.length) return albumDetail.value.authors.join(' / ')
  const raw = route.query.authors as string
  return raw ? raw.split(',').join(' / ') : ''
})

// ---- 核心数据 ----
const albumDetail = ref<AlbumDetail | null>(null)
const photoDetail = ref<PhotoDetail | null>(null)
const loading = ref(true)

// ---- Tab ----
type TabKey = 'info' | 'chapters' | 'preview' | 'comments'
const tabs = computed(() => {
  const chapterCount = albumDetail.value?.photoMetas?.length
  const commentCount = albumDetail.value?.commentCount
  return [
    { key: 'info' as const, label: '本子信息' },
    { key: 'chapters' as const, label: chapterCount ? `章节 (${chapterCount})` : '章节' },
    { key: 'preview' as const, label: '预览' },
    { key: 'comments' as const, label: commentCount ? `评论 (${commentCount})` : '评论' },
  ]
})
const activeTab = ref<TabKey>('info')
const tabScrollPositions = reactive<Record<TabKey, number>>({
  info: 0,
  chapters: 0,
  preview: 0,
  comments: 0,
})

// ---- 章节 ----
const selectedChapterId = ref('')
const selectedChapterDownloadStatus = computed(() =>
  chapterDownloadStatuses.value.get(selectedChapterId.value),
)
const selectedChapterHasDownload = computed(
  () => selectedChapterDownloadStatus.value === 'completed',
)
const chapterLoading = ref(false)

// ---- 章节操作栏 ----
const showChapterActions = ref(false)
const chapterDownloadStatuses = ref<Map<string, string>>(new Map())
const chapterSourceMap = ref<Map<string, ChapterSourceSummary>>(new Map())
const chapterCbzStatuses = computed(() => {
  const map = new Map<string, boolean>()
  for (const [key, value] of chapterSourceMap.value) map.set(key, Boolean(value.cbz))
  return map
})
const chapterPdfStatuses = computed(() => {
  const map = new Map<string, boolean>()
  for (const [key, value] of chapterSourceMap.value) map.set(key, Boolean(value.pdf))
  return map
})
const selectedChapterSources = computed(
  () => chapterSourceMap.value.get(selectedChapterId.value) ?? null,
)
const selectedChapterCbz = computed(() => selectedChapterSources.value?.cbz ?? null)
const selectedChapterPdf = computed(() => selectedChapterSources.value?.pdf ?? null)
let downloadProgressHandle: ListenerHandle | null = null
let downloadStatusRevision = 0

type ReaderSource = ChapterSourceKind
type PreviewSource = ChapterSourceKind

const sourceMenuOpen = ref(false)
const previewLoadedKey = ref('')
let previewPdfDoc: pdfjsLib.PDFDocumentProxy | null = null
const previewObjectUrls = new Set<string>()

const refreshDownloadStatuses = async () => {
  const revision = ++downloadStatusRevision
  const generation = albumLoadGeneration
  const targetAlbumId = albumId.value
  try {
    const result = await JmcomicService.getDownloadTaskStatuses(targetAlbumId)
    // 重连补读期间收到的进度比快照更新，不能被迟到的响应覆盖。
    if (revision !== downloadStatusRevision || generation !== albumLoadGeneration || targetAlbumId !== albumId.value) return
    chapterDownloadStatuses.value = new Map(
      result.statuses.map((item) => [item.chapterId, item.status]),
    )
  } catch {
    // ignore
  }
}

const refreshLocalFileRecordStatuses = async () => {
  try {
    chapterSourceMap.value = await ChapterSourceService.getAlbumSources(albumId.value)
  } catch {
    chapterSourceMap.value = new Map()
  }
}

// ---- 操作 ----
const actionBusy = reactive({ like: false, favorite: false })

// ---- 收藏夹选择弹窗 ----
const auth = useAuth()
const isLoggedIn = auth.isLoggedIn
const userInfo = auth.userInfo
const accountId = computed(
  () => userInfo?.value?.uid ?? (isLoggedIn.value ? 'authenticated' : null),
)
const {
  folders: pickerOnlineFolders,
  counts: onlineFolderCounts,
  hasSuccessfulData: onlineFolderHasSuccessfulData,
  isFetching: onlineFolderRefreshing,
  errorMessage: onlineFolderErrorMessage,
  refresh: refreshFavoriteFolders,
  invalidate: invalidateFavoriteFolders,
  clear: clearFavoriteFolders,
} = useFavoriteFolderStore()
const onlineFolderLoading = computed(
  () => onlineFolderRefreshing.value && !onlineFolderHasSuccessfulData.value,
)
const showFolderPicker = ref(false)

const pickerOfflineFolders = ref<FolderEntry[]>([])

async function refreshOnlineFolderData() {
  if (!isLoggedIn.value) {
    clearFavoriteFolders()
    return
  }
  await refreshFavoriteFolders(accountId.value)
}

function openFolderPicker() {
  pickerOfflineFolders.value = OfflineFavoriteService.getFolders()
  showFolderPicker.value = true

  void (async () => {
    try {
      await OfflineFavoriteService.ensureInit()
      pickerOfflineFolders.value = OfflineFavoriteService.getFolders()
    } catch {
      // 离线收藏夹读取失败时保留当前缓存。
    }
  })()
  void refreshOnlineFolderData()
}

async function onPickerSelect(payload: { folderId: string; source: 'online' | 'offline' }) {
  showFolderPicker.value = false
  if (!albumDetail.value) return

  actionBusy.favorite = true
  try {
    if (payload.source === 'online') {
      await JmcomicService.favoriteToFolder(albumId.value, payload.folderId)
      invalidateFavoritePageCache()
      invalidateFavoriteFolders()
      void refreshOnlineFolderData()
    } else {
      await OfflineFavoriteService.addItem(payload.folderId, {
        id: albumDetail.value.id,
        title: albumDetail.value.title,
        coverUrl: albumDetail.value.image,
        authors: albumDetail.value.authors,
        tags: albumDetail.value.tags,
      })
      invalidateFavoritePageCache()
    }
    albumDetail.value.isFavorite = true
    await showToast('已收藏', 'success')
  } catch (e: any) {
    await showToast(sanitizeError(e, '收藏失败'), 'danger')
  } finally {
    actionBusy.favorite = false
  }
}

async function onPickerAddFolder(source: 'online' | 'offline') {
  const alert = await createAppAlert({
    header: '新建收藏夹',
    inputs: [{ name: 'name', type: 'text', placeholder: '收藏夹名称' }],
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '确定',
        handler: async (data) => {
          const name = data?.name?.trim()
          if (!name) return

          if (source === 'online') {
            try {
              const r = await JmcomicService.manageFavoriteFolder('add', '0', name, '')
              if (r.status === 'ok') {
                await showToast('收藏夹已创建', 'success')
                invalidateFavoriteFolders()
                await refreshOnlineFolderData()
              }
            } catch {
              /* ignore */
            }
          } else {
            await OfflineFavoriteService.createFolder(name)
            pickerOfflineFolders.value = OfflineFavoriteService.getFolders()
            await showToast('收藏夹已创建', 'success')
          }
        },
      },
    ],
  })
  await alert.present()
}

// ---- 预览 ----
const previewImageTotal = ref(0)
const previewLoading = ref(false)
const previewSourceOverride = ref<PreviewSource | null>(null)
const previewAutoLoad = ref(false)
let imageReadyListenerHandle: ListenerHandle | null = null

interface PreviewLoadContext {
  requestGeneration: number
  albumId: string
  chapterId: string
  source: PreviewSource
  photo: PhotoDetail | null
  pdfDoc: pdfjsLib.PDFDocumentProxy | null
  localSource: LocalChapterSource | null
}

let previewRequestGeneration = 0
let previewLoadContext: PreviewLoadContext | null = null

const removePreviewImageReadyListener = (handle = imageReadyListenerHandle) => {
  if (!handle) return
  if (handle === imageReadyListenerHandle) imageReadyListenerHandle = null
  void handle.remove().catch(() => {})
}

const clearPreviewPdf = () => {
  for (const url of previewObjectUrls) {
    URL.revokeObjectURL(url)
  }
  previewObjectUrls.clear()
  previewPdfDoc?.destroy()
  previewPdfDoc = null
}

const isCurrentPreviewRequest = (requestGeneration: number) =>
  requestGeneration === previewRequestGeneration

const invalidatePreviewRequest = () => {
  previewRequestGeneration += 1
  previewLoadContext = null
  previewBatches.reset()
  previewSourceOverride.value = null
  previewAutoLoad.value = false
  previewImageTotal.value = 0
  previewLoadedKey.value = ''
  previewLoading.value = false
  removePreviewImageReadyListener()
  clearPreviewPdf()
}

// ---- 评论 ----
const comments = ref<CommentItem[]>([])
const commentsLoading = ref(false)
const commentPage = ref(1)
const totalComments = ref(0)
const hasMoreComments = computed(() => comments.value.length < totalComments.value)
let commentLoadGeneration = 0

// ---- Tab 栏粘性 ----
const tabBarSticky = ref(false)
const headerRef = ref<InstanceType<typeof AlbumHeader> | null>(null)
const tabBarRef = ref<HTMLElement | null>(null)
const tabGestureRef = ref<HTMLElement | null>(null)
const tabContentRef = ref<HTMLElement | null>(null)
const previewTabRef = ref<InstanceType<typeof AlbumPreviewTab> | null>(null)
const contentRef = ref<InstanceType<typeof IonContent> | null>(null)
const PREVIEW_NEAR_BOTTOM_THRESHOLD = 200
const tabPanelRefs = new Map<TabKey, HTMLElement>()
let tabSwipeGesture: Gesture | undefined
let tabResizeObserver: ResizeObserver | undefined
let wasDeactivated = false
const tabSwipeActive = ref(false)
const tabSwipeSettling = ref(false)
const tabSwipeBaseIndex = ref(0)
const tabSwipeOffset = ref(0)
const tabSwipeHeight = ref(0)
const TAB_SWIPE_SETTLE_MS = 280
const TAB_SWIPE_GAP = 18
const activeTabIndex = computed(() => tabs.value.findIndex((tab) => tab.key === activeTab.value))
const tabContentStyle = computed(() =>
  tabSwipeActive.value ? { minHeight: `${Math.max(tabSwipeHeight.value + 24, 144)}px` } : {},
)
const visualTabProgress = computed(() => {
  if (!tabSwipeActive.value) return Math.max(activeTabIndex.value, 0)
  const progress = tabSwipeBaseIndex.value - tabSwipeOffset.value / getTabSwipeStride()
  return Math.max(0, Math.min(tabs.value.length - 1, progress))
})
const tabBarStyle = computed(() => ({
  '--tab-count': String(tabs.value.length),
  '--tab-progress': String(visualTabProgress.value),
}))

const resolveDetailScrollElement = async (): Promise<HTMLElement | null> => {
  const ionContentEl = contentRef.value?.$el as any
  if (!ionContentEl) return null
  return (await ionContentEl.getScrollElement?.()) ?? null
}

const saveActiveTabScrollPosition = async () => {
  const key = activeTab.value
  const el = await resolveDetailScrollElement()
  if (el && activeTab.value === key) tabScrollPositions[key] = el.scrollTop
}

const restoreTabScrollPosition = async (key: TabKey, scrollTop = tabScrollPositions[key]) => {
  await nextTick()
  if (activeTab.value !== key) return

  const el = await resolveDetailScrollElement()
  if (!el || activeTab.value !== key) return
  el.scrollTop = Math.max(0, scrollTop)
}

// ---- 计算属性 ----
const selectedChapterPageCount = computed(() => {
  if (photoDetail.value && photoDetail.value?.id === selectedChapterId.value) {
    return photoDetail.value?.images.length
  }
  return albumDetail.value?.pageCount ?? 0
})

// ---- 数据加载 ----
const resetAlbumState = (preserveTabState = false) => {
  chapterLoadGeneration += 1
  invalidatePreviewRequest()
  commentLoadGeneration += 1
  albumDetail.value = null
  photoDetail.value = null
  selectedChapterId.value = ''
  chapterLoading.value = false
  comments.value = []
  commentsLoading.value = false
  commentPage.value = 1
  totalComments.value = 0
  if (!preserveTabState) {
    activeTab.value = 'info'
    tabScrollPositions.info = 0
    tabScrollPositions.chapters = 0
    tabScrollPositions.preview = 0
    tabScrollPositions.comments = 0
  }
  showChapterActions.value = false
  sourceMenuOpen.value = false
  chapterDownloadStatuses.value = new Map()
  chapterSourceMap.value = new Map()
  loading.value = true
}

const resolveDetailChapterId = (
  album: AlbumDetail,
  requestedId: string,
  targetAlbumId = albumId.value,
): string => {
  const requested = album.photoMetas.find((meta) => meta.id === requestedId)
  if (requested) return requested.id

  const matchedAlbumId = album.photoMetas.find((meta) => meta.id === targetAlbumId)
  return matchedAlbumId?.id ?? album.photoMetas[0]?.id ?? ''
}

const loadAlbumData = async (force = false) => {
  const targetAlbumId = albumId.value
  const requestedId = requestedChapterId.value
  const loadKey = `${targetAlbumId}:${requestedId}`
  if (!force && loadKey === activeAlbumLoadKey && loading.value) return

  const loadGeneration = ++albumLoadGeneration
  void downloadProgressHandle?.remove()
  downloadProgressHandle = null
  activeAlbumLoadKey = loadKey
  detailStateAlbumId = targetAlbumId
  resetAlbumState(force)
  const isCurrentLoad = () =>
    loadGeneration === albumLoadGeneration &&
    albumId.value === targetAlbumId &&
    requestedChapterId.value === requestedId

  try {
    let album: AlbumDetail
    let initialPhoto: PhotoDetail | null = null
    if (requestedId) {
      album = await JmcomicService.getAlbum(targetAlbumId)
    } else {
      const [loadedAlbum, loadedPhoto] = await Promise.all([
        JmcomicService.getAlbum(targetAlbumId),
        JmcomicService.getPhoto(targetAlbumId),
      ])
      album = loadedAlbum
      initialPhoto = loadedPhoto
    }
    if (!isCurrentLoad()) return

    albumDetail.value = album
    const targetChapterId = resolveDetailChapterId(album, requestedId, targetAlbumId)
    selectedChapterId.value = targetChapterId
    const initialChapterGeneration = chapterLoadGeneration
    let initialChapterResultCurrent = true
    if (targetChapterId) {
      const loadedPhoto =
        initialPhoto?.id === targetChapterId
          ? initialPhoto
          : await JmcomicService.getPhoto(targetChapterId)
      initialChapterResultCurrent =
        isCurrentLoad() &&
        chapterLoadGeneration === initialChapterGeneration &&
        selectedChapterId.value === targetChapterId
      if (initialChapterResultCurrent) photoDetail.value = loadedPhoto
    }
    if (!isCurrentLoad()) return

    if (initialChapterResultCurrent) recordBrowseHistory()
  } catch {
    // 保留 query 数据展示
  } finally {
    if (isCurrentLoad()) loading.value = false
  }

  if (!isCurrentLoad()) return
  await refreshDownloadStatuses()
  if (!isCurrentLoad()) return
  await refreshLocalFileRecordStatuses()
  if (!isCurrentLoad()) return
  downloadProgressHandle = watchDownloadProgress((data) => {
    if (data.albumId !== targetAlbumId || !isCurrentLoad()) return
    downloadStatusRevision++
    const map = new Map(chapterDownloadStatuses.value)
    if (data.status === 'cancelled') {
      map.delete(data.chapterId)
    } else {
      map.set(data.chapterId, data.status)
    }
    chapterDownloadStatuses.value = map
  }, () => {
    if (isCurrentLoad()) void refreshDownloadStatuses()
  })

  if (isCurrentLoad() && activeTab.value === 'preview') {
    await loadPreview()
  } else if (isCurrentLoad() && activeTab.value === 'comments') {
    await loadComments()
  }
}

onMounted(() => {
  setLeftMenuGestureEnabled(false)
  loadAlbumData()
  nextTick(() => {
    setupTabSwipeGesture()
    observeActiveTabPanel()
  })
})

// ---- Tab 切换 ----
const switchTab = async (key: TabKey) => {
  showChapterActions.value = false
  await saveActiveTabScrollPosition()
  const targetScrollTop = tabScrollPositions[key]
  activeTab.value = key
  if (key === 'preview') {
    await loadPreview()
  } else if (key === 'comments') {
    await loadComments()
  }
  await restoreTabScrollPosition(key, targetScrollTop)
}

const setTabPanelRef = (key: TabKey, el: Element | ComponentPublicInstance | null) => {
  if (el instanceof HTMLElement) {
    tabPanelRefs.set(key, el)
  } else {
    tabPanelRefs.delete(key)
  }
}

const setPreviewTabRef = (el: Element | ComponentPublicInstance | null) => {
  previewTabRef.value =
    el && !(el instanceof Element) ? (el as InstanceType<typeof AlbumPreviewTab>) : null
}

const measureActiveTabPanel = () => {
  const panel = tabPanelRefs.get(activeTab.value)
  if (!panel) return
  tabSwipeHeight.value = panel.offsetHeight
}

const observeActiveTabPanel = () => {
  tabResizeObserver?.disconnect()
  const panel = tabPanelRefs.get(activeTab.value)
  if (!panel) return
  measureActiveTabPanel()
  tabResizeObserver = new ResizeObserver(measureActiveTabPanel)
  tabResizeObserver.observe(panel)
}

const getTabPanelStyle = (index: number) => {
  if (!tabSwipeActive.value) return {}
  const offset = (index - tabSwipeBaseIndex.value) * getTabSwipeStride() + tabSwipeOffset.value
  return { transform: `translate3d(${offset}px, 0, 0)` }
}

const getTabPanelWidth = () => {
  const panel = tabPanelRefs.get(activeTab.value)
  if (panel?.offsetWidth) return panel.offsetWidth

  const contentEl = tabContentRef.value
  const contentWidth = contentEl?.clientWidth || tabGestureRef.value?.clientWidth || 1
  if (!contentEl) return Math.max(1, contentWidth - 28)

  const style = getComputedStyle(contentEl)
  const paddingX = parseFloat(style.paddingLeft || '0') + parseFloat(style.paddingRight || '0')
  return Math.max(1, contentWidth - paddingX)
}

const getTabSwipeStride = () => getTabPanelWidth() + TAB_SWIPE_GAP

const getTabButtonStyle = (index: number) => {
  const distance = Math.abs(index - visualTabProgress.value)
  return { color: distance < 0.5 ? 'var(--jq-tab-selected-text)' : 'var(--jq-tab-text)' }
}

const getClampedTabSwipeOffset = (deltaX: number) => {
  const baseIndex = tabSwipeBaseIndex.value
  const atFirst = baseIndex <= 0
  const atLast = baseIndex >= tabs.value.length - 1
  if ((atFirst && deltaX > 0) || (atLast && deltaX < 0)) {
    return 0
  }
  const stride = getTabSwipeStride()
  return Math.max(-stride, Math.min(stride, deltaX))
}

const shouldLetRelatedScrollHandle = (detail: { deltaX: number; event: UIEvent }) => {
  const target = detail.event.target
  if (!(target instanceof Element)) return false
  const scrollEl = target.closest('.related-scroll') as HTMLElement | null
  if (!scrollEl) return false
  if (detail.deltaX === 0) {
    return scrollEl.scrollWidth > scrollEl.clientWidth + 1
  }

  if (detail.deltaX < 0) {
    return scrollEl.scrollLeft + scrollEl.clientWidth < scrollEl.scrollWidth - 1
  }
  if (detail.deltaX > 0) {
    return scrollEl.scrollLeft > 0
  }
  return false
}

const resetTabSwipeState = () => {
  tabSwipeActive.value = false
  tabSwipeSettling.value = false
  tabSwipeOffset.value = 0
  nextTick(() => observeActiveTabPanel())
}

const openSideMenuFromDetail = () => {
  openLeftMenu()
}

const finishTabSwipe = (targetIndex: number | null, endOffset: number) => {
  tabSwipeSettling.value = true
  tabSwipeOffset.value = endOffset
  window.setTimeout(() => {
    const target = targetIndex === null ? null : tabs.value[targetIndex]
    if (target) {
      void switchTab(target.key)
    }
    resetTabSwipeState()
  }, TAB_SWIPE_SETTLE_MS)
}

const setupTabSwipeGesture = () => {
  tabSwipeGesture?.destroy()
  tabSwipeGesture = undefined
  const el = tabGestureRef.value
  if (!el) return

  tabSwipeGesture = createGesture({
    el,
    gestureName: 'album-detail-tab-swipe',
    gesturePriority: 35,
    threshold: 12,
    direction: 'x',
    canStart: (detail) => !tabSwipeSettling.value && !shouldLetRelatedScrollHandle(detail),
    onStart: () => {
      tabSwipeBaseIndex.value = activeTabIndex.value
      tabSwipeActive.value = true
      tabSwipeSettling.value = false
      tabSwipeOffset.value = 0
      measureActiveTabPanel()
    },
    onMove: (detail) => {
      tabSwipeOffset.value = getClampedTabSwipeOffset(detail.deltaX)
    },
    onEnd: (detail) => {
      const baseIndex = tabSwipeBaseIndex.value
      const stride = getTabSwipeStride()
      const threshold = Math.min(90, getTabPanelWidth() * 0.22)
      const shouldMove = Math.abs(detail.deltaX) > threshold || Math.abs(detail.velocityX) > 0.35
      const nextIndex = detail.deltaX < 0 ? baseIndex + 1 : baseIndex - 1

      if (shouldMove && detail.deltaX > 0 && baseIndex === 0) {
        resetTabSwipeState()
        void openSideMenuFromDetail()
        return
      }

      if (shouldMove && nextIndex >= 0 && nextIndex < tabs.value.length) {
        finishTabSwipe(nextIndex, nextIndex > baseIndex ? -stride : stride)
        return
      }

      finishTabSwipe(null, 0)
    },
  })
  tabSwipeGesture.enable(true)
}

watch(activeTab, () => {
  nextTick(() => observeActiveTabPanel())
})

// ---- 章节选择 ----
const selectChapter = async (chapterId: string) => {
  if (chapterId === selectedChapterId.value) {
    // 再次点击同一章节：切换操作栏
    showChapterActions.value = !showChapterActions.value
    return
  }
  // 不同章节：隐藏操作栏，加载新章节
  showChapterActions.value = false
  sourceMenuOpen.value = false
  invalidatePreviewRequest()
  const targetAlbumId = albumId.value
  const chapterGeneration = ++chapterLoadGeneration
  selectedChapterId.value = chapterId
  chapterLoading.value = true
  const isCurrentChapterLoad = () =>
    chapterGeneration === chapterLoadGeneration &&
    albumId.value === targetAlbumId &&
    selectedChapterId.value === chapterId

  try {
    const photo = await JmcomicService.getPhoto(chapterId)
    if (!isCurrentChapterLoad()) return
    photoDetail.value = photo
    recordBrowseHistory()
  } catch (e: any) {
    if (isCurrentChapterLoad()) await showToast(sanitizeError(e, '章节加载失败'), 'danger')
  } finally {
    if (isCurrentChapterLoad()) chapterLoading.value = false
  }

  if (isCurrentChapterLoad() && activeTab.value === 'preview') {
    await loadPreview()
  }
}

const onDownloadChapter = async (chapterId: string) => {
  if (chapterId !== selectedChapterId.value) {
    invalidatePreviewRequest()
    selectedChapterId.value = chapterId
  }
  await handleDownload()
  await refreshDownloadStatuses()
}

const getPreferredSource = (): PreviewSource => {
  if (selectedChapterHasDownload.value) return 'download'
  if (selectedChapterCbz.value) return 'cbz'
  if (selectedChapterPdf.value) return 'pdf'
  return 'network'
}

const openReaderBySource = async (source: ReaderSource, page?: number) => {
  const chapterId = selectedChapterId.value || albumId.value
  sourceMenuOpen.value = false
  const resolved = await ChapterSourceService.resolve(albumId.value, chapterId, source)
  if (!resolved) {
    await showToast(`当前章节没有可用的 ${source.toUpperCase()} 来源`, 'medium')
    await refreshLocalFileRecordStatuses()
    return
  }
  await router.push(
    ChapterSourceService.readerLocation(
      resolved,
      {
        albumId: albumId.value,
        albumTitle: albumTitle.value,
        chapterId,
        chapterTitle: photoDetail.value?.title || albumTitle.value,
        authors: albumAuthors.value,
        coverUrl: coverUrl.value,
        totalPages: selectedChapterPageCount.value,
      },
      page,
    ),
  )
}

const toggleSourceMenu = () => {
  sourceMenuOpen.value = !sourceMenuOpen.value
}

// ---- 预览 ----
const setupPreviewImageReadyListener = async (
  chapterId: string,
  requestGeneration: number,
  setImageSlot: PreviewImageSlotSetter,
): Promise<boolean> => {
  const listenerHandle = await JmcomicService.addImageReadyListener(
    chapterId,
    (sortOrder) => {
      setImageSlot(sortOrder, getImageUrl(chapterId, sortOrder, 'thumb'))
    },
    { type: 'thumb' },
  )
  if (!isCurrentPreviewRequest(requestGeneration)) {
    removePreviewImageReadyListener(listenerHandle)
    return false
  }
  imageReadyListenerHandle = listenerHandle
  return true
}

const loadDownloadedPreview = async (
  targetAlbumId: string,
  chapterId: string,
  requestGeneration: number,
  setImageSlot: PreviewImageSlotSetter,
): Promise<PhotoDetail | null> => {
  let photo: PhotoDetail
  try {
    photo = await JmcomicService.getPhoto(chapterId)
  } catch {
    if (!isCurrentPreviewRequest(requestGeneration)) return null
    photo = await JmcomicService.getDownloadedPhoto(targetAlbumId, chapterId)
  }
  if (!isCurrentPreviewRequest(requestGeneration)) return null
  const listenerReady = await setupPreviewImageReadyListener(
    chapterId,
    requestGeneration,
    setImageSlot,
  )
  return listenerReady ? photo : null
}

const renderPdfPreviewPage = async (
  pdfDoc: pdfjsLib.PDFDocumentProxy,
  pageNum: number,
  requestGeneration: number,
): Promise<string | null> => {
  if (!isCurrentPreviewRequest(requestGeneration)) return null
  let page: pdfjsLib.PDFPageProxy | null = null
  try {
    page = await pdfDoc.getPage(pageNum)
    if (!isCurrentPreviewRequest(requestGeneration)) return null
    const rawViewport = page.getViewport({ scale: 1 })
    const targetWidth = getPreviewGridItemWidth(getAlbumPreviewGrid())
    const scale = Math.max(
      0.4,
      (targetWidth * Math.min(window.devicePixelRatio || 1, 2)) / rawViewport.width,
    )
    const viewport = page.getViewport({ scale })
    const canvas = document.createElement('canvas')
    canvas.width = viewport.width
    canvas.height = viewport.height
    const task = page.render({ canvas, viewport })
    await task.promise
    if (!isCurrentPreviewRequest(requestGeneration)) return null
    const blob = await new Promise<Blob | null>((resolve) =>
      canvas.toBlob((b) => resolve(b), 'image/jpeg', 0.82),
    )
    if (!blob || !isCurrentPreviewRequest(requestGeneration)) return null
    const url = URL.createObjectURL(blob)
    if (!isCurrentPreviewRequest(requestGeneration)) {
      URL.revokeObjectURL(url)
      return null
    }
    previewObjectUrls.add(url)
    return url
  } catch {
    return null
  } finally {
    page?.cleanup()
  }
}

const renderPdfPreviewBatch = async (
  start: number,
  end: number,
  setImageSlot: PreviewImageSlotSetter,
  context: PreviewLoadContext,
) => {
  const pdfDoc = context.pdfDoc
  if (!pdfDoc || !isCurrentPreviewRequest(context.requestGeneration)) return
  const missingPages = Array.from({ length: end - start }, (_, i) => start + i + 1).filter(
    (pageNum) => !previewBatches.slots.value[pageNum - 1],
  )
  const rendered = await Promise.all(
    missingPages.map((pageNum) => {
      const physicalPage = context.localSource
        ? context.localSource.chapter.startPage + pageNum - 1
        : pageNum
      return renderPdfPreviewPage(pdfDoc, physicalPage, context.requestGeneration).then((url) => ({
        pageNum,
        url,
      }))
    }),
  )
  if (!isCurrentPreviewRequest(context.requestGeneration)) return
  for (const item of rendered) {
    if (item.url) setImageSlot(item.pageNum, item.url)
  }
}

const loadPdfPreview = async (
  source: LocalChapterSource,
  requestGeneration: number,
): Promise<pdfjsLib.PDFDocumentProxy | null> => {
  const arrayBuffer = await fetchPdfArrayBuffer(source.file.fileRef)
  if (!isCurrentPreviewRequest(requestGeneration)) return null
  const pdfDoc = await pdfjsLib.getDocument(buildPdfDocumentParams(arrayBuffer)).promise
  if (!isCurrentPreviewRequest(requestGeneration)) {
    void pdfDoc.destroy()
    return null
  }
  return pdfDoc
}

const loadNetworkPreview = async (
  chapterId: string,
  requestGeneration: number,
  setImageSlot: PreviewImageSlotSetter,
): Promise<PhotoDetail | null> => {
  const photo = await JmcomicService.getPhoto(chapterId)
  if (!isCurrentPreviewRequest(requestGeneration)) return null
  const listenerReady = await setupPreviewImageReadyListener(
    chapterId,
    requestGeneration,
    setImageSlot,
  )
  return listenerReady ? photo : null
}

const getAlbumPreviewGrid = (): HTMLElement | null => {
  const root = previewTabRef.value?.$el as HTMLElement | undefined
  return root?.querySelector<HTMLElement>('.preview-grid') ?? null
}

const loadPreviewBatch = async (
  start: number,
  end: number,
  setImageSlot: PreviewImageSlotSetter,
) => {
  const context = previewLoadContext
  if (!context || !isCurrentPreviewRequest(context.requestGeneration)) return

  if (context.source === 'pdf') {
    await renderPdfPreviewBatch(start, end, setImageSlot, context)
    return
  }

  if (context.source === 'cbz' && context.localSource) {
    for (let index = start; index < end; index++) {
      const logicalPage = index + 1
      setImageSlot(
        logicalPage,
        runtime.resources.cbzPageUrl({
          file: context.localSource.file.fileRef,
          page: context.localSource.chapter.startPage + index,
        }),
      )
    }
    return
  }

  const photo = context.photo
  if (!photo) return

  const batch = photo.images.slice(start, end)
  const result: PreloadResult = await JmcomicService.preloadImages(
    context.chapterId,
    batch,
    'thumb',
  )
  if (!isCurrentPreviewRequest(context.requestGeneration)) return
  for (const sortOrder of result.cached) {
    setImageSlot(sortOrder, getImageUrl(context.chapterId, sortOrder, 'thumb'))
  }
}

const previewBatches = usePreviewBatches(previewImageTotal, loadPreviewBatch)
const previewSlots = previewBatches.slots
const previewDisplayCount = previewBatches.displayCount
const previewLoadingMore = previewBatches.loadingMore
const previewLoadedCount = previewBatches.loadedCount
const previewAllVisible = previewBatches.allVisible

const maybeLoadMorePreviewAfterRender = async (
  requestGeneration = previewRequestGeneration,
): Promise<void> => {
  if (!isCurrentPreviewRequest(requestGeneration)) return
  if (!previewAutoLoad.value || activeTab.value !== 'preview') return
  if (previewBatches.allVisible.value || previewBatches.loadingMore.value) return

  await nextTick()
  if (!isCurrentPreviewRequest(requestGeneration)) return
  const el = await resolveDetailScrollElement()
  if (!isCurrentPreviewRequest(requestGeneration)) return
  if (!el) return
  const remaining = el.scrollHeight - el.scrollTop - el.clientHeight
  if (remaining >= PREVIEW_NEAR_BOTTOM_THRESHOLD) return

  const batchFilled = await previewBatches.expandBatch()
  if (!isCurrentPreviewRequest(requestGeneration)) return
  if (batchFilled) await maybeLoadMorePreviewAfterRender(requestGeneration)
}

const loadPreview = async () => {
  const chapterId = selectedChapterId.value
  if (!chapterId) {
    invalidatePreviewRequest()
    return
  }

  const targetAlbumId = albumId.value
  invalidatePreviewRequest()
  const requestGeneration = previewRequestGeneration
  previewLoading.value = true

  try {
    const resolved = await ChapterSourceService.resolve(targetAlbumId, chapterId)
    if (!isCurrentPreviewRequest(requestGeneration)) return
    if (!resolved) {
      await showToast('当前章节没有可用的阅读来源', 'medium')
      await refreshLocalFileRecordStatuses()
      return
    }
    const source = resolved.kind
    const localSource = source === 'cbz' || source === 'pdf' ? resolved : null
    const cacheKey = `${source}:${chapterId}:${localSource?.file.id ?? ''}`

    let context: PreviewLoadContext | null = null
    if (source === 'download') {
      try {
        const setImageSlot = previewBatches.createImageSlotSetter()
        const photo = await loadDownloadedPreview(
          targetAlbumId,
          chapterId,
          requestGeneration,
          setImageSlot,
        )
        if (!photo || !isCurrentPreviewRequest(requestGeneration)) return
        photoDetail.value = photo
        previewImageTotal.value = photo.images.length
        context = {
          requestGeneration,
          albumId: targetAlbumId,
          chapterId,
          source,
          photo,
          pdfDoc: null,
          localSource: null,
        }
      } catch (e: unknown) {
        if (!isCurrentPreviewRequest(requestGeneration)) return
        removePreviewImageReadyListener()
        await showToast(sanitizeError(e, '预览加载失败'), 'danger')
        return
      }
    } else if (source === 'cbz' && localSource) {
      previewImageTotal.value = localSource.chapter.pageCount
      context = {
        requestGeneration,
        albumId: targetAlbumId,
        chapterId,
        source,
        photo: null,
        pdfDoc: null,
        localSource,
      }
    } else if (source === 'pdf' && localSource) {
      try {
        const pdfDoc = await loadPdfPreview(localSource, requestGeneration)
        if (!pdfDoc || !isCurrentPreviewRequest(requestGeneration)) return
        previewPdfDoc = pdfDoc
        previewImageTotal.value = localSource.chapter.pageCount
        context = {
          requestGeneration,
          albumId: targetAlbumId,
          chapterId,
          source,
          photo: null,
          pdfDoc,
          localSource,
        }
      } catch (e: unknown) {
        if (!isCurrentPreviewRequest(requestGeneration)) return
        await showToast(sanitizeError(e, '预览加载失败'), 'danger')
        return
      }
    } else {
      try {
        const setImageSlot = previewBatches.createImageSlotSetter()
        const photo = await loadNetworkPreview(chapterId, requestGeneration, setImageSlot)
        if (!photo || !isCurrentPreviewRequest(requestGeneration)) return
        photoDetail.value = photo
        previewImageTotal.value = photo.images.length
        context = {
          requestGeneration,
          albumId: targetAlbumId,
          chapterId,
          source: 'network',
          photo,
          pdfDoc: null,
          localSource: null,
        }
      } catch (e: unknown) {
        if (!isCurrentPreviewRequest(requestGeneration)) return
        removePreviewImageReadyListener()
        await showToast(sanitizeError(e, '预览加载失败'), 'danger')
        return
      }
    }

    if (!context || !isCurrentPreviewRequest(requestGeneration)) return
    previewLoadContext = context
    previewSourceOverride.value = context.source
    await nextTick()
    if (!isCurrentPreviewRequest(requestGeneration)) return
    await previewBatches.initialize()
    if (!isCurrentPreviewRequest(requestGeneration)) return
    previewLoadedKey.value = cacheKey
  } finally {
    if (isCurrentPreviewRequest(requestGeneration)) previewLoading.value = false
  }
}

// ---- 浏览历史 ----

const recordBrowseHistory = () => {
  const id = albumId.value
  const title = albumTitle.value
  if (!id || !title) return

  HistoryService.recordBrowse({
    albumId: id,
    albumTitle: title,
    coverUrl: coverUrl.value,
    authors: albumAuthors.value,
    chapterId: selectedChapterId.value,
    chapterTitle: photoDetail.value?.title || '',
  })
}

// 弹窗关闭且未选择时重置 busy 状态
watch(showFolderPicker, (open) => {
  if (!open) actionBusy.favorite = false
})

// 同组件导航（相关本子跳转）时重新加载数据
watch(albumId, (newId) => {
  if (newId && newId !== detailStateAlbumId) {
    loadAlbumData()
    void restoreTabScrollPosition('info', 0)
  }
})

watch(requestedChapterId, (chapterId) => {
  if (!albumId.value) return

  const album = albumDetail.value
  if (!album || albumId.value !== detailStateAlbumId) {
    void loadAlbumData()
    return
  }

  const targetChapterId = resolveDetailChapterId(album, chapterId)
  if (!targetChapterId || targetChapterId === selectedChapterId.value) return
  void selectChapter(targetChapterId)
})

onActivated(() => {
  setLeftMenuGestureEnabled(false)
  if (wasDeactivated && loading.value) void loadAlbumData(true)
  wasDeactivated = false
  void restoreTabScrollPosition(activeTab.value)
})

onDeactivated(() => {
  wasDeactivated = true
  void saveActiveTabScrollPosition()
  setLeftMenuGestureEnabled(true)
})

onUnmounted(() => {
  albumLoadGeneration++
  tabSwipeGesture?.destroy()
  tabResizeObserver?.disconnect()
  setLeftMenuGestureEnabled(true)
  invalidatePreviewRequest()
  downloadProgressHandle?.remove()
})

const loadMorePreview = async () => {
  const requestGeneration = previewRequestGeneration
  previewAutoLoad.value = true
  const batchFilled = await previewBatches.expandBatch()
  if (!isCurrentPreviewRequest(requestGeneration)) return
  if (batchFilled) await maybeLoadMorePreviewAfterRender(requestGeneration)
}

watch(previewLoadedCount, (count) => {
  if (!previewAutoLoad.value || activeTab.value !== 'preview') return
  if (previewBatches.loadingMore.value || previewBatches.allVisible.value) return
  if (count === previewDisplayCount.value) {
    void maybeLoadMorePreviewAfterRender()
  }
})

const onOpenReader = (page: number) => {
  void openReaderBySource(previewSourceOverride.value ?? getPreferredSource(), page)
}

// ---- 评论 ----
const loadComments = async (append = false) => {
  if (commentsLoading.value) return
  const requestGeneration = commentLoadGeneration
  const page = append ? commentPage.value : 1
  if (!append) {
    commentPage.value = 1
    comments.value = []
    totalComments.value = 0
  }
  commentsLoading.value = true
  try {
    const result = await JmcomicService.getComments({
      albumId: albumId.value,
      page,
    })
    if (requestGeneration !== commentLoadGeneration) return
    totalComments.value = result.total
    if (append) {
      comments.value.push(...result.list)
    } else {
      comments.value = result.list
    }
    commentPage.value = page + 1
  } catch (e: any) {
    if (requestGeneration === commentLoadGeneration) {
      await showToast(sanitizeError(e, '评论加载失败'), 'danger')
    }
  } finally {
    if (requestGeneration === commentLoadGeneration) commentsLoading.value = false
  }
}

const loadMoreComments = async () => {
  if (!hasMoreComments.value || commentsLoading.value) return
  await loadComments(true)
}

// ---- 操作：点赞/收藏/下载 ----

function adjustLikeCount(likes: string, delta: 1 | -1): string {
  if (/^\d+$/.test(likes)) {
    return String(parseInt(likes, 10) + delta)
  }
  return likes
}

const handleToggleLike = async () => {
  if (!isLoggedIn.value) {
    await showToast('请先登录', 'medium')
    return
  }
  if (actionBusy.like || !albumDetail.value) return
  actionBusy.like = true
  const wasLiked = albumDetail.value.isLiked
  albumDetail.value.isLiked = !wasLiked
  albumDetail.value.likes = adjustLikeCount(albumDetail.value.likes, wasLiked ? -1 : 1)
  try {
    await JmcomicService.toggleAlbumLike(albumId.value)
    await showToast(wasLiked ? '已取消点赞' : '已点赞', 'success')
  } catch (e: any) {
    const msg = sanitizeError(e, '')
    if (/已经评价/.test(msg)) {
      if (wasLiked) {
        albumDetail.value.isLiked = true
        albumDetail.value.likes = adjustLikeCount(albumDetail.value.likes, 1)
        await showToast('暂不支持取消点赞', 'medium')
      } else {
        await showToast('已点赞', 'success')
      }
    } else {
      albumDetail.value.isLiked = wasLiked
      albumDetail.value.likes = adjustLikeCount(albumDetail.value.likes, wasLiked ? 1 : -1)
      await showToast(sanitizeError(e, '点赞失败'), 'danger')
    }
  } finally {
    actionBusy.like = false
  }
}

const handleToggleFavorite = async () => {
  if (actionBusy.favorite || !albumDetail.value) return
  // 已收藏：直接取消
  if (albumDetail.value.isFavorite) {
    actionBusy.favorite = true
    try {
      await JmcomicService.toggleAlbumFavorite(albumId.value)
      invalidateFavoritePageCache()
      invalidateFavoriteFolders()
      void refreshOnlineFolderData()
      albumDetail.value.isFavorite = false
      await showToast('已取消收藏', 'success')
    } catch (e: any) {
      await showToast(sanitizeError(e, '取消收藏失败'), 'danger')
    } finally {
      actionBusy.favorite = false
    }
    return
  }
  // 未收藏：打开收藏夹选择弹窗
  actionBusy.favorite = true
  void openFolderPicker()
}

type ChapterDownloadContext = {
  albumId: string
  albumTitle: string
  coverUrl: string
  isSingleEpisode?: boolean
  chapterTitles: Map<string, string>
}

const createChapterDownloadContext = (): ChapterDownloadContext | null => {
  const targetAlbumId = typeof albumId.value === 'string' ? albumId.value.trim() : ''
  const album = albumDetail.value
  if (!targetAlbumId || !album) return null

  return {
    albumId: targetAlbumId,
    albumTitle: album.title,
    coverUrl: album.image,
    isSingleEpisode: album.isSingleEpisode,
    chapterTitles: new Map(
      album.photoMetas
        .filter((meta) => typeof meta.id === 'string' && meta.id.trim().length > 0)
        .map((meta) => [meta.id, meta.title] as const),
    ),
  }
}

const downloadSingleChapter = async (
  chapterId: unknown,
  context: ChapterDownloadContext,
): Promise<boolean> => {
  if (typeof chapterId !== 'string' || !chapterId.trim()) return false
  const targetChapterId = chapterId.trim()
  const taskId = makeTaskId(context.albumId, targetChapterId)
  const existing = OfflineDownloadService.getAll().find(
    (t) => t.taskId === taskId && t.status !== 'failed',
  )
  if (existing) return false

  const chapterTitle = context.chapterTitles.get(targetChapterId) || targetChapterId

  try {
    await JmcomicService.downloadChapter(
      context.albumId,
      targetChapterId,
      context.albumTitle,
      chapterTitle,
      context.coverUrl,
    )
    OfflineDownloadService.addTask({
      taskId,
      albumId: context.albumId,
      chapterId: targetChapterId,
      albumTitle: context.albumTitle,
      chapterTitle,
      coverUrl: context.coverUrl,
      isSingleEpisode: context.isSingleEpisode,
      totalPages: 0,
      downloadedPages: 0,
      status: 'queued',
      createdAt: Date.now(),
    })
    return true
  } catch (e: any) {
    await showToast(sanitizeError(e, '下载提交失败'), 'danger')
    return false
  }
}

const handleDownload = async () => {
  const chapterId = selectedChapterId.value
  const context = createChapterDownloadContext()
  if (!chapterId || !context) return

  const taskId = makeTaskId(context.albumId, chapterId)
  const existing = OfflineDownloadService.getAll().find(
    (t) => t.taskId === taskId && t.status !== 'failed',
  )
  if (existing) {
    await showToast('该章节已在下载队列中', 'medium')
    return
  }

  const success = await downloadSingleChapter(chapterId, context)
  if (success) {
    await showToast('已加入下载队列', 'success')
    await refreshDownloadStatuses()
  }
}

const onBatchDownload = async (chapterIds: string[]) => {
  if (!chapterIds.length) return
  const context = createChapterDownloadContext()
  if (!context) {
    await showToast('下载信息已失效，请重新进入详情页', 'danger')
    return
  }

  let successCount = 0
  for (const id of chapterIds) {
    if (await downloadSingleChapter(id, context)) {
      successCount++
    }
  }
  if (successCount > 0) {
    await showToast(`已加入 ${successCount} 个下载任务`, 'success')
    await refreshDownloadStatuses()
  }
}

const startReading = () => {
  void openReaderBySource(getPreferredSource())
}

// ---- 导航 ----
const onNavigateAlbum = (related: AlbumMeta) => {
  void router.push({
    path: `/album/${related.id}`,
    query: { title: related.title, coverUrl: related.coverUrl, authors: related.authors.join(',') },
  })
}

const goBack = () => {
  if (window.history.length > 1) {
    router.back()
  } else {
    void router.push('/home')
  }
}

// ---- 滚动：Tab 栏吸顶 + 预览/评论触底加载 ----
const handleScroll = async (event: CustomEvent<{ scrollTop?: number }>) => {
  const scrollTop = event.detail?.scrollTop
  if (typeof scrollTop === 'number') {
    tabScrollPositions[activeTab.value] = scrollTop
  }

  const headerEl = headerRef.value?.$el as HTMLElement | undefined
  if (!headerEl || !tabBarRef.value) return
  tabBarSticky.value = headerEl.getBoundingClientRect().bottom <= 0

  if (activeTab.value === 'preview') {
    if (
      !previewAutoLoad.value ||
      previewBatches.allVisible.value ||
      previewBatches.loadingMore.value
    )
      return
    const requestGeneration = previewRequestGeneration
    const el = await resolveDetailScrollElement()
    if (!isCurrentPreviewRequest(requestGeneration)) return
    if (!el) return
    if (el.scrollHeight - el.scrollTop - el.clientHeight < PREVIEW_NEAR_BOTTOM_THRESHOLD) {
      const batchFilled = await previewBatches.expandBatch()
      if (!isCurrentPreviewRequest(requestGeneration)) return
      if (batchFilled) await maybeLoadMorePreviewAfterRender(requestGeneration)
    }
    return
  }

  if (activeTab.value !== 'comments') return
  if (!hasMoreComments.value || commentsLoading.value) return
  const el = await resolveDetailScrollElement()
  if (!el) return
  if (el.scrollHeight - el.scrollTop - el.clientHeight < 200) {
    loadMoreComments()
  }
}
</script>

<style scoped>
.detail-page-container {
  --detail-content-max: 720px;
  --detail-page-inset: 24px;

  width: 100%;
  container-type: inline-size;
}

.detail-layout {
  width: 100%;
  min-width: 0;
}

.tab-gesture-area {
  min-width: 0;
  --tab-bar-centered-offset: 0px;
}

/* Tab 栏 */
.tab-bar {
  display: flex;
  gap: 2px;
  padding: 8px 12px;
  margin-bottom: 0;
  background: var(--jq-surface-tab-bar);
  border-bottom: 1px solid var(--jq-border-toolbar);
  position: relative;
  z-index: 10;
  transition:
    padding-top 0.1s ease,
    margin-bottom 0.1s ease;
}

.tab-bar.sticky {
  padding-top: calc(var(--ion-safe-area-top) + 8px);
  margin-bottom: calc(-1 * var(--ion-safe-area-top));
  position: sticky;
  top: 0;
  box-shadow: 0 2px 10px var(--jq-shadow-toolbar-subtle);
}

.tab-btn {
  flex: 1;
  height: 34px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--jq-tab-text);
  font-size: 12px;
  font-weight: 600;
  position: relative;
  z-index: 1;
  transition: color 0.18s ease;
}

.tab-btn.active {
  color: var(--jq-tab-selected-text);
}

.tab-active-indicator {
  position: absolute;
  left: 12px;
  top: 8px;
  width: calc((100% - 24px - (var(--tab-count) - 1) * 2px) / var(--tab-count));
  height: 34px;
  border-radius: 8px;
  background: linear-gradient(145deg, var(--jq-action-accent), var(--jq-action-gradient-active-end));
  box-shadow: 0 4px 10px var(--jq-shadow-tab-indicator);
  transform: translate3d(calc(var(--tab-progress) * (100% + 2px)), 0, 0);
  transition:
    top 0.1s ease,
    transform 0.24s cubic-bezier(0.22, 1, 0.36, 1);
}

.tab-bar.sticky .tab-active-indicator {
  top: calc(var(--ion-safe-area-top) + 8px);
}

.tab-bar.swiping .tab-active-indicator {
  transition: none;
}

.tab-bar.settling .tab-active-indicator {
  transition:
    top 0.1s ease,
    transform 0.28s cubic-bezier(0.22, 1, 0.36, 1);
}

/* Tab 内容 */
.tab-content {
  width: 100%;
  box-sizing: border-box;
  padding: 12px 14px;
  overflow: hidden;
  position: relative;
  touch-action: pan-y;
}

.tab-panel {
  display: none;
  width: 100%;
}

.tab-panel.current {
  display: block;
}

.tab-content.swiping .tab-panel {
  display: block;
  position: absolute;
  top: 12px;
  right: 14px;
  bottom: auto;
  left: 14px;
  width: calc(100% - 28px);
  will-change: transform;
}

.tab-content.settling .tab-panel {
  transition: transform 0.28s cubic-bezier(0.22, 1, 0.36, 1);
}

.bottom-spacer {
  height: 80px;
}

@media (min-width: 680px) {
  .tab-content {
    max-width: 720px;
    margin: 0 auto;
  }

  .tab-content.swiping .tab-panel {
    width: calc(100% - 28px);
  }
}

@container (min-width: 960px) {
  .detail-layout {
    --detail-content-max: 960px;

    box-sizing: border-box;
    max-width: 1320px;
    margin-inline: auto;
    padding-inline: 24px;
  }

  .tab-gesture-area {
    margin-top: 0;
    --tab-bar-centered-offset: max(0px, (100cqw - 48px - var(--detail-content-max)) / 2);
  }

  .tab-bar {
    width: 100%;
    max-width: 960px;
    margin-inline: auto;
    position: sticky;
    top: 0;
    padding-top: calc(var(--ion-safe-area-top) + 8px);
    margin-bottom: calc(-1 * var(--ion-safe-area-top));
    isolation: isolate;
    background: transparent;
    border-bottom: 0;
    box-shadow: 0 2px 10px var(--jq-shadow-toolbar-subtle);
  }

  .tab-active-indicator {
    top: calc(var(--ion-safe-area-top) + 8px);
  }

  .tab-bar::before {
    content: '';
    position: absolute;
    top: 0;
    right: auto;
    bottom: 0;
    left: calc(-1 * (var(--detail-page-inset) + var(--tab-bar-centered-offset)));
    width: 100cqw;
    background: var(--jq-surface-tab-bar);
    border-bottom: 1px solid var(--jq-border-toolbar);
    pointer-events: none;
    z-index: -1;
  }

  .tab-bar.sticky::before {
    box-shadow: 0 2px 10px var(--jq-shadow-toolbar-subtle);
  }

  .tab-content {
    width: min(100%, 960px);
    padding: 20px 0;
    max-width: 960px;
    margin-inline: auto;
  }

  .tab-content.swiping .tab-panel {
    top: 20px;
    right: 0;
    bottom: auto;
    left: 0;
    width: 100%;
  }
}

@media (min-width: 1264px) {
  .detail-page-container {
    --detail-page-inset: clamp(150px, 15cqw, 300px);
  }

  .detail-layout {
    max-width: none;
    margin-inline: 0;
    padding-inline: var(--detail-page-inset) 24px;
  }

  .tab-gesture-area {
    --tab-bar-centered-offset: 0px;
  }

  .tab-bar,
  .tab-content {
    box-sizing: border-box;
    width: 100%;
    max-width: var(--detail-content-max);
    margin-inline: 0 auto;
  }

  .tab-bar {
    box-shadow: none;
  }

  .tab-bar.sticky::before {
    box-shadow: none;
  }
}
</style>
