<template>
  <IonPage>
    <div ref="pageShellRef" class="favorite-page-layout">
      <IonContent ref="contentRef" :scroll-events="true" @ion-scroll="handleContentScroll">
        <IonRefresher
          slot="fixed"
          :disabled="canLoadPrevious && pageAtTop"
          @ion-refresh="handleRefresh"
        >
          <IonRefresherContent />
        </IonRefresher>

        <div class="favorite-page-top desktop-page-content" :inert="multiSelectActive">
          <div class="favorite-page-toolbar" :class="{ pinned: pullHeaderPinned }">
            <MenuToggleButton />
            <div class="toolbar-favorite">
              <div class="toolbar-row">
                <FavoriteSearchBar
                  ref="searchBarRef"
                  :query="currentFavoriteQuery"
                  :loading="busy"
                  @search="submitSearch"
                />
                <button
                  type="button"
                  class="folders-toggle-btn"
                  aria-label="收藏夹列表"
                  aria-controls="favorite-side-menu"
                  :aria-expanded="isWideLayout ? widePaneOpen : rightMenuOpen"
                  @click="openRightMenu"
                >
                  <IonIcon :icon="folderOpenOutline" />
                </button>
              </div>
            </div>
          </div>
        </div>

        <SearchResultContainer
          ref="resultContainerRef"
          class="desktop-page-content"
          :result="resultMeta"
          :items="displayItems"
          :loading="initialLoading"
          :loading-previous="loadingPrevious"
          :loading-next="loadingNext"
          :can-load-previous="canLoadPrevious"
          :page-at-top="pageAtTop"
          :error-message="errorMessage"
          :mode="displayMode"
          :multi-select="multiSelectActive"
          :selected-ids="multiSelectedIds"
          :loaded-page-start="loadedPageStart"
          :loaded-page-end="loadedPageEnd"
          :downloaded-album-ids="downloadedAlbumIds"
          :removing-ids="removingIds"
          idle-text="请在右侧收藏夹菜单中选择文件夹"
          @mode-change="displayMode = $event"
          @item-click="handleItemClick"
          @long-press="enterMultiSelect($event.id)"
          @selection-toggle="toggleMultiSelect($event.id)"
          @load-previous="handleLoadPrevious"
          @pull-state-change="pullGestureActive = $event"
          @retry="retrySearch"
        >
          <template #item-actions="{ item }">
            <button
              type="button"
              class="card-more-btn"
              :class="{ active: cardMenu?.item.id === item.id }"
              aria-label="更多操作"
              @pointerdown.stop
              @click.stop="openCardMenu(item, $event)"
            >
              <IonIcon :icon="ellipsisVertical" />
            </button>
          </template>
        </SearchResultContainer>

        <QuickActionFab
          slot="fixed"
          @search="openRightMenu"
          @jump="jumpToPage"
          @top="scrollToTop"
          @back="goBack"
        />
      </IonContent>

      <div
        v-if="multiSelectActive"
        class="multi-select-overlay multi-select-overlay--flush"
        :class="{ 'multi-select-overlay--folder-pane-open': isWideLayout && widePaneOpen }"
      >
        <MultiSelectInfoBar
          :count="multiSelectCount"
          :preparing="multiSelectPreparing"
          :preparing-action="multiSelectPreparingAction"
          :all-selected="multiSelectAllSelected"
          @cancel="exitMultiSelect"
          @select-all="prepareFavoriteSelection(false)"
          @invert="prepareFavoriteSelection(true)"
        />
        <MultiSelectActionBar
          :actions="favoriteMultiActions"
          :disabled="!multiSelectCount || multiSelectPreparing || multiSelectExecuting"
          @action="executeFavoriteMultiAction"
        />
      </div>

      <FavoriteSideMenu
        ref="sideMenuRef"
        v-model="rightMenuOpen"
        v-model:pane-open="widePaneOpen"
        :inert="multiSelectActive"
        :display-mode="isWideLayout ? 'pane' : 'overlay'"
        :online-folders="onlineFolderEntries"
        :offline-folders="offlineFolderEntries"
        :selected-online-id="folderSource === 'online' ? currentFolderId : ''"
        :selected-offline-id="folderSource === 'offline' ? currentFolderId : ''"
        :online-folder-counts="onlineFolderCounts"
        :online-has-successful-data="onlineFolderHasSuccessfulData"
        :online-loading="onlineFolderLoading"
        :online-refreshing="onlineFolderRefreshing"
        :online-error-message="onlineFolderErrorMessage"
        @select-online-folder="onSelectOnlineFolder"
        @select-offline-folder="onSelectOfflineFolder"
        @add-folder="onAddFolder"
        @rename-folder="onRenameFolder"
        @delete-folder="onDeleteFolder"
        @move-folder="onMoveFolder"
        @copy-folder="onCopyFolder"
        @export-folder="onExportFolder"
        @retry-online="refreshOnlineFolderData"
      />
    </div>

    <!-- 操作进度遮罩（阻塞式，不可关闭） -->
    <div v-if="showProgressModal" class="progress-overlay">
      <div class="progress-dialog">
        <div class="progress-title">{{ progressTitle }}</div>

        <div class="progress-bar">
          <div class="progress-fill" :style="{ width: progressPercent + '%' }" />
        </div>
        <div class="progress-percent">{{ progressPercent }}%</div>

        <div class="progress-count">已完成：{{ progressCurrent }} / {{ progressTotal }} 个本子</div>

        <div v-if="progressCurrentItem" class="progress-file">
          {{ progressCurrentItem }}
        </div>

        <div class="progress-warning">请勿关闭应用</div>
      </div>
    </div>

    <CardContextMenu
      :visible="Boolean(cardMenu)"
      :anchor="cardMenu?.anchor ?? null"
      :actions="cardMenuActions"
      @close="closeCardMenu"
      @select="handleCardMenuAction"
    />
  </IonPage>
</template>

<script setup lang="ts">
import {
  computed,
  nextTick,
  onActivated,
  onBeforeUnmount,
  onDeactivated,
  onMounted,
  ref,
  watch,
} from 'vue'
import { useRouter } from 'vue-router'
import {
  createGesture,
  type Gesture,
  IonContent,
  IonIcon,
  IonPage,
  IonRefresher,
  IonRefresherContent,
  useBackButton,
} from '@ionic/vue'
import { createAppAlert } from '@/services/AppAlertService'
import type { ListenerHandle } from '@/runtime/BackendEvents'
import {
  bookOutline,
  downloadOutline,
  ellipsisVertical,
  folderOpenOutline,
  listOutline,
  swapHorizontalOutline,
  trashOutline,
} from 'ionicons/icons'
import type { ScrollCustomEvent } from '@ionic/core'
import MenuToggleButton from '@/components/common/MenuToggleButton.vue'
import QuickActionFab from '@/components/common/QuickActionFab.vue'
import FavoriteSearchBar from '@/components/favorite/FavoriteSearchBar.vue'
import FavoriteSideMenu from '@/components/favorite/FavoriteSideMenu.vue'
import CardContextMenu from '@/components/common/CardContextMenu.vue'
import MultiSelectInfoBar from '@/components/common/MultiSelectInfoBar.vue'
import MultiSelectActionBar from '@/components/common/MultiSelectActionBar.vue'
import { useMultiSelect } from '@/composables/useMultiSelect'
import type {
  SearchResultContainerExposed,
  SearchResultDisplayItem,
} from '@/components/search/SearchResultContainer.vue'
import SearchResultContainer from '@/components/search/SearchResultContainer.vue'
import { JmcomicService, sanitizeError, showToast } from '@/services/JmcomicService'
import { OfflineDownloadService } from '@/services/OfflineDownloadService'
import {
  OfflineFavoriteService,
  offlineFolderCache,
  offlineTotalCount,
} from '@/services/OfflineFavoriteService'
import { ExportFormatService } from '@/services/ExportFormatService'
import { useAuth } from '@/composables/useAuth'
import { useFavoriteFolderStore } from '@/composables/favoriteFolderStore'
import type {
  FavoriteQuery,
  FavoriteResult,
  FolderEntry,
  SearchResult,
  SearchResultItem,
} from '@/services/JmcomicTypes'
import { OFFLINE_ALL_FOLDER_ID } from '@/services/JmcomicTypes'
import { closeLeftMenu, useSideMenuState } from '@/composables/useSideMenuState'
import { cachedState, clearFavoritePageCache } from '@/composables/favoritePageCache'

defineOptions({ name: 'FavoritePage' })

const { isDraggingRight, isSnappingClosed, leftMenuOpen, rightDragProgress, rightMenuOpen } =
  useSideMenuState()

const WIDE_LAYOUT_MIN_WIDTH = 1280
const NEXT_PAGE_THRESHOLD = 220

const router = useRouter()

