<template>
  <IonPage>
    <IonContent ref="contentRef" :scroll-events="true" @ion-scroll="handleContentScroll">
      <Transition name="category-overlay">
        <div
          v-if="categoryOverlayVisible"
          class="category-overlay"
          @click.self="closeSearchOverlay"
        >
          <div class="category-overlay-panel">
            <CategorySearchToolbar @search="submitOverlayCategory" />
          </div>
        </div>
      </Transition>

      <div class="category-page-top" :inert="multiSelectActive">
        <div
          class="category-page-toolbar desktop-page-content"
          :class="{ pinned: pullHeaderPinned }"
        >
          <MenuToggleButton />
          <div class="toolbar-category">
            <CategorySearchToolbar @search="resetWithPage" />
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
        idle-text="分类搜索结果将在这里显示"
        @mode-change="displayMode = $event"
        @item-click="handleItemClick"
        @long-press="enterMultiSelect($event.id)"
        @selection-toggle="toggleMultiSelect($event.id)"
        @load-previous="handleLoadPrevious"
        @pull-state-change="pullGestureActive = $event"
        @retry="retrySearch"
      >
        <template v-if="displayMode === 'list'" #item-actions="{ item }">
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

      <CardContextMenu
        :visible="Boolean(cardMenu)"
        :anchor="cardMenu?.anchor ?? null"
        :actions="cardMenuActions"
        @close="closeCardMenu"
        @select="handleCardMenuAction"
      />

      <!-- 收藏夹选择弹窗 -->
      <FavoriteFolderPicker
        v-model="showFolderPicker"
        :online-folders="pickerOnlineFolders"
        :offline-folders="pickerOfflineFolders"
        :online-folder-counts="pickerOnlineFolderCounts"
        :online-has-successful-data="onlineFolderHasSuccessfulData"
        :online-loading="onlineFolderLoading"
        :online-refreshing="onlineFolderRefreshing"
        :online-error-message="onlineFolderErrorMessage"
        :hide-online="!isLoggedIn"
        @select="onPickerSelect"
        @update:model-value="onFavoritePickerVisibilityChange"
        @add-folder="onPickerAddFolder"
        @retry-online="refreshOnlineFolderData"
      />

      <QuickActionFab
        v-if="resultMeta"
        slot="fixed"
        @search="openSearch"
        @jump="jumpToPage"
        @top="scrollToTop"
        @back="clearResult"
      />
    </IonContent>

    <div v-if="multiSelectActive" class="multi-select-overlay multi-select-overlay--flush">
      <MultiSelectInfoBar
        :count="multiSelectCount"
        :all-selected="multiSelectAllSelected"
        @cancel="exitMultiSelect"
        @select-all="selectAllMultiItems(displayItems.map(({ item }) => item.id))"
        @invert="invertMultiItems(displayItems.map(({ item }) => item.id))"
      />
      <MultiSelectActionBar
        :actions="[
          { id: 'favorite', label: '收藏' },
          { id: 'download', label: '下载', disabled: downloadSubmitting },
        ]"
        :disabled="!multiSelectCount || multiSelectExecuting"
        @action="handleMultiSelectAction"
      />
    </div>
    <BatchProgressOverlay
      v-if="multiSelectExecuting"
      :title="multiSelectProgressLabel"
      :current="multiSelectProgressCurrent"
      :total="multiSelectProgressTotal"
      :current-item="multiSelectProgressTitle"
      unit="个本子"
    />
  </IonPage>
</template>