// --- 收藏夹源 ---
type FolderSource = 'online' | 'offline'
const folderSource = ref<FolderSource>('offline')
const currentFolderId = ref('default')
const currentKeyword = ref('')
const auth = useAuth()
const isLoggedIn = auth.isLoggedIn
const userInfo = auth.userInfo
const accountId = computed(
  () => userInfo?.value?.uid ?? (isLoggedIn.value ? 'authenticated' : null),
)
const {
  folders: onlineFolderEntries,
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
const onlineFolderMap = computed<Record<string, string>>(() =>
  Object.fromEntries(onlineFolderEntries.value.map((folder) => [folder.id, folder.name])),
)

const offlineFolderEntries = computed<FolderEntry[]>(() => {
  const folders = offlineFolderCache.value
  const totalCount = offlineTotalCount.value
  const allEntry: FolderEntry = { id: OFFLINE_ALL_FOLDER_ID, name: '全部', count: totalCount }
  return [allEntry, ...folders]
})
computed(() => {
  if (folderSource.value === 'online') {
    return onlineFolderMap.value[currentFolderId.value] ?? ''
  }
  if (currentFolderId.value === 'default') return ''
  return offlineFolderEntries.value.find((f) => f.id === currentFolderId.value)?.name ?? ''
})
// --- 搜索结果 ---
const resultMeta = ref<SearchResult | null>(null)
const selection = useMultiSelect<string>()
const {
  active: multiSelectActive,
  selected: multiSelectedIds,
  count: multiSelectCount,
  allSelected: multiSelectAllSelected,
  enter: enterMultiSelect,
  toggle: toggleMultiSelect,
  selectAll: selectAllMultiItems,
  invert: invertMultiItems,
  exit: clearMultiSelect,
} = selection
const multiSelectPreparing = ref(false)
const multiSelectPreparingAction = ref<'select-all' | 'invert' | null>(null)
const multiSelectExecuting = ref(false)
const downloadSubmitting = ref(false)
let multiSelectRequestToken = 0
function exitMultiSelect() {
  multiSelectRequestToken++
  multiSelectPreparing.value = false
  multiSelectPreparingAction.value = null
  clearMultiSelect()
}
useBackButton(5, (processNextHandler) => {
  if (multiSelectExecuting.value || showProgressModal.value) return
  if (multiSelectActive.value) exitMultiSelect()
  else processNextHandler()
})
const initialLoading = ref(false)
const loadingPrevious = ref(false)
const loadingNext = ref(false)
const errorMessage = ref('')
const displayMode = ref<'list' | 'grid'>('list')
const pageAtTop = ref(true)
const pullGestureActive = ref(false)

const contentRef = ref<InstanceType<typeof IonContent> | null>(null)
const pageShellRef = ref<HTMLElement | null>(null)
const scrollElementRef = ref<HTMLElement | null>(null)
const resultContainerRef = ref<SearchResultContainerExposed | null>(null)
const searchBarRef = ref<{ focusInput: () => Promise<void> } | null>(null)
const sideMenuRef = ref<InstanceType<typeof FavoriteSideMenu> | null>(null)
const pageWidth = ref(0)
const widePaneOpen = ref(false)
const isWideLayout = computed(() => pageWidth.value >= WIDE_LAYOUT_MIN_WIDTH)

let pageResizeObserver: ResizeObserver | undefined

const pageCache = ref<Record<number, SearchResultItem[]>>({})

/** 在线关键字搜索时缓存全部过滤结果，翻页直接切片不重复拉取 */
const onlineSearchCache = ref<{ generation: number; items: SearchResultItem[] } | null>(null)

interface FavoriteViewContext {
  generation: number
  accountId: string | null
  source: FolderSource
  folderId: string
  keyword: string
}

let queryGeneration = 0

const captureViewContext = (generation = queryGeneration): FavoriteViewContext => ({
  generation,
  accountId: accountId.value,
  source: folderSource.value,
  folderId: currentFolderId.value,
  keyword: currentKeyword.value.trim(),
})

const isCurrentViewContext = (context: FavoriteViewContext) =>
  context.generation === queryGeneration &&
  context.accountId === accountId.value &&
  context.source === folderSource.value &&
  context.folderId === currentFolderId.value &&
  context.keyword === currentKeyword.value.trim()

const beginViewContext = () => {
  queryGeneration += 1
  return captureViewContext()
}

const matchesKeyword = (item: SearchResultItem, kw: string): boolean => {
  const kwLower = kw.toLowerCase()
  if (item.id === kw) return true
  if (item.title.toLowerCase().includes(kwLower)) return true
  if (item.authors.some((a) => a.toLowerCase().includes(kwLower))) return true
  if (item.tags.some((t) => t.toLowerCase().includes(kwLower))) return true
  return false
}

// ---- 下载状态 ----
const downloadedAlbumIds = ref<Set<string>>(new Set())
let downloadProgressHandle: ListenerHandle | null = null

let downloadStatusRequest = 0
let favoriteUnmounted = false
const refreshDownloadStatuses = async () => {
  const request = ++downloadStatusRequest
  const context = captureViewContext()
  const albumIds = displayItems.value.map((entry) => entry.item.id)
  if (!albumIds.length) {
    downloadedAlbumIds.value = new Set()
    return
  }
  try {
    const result = await JmcomicService.getCompletedDownloadAlbumIds(albumIds)
    if (request !== downloadStatusRequest || !isCurrentViewContext(context)) return
    const set = new Set<string>(result.albumIds)
    try {
      const imported = await JmcomicService.getImportedLocalFiles()
      for (const file of imported.files) {
        if (file.albumId && albumIds.includes(file.albumId)) set.add(file.albumId)
      }
    } catch (error) {
      console.warn('读取收藏导入文件标记失败', error)
    }
    if (request !== downloadStatusRequest || !isCurrentViewContext(context)) return
    downloadedAlbumIds.value = set
  } catch (error) {
    if (request === downloadStatusRequest && isCurrentViewContext(context)) {
      console.warn('读取收藏下载标记失败', error)
    }
  }
}

const saveToCache = () => {
  if (!resultMeta.value) return
  cachedState.value = {
    accountId: accountId.value ?? '',
    keyword: currentKeyword.value,
    stale: false,
    folderSource: folderSource.value,
    currentFolderId: currentFolderId.value,
    onlineFolderMap: { ...onlineFolderMap.value },
    onlineFolderCounts: { ...onlineFolderCounts.value },
    resultMeta: resultMeta.value,
    pageCache: { ...pageCache.value },
    displayMode: displayMode.value,
  }
}

const restoreFromCache = (): boolean => {
  const c = cachedState.value
  if (!c || c.accountId !== (accountId.value ?? '')) {
    return false
  }
  folderSource.value = c.folderSource
  currentFolderId.value = c.currentFolderId
  currentKeyword.value = c.keyword ?? ''
  resultMeta.value = c.resultMeta
  pageCache.value = c.pageCache
  displayMode.value = c.displayMode
  return true
}

let silentRefreshRequest: {
  context: FavoriteViewContext
  promise: Promise<void>
} | null = null

const sameViewContext = (left: FavoriteViewContext, right: FavoriteViewContext) =>
  left.generation === right.generation &&
  left.accountId === right.accountId &&
  left.source === right.source &&
  left.folderId === right.folderId &&
  left.keyword === right.keyword

const silentRefresh = () => {
  const context = captureViewContext()
  if (silentRefreshRequest && sameViewContext(silentRefreshRequest.context, context)) {
    return silentRefreshRequest.promise
  }

  const cachedPages = loadedPages.value.length > 0 ? [...loadedPages.value] : [1]
  const originalSearchCache = onlineSearchCache.value
  const request: { context: FavoriteViewContext; promise: Promise<void> } = {
    context,
    promise: Promise.resolve(),
  }
  const promise = (async () => {
    try {
      // A keyword cache represents the whole query. Clear it so this refresh
      // cannot reuse an older result while rebuilding every cached page.
      if (context.source === 'online' && context.keyword) onlineSearchCache.value = null

      const refreshedPages: Record<number, SearchResultItem[]> = {}
      let refreshedMeta: SearchResult | null = null
      for (const page of cachedPages) {
        const pageResult = await fetchPage(page, context)
        refreshedPages[page] = pageResult.content
        if (!refreshedMeta) refreshedMeta = pageResult
      }

      if (!isCurrentViewContext(context) || !refreshedMeta) return

      const nextPageCache: Record<number, SearchResultItem[]> = {}
      for (const page of cachedPages) {
        if (page <= refreshedMeta.totalPages) {
          nextPageCache[page] = refreshedPages[page] ?? []
        }
      }
      // Commit only after every cached page has completed successfully and
      // the original query context is still current.
      resultMeta.value = refreshedMeta
      pageCache.value = nextPageCache
      saveToCache()
    } catch {
      if (isCurrentViewContext(context)) {
        onlineSearchCache.value = originalSearchCache
        if (cachedState.value) cachedState.value = { ...cachedState.value, stale: true }
      }
      // Keep the original page/result snapshot untouched for the next retry.
    } finally {
      if (silentRefreshRequest === request) silentRefreshRequest = null
    }
  })()
  request.promise = promise
  silentRefreshRequest = request
  return promise
}

const currentFavoriteQuery = computed<FavoriteQuery>(() => ({
  folderId: folderSource.value === 'online' ? currentFolderId.value : '0',
  page: 1,
  keyword: currentKeyword.value,
}))

const loadedPages = computed(() =>
  Object.keys(pageCache.value)
    .map(Number)
    .filter((page) => Number.isInteger(page))
    .sort((a, b) => a - b),
)

const loadedPageStart = computed(() => loadedPages.value[0] ?? null)
const loadedPageEnd = computed(() => loadedPages.value.at(-1) ?? null)

const displayItems = computed<SearchResultDisplayItem[]>(() =>
  loadedPages.value.flatMap((page) =>
    (pageCache.value[page] ?? []).map((item, indexInPage) => ({
      item,
      page,
      indexInPage,
    })),
  ),
)

watch(
  [() => accountId.value, () => displayItems.value.map((entry) => entry.item.id).join('\u001f')],
  () => void refreshDownloadStatuses(),
  { immediate: true, flush: 'post' },
)

const canLoadPrevious = computed(
  () => !!resultMeta.value && loadedPageStart.value !== null && loadedPageStart.value > 1,
)

const canLoadNext = computed(
  () =>
    !!resultMeta.value &&
    loadedPageEnd.value !== null &&
    loadedPageEnd.value < resultMeta.value.totalPages,
)

const busy = computed(() => initialLoading.value || loadingPrevious.value || loadingNext.value)

const pullHeaderPinned = computed(
  () => pageAtTop.value && (pullGestureActive.value || loadingPrevious.value),
)

const resolveScrollElement = async () => {
  if (scrollElementRef.value) return scrollElementRef.value
  const contentEl = contentRef.value?.$el as HTMLIonContentElement | undefined
  if (!contentEl?.getScrollElement) return null
  scrollElementRef.value = await contentEl.getScrollElement()
  return scrollElementRef.value
}

const updatePageWidth = (width: number) => {
  pageWidth.value = width
}

const measurePageWidth = () => {
  const shell = pageShellRef.value
  if (!shell) return
  const measuredWidth =
    shell.getBoundingClientRect().width || shell.clientWidth || window.innerWidth
  updatePageWidth(measuredWidth)
}

const startPageResizeObserver = () => {
  pageResizeObserver?.disconnect()
  pageResizeObserver = undefined
  measurePageWidth()

  const shell = pageShellRef.value
  if (!shell || typeof ResizeObserver === 'undefined') return

  pageResizeObserver = new ResizeObserver((entries) => {
    const width = entries[0]?.contentRect.width
    if (typeof width === 'number') {
      updatePageWidth(width)
    }
  })
  pageResizeObserver.observe(shell)
}

const stopPageResizeObserver = () => {
  pageResizeObserver?.disconnect()
  pageResizeObserver = undefined
}

// --- 数据获取 ---
const fetchOnlineFavorites = async (
  page: number,
  context: FavoriteViewContext,
): Promise<SearchResult> => {
  const kw = context.keyword
  const pageSize = 20

  if (kw) {
    const cachedSearch =
      onlineSearchCache.value?.generation === context.generation
        ? onlineSearchCache.value.items
        : null
    let filtered: SearchResultItem[]
    if (cachedSearch) {
      filtered = cachedSearch
    } else {
      const allItems: SearchResultItem[] = []
      let p = 1
      let tp = 1
      while (p <= tp) {
        const result: FavoriteResult = await JmcomicService.favorites({
          folderId: context.folderId,
          page: p,
        })
        allItems.push(...result.content)
        tp = result.totalPages
        p++
        if (p <= tp) {
          await new Promise((r) => setTimeout(r, 100))
        }
      }
      filtered = allItems.filter((item) => matchesKeyword(item, kw))
      if (isCurrentViewContext(context)) {
        onlineSearchCache.value = { generation: context.generation, items: filtered }
      }
    }

    const totalItems = filtered.length
    const totalPages = Math.max(1, Math.ceil(totalItems / pageSize))
    const currentPage = Math.min(Math.max(1, page), totalPages)
    const start = (currentPage - 1) * pageSize
    return {
      currentPage,
      totalItems,
      totalPages,
      content: filtered.slice(start, start + pageSize),
    }
  }

  // 无关键字：清缓存，走服务端分页
  if (isCurrentViewContext(context)) onlineSearchCache.value = null
  const result: FavoriteResult = await JmcomicService.favorites({
    folderId: context.folderId,
    page,
  })
  return {
    currentPage: result.currentPage,
    totalItems: result.totalItems,
    totalPages: result.totalPages,
    content: result.content,
  }
}

const fetchOfflineFavorites = async (
  page: number,
  context: FavoriteViewContext,
): Promise<SearchResult> => {
  const pageSize = 20
  if (context.folderId === OFFLINE_ALL_FOLDER_ID) {
    const items = await OfflineFavoriteService.getAllItemsMerged()
    const kw = context.keyword || undefined
    const filtered = kw ? items.filter((i) => matchesKeyword(i, kw)) : items
    const totalItems = filtered.length
    const totalPages = Math.max(1, Math.ceil(totalItems / pageSize))
    const currentPage = Math.min(Math.max(1, page), totalPages)
    const start = (currentPage - 1) * pageSize
    return {
      currentPage,
      totalItems,
      totalPages,
      content: filtered.slice(start, start + pageSize),
    }
  }
  const result = await OfflineFavoriteService.getItems(
    context.folderId,
    context.keyword || undefined,
    page,
    pageSize,
  )
  return {
    currentPage: result.currentPage,
    totalItems: result.totalItems,
    totalPages: result.totalPages,
    content: result.content,
  }
}

const fetchPage = async (page: number, context = captureViewContext()): Promise<SearchResult> => {
  if (context.source === 'online') {
    return await fetchOnlineFavorites(page, context)
  }
  return fetchOfflineFavorites(page, context)
}

const resetWithPage = async (page: number = 1) => {
  if (multiSelectActive.value) return
  const context = beginViewContext()
  onlineSearchCache.value = null
  initialLoading.value = true
  loadingPrevious.value = false
  loadingNext.value = false
  errorMessage.value = ''
  resultMeta.value = null
  pageCache.value = {}
  try {
    const pageResult = await fetchPage(page, context)
    if (!isCurrentViewContext(context)) return
    resultMeta.value = pageResult
    pageCache.value = { [page]: pageResult.content }
    saveToCache()
    await nextTick()
    void contentRef.value?.$el?.scrollToTop?.(0)
    pageAtTop.value = true
  } catch (error) {
    if (!isCurrentViewContext(context)) return
    resultMeta.value = null
    pageCache.value = {}
    errorMessage.value = sanitizeError(error, '加载失败')
  } finally {
    if (isCurrentViewContext(context)) initialLoading.value = false
  }
}

interface RemovalAnchor {
  itemId: string
  top: number | null
}

interface RemovalResult {
  page: number
  anchor: RemovalAnchor | null
}

const getEntryKey = (entry: SearchResultDisplayItem) =>
  `${entry.page}-${entry.indexInPage}-${entry.item.id}`

const removeItemFromCurrentView = (
  itemId: string,
  context: FavoriteViewContext,
): RemovalResult | null => {
  if (!isCurrentViewContext(context)) return null

  const anchorEntry = displayItems.value.find((entry) => entry.item.id !== itemId)
  const anchor = anchorEntry
    ? {
        itemId: anchorEntry.item.id,
        top:
          resultContainerRef.value
            ?.getEntryElement(getEntryKey(anchorEntry))
            ?.getBoundingClientRect().top ?? null,
      }
    : null

  let removedPage: number | null = null
  const nextPageCache: Record<number, SearchResultItem[]> = {}
  for (const [pageString, items] of Object.entries(pageCache.value)) {
    const page = Number(pageString)
    const nextItems = [...items]
    const itemIndex = nextItems.findIndex((candidate) => candidate.id === itemId)
    if (itemIndex >= 0 && removedPage === null) {
      nextItems.splice(itemIndex, 1)
      removedPage = page
    }
    nextPageCache[page] = nextItems
  }

  if (removedPage === null) return null

  const previousTotal = resultMeta.value?.totalItems ?? 0
  const nextTotal = Math.max(0, previousTotal - 1)
  resultMeta.value = resultMeta.value
    ? {
        ...resultMeta.value,
        totalItems: nextTotal,
        totalPages: Math.max(1, Math.ceil(nextTotal / 20)),
      }
    : null
  pageCache.value = nextPageCache
  onlineSearchCache.value = null
  saveToCache()
  return { page: removedPage, anchor }
}

const replenishAfterRemoval = async (
  removal: RemovalResult,
  itemId: string,
  context: FavoriteViewContext,
) => {
  const lastLoadedPage = loadedPageEnd.value
  if (!lastLoadedPage || !isCurrentViewContext(context)) return

  try {
    const results: Array<{ page: number; result: SearchResult }> = []
    for (let page = removal.page; page <= lastLoadedPage; page++) {
      const result = await fetchPage(page, context)
      results.push({ page, result })
    }
    if (!isCurrentViewContext(context) || results.length === 0) return

    const previousTotal = resultMeta.value?.totalItems ?? 0
    const serverTotal = results[0].result.totalItems
    const totalItems = Math.max(0, Math.min(serverTotal, previousTotal))
    const totalPages = Math.max(1, Math.ceil(totalItems / 20))
    const nextPageCache = { ...pageCache.value }
    for (const { page, result } of results) {
      if (page > totalPages) {
        delete nextPageCache[page]
        continue
      }
      nextPageCache[page] = result.content.filter((item) => item.id !== itemId)
    }
    resultMeta.value = {
      ...results[0].result,
      totalItems,
      totalPages,
    }
    pageCache.value = nextPageCache
    saveToCache()

    if (removal.anchor) {
      await nextTick()
      const nextEntry = displayItems.value.find((entry) => entry.item.id === removal.anchor?.itemId)
      if (nextEntry && removal.anchor.top !== null) {
        const nextTop = resultContainerRef.value
          ?.getEntryElement(getEntryKey(nextEntry))
          ?.getBoundingClientRect().top
        const scrollElement = await resolveScrollElement()
        if (nextTop !== undefined && nextTop !== null && scrollElement) {
          scrollElement.scrollTop += nextTop - removal.anchor.top
        }
      }
    }
  } catch {
    // The confirmed local removal remains visible; the next explicit refresh retries.
  }
}

// --- 卡片移除退场动画 ---
const CARD_REMOVE_ANIMATION_MS = 260

const removingIds = ref<Set<string>>(new Set())

const prefersReducedMotion = () =>
  typeof window !== 'undefined' &&
  typeof window.matchMedia === 'function' &&
  window.matchMedia('(prefers-reduced-motion: reduce)').matches

const waitForRemovalAnimation = () =>
  new Promise<void>((resolve) => {
    if (prefersReducedMotion()) {
      resolve()
      return
    }
    window.setTimeout(resolve, CARD_REMOVE_ANIMATION_MS)
  })

const animateRemoveFromView = async (itemId: string, context: FavoriteViewContext) => {
  if (!isCurrentViewContext(context)) return
  const withId = new Set(removingIds.value)
  withId.add(itemId)
  removingIds.value = withId
  await nextTick()
  await waitForRemovalAnimation()
  const removal = removeItemFromCurrentView(itemId, context)
  const cleared = new Set(removingIds.value)
  cleared.delete(itemId)
  removingIds.value = cleared
  if (removal) void replenishAfterRemoval(removal, itemId, context)
}

const submitSearch = (query: FavoriteQuery) => {
  if (multiSelectActive.value) return
  currentKeyword.value = query.keyword ?? ''
  void resetWithPage(1)
}

const retrySearch = () => {
  void resetWithPage(1)
}

const handleRefresh = async (event: CustomEvent) => {
  if (multiSelectActive.value) {
    ;(event.target as HTMLIonRefresherElement).complete()
    return
  }
  const refresher = event.target as HTMLIonRefresherElement
  const context = captureViewContext()
  try {
    if (context.source === 'online') {
      onlineSearchCache.value = null
      errorMessage.value = ''
      const result = await fetchOnlineFavorites(1, context)
      if (!isCurrentViewContext(context)) return
      resultMeta.value = result
      pageCache.value = { 1: result.content }
    } else {
      const result = await fetchOfflineFavorites(1, context)
      if (!isCurrentViewContext(context)) return
      resultMeta.value = result
      pageCache.value = { 1: result.content }
    }
  } catch {
    if (isCurrentViewContext(context) && context.source === 'online') {
      errorMessage.value = '刷新失败'
    }
  } finally {
    refresher.complete()
  }
}

// --- 分页 ---
const appendPage = async (page: number) => {
  if (multiSelectActive.value || loadingNext.value || initialLoading.value || !canLoadNext.value)
    return
  const context = captureViewContext()
  loadingNext.value = true
  try {
    errorMessage.value = ''
    const pageResult = await fetchPage(page, context)
    if (!isCurrentViewContext(context)) return
    resultMeta.value = pageResult
    pageCache.value = { ...pageCache.value, [page]: pageResult.content }
    saveToCache()
    await maybeLoadNextAfterRender()
  } catch (error) {
    if (isCurrentViewContext(context)) {
      errorMessage.value = sanitizeError(error, '加载下一页失败')
    }
  } finally {
    if (isCurrentViewContext(context)) loadingNext.value = false
  }
}

const prependPage = async (page: number) => {
  if (
    multiSelectActive.value ||
    loadingPrevious.value ||
    initialLoading.value ||
    !canLoadPrevious.value
  )
    return
  const context = captureViewContext()

  const contentScrollElement = await resolveScrollElement()
  const anchorEntry = displayItems.value[0]
  const anchorEntryKey = anchorEntry
    ? `${anchorEntry.page}-${anchorEntry.indexInPage}-${anchorEntry.item.id}`
    : null
  const previousAnchorTop = anchorEntryKey
    ? (resultContainerRef.value?.getEntryElement(anchorEntryKey)?.getBoundingClientRect().top ??
      null)
    : null
  const resultRoot = resultContainerRef.value?.getRootElement()
  const previousRootTop = resultRoot?.getBoundingClientRect().top ?? null

  if (!contentScrollElement || !resultRoot) return

  loadingPrevious.value = true
  try {
    errorMessage.value = ''
    const pageResult = await fetchPage(page, context)
    if (!isCurrentViewContext(context)) return
    resultMeta.value = pageResult
    pageCache.value = { [page]: pageResult.content, ...pageCache.value }
    saveToCache()
    await nextTick()
    if (anchorEntryKey && previousAnchorTop !== null) {
      const nextAnchorTop =
        resultContainerRef.value?.getEntryElement(anchorEntryKey)?.getBoundingClientRect().top ??
        null
      if (nextAnchorTop !== null) {
        contentScrollElement.scrollTop += nextAnchorTop - previousAnchorTop
        return
      }
    }
    const nextRootTop = resultRoot.getBoundingClientRect().top
    if (previousRootTop !== null) {
      contentScrollElement.scrollTop += nextRootTop - previousRootTop
    }
  } catch (error) {
    if (isCurrentViewContext(context)) {
      errorMessage.value = sanitizeError(error, '加载上一页失败')
    }
  } finally {
    if (isCurrentViewContext(context)) loadingPrevious.value = false
  }
}

const maybeLoadNextAfterRender = async () => {
  if (!canLoadNext.value || loadingNext.value || initialLoading.value) return
  await nextTick()
  const scrollElement = await resolveScrollElement()
  if (!scrollElement || loadedPageEnd.value === null) return
  const remain = scrollElement.scrollHeight - scrollElement.clientHeight - scrollElement.scrollTop
  if (remain <= NEXT_PAGE_THRESHOLD) {
    void appendPage(loadedPageEnd.value + 1)
  }
}

const handleLoadPrevious = () => {
  if (loadedPageStart.value !== null) {
    void prependPage(loadedPageStart.value - 1)
  }
}

const handleContentScroll = async (event: ScrollCustomEvent) => {
  pageAtTop.value = event.detail.scrollTop <= 2
  if (!canLoadNext.value || loadingNext.value || initialLoading.value) return

  const scrollElement = scrollElementRef.value ?? (await resolveScrollElement())
  if (!scrollElement) return
  const remain = scrollElement.scrollHeight - scrollElement.clientHeight - event.detail.scrollTop
  if (remain <= NEXT_PAGE_THRESHOLD && loadedPageEnd.value !== null) {
    void appendPage(loadedPageEnd.value + 1)
  }
}

// --- 事件处理 ---
const handleItemClick = (item: SearchResultItem) => {
  void router.push({
    path: `/album/${item.id}`,
    query: {
      title: item.title,
      coverUrl: item.coverUrl,
      authors: item.authors.join(','),
    },
  })
}

const scrollToTop = () => {
  void contentRef.value?.$el?.scrollToTop?.(300)
}

const jumpToPage = async () => {
  if (!resultMeta.value) return

  const totalPages = resultMeta.value.totalPages
  const alert = await createAppAlert({
    header: '跳转页码',
    message: `请输入 1 - ${totalPages} 的页码`,
    inputs: [
      {
        name: 'page',
        type: 'number',
        min: 1,
        max: totalPages,
        value: String(resultMeta.value.currentPage),
        placeholder: '页码',
      },
    ],
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '跳转',
        handler: (data: { page?: string }) => {
          const page = Number(data.page)
          if (!Number.isInteger(page) || page < 1 || page > totalPages) return false
          void resetWithPage(page)
          return true
        },
      },
    ],
  })

  await alert.present()
}

const goBack = () => {
  if (window.history.length > 1) {
    router.back()
    return
  }
  void router.push('/home')
}

const getPanelWidth = () => Math.min(window.innerWidth * 0.78, 320)

const openRightMenu = async () => {
  if (leftMenuOpen.value) {
    closeLeftMenu()
  }

  if (isWideLayout.value) {
    widePaneOpen.value = true
    void refreshOnlineFolderData()
    return
  }

  // 两阶段入场动画：先渲染在关闭位置，再 transition 到打开位置
  rightDragProgress.value = 0
  isDraggingRight.value = true
  rightMenuOpen.value = true
  void refreshOnlineFolderData()
  await nextTick()
  const panelEl = sideMenuRef.value?.panelRef
  if (panelEl) void panelEl.offsetHeight // 强制 reflow，确认初始位置已渲染
  rightDragProgress.value = 1
  isDraggingRight.value = false
}

const onSelectOnlineFolder = (folderId: string) => {
  if (multiSelectActive.value) return
  if (multiSelectActive.value) return
  folderSource.value = 'online'
  currentFolderId.value = folderId
  currentKeyword.value = ''
  void resetWithPage(1)
}

const onSelectOfflineFolder = (folderId: string) => {
  if (multiSelectActive.value) return
  if (multiSelectActive.value) return
  folderSource.value = 'offline'
  currentFolderId.value = folderId
  currentKeyword.value = ''
  void resetWithPage(1)
}