<script setup lang="ts">
import { computed, nextTick, onActivated, onDeactivated, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { IonContent, IonIcon, IonPage, useBackButton } from '@ionic/vue'
import { createAppAlert } from '@/services/AppAlertService'
import {
  bookOutline,
  downloadOutline,
  ellipsisVertical,
  heartOutline,
  informationCircleOutline,
  listOutline,
} from 'ionicons/icons'
import type { ScrollCustomEvent } from '@ionic/core'
import CategorySearchToolbar from '@/components/search/CategorySearchToolbar.vue'
import CardContextMenu from '@/components/common/CardContextMenu.vue'
import MultiSelectInfoBar from '@/components/common/MultiSelectInfoBar.vue'
import MultiSelectActionBar from '@/components/common/MultiSelectActionBar.vue'
import BatchProgressOverlay from '@/components/common/BatchProgressOverlay.vue'
import { useMultiSelect } from '@/composables/useMultiSelect'
import MenuToggleButton from '@/components/common/MenuToggleButton.vue'
import QuickActionFab from '@/components/common/QuickActionFab.vue'
import FavoriteFolderPicker from '@/components/favorite/FavoriteFolderPicker.vue'
import type {
  SearchResultContainerExposed,
  SearchResultDisplayItem,
} from '@/components/search/SearchResultContainer.vue'
import SearchResultContainer from '@/components/search/SearchResultContainer.vue'
import { JmcomicService, sanitizeError, showToast } from '@/services/JmcomicService'
import { OfflineDownloadService } from '@/services/OfflineDownloadService'
import { OfflineFavoriteService } from '@/services/OfflineFavoriteService'
import { useAuth } from '@/composables/useAuth'
import { useFavoriteFolderStore } from '@/composables/favoriteFolderStore'
import { invalidateFavoritePageCache } from '@/composables/favoritePageCache'
import type {
  FolderEntry,
  SearchQuery,
  SearchResult,
  SearchResultItem,
} from '@/services/JmcomicTypes'

defineOptions({ name: 'CategoryPage' })

const router = useRouter()

const NEXT_PAGE_THRESHOLD = 220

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
  exit: exitMultiSelect,
} = selection
const multiSelectExecuting = ref(false)
const downloadSubmitting = ref(false)
const multiSelectProgressLabel = ref('正在处理')
const multiSelectProgressCurrent = ref(0)
const multiSelectProgressTotal = ref(0)
const multiSelectProgressTitle = ref('')
useBackButton(5, (processNextHandler) => {
  if (multiSelectExecuting.value) return
  if (multiSelectActive.value) exitMultiSelect()
  else processNextHandler()
})
const initialLoading = ref(false)
const loadingPrevious = ref(false)
const loadingNext = ref(false)
const errorMessage = ref('')
const displayMode = ref<'list' | 'grid'>('grid')
const lastQuery = ref<SearchQuery | null>(null)
const contentRef = ref<InstanceType<typeof IonContent> | null>(null)
const scrollElementRef = ref<HTMLElement | null>(null)
const categoryOverlayVisible = ref(false)
const resultContainerRef = ref<SearchResultContainerExposed | null>(null)
const pageCache = ref<Record<number, SearchResultItem[]>>({})
const pageAtTop = ref(true)
const pullGestureActive = ref(false)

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

const canLoadPrevious = computed(
  () => !!resultMeta.value && loadedPageStart.value !== null && loadedPageStart.value > 1,
)

const canLoadNext = computed(
  () =>
    !!resultMeta.value &&
    loadedPageEnd.value !== null &&
    loadedPageEnd.value < resultMeta.value.totalPages,
)

const pullHeaderPinned = computed(
  () => pageAtTop.value && (pullGestureActive.value || loadingPrevious.value),
)

const resolveScrollElement = async () => {
  if (scrollElementRef.value) {
    return scrollElementRef.value
  }

  const contentEl = contentRef.value?.$el as HTMLIonContentElement | undefined
  if (!contentEl?.getScrollElement) {
    return null
  }

  scrollElementRef.value = await contentEl.getScrollElement()
  return scrollElementRef.value
}

const maybeLoadNextAfterRender = async () => {
  if (!canLoadNext.value || loadingNext.value || initialLoading.value) {
    return
  }

  await nextTick()

  const scrollElement = await resolveScrollElement()
  if (!scrollElement || loadedPageEnd.value === null) {
    return
  }

  const remain = scrollElement.scrollHeight - scrollElement.clientHeight - scrollElement.scrollTop
  if (remain <= NEXT_PAGE_THRESHOLD) {
    void appendPage(loadedPageEnd.value + 1)
  }
}

const fetchPage = async (query: SearchQuery, page: number) => {
  return await JmcomicService.categories({ ...query, page })
}