// --- 收藏夹管理事件 ---
const busyManagement = ref(false)

// --- 操作进度弹窗 ---
const showProgressModal = ref(false)
const progressTitle = ref('')
const progressCurrent = ref(0)
const progressTotal = ref(0)
const progressCurrentItem = ref('')

const progressPercent = computed(() => {
  if (progressTotal.value <= 0) return 0
  return Math.round((progressCurrent.value / progressTotal.value) * 100)
})

// --- 卡片操作菜单 ---
interface CardMenuState {
  item: SearchResultItem
  anchor: HTMLElement
}

const cardMenu = ref<CardMenuState | null>(null)
const cardMenuActions = computed(() => [
  { id: 'read', label: '阅读', icon: bookOutline },
  { id: 'move', label: '移动', icon: swapHorizontalOutline },
  { id: 'download', label: '下载', icon: downloadOutline },
  { id: 'remove', label: '取消收藏', icon: trashOutline, danger: true },
  { id: 'multi-select', label: '多选', icon: listOutline },
])

const favoriteMultiActions = computed(() => {
  const actions: { id: string; label: string; disabled?: boolean }[] = [
    { id: 'download', label: '下载', disabled: downloadSubmitting.value },
  ]
  if (!(folderSource.value === 'offline' && currentFolderId.value === OFFLINE_ALL_FOLDER_ID))
    actions.push({ id: 'remove', label: '取消收藏' })
  if (currentFolderId.value !== OFFLINE_ALL_FOLDER_ID) actions.push({ id: 'move', label: '移动' })
  return actions
})

function openCardMenu(item: SearchResultItem, event: MouseEvent) {
  const anchor = event.currentTarget as HTMLElement
  if (cardMenu.value?.anchor === anchor) {
    closeCardMenu()
    return
  }
  cardMenu.value = { item, anchor }
}

function closeCardMenu() {
  cardMenu.value = null
}

function handleCardMenuAction(action: string) {
  const item = cardMenu.value?.item
  if (!item) return
  if (action === 'multi-select') {
    closeCardMenu()
    enterMultiSelect(item.id)
    return
  }
  if (action === 'read') void handleCardRead(item)
  else if (action === 'move') void handleCardMove(item)
  else if (action === 'download') void handleCardDownload(item)
  else if (action === 'remove') void handleCardRemove(item)
}

async function prepareFavoriteSelection(invert: boolean) {
  if (multiSelectPreparing.value || multiSelectExecuting.value) return
  const token = ++multiSelectRequestToken
  const context = captureViewContext()
  multiSelectPreparing.value = true
  multiSelectPreparingAction.value = invert ? 'invert' : 'select-all'
  try {
    const first = await fetchPage(1, context)
    if (token !== multiSelectRequestToken) return
    const items = [...first.content]
    for (let page = 2; page <= first.totalPages; page++) {
      items.push(...(await fetchPage(page, context)).content)
      if (token !== multiSelectRequestToken) return
    }
    if (token !== multiSelectRequestToken || !isCurrentViewContext(context)) return
    const ids = [...new Set(items.map((item) => item.id))]
    if (invert) invertMultiItems(ids)
    else selectAllMultiItems(ids)
  } catch {
    if (token === multiSelectRequestToken)
      await showToast('读取完整收藏夹失败，本次选择未生效', 'danger')
  } finally {
    if (token === multiSelectRequestToken) {
      multiSelectPreparing.value = false
      multiSelectPreparingAction.value = null
    }
  }
}

async function executeFavoriteMultiAction(action: string) {
  if (multiSelectExecuting.value || multiSelectPreparing.value) return
  const isDownload = action === 'download'
  if (isDownload && downloadSubmitting.value) return
  const context = captureViewContext()
  const token = ++multiSelectRequestToken
  const selected = [...multiSelectedIds.value]
  const visibleItems = displayItems.value.map(({ item }) => item)
  const itemMap = new Map(visibleItems.map((item) => [item.id, item]))
  if (isDownload) {
    downloadSubmitting.value = true
    // 下载使用本次选择和文件夹快照，补读分页也不占用页面的多选状态。
    exitMultiSelect()
  }
  try {
    if (isDownload) await showToast('批量下载已开始', 'success')
    if (selected.some((id) => !itemMap.has(id))) {
      if (!isDownload) multiSelectPreparing.value = true
      try {
        const first = await fetchPage(1, context)
        if (!isDownload && (token !== multiSelectRequestToken || !isCurrentViewContext(context)))
          return
        const all = [...first.content]
        for (let page = 2; page <= first.totalPages; page++) {
          all.push(...(await fetchPage(page, context)).content)
          if (!isDownload && (token !== multiSelectRequestToken || !isCurrentViewContext(context)))
            return
        }
        for (const item of all) itemMap.set(item.id, item)
      } catch {
        if (isDownload || token === multiSelectRequestToken)
          await showToast('读取所选收藏内容失败，操作未执行', 'danger')
        return
      } finally {
        if (!isDownload && token === multiSelectRequestToken) multiSelectPreparing.value = false
      }
    }
    if (!isDownload && (token !== multiSelectRequestToken || !multiSelectActive.value)) return
    const items = selected
      .map((id) => itemMap.get(id))
      .filter((item): item is SearchResultItem => !!item)
    if (action === 'move') {
      const isOnline = context.source === 'online'
      const folders = isOnline
        ? Object.entries(onlineFolderMap.value)
            .filter(([id]) => id !== context.folderId)
            .map(([id, name]) => ({ id, name }))
        : OfflineFavoriteService.getFolders().filter((folder) => folder.id !== context.folderId)
      if (!folders.length) {
        await showToast('没有其他收藏夹', 'medium')
        return
      }
      const alert = await createAppAlert({
        header: '移动到',
        inputs: folders.map((folder) => ({
          type: 'radio' as const,
          label: folder.name,
          value: folder.id,
        })),
        buttons: [
          { text: '取消', role: 'cancel' },
          {
            text: '确定',
            handler: (targetId: string) => {
              if (targetId && token === multiSelectRequestToken && multiSelectActive.value)
                void performMultiFavoriteAction('move', items, context, targetId)
            },
          },
        ],
      })
      await alert.present()
      return
    }
    await performMultiFavoriteAction(action, items, context)
  } finally {
    if (isDownload) downloadSubmitting.value = false
  }
}

async function performMultiFavoriteAction(
  action: string,
  items: SearchResultItem[],
  context: FavoriteViewContext,
  targetFolderId?: string,
) {
  const isDownload = action === 'download'
  if (!isDownload) {
    multiSelectExecuting.value = true
    progressTitle.value = action === 'move' ? '批量移动收藏' : '批量取消收藏'
    progressCurrent.value = 0
    progressTotal.value = items.length
    showProgressModal.value = true
  }
  let succeeded = 0
  let failed = 0
  const backupKey = `multi-favorite-move-${Date.now()}`
  let backupRetained = false
  try {
    if (action === 'move' && context.source === 'offline') {
      try {
        const result = await JmcomicService.saveOfflineBackup(backupKey, items)
        if (!result.success) throw new Error('移动备份未保存')
      } catch {
        await showToast('移动前备份失败，未执行移动', 'danger')
        return
      }
    }
    for (const item of items) {
      if (!isDownload) progressCurrentItem.value = item.title
      try {
        if (action === 'remove') {
          if (context.source === 'online') {
            const result = await JmcomicService.toggleAlbumFavorite(item.id, context.folderId)
            if (!result.success) throw new Error('取消收藏失败')
          } else {
            const result = await JmcomicService.removeOfflineFavorite(context.folderId, item.id)
            if (!result.success) throw new Error('取消收藏失败')
          }
        } else if (action === 'move' && targetFolderId) {
          if (context.source === 'online') {
            if (targetFolderId === '0') {
              const removed = await JmcomicService.toggleAlbumFavorite(item.id, context.folderId)
              if (!removed.success) throw new Error('移出源收藏夹失败')
              const added = await JmcomicService.toggleAlbumFavorite(item.id, '0')
              if (!added.success) throw new Error('加入默认收藏夹失败')
            } else {
              const result = await JmcomicService.manageFavoriteFolder(
                'move',
                targetFolderId,
                '',
                item.id,
              )
              if (result.status !== 'ok') throw new Error(result.msg || '移动失败')
            }
          } else {
            const removed = await JmcomicService.removeOfflineFavorite(context.folderId, item.id)
            if (!removed.success) throw new Error('移出源收藏夹失败')
            const added = await JmcomicService.addOfflineFavorite(targetFolderId, item)
            if (!added.success) throw new Error('加入目标收藏夹失败')
          }
        } else if (action === 'download') {
          const photo = await JmcomicService.getPhoto(item.id)
          const taskId = `${item.id}_${photo.id}`
          if (
            OfflineDownloadService.getAll().some(
              (task) => task.taskId === taskId && task.status !== 'failed',
            )
          )
            throw new Error('章节已在下载队列中')
          const result = await JmcomicService.downloadChapter(
            item.id,
            photo.id,
            item.title,
            photo.title,
            item.coverUrl,
          )
          if (!result.taskId) throw new Error('下载任务未提交')
          OfflineDownloadService.addTask({
            taskId: result.taskId,
            albumId: item.id,
            chapterId: photo.id,
            albumTitle: item.title,
            chapterTitle: photo.title,
            coverUrl: item.coverUrl,
            isSingleEpisode: photo.isSingleEpisode,
            totalPages: 0,
            downloadedPages: 0,
            status: 'queued',
            createdAt: Date.now(),
          })
        }
        succeeded++
      } catch {
        failed++
      }
      if (!isDownload) progressCurrent.value++
    }
    if (isDownload) {
      if (failed) {
        await showToast(`已加入下载队列：成功 ${succeeded} 项，失败 ${failed} 项`, 'medium')
      }
      return
    }
    if (action === 'move' && context.source === 'offline' && failed === 0) {
      try {
        const result = await JmcomicService.deleteOfflineBackup(backupKey)
        backupRetained = !result.success
      } catch {
        backupRetained = true
      }
    }
    exitMultiSelect()
    await resetWithPage(1)
    if (action === 'move' && context.source === 'offline' && failed > 0)
      await showToast(`移动部分失败，选中项备份已保留（${backupKey}）`, 'medium')
    if (backupRetained) await showToast(`移动已完成，但临时备份未能删除：${backupKey}`, 'medium')
    await showToast(
      `操作完成：成功 ${succeeded} 项，失败 ${failed} 项`,
      failed ? 'medium' : 'success',
    )
  } finally {
    if (!isDownload) {
      showProgressModal.value = false
      multiSelectExecuting.value = false
      exitMultiSelect()
    }
  }
}

// 组件卸载时清理
onBeforeUnmount(() => {
  favoriteUnmounted = true
  downloadStatusRequest++
  downloadProgressHandle?.remove()
  stopPageResizeObserver()
})

// --- 卡片操作：阅读 ---
async function handleCardRead(item: SearchResultItem) {
  closeCardMenu()
  try {
    const photo = await JmcomicService.getPhoto(item.id)
    await router.push({
      path: `/album/${item.id}/read/${photo.id}`,
      query: { title: item.title, coverUrl: item.coverUrl, total: String(photo.images.length) },
    })
  } catch {
    await showToast('获取章节失败', 'danger')
  }
}

// --- 卡片操作：移动 ---
async function handleCardMove(item: SearchResultItem) {
  closeCardMenu()
  const context = captureViewContext()
  if (context.folderId === OFFLINE_ALL_FOLDER_ID) {
    await showToast('全部视图不支持移动，请进入具体文件夹操作', 'medium')
    return
  }
  const isOnline = folderSource.value === 'online'
  let folders: { id: string; name: string }[]

  if (isOnline) {
    folders = Object.entries(onlineFolderMap.value)
      .filter(([id]) => id !== context.folderId)
      .map(([id, name]) => ({ id, name }))
  } else {
    folders = OfflineFavoriteService.getFolders().filter((f) => f.id !== context.folderId)
  }

  if (folders.length === 0) {
    await showToast('没有其他收藏夹', 'medium')
    return
  }

  const alert = await createAppAlert({
    header: '移动到',
    inputs: folders.map((f) => ({
      type: 'radio' as const,
      label: f.name,
      value: f.id,
    })),
    buttons: [
      { text: '取消', role: 'cancel' as const },
      {
        text: '确定',
        handler: async (data: string) => {
          if (!data) return
          await alert.dismiss()
          void performCardMove(item, context, isOnline, data)
        },
      },
    ],
  })
  await alert.present()
}

async function performCardMove(
  item: SearchResultItem,
  context: FavoriteViewContext,
  isOnline: boolean,
  targetFolderId: string,
) {
  if (isOnline) {
    let sourceRemoved = false
    try {
      if (targetFolderId === '0') {
        await JmcomicService.toggleAlbumFavorite(item.id, context.folderId)
        sourceRemoved = true
        await JmcomicService.toggleAlbumFavorite(item.id, '0')
      } else {
        await JmcomicService.manageFavoriteFolder('move', targetFolderId, '', item.id)
      }
      invalidateFavoriteFolders()
      void refreshOnlineFolderData()
      if (context.folderId !== '0') {
        await animateRemoveFromView(item.id, context)
      }
      await showToast('已移动', 'success')
    } catch {
      if (sourceRemoved) {
        invalidateFavoriteFolders()
        void refreshOnlineFolderData()
        if (isCurrentViewContext(context)) void resetWithPage(1)
      }
      await showToast('移动失败', 'danger')
    }
  } else {
    let sourceRemoved = false
    try {
      await OfflineFavoriteService.removeItem(context.folderId, item.id)
      sourceRemoved = true
      await OfflineFavoriteService.addItem(targetFolderId, item)
      await animateRemoveFromView(item.id, context)
      await showToast('已移动', 'success')
    } catch {
      if (sourceRemoved && isCurrentViewContext(context)) void resetWithPage(1)
      await showToast('移动失败', 'danger')
    }
  }
}