const resetWithPage = async (query: SearchQuery) => {
  if (multiSelectActive.value) return
  const targetQuery = { ...query, page: query.page ?? 1 }
  lastQuery.value = targetQuery
  initialLoading.value = true
  errorMessage.value = ''
  resultMeta.value = null
  pageCache.value = {}
  try {
    const pageResult = await fetchPage(targetQuery, targetQuery.page!)
    resultMeta.value = pageResult
    pageCache.value = {
      [targetQuery.page!]: pageResult.content,
    }
    await nextTick()
    void contentRef.value?.$el?.scrollToTop?.(0)
    pageAtTop.value = true
  } catch (error) {
    resultMeta.value = null
    pageCache.value = {}
    errorMessage.value = sanitizeError(error, '搜索失败')
  } finally {
    initialLoading.value = false
  }
}

const retrySearch = () => {
  if (lastQuery.value) {
    void resetWithPage(lastQuery.value)
  }
}

const openSearch = () => {
  if (multiSelectActive.value) return
  categoryOverlayVisible.value = true
}

const closeSearchOverlay = () => {
  categoryOverlayVisible.value = false
}

const submitOverlayCategory = (query: SearchQuery) => {
  closeSearchOverlay()
  void resetWithPage(query)
}

const scrollToTop = () => {
  void contentRef.value?.$el?.scrollToTop?.(300)
}

const appendPage = async (page: number) => {
  if (
    multiSelectActive.value ||
    !lastQuery.value ||
    loadingNext.value ||
    initialLoading.value ||
    !canLoadNext.value
  ) {
    return
  }

  loadingNext.value = true
  try {
    errorMessage.value = ''
    const pageResult = await fetchPage(lastQuery.value, page)
    resultMeta.value = pageResult
    pageCache.value = {
      ...pageCache.value,
      [page]: pageResult.content,
    }
    await maybeLoadNextAfterRender()
  } catch (error) {
    errorMessage.value = sanitizeError(error, '加载下一页失败')
  } finally {
    loadingNext.value = false
  }
}

const prependPage = async (page: number) => {
  if (
    multiSelectActive.value ||
    !lastQuery.value ||
    loadingPrevious.value ||
    initialLoading.value ||
    !canLoadPrevious.value
  ) {
    return
  }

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

  if (!contentScrollElement || !resultRoot) {
    return
  }

  loadingPrevious.value = true
  try {
    errorMessage.value = ''
    const pageResult = await fetchPage(lastQuery.value, page)
    resultMeta.value = pageResult
    pageCache.value = {
      [page]: pageResult.content,
      ...pageCache.value,
    }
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
    errorMessage.value = sanitizeError(error, '加载上一页失败')
  } finally {
    loadingPrevious.value = false
  }
}

const handleLoadPrevious = () => {
  if (loadedPageStart.value !== null) {
    void prependPage(loadedPageStart.value - 1)
  }
}

const handleContentScroll = async (event: ScrollCustomEvent) => {
  pageAtTop.value = event.detail.scrollTop <= 2

  if (!canLoadNext.value || loadingNext.value || initialLoading.value) {
    return
  }

  const scrollElement = scrollElementRef.value ?? (await resolveScrollElement())
  if (!scrollElement) {
    return
  }

  const remain = scrollElement.scrollHeight - scrollElement.clientHeight - event.detail.scrollTop
  if (remain <= NEXT_PAGE_THRESHOLD && loadedPageEnd.value !== null) {
    void appendPage(loadedPageEnd.value + 1)
  }
}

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

const handleMultiSelectAction = async (action: string) => {
  const selectedItems = displayItems.value.filter(({ item }) =>
    selection.selected.value.has(item.id),
  )
  if (action === 'favorite') {
    pendingFavoriteItems.value = selectedItems.map(({ item }) => item)
    pickerTargetItem.value = selectedItems[0]?.item ?? null
    if (pickerTargetItem.value) void openFolderPicker()
    return
  }
  if (action === 'download') {
    if (downloadSubmitting.value) return
    downloadSubmitting.value = true
    // 本批条目已快照，提交过程不再占用或清理页面的多选状态。
    selection.exit()
    let succeeded = 0
    let failed = 0
    try {
      await showToast('批量下载已开始', 'success')
      for (const { item } of selectedItems) {
        try {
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
          succeeded++
        } catch {
          failed++
        }
      }
      if (failed) {
        await showToast(`已加入下载队列：成功 ${succeeded} 项，失败 ${failed} 项`, 'medium')
      }
    } finally {
      downloadSubmitting.value = false
    }
  }
}

// ========== 卡片操作菜单 ==========