// --- 卡片操作：下载 ---
async function handleCardDownload(item: SearchResultItem) {
  closeCardMenu()
  try {
    const photo = await JmcomicService.getPhoto(item.id)
    const taskId = `${item.id}_${photo.id}`
    const existing = OfflineDownloadService.getAll().find(
      (t) => t.taskId === taskId && t.status !== 'failed',
    )
    if (existing) {
      await showToast('该章节已在下载队列中', 'medium')
      return
    }
    await JmcomicService.downloadChapter(item.id, photo.id, item.title, photo.title, item.coverUrl)
    OfflineDownloadService.addTask({
      taskId,
      albumId: item.id,
      chapterId: photo.id,
      albumTitle: item.title,
      chapterTitle: photo.title,
      coverUrl: item.coverUrl,
      isSingleEpisode: photo.isSingleEpisode,
      totalPages: 0,
      downloadedPages: 0,
      status: 'queued',
      createdAt: Date.now(),
    })
    await showToast('已加入下载队列', 'success')
  } catch {
    await showToast('获取章节失败', 'danger')
  }
}

// --- 卡片操作：取消收藏 ---
async function handleCardRemove(item: SearchResultItem) {
  closeCardMenu()
  const context = captureViewContext()
  if (context.folderId === OFFLINE_ALL_FOLDER_ID) {
    await showToast('全部视图不支持移除，请进入具体文件夹操作', 'medium')
    return
  }
  const isOnline = folderSource.value === 'online'
  const alert = await createAppAlert({
    header: '取消收藏',
    message: `确定将「${item.title}」从收藏夹移除？`,
    buttons: [
      { text: '取消', role: 'cancel' as const },
      {
        text: '移除',
        role: 'destructive' as const,
        cssClass: 'danger-alert',
        handler: async () => {
          await alert.dismiss()
          void performCardRemove(item, context, isOnline)
        },
      },
    ],
  })
  await alert.present()
}

async function performCardRemove(
  item: SearchResultItem,
  context: FavoriteViewContext,
  isOnline: boolean,
) {
  if (isOnline) {
    try {
      await JmcomicService.toggleAlbumFavorite(item.id, context.folderId)
      invalidateFavoriteFolders()
      void refreshOnlineFolderData()
      await animateRemoveFromView(item.id, context)
      await showToast('已取消收藏', 'success')
    } catch {
      await showToast('操作失败', 'danger')
    }
  } else {
    try {
      await OfflineFavoriteService.removeItem(context.folderId, item.id)
      await animateRemoveFromView(item.id, context)
      await showToast('已取消收藏', 'success')
    } catch {
      await showToast('操作失败', 'danger')
    }
  }
}

const onAddFolder = async (source: 'online' | 'offline') => {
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
            await alert.dismiss()
            try {
              const r = await JmcomicService.manageFavoriteFolder('add', '0', name, '')
              if (r.status === 'ok') {
                await refreshOnlineFolderList()
                await showToast('收藏夹已创建', 'success')
              } else {
                await showToast(r.msg || '创建失败', 'danger')
              }
            } catch {
              await showToast('创建失败', 'danger')
            }
          } else {
            await OfflineFavoriteService.createFolder(name)
            await showToast('收藏夹已创建', 'success')
          }
        },
      },
    ],
  })
  await alert.present()
}

const onRenameFolder = async (payload: {
  folderId: string
  folderName: string
  isOnline: boolean
}) => {
  const alert = await createAppAlert({
    header: '重命名收藏夹',
    inputs: [{ name: 'name', type: 'text', placeholder: '新名称', value: payload.folderName }],
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '确定',
        handler: async (data) => {
          const name = data?.name?.trim()
          if (!name || name === payload.folderName) return
          if (payload.isOnline) {
            await alert.dismiss()
            try {
              const r = await JmcomicService.manageFavoriteFolder(
                'edit',
                payload.folderId,
                name,
                '',
              )
              if (r.status === 'ok') {
                await refreshOnlineFolderList()
                await showToast('已重命名', 'success')
              } else {
                await showToast(r.msg || '重命名失败', 'danger')
              }
            } catch {
              await showToast('重命名失败', 'danger')
            }
          } else {
            await OfflineFavoriteService.renameFolder(payload.folderId, name)
            await showToast('已重命名', 'success')
          }
        },
      },
    ],
  })
  await alert.present()
}

const onDeleteFolder = async (payload: {
  folderId: string
  folderName: string
  isOnline: boolean
}) => {
  const alert = await createAppAlert({
    header: '删除收藏夹',
    message: `确定删除「${payload.folderName}」吗？此操作不可撤销。`,
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '删除',
        role: 'destructive',
        cssClass: 'danger-alert',
        handler: async () => {
          if (payload.isOnline) {
            try {
              await alert.dismiss()
              const r = await JmcomicService.manageFavoriteFolder('del', payload.folderId, '', '')
              if (r.status === 'ok') {
                if (folderSource.value === 'online' && currentFolderId.value === payload.folderId) {
                  currentFolderId.value = '0'
                  void resetWithPage(1)
                }
                await refreshOnlineFolderList()
                await showToast('已删除', 'success')
              } else {
                await showToast(r.msg || '删除失败', 'danger')
              }
            } catch {
              await showToast('删除失败', 'danger')
            }
          } else {
            await OfflineFavoriteService.deleteFolder(payload.folderId)
            if (folderSource.value === 'offline' && currentFolderId.value === payload.folderId) {
              const folders = OfflineFavoriteService.getFolders()
              currentFolderId.value = folders[0]?.id ?? 'default'
            }
            void resetWithPage(1)
            await showToast('已删除', 'success')
          }
        },
      },
    ],
  })
  await alert.present()
}

const onCopyFolder = async (payload: {
  folderId: string
  folderName: string
  isOnline: boolean
}) => {
  if (busyManagement.value) {
    await showToast('操作进行中，请稍候', 'medium')
    return
  }

  if (payload.isOnline) {
    // 在线 → 离线：读取在线源夹全部项，写入本地离线文件夹
    const alert = await createAppAlert({
      header: '复制到离线收藏夹',
      message: '将在线收藏夹内容复制到本地离线文件夹，确定吗？',
      inputs: [
        {
          name: 'name',
          type: 'text',
          placeholder: '新文件夹名称',
          value: `${payload.folderName} (副本)`,
        },
      ],
      buttons: [
        { text: '取消', role: 'cancel' },
        {
          text: '确定',
          handler: async (data) => {
            const name = data?.name?.trim()
            if (!name) return
            await alert.dismiss()
            busyManagement.value = true
            showProgressModal.value = true
            progressTitle.value = '正在复制到离线'
            progressCurrent.value = 0
            progressTotal.value = 0
            progressCurrentItem.value = ''
            try {
              const items: SearchResultItem[] = []
              let page = 1
              let totalPages = 1
              while (page <= totalPages) {
                const r = await JmcomicService.favorites({ folderId: payload.folderId, page })
                r.content.forEach((item) => items.push(item))
                if (progressTotal.value === 0) progressTotal.value = r.totalItems
                totalPages = r.totalPages
                page++
                progressCurrent.value = items.length
                if (items.length > 0) progressCurrentItem.value = items[items.length - 1].title
              }
              const newId = await OfflineFavoriteService.createFolder(name)
              if (items.length > 0) {
                await OfflineFavoriteService.addItems(newId, items)
              }
              await showToast(`已复制 ${items.length} 个本子到离线`, 'success')
            } catch {
              await showToast('复制失败', 'danger')
            }
            showProgressModal.value = false
            busyManagement.value = false
          },
        },
      ],
    })
    await alert.present()
  } else {
    // 离线子夹：离线副本 或 同步到在线
    const alert = await createAppAlert({
      header: '复制收藏夹',
      inputs: [
        {
          name: 'name',
          type: 'text',
          placeholder: '新文件夹名称',
          value: `${payload.folderName} (副本)`,
        },
        {
          name: 'target',
          type: 'radio',
          label: '离线副本',
          value: 'offline',
          checked: true,
        },
        {
          name: 'target',
          type: 'radio',
          label: '同步到在线',
          value: 'online',
        },
      ],
      buttons: [
        { text: '取消', role: 'cancel' },
        {
          text: '确定',
          handler: async (data: string | Record<string, string>) => {
            const form = typeof data === 'string' ? { target: data } : data || {}
            const name = (form.name ?? '').trim()
            if (!name) return
            await alert.dismiss()
            busyManagement.value = true

            if (form.target === 'online') {
              // 离线 → 在线
              try {
                const items =
                  payload.folderId === OFFLINE_ALL_FOLDER_ID
                    ? await OfflineFavoriteService.getAllItemsMerged()
                    : await OfflineFavoriteService.getAllItems(payload.folderId)
                if (items.length === 0) {
                  await showToast('源文件夹为空', 'medium')
                  busyManagement.value = false
                  return
                }
                // 1. 创建在线文件夹
                const createResult = await JmcomicService.manageFavoriteFolder('add', '0', name, '')
                if (createResult.status !== 'ok') {
                  await showToast('创建在线文件夹失败', 'danger')
                  busyManagement.value = false
                  return
                }
                await refreshOnlineFolderList()
                const newFolderId = Object.entries(onlineFolderMap.value).find(
                  ([, fName]) => fName === name,
                )?.[0]
                if (!newFolderId) {
                  await showToast('创建成功但无法定位新文件夹', 'danger')
                  busyManagement.value = false
                  return
                }
                // 2. 获取在线已收藏 ID 集合（分页遍历"全部"）
                const favoritedIds = new Set<string>()
                let fp = 1
                let ftp = 1
                while (fp <= ftp) {
                  const r = await JmcomicService.favorites({ folderId: '0', page: fp })
                  r.content.forEach((item) => favoritedIds.add(item.id))
                  ftp = r.totalPages
                  fp++
                }
                // 3. 逐项处理（收集失败项）
                showProgressModal.value = true
                progressTitle.value = '正在同步到在线'
                progressTotal.value = items.length
                progressCurrent.value = 0
                progressCurrentItem.value = ''
                let ok = 0
                const failed: string[] = []
                for (const item of items) {
                  try {
                    if (!favoritedIds.has(item.id)) {
                      await JmcomicService.toggleAlbumFavorite(item.id, '0')
                    }
                    await JmcomicService.manageFavoriteFolder('move', newFolderId, '', item.id)
                    ok++
                  } catch {
                    failed.push(item.title || item.id)
                  }
                  progressCurrent.value = ok + failed.length
                  progressCurrentItem.value = item.title || item.id
                }
                showProgressModal.value = false
                if (failed.length > 0) {
                  await showToast(
                    `已同步 ${ok}/${items.length} 个，失败 ${failed.length} 项：${failed.slice(0, 3).join('、')}${failed.length > 3 ? ' 等' : ''}`,
                    'medium',
                  )
                } else {
                  await showToast(`已同步 ${ok} 个本子到在线`, 'success')
                }
              } catch {
                showProgressModal.value = false
                await showToast('同步失败', 'danger')
              }
            } else {
              // 离线 → 离线
              let newId: string
              if (payload.folderId === OFFLINE_ALL_FOLDER_ID) {
                const items = await OfflineFavoriteService.getAllItemsMerged()
                newId = await OfflineFavoriteService.createFolder(name)
                if (items.length > 0) {
                  await OfflineFavoriteService.addItems(newId, items)
                }
              } else {
                newId = await OfflineFavoriteService.copyFolder(payload.folderId, name)
              }
              await showToast('已复制', 'success')
              if (folderSource.value === 'offline' && currentFolderId.value === payload.folderId) {
                currentFolderId.value = newId
                void resetWithPage(1)
              }
            }
            busyManagement.value = false
          },
        },
      ],
    })
    await alert.present()
  }
}

const onMoveFolder = async (payload: {
  folderId: string
  folderName: string
  isOnline: boolean
}) => {
  if (busyManagement.value) {
    await showToast('操作进行中，请稍候', 'medium')
    return
  }

  if (payload.isOnline) {
    // 在线 → 在线：选择目标文件夹 → 备份 → 逐项移动 → 验证
    const targets = Object.entries(onlineFolderMap.value)
      .filter(([id]) => id !== payload.folderId)
      .map(([id, name]) => ({ id, name }))

    if (targets.length === 0) {
      await showToast('没有其他在线收藏夹', 'medium')
      return
    }

    const alert = await createAppAlert({
      header: '移动到',
      message: `将「${payload.folderName}」的全部本子移动到：`,
      inputs: targets.map((t) => ({
        type: 'radio' as const,
        label: t.name,
        value: t.id,
      })),
      buttons: [
        { text: '取消', role: 'cancel' },
        {
          text: '确定',
          handler: async (targetId: string) => {
            if (!targetId) return
            await alert.dismiss()
            busyManagement.value = true

            try {
              // 1. 读取源夹全部项并本地备份
              const fullItems: SearchResultItem[] = []
              let page = 1
              let totalPages = 1
              while (page <= totalPages) {
                const r = await JmcomicService.favorites({ folderId: payload.folderId, page })
                r.content.forEach((item) => fullItems.push(item))
                totalPages = r.totalPages
                page++
              }

              const backupKey = `move_${payload.folderId}_${Date.now()}`
              await OfflineFavoriteService.saveBackup(backupKey, fullItems)

              // 2. 并发移动（concurrency=3, delay=200ms）
              showProgressModal.value = true
              progressTitle.value = '正在移动'
              progressTotal.value = fullItems.length
              progressCurrent.value = 0
              progressCurrentItem.value = ''

              const concurrency = 3
              const delayMs = 200
              let cursor = 0
              let moved = 0

              const moveToAll = targetId === '0'

              const worker = async () => {
                while (cursor < fullItems.length) {
                  const i = cursor++
                  try {
                    if (moveToAll) {
                      await JmcomicService.toggleAlbumFavorite(fullItems[i].id, payload.folderId)
                      await JmcomicService.toggleAlbumFavorite(fullItems[i].id, '0')
                    } else {
                      await JmcomicService.manageFavoriteFolder(
                        'move',
                        targetId,
                        '',
                        fullItems[i].id,
                      )
                    }
                    moved++
                    progressCurrent.value = moved
                    progressCurrentItem.value = fullItems[i].title || fullItems[i].id
                  } catch {
                    /* skip */
                    progressCurrent.value++
                  }
                  if (delayMs > 0 && cursor < fullItems.length) {
                    await new Promise((r) => setTimeout(r, delayMs))
                  }
                }
              }

              const workerCount = Math.min(concurrency, fullItems.length)
              await Promise.all(Array.from({ length: workerCount }, () => worker()))
              showProgressModal.value = false

              // 3. 验证
              if (moved === fullItems.length) {
                await OfflineFavoriteService.deleteBackup(backupKey)
                await refreshOnlineFolderList()
                await showToast(`已移动 ${moved} 个本子`, 'success')
                void resetWithPage(1)
              } else {
                await showToast(
                  `已移动 ${moved}/${fullItems.length} 个本子（备份已保留）`,
                  'medium',
                )
                await refreshOnlineFolderList()
                void resetWithPage(1)
              }
            } catch (e) {
              showProgressModal.value = false
              await showToast('移动失败，可通过备份恢复', 'danger')
            }
            busyManagement.value = false
          },
        },
      ],
    })
    await alert.present()
  } else {
    // 离线 → 离线：选择目标文件夹 → 移动全部项
    const targets = OfflineFavoriteService.getFolders().filter(
      (f) => f.id !== payload.folderId && f.id !== OFFLINE_ALL_FOLDER_ID,
    )

    if (targets.length === 0) {
      await showToast('没有其他离线收藏夹', 'medium')
      return
    }

    const alert = await createAppAlert({
      header: '移动到',
      message: `将「${payload.folderName}」的全部本子移动到：`,
      inputs: targets.map((t) => ({
        type: 'radio' as const,
        label: t.name,
        value: t.id,
      })),
      buttons: [
        { text: '取消', role: 'cancel' },
        {
          text: '确定',
          handler: async (targetId: string) => {
            if (!targetId) return
            await alert.dismiss()
            busyManagement.value = true
            if (payload.folderId === OFFLINE_ALL_FOLDER_ID) {
              await OfflineFavoriteService.mergeAllToFolder(targetId)
            } else {
              await OfflineFavoriteService.moveAllItems(payload.folderId, targetId)
            }
            await showToast('已移动', 'success')
            if (folderSource.value === 'offline' && currentFolderId.value === payload.folderId) {
              currentFolderId.value = targetId
              void resetWithPage(1)
            }
            busyManagement.value = false
          },
        },
      ],
    })
    await alert.present()
  }
}

const onExportFolder = async (payload: {
  folderId: string
  folderName: string
  isOnline: boolean
}) => {
  if (busyManagement.value) {
    await showToast('操作进行中，请稍候', 'medium')
    return
  }
  busyManagement.value = true
  const template = ExportFormatService.getExportFormat()

  try {
    let items: SearchResultItem[]
    if (payload.isOnline) {
      items = []
      let page = 1
      let totalPages = 1
      while (page <= totalPages) {
        const r = await JmcomicService.favorites({ folderId: payload.folderId, page })
        items.push(...r.content)
        await new Promise((r) => setTimeout(r, 100))
        totalPages = r.totalPages
        page++
      }
    } else if (payload.folderId === OFFLINE_ALL_FOLDER_ID) {
      items = await OfflineFavoriteService.getAllItemsMerged()
    } else {
      items = await OfflineFavoriteService.getAllItems(payload.folderId)
    }

    if (items.length === 0) {
      await showToast('该文件夹没有内容', 'medium')
      return
    }

    const text = items
      .map((item) => ExportFormatService.renderExportFormat(template, item))
      .join('\n')

    try {
      await navigator.clipboard.writeText(text)
      await showToast(`已复制 ${items.length} 条到剪贴板`, 'success')
    } catch {
      // clipboard 不可用，用 alert 展示
      const alert = await createAppAlert({
        header: '导出结果',
        message: `共 ${items.length} 条，请手动复制：`,
        inputs: [{ name: 'text', type: 'textarea', value: text }],
        buttons: [{ text: '关闭', role: 'cancel' }],
      })
      await alert.present()
    }
  } catch (e) {
    await showToast('导出失败', 'danger')
  } finally {
    busyManagement.value = false
  }
}

async function refreshOnlineFolderList() {
  invalidateFavoriteFolders()
  await refreshOnlineFolderData()
}

// --- 初始化 ---
async function refreshOnlineFolderData() {
  if (!isLoggedIn.value) {
    clearFavoriteFolders()
    return
  }
  await refreshFavoriteFolders(accountId.value)
}

const initOnlineFolders = async () => {
  await OfflineFavoriteService.ensureInit()
  if (!isLoggedIn.value) {
    clearFavoriteFolders()
    folderSource.value = 'offline'
    const offlineFolders = OfflineFavoriteService.getFolders()
    if (offlineFolders.length > 0) {
      currentFolderId.value = offlineFolders[0].id
      void resetWithPage(1)
    } else {
      currentFolderId.value = OFFLINE_ALL_FOLDER_ID
    }
    return
  }

  const hasCached = restoreFromCache()
  if (!hasCached) initialLoading.value = true

  if (!hasCached) {
    folderSource.value = 'online'
    currentFolderId.value = '0'
    void resetWithPage(1)
  } else {
    void silentRefresh()
  }

  await refreshOnlineFolderData()
  if (!hasCached && !onlineFolderHasSuccessfulData.value && !resultMeta.value) {
    folderSource.value = 'offline'
    const offlineFolders = OfflineFavoriteService.getFolders()
    if (offlineFolders.length > 0) {
      currentFolderId.value = offlineFolders[0].id
      void resetWithPage(1)
    } else {
      currentFolderId.value = OFFLINE_ALL_FOLDER_ID
      initialLoading.value = false
    }
  }
}