const auth = useAuth()
const isLoggedIn = auth.isLoggedIn
const userInfo = auth.userInfo
const accountId = computed(
  () => userInfo?.value?.uid ?? (isLoggedIn.value ? 'authenticated' : null),
)
const {
  folders: pickerOnlineFolders,
  counts: pickerOnlineFolderCounts,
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

interface CardMenuState {
  item: SearchResultItem
  anchor: HTMLElement
}

const cardMenu = ref<CardMenuState | null>(null)
const cardMenuActions = computed(() => [
  { id: 'detail', label: '详情', icon: informationCircleOutline },
  { id: 'read', label: '阅读', icon: bookOutline },
  { id: 'download', label: '下载', icon: downloadOutline },
  { id: 'favorite', label: '收藏', icon: heartOutline },
  { id: 'multi-select', label: '多选', icon: listOutline },
])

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
    selection.enter(item.id)
    return
  }
  if (action === 'detail') handleCardDetail(item)
  else if (action === 'read') void handleCardRead(item)
  else if (action === 'download') void handleCardDownload(item)
  else if (action === 'favorite') void handleCardFavorite(item)
}

function handleCardDetail(item: SearchResultItem) {
  closeCardMenu()
  void router.push({
    path: `/album/${item.id}`,
    query: { title: item.title, coverUrl: item.coverUrl, authors: item.authors.join(',') },
  })
}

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

function handleCardFavorite(item: SearchResultItem) {
  closeCardMenu()
  pickerTargetItem.value = item
  void openFolderPicker()
}

// ========== 收藏夹选择弹窗 ==========

const showFolderPicker = ref(false)
const pickerTargetItem = ref<SearchResultItem | null>(null)
const pendingFavoriteItems = ref<SearchResultItem[]>([])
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
  const item = pickerTargetItem.value
  pickerTargetItem.value = null
  if (!item) return
  if (pendingFavoriteItems.value.length) {
    const items = pendingFavoriteItems.value
    pendingFavoriteItems.value = []
    let succeeded = 0
    let failed = 0
    multiSelectExecuting.value = true
    multiSelectProgressLabel.value = '正在收藏'
    multiSelectProgressCurrent.value = 0
    multiSelectProgressTotal.value = items.length
    for (const favoriteItem of items) {
      multiSelectProgressTitle.value = favoriteItem.title
      try {
        if (payload.source === 'online') {
          const result = await JmcomicService.favoriteToFolder(favoriteItem.id, payload.folderId)
          if (!result.success) throw new Error('收藏失败')
        } else {
          const result = await JmcomicService.addOfflineFavorite(payload.folderId, favoriteItem)
          if (!result.success) throw new Error('收藏失败')
        }
        succeeded++
      } catch {
        failed++
      }
      multiSelectProgressCurrent.value++
    }
    multiSelectExecuting.value = false
    invalidateFavoritePageCache()
    if (payload.source === 'online') {
      invalidateFavoriteFolders()
      void refreshOnlineFolderData()
    } else await OfflineFavoriteService.refreshCache()
    await showToast(
      `收藏完成：成功 ${succeeded} 项，失败 ${failed} 项`,
      failed ? 'medium' : 'success',
    )
    exitMultiSelect()
    return
  }
  void executeFavorite(item, payload)
}

function onFavoritePickerVisibilityChange(visible: boolean) {
  if (!visible && pendingFavoriteItems.value.length) {
    pendingFavoriteItems.value = []
    pickerTargetItem.value = null
  }
}

async function executeFavorite(
  item: SearchResultItem,
  payload: { folderId: string; source: 'online' | 'offline' },
) {
  try {
    if (payload.source === 'online') {
      const album = await JmcomicService.getAlbum(item.id)
      if (album.isFavorite && payload.folderId === '0') {
        showToast('该本子已在收藏夹中', 'medium')
        return
      }
      await JmcomicService.favoriteToFolder(item.id, payload.folderId)
      invalidateFavoritePageCache()
      invalidateFavoriteFolders()
      void refreshOnlineFolderData()
      showToast('已收藏到在线收藏夹', 'success')
    } else {
      await OfflineFavoriteService.addItem(payload.folderId, item)
      invalidateFavoritePageCache()
      showToast('已收藏到离线收藏夹', 'success')
    }
  } catch (e: any) {
    showToast(sanitizeError(e, '收藏失败'), 'danger')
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
              } else {
                await showToast(r.msg || '创建失败', 'danger')
              }
            } catch {
              await showToast('创建失败', 'danger')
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

const clearResult = () => {
  if (multiSelectActive.value) return
  resultMeta.value = null
  pageCache.value = {}
  errorMessage.value = ''
  lastQuery.value = null
}

const jumpToPage = async () => {
  if (multiSelectActive.value) return
  if (!resultMeta.value || !lastQuery.value) {
    return
  }

  const alert = await createAppAlert({
    header: '跳转页码',
    message: `请输入 1 - ${resultMeta.value.totalPages} 的页码`,
    inputs: [
      {
        name: 'page',
        type: 'number',
        min: 1,
        max: resultMeta.value.totalPages,
        value: String(lastQuery.value.page ?? 1),
        placeholder: '页码',
      },
    ],
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '跳转',
        handler: (data: { page?: string }) => {
          const page = Number(data.page)
          if (!Number.isInteger(page) || page < 1 || page > resultMeta.value!.totalPages) {
            return false
          }
          void resetWithPage({ ...lastQuery.value!, page })
          return true
        },
      },
    ],
  })

  await alert.present()
}

const savedScrollTop = ref(0)

onDeactivated(() => {
  exitMultiSelect()
  savedScrollTop.value = scrollElementRef.value?.scrollTop ?? 0
})

onActivated(async () => {
  await nextTick()
  const scrollEl = scrollElementRef.value ?? (await resolveScrollElement())
  if (scrollEl && savedScrollTop.value > 0) {
    scrollEl.scrollTop = savedScrollTop.value
  }
})

onMounted(() => {
  void resolveScrollElement()
})
</script>

<style scoped>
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
.multi-select-overlay > * {
  pointer-events: auto;
}
</style>

<style scoped>
.toolbar-start {
  padding: 0 0 8px 14px;
}

:deep(ion-header),
:deep(ion-toolbar) {
  overflow: visible;
}

:deep(ion-toolbar) {
  --min-height: auto;
}

.category-page-top {
  padding: calc(var(--ion-safe-area-top) + 2px) 14px 0;
}

@media (min-width: 1264px) {
  .category-page-top {
    padding-right: 0;
    padding-left: 0;
  }
}

.category-overlay {
  position: fixed;
  inset: 0;
  z-index: 40;
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding: calc(10px + var(--ion-safe-area-top)) 14px 14px;
  background: var(--jq-backdrop-search);
}

.category-overlay-panel {
  width: min(100%, 920px);
}

.category-page-toolbar {
  --desktop-page-max-width: 1000px;
  display: flex;
  align-items: start;
  gap: 5px;
  max-width: 1000px;
  margin-inline: auto;
}

.category-page-toolbar > :deep(.menu-toggle-btn) {
  flex: 0 0 auto;
}

.category-page-toolbar.pinned {
  position: sticky;
  top: 0;
  z-index: 8;
  padding-bottom: 10px;
  background: linear-gradient(180deg, var(--jq-surface-toolbar-pinned) 0%, var(--jq-surface-toolbar-pinned) 78%, var(--jq-surface-toolbar-fade) 100%);
}

.toolbar-category {
  flex: 1 1 auto;
  min-width: 0;
}

.category-overlay-enter-active,
.category-overlay-leave-active {
  transition: opacity 0.18s ease;
}

.category-overlay-enter-active .category-overlay-panel,
.category-overlay-leave-active .category-overlay-panel {
  transition:
    transform 0.22s ease,
    opacity 0.22s ease;
}

.category-overlay-enter-from,
.category-overlay-leave-to {
  opacity: 0;
}

.category-overlay-enter-from .category-overlay-panel,
.category-overlay-leave-to .category-overlay-panel {
  opacity: 0;
  transform: translateY(-14px);
}

/* ---- 卡片更多操作按钮 ---- */

:deep(.card-more-btn) {
  position: absolute;
  right: 2px;
  top: 50%;
  transform: translateY(-50%);
  width: 28px;
  height: 28px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--jq-action-label);
  font-size: 18px;
  cursor: pointer;
  z-index: 2;
}

:deep(.card-more-btn.active) {
  background: var(--jq-action-menu-active-bg);
  color: var(--jq-action-emphasis-text);
}
</style>