// --- 手势（仅关闭） ---
let menuCloseGesture: Gesture | undefined

let closeStartProgress = 0

const setupCloseGesture = () => {
  menuCloseGesture?.destroy()
  menuCloseGesture = undefined

  const panelEl = sideMenuRef.value?.panelRef as HTMLElement | undefined
  if (!panelEl) return

  menuCloseGesture = createGesture({
    el: panelEl,
    gestureName: 'fav-menu-close',
    gesturePriority: 31,
    threshold: 0,
    canStart: () => rightMenuOpen.value && !isDraggingRight.value,
    onStart: () => {
      isDraggingRight.value = true
      closeStartProgress = rightDragProgress.value || 1
    },
    onMove: (detail) => {
      const pw = getPanelWidth()
      const progress = Math.max(0, Math.min(1, closeStartProgress - detail.deltaX / pw))
      rightDragProgress.value = progress
    },
    onEnd: (detail) => {
      isDraggingRight.value = false
      const velocity = detail.velocityX
      let snapOpen: boolean
      if (velocity > 0.3) {
        snapOpen = false // 向右快速划动 → 关闭
      } else if (velocity < -0.3) {
        snapOpen = true // 向左快速划动 → 保持打开
      } else {
        snapOpen = rightDragProgress.value >= 0.75 // 拖动超过 25% 则关闭
      }
      if (snapOpen) {
        rightDragProgress.value = 1
      } else {
        isSnappingClosed.value = true
        rightDragProgress.value = 0
        setTimeout(() => {
          rightMenuOpen.value = false
          isSnappingClosed.value = false
        }, 260)
      }
    },
  })
  menuCloseGesture.enable(true)
}

const resetOverlayMenuState = () => {
  menuCloseGesture?.destroy()
  menuCloseGesture = undefined
  rightMenuOpen.value = false
  isDraggingRight.value = false
  isSnappingClosed.value = false
  rightDragProgress.value = 0
}

// 宽屏 pane 与窄屏 overlay 不共享打开状态，跨越断点时始终从当前模式的默认状态开始。
watch(isWideLayout, (wide) => {
  widePaneOpen.value = wide
  resetOverlayMenuState()
})

// 右侧菜单打开时建立关闭手势，关闭时销毁；每次实际打开都后台刷新共享列表。
watch(rightMenuOpen, (open) => {
  if (open) {
    nextTick(() => setupCloseGesture())
  } else {
    menuCloseGesture?.destroy()
    menuCloseGesture = undefined
  }
})

watch(widePaneOpen, (open) => {
  if (open) void refreshOnlineFolderData()
})

const handleLogout = () => {
  clearFavoriteFolders()
  clearFavoritePageCache()
  queryGeneration += 1
  onlineSearchCache.value = null
  folderSource.value = 'offline'
  currentKeyword.value = ''

  const folders = OfflineFavoriteService.getFolders()
  if (folders.length > 0) {
    currentFolderId.value = folders[0].id
    void resetWithPage(1)
    return
  }

  currentFolderId.value = OFFLINE_ALL_FOLDER_ID
  resultMeta.value = null
  pageCache.value = {}
  initialLoading.value = false
  loadingPrevious.value = false
  loadingNext.value = false
  errorMessage.value = ''
  pageAtTop.value = true
}

// 登录态从未登录变为已登录时自动切换到在线收藏夹
watch([isLoggedIn, accountId], ([loggedIn, currentAccount], [wasLoggedIn, previousAccount]) => {
  if (loggedIn && (!wasLoggedIn || currentAccount !== previousAccount)) {
    initialLoading.value = true
    folderSource.value = 'online'
    currentFolderId.value = '0'
    void resetWithPage(1)
    invalidateFavoriteFolders()
    void refreshOnlineFolderData()
  } else if (!loggedIn && wasLoggedIn) {
    handleLogout()
  }
})

onMounted(async () => {
  startPageResizeObserver()
  void initOnlineFolders()
  nextTick(() => {
    void resolveScrollElement()
  })
  const handle = await JmcomicService.addDownloadProgressListener((data) => {
    if (
      ['completed', 'failed', 'cancelled'].includes(data.status) &&
      displayItems.value.some((entry) => entry.item.id === data.albumId)
    ) {
      void refreshDownloadStatuses()
    }
  })
  if (favoriteUnmounted) void handle.remove()
  else downloadProgressHandle = handle
})

// --- keepAlive 状态保存 ---
const savedScrollTop = ref(0)

onDeactivated(() => {
  exitMultiSelect()
  savedScrollTop.value = scrollElementRef.value?.scrollTop ?? 0
  stopPageResizeObserver()
  menuCloseGesture?.destroy()
  menuCloseGesture = undefined
  widePaneOpen.value = false
  rightMenuOpen.value = false
  isDraggingRight.value = false
  isSnappingClosed.value = false
  rightDragProgress.value = 0
})

onActivated(async () => {
  await nextTick()
  startPageResizeObserver()
  void refreshDownloadStatuses()
  void refreshOnlineFolderData()
  if (cachedState.value?.stale && resultMeta.value) void silentRefresh()
  if (isWideLayout.value) {
    widePaneOpen.value = true
  }
  const scrollEl = scrollElementRef.value ?? (await resolveScrollElement())
  if (scrollEl && savedScrollTop.value > 0) {
    scrollEl.scrollTop = savedScrollTop.value
  }
})
</script>

<style scoped>
.favorite-page-layout {
  --favorite-pane-width: 280px;
  display: flex;
  flex: 1 1 auto;
  width: 100%;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.favorite-page-layout > ion-content {
  flex: 1 1 auto;
  min-width: 0;
  min-height: 0;
}

.favorite-page-top {
  --desktop-page-max-width: 1000px;
  padding: calc(var(--ion-safe-area-top) + 2px) 14px 0;
  box-sizing: border-box;
  width: 100%;
  max-width: 1000px;
  margin: 0 auto;
}

.favorite-page-toolbar {
  display: flex;
  align-items: start;
  gap: 10px;
}

.favorite-page-toolbar > :deep(.menu-toggle-btn) {
  flex: 0 0 auto;
}

.favorite-page-toolbar.pinned {
  position: sticky;
  top: 0;
  z-index: 8;
  padding-bottom: 10px;
  background: linear-gradient(180deg, var(--jq-surface-toolbar-pinned) 0%, var(--jq-surface-toolbar-pinned) 78%, var(--jq-surface-toolbar-fade) 100%);
}

.toolbar-favorite {
  flex: 1 1 auto;
  min-width: 0;
}

.toolbar-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
}

.toolbar-row > :first-child {
  flex: 1;
  min-width: 0;
}

.folders-toggle-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 40px;
  height: 40px;
  border: 0;
  border-radius: 16px;
  background: var(--jq-surface-chip);
  color: var(--jq-action-menu-toggle-text);
  font-size: 20px;
  box-shadow: -1px 5px 5px 0 var(--jq-shadow-toolbar-subtle);
  cursor: pointer;
}

.folders-toggle-btn:active {
  transform: scale(0.94);
}

.folders-toggle-btn:focus-visible {
  outline: 3px solid var(--jq-focus-ring-soft);
  outline-offset: 2px;
}

.current-folder-label {
  margin-top: 6px;
  padding: 2px 10px;
  font-size: 11px;
  color: var(--jq-text-label);
  background: var(--jq-surface-tag);
  border-radius: 999px;
  display: inline-block;
}

/* 卡片更多操作按钮 */
.card-more-btn {
  position: absolute;
  right: 2px;
  top: 50%;
  transform: translateY(-50%);
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--jq-action-label);
  font-size: 18px;
  cursor: pointer;
}

.card-more-btn:active,
.card-more-btn.active {
  background: var(--jq-action-menu-active-bg);
  color: var(--jq-action-emphasis-text);
}

/* --- 操作进度弹窗 --- */
.progress-overlay {
  position: fixed;
  inset: 0;
  background: var(--jq-backdrop-dialog);
  z-index: 9999;
  display: flex;
  align-items: center;
  justify-content: center;
}

.progress-dialog {
  background: var(--jq-surface-panel);
  border-radius: 16px;
  padding: 32px 28px 24px;
  width: 300px;
  text-align: center;
  box-shadow: 0 8px 30px var(--jq-shadow-dialog);
}

.progress-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--jq-text-heading);
  margin-bottom: 20px;
}

.progress-bar {
  height: 8px;
  background: var(--jq-progress-track);
  border-radius: 4px;
  overflow: hidden;
}

.progress-fill {
  height: 100%;
  background: linear-gradient(135deg, var(--jq-progress-fill-start), var(--jq-progress-fill-end));
  border-radius: 4px;
  transition: width 0.25s ease;
}

.progress-percent {
  font-size: 28px;
  font-weight: 700;
  color: var(--jq-progress-accent);
  margin: 12px 0 8px;
}

.progress-count {
  font-size: 13px;
  color: var(--jq-text-secondary);
  margin-bottom: 4px;
}

.progress-file {
  font-size: 11px;
  color: var(--jq-text-placeholder);
  margin-bottom: 16px;
  word-break: break-all;
  max-height: 32px;
  overflow: hidden;
}

.progress-warning {
  font-size: 12px;
  color: var(--jq-status-progress-warning);
  margin-top: 8px;
}
.multi-select-overlay {
  --desktop-page-max-width: 1000px;
  position: fixed;
  inset: 0;
  z-index: 30;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: space-between;
  pointer-events: none;
}
.multi-select-overlay--folder-pane-open {
  right: var(--favorite-pane-width);
}
.multi-select-overlay > * {
  pointer-events: auto;
}
</style>
