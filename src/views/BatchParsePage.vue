<template>
  <IonPage>
    <IonHeader class="ion-no-border">
      <IonToolbar>
        <div class="toolbar-content desktop-page-content">
          <div class="header-row">
            <div class="toolbar-start">
              <MenuToggleButton />
            </div>
            <button type="button" class="header-btn" @click="sourceExpanded = !sourceExpanded">
              <span class="header-btn-label">{{ sourceExpanded ? '收起原文' : '展开原文' }}</span>
              <IonIcon :icon="sourceExpanded ? chevronUpOutline : chevronDownOutline" />
            </button>
            <button
              type="button"
              class="header-btn"
              :class="{ active: editing }"
              @click="toggleEdit"
            >
              <IonIcon :icon="createOutline" />
            </button>
          </div>

          <div v-show="sourceExpanded" class="source-area">
            <template v-if="editing">
              <div class="edit-toolbar">
                <div class="edit-fields">
                  <input
                    v-model="findText"
                    class="edit-input"
                    placeholder="查找"
                    aria-label="查找文本"
                    enterkeyhint="done"
                  />
                  <input
                    v-model="replaceText"
                    class="edit-input"
                    placeholder="替换为"
                    aria-label="替换文本"
                    enterkeyhint="done"
                  />
                </div>
                <div class="edit-actions">
                  <button type="button" class="edit-btn" @click="replaceAll">全部替换</button>
                  <button type="button" class="edit-btn" @click="removeSpaces">去除空格</button>
                  <button
                    type="button"
                    class="edit-btn"
                    :disabled="!canNormalizeEditText"
                    @click="normalizeEditText"
                  >
                    按 ID 分行
                  </button>
                  <button type="button" class="edit-btn apply" @click="applyEdit">应用修改</button>
                </div>
              </div>
              <textarea v-model="editText" class="source-textarea" rows="5" spellcheck="false" />
            </template>

            <div v-else ref="sourceScrollRef" class="source-scroll">
              <div
                v-for="(line, li) in sourceLines"
                :key="li"
                class="source-line"
                :class="{
                  'current-line': li === currentHighlightLine,
                  'no-results': line.hasOnlyFailed,
                }"
                @click="onSourceLineClick(li)"
              >
                <template v-for="(seg, si) in line.segments" :key="si">
                  <button
                    v-if="seg.itemIndex !== undefined"
                    type="button"
                    class="source-id"
                    :class="segClass(seg.type)"
                    :aria-label="`定位到 ${seg.text}`"
                    @click.stop="onSourceItemClick(seg.itemIndex)"
                  >
                    {{ seg.text }}
                  </button>
                  <span v-else :class="segClass(seg.type)">{{ seg.text }}</span>
                </template>
              </div>
            </div>
          </div>

          <div v-show="sourceExpanded && !editing" class="source-actions-row">
            <label class="fav-toggle-label">
              <span class="fav-toggle-text">显示已收藏</span>
              <button
                type="button"
                class="fav-toggle"
                :class="{ on: showFavStatus }"
                :disabled="loadingFavStatus"
                role="switch"
                :aria-checked="showFavStatus"
                @click="toggleFavStatus"
              >
                <IonSpinner v-if="loadingFavStatus" name="dots" class="fav-toggle-spinner" />
                <span v-else class="fav-toggle-knob" />
              </button>
            </label>
            <button
              type="button"
              class="save-list-btn"
              :disabled="loading || albumResults.every((a) => a === null)"
              @click="openBatchSave"
            >
              <IonIcon :icon="bookmarkOutline" class="save-list-icon" />
              <span>保存当前列表到收藏夹</span>
            </button>
          </div>
        </div>
      </IonToolbar>
    </IonHeader>

    <IonContent
      ref="contentRef"
      :scroll-events="true"
      @ion-scroll="onContentScroll"
      @pointerdown="releaseHighlightLock"
      @touchstart="releaseHighlightLock"
      @wheel="releaseHighlightLock"
      @keydown="releaseHighlightLock"
      @click="releaseHighlightLock"
    >
      <div class="page-shell desktop-page-content">
        <div class="fav-legend">
          <span class="fav-legend-item"><span class="fav-legend-dot online" /> 在线收藏</span>
          <span class="fav-legend-item"><span class="fav-legend-dot offline" /> 离线收藏</span>
          <span class="fav-legend-item"><span class="fav-legend-dot both" /> 双端收藏</span>
        </div>
        <SearchResultContainer
          ref="resultContainerRef"
          :result="resultMeta"
          :items="displayItems"
          :loading="loading"
          :loading-previous="false"
          :loading-next="false"
          :can-load-previous="false"
          :error-message="errorMessage"
          :mode="displayMode"
          :fav-border-class-map="favBorderClassMap"
          :active-entry-key="activeEntryKey"
          idle-text=""
          empty-text="未找到对应本子"
          @item-click="handleItemClick"
          @mode-change="displayMode = $event"
        >
          <template v-if="displayMode === 'list'" #item-actions="{ item }">
            <button
              type="button"
              class="card-more-btn"
              :class="{ active: cardMenu?.item.id === item.id }"
              aria-label="更多操作"
              @click.stop="openCardMenu(item, $event)"
            >
              <IonIcon :icon="ellipsisVertical" />
            </button>
          </template>
        </SearchResultContainer>
      </div>
    </IonContent>

    <!-- 卡片操作上下文菜单 -->
    <div
      v-if="cardMenu"
      ref="cardMenuRef"
      class="card-context-menu"
      :style="cardMenuStyle"
      @mousedown.prevent.stop
      @touchstart.stop
    >
      <button type="button" class="card-menu-item" @click.stop="handleCardDetail(cardMenu.item)">
        <IonIcon :icon="informationCircleOutline" class="card-menu-icon" />
        <span>详情</span>
      </button>
      <button type="button" class="card-menu-item" @click.stop="handleCardRead(cardMenu.item)">
        <IonIcon :icon="bookOutline" class="card-menu-icon" />
        <span>阅读</span>
      </button>
      <button type="button" class="card-menu-item" @click.stop="handleCardDownload(cardMenu.item)">
        <IonIcon :icon="downloadOutline" class="card-menu-icon" />
        <span>下载</span>
      </button>
      <button type="button" class="card-menu-item" @click.stop="handleCardFavorite(cardMenu.item)">
        <IonIcon :icon="heartOutline" class="card-menu-icon" />
        <span>收藏</span>
      </button>
      <button
        type="button"
        class="card-menu-item card-menu-item--danger"
        @click.stop="handleCardRemove(cardMenu.item)"
      >
        <IonIcon :icon="trashOutline" class="card-menu-icon" />
        <span>从列表移除</span>
      </button>
    </div>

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
      @add-folder="onPickerAddFolder"
      @retry-online="refreshOnlineFolderData"
    />

    <!-- 操作进度遮罩 -->
    <div v-if="showProgressModal" class="progress-overlay">
      <div class="progress-dialog">
        <div class="progress-title">{{ progressTitle }}</div>
        <div class="progress-bar">
          <div class="progress-fill" :style="{ width: progressPercent + '%' }" />
        </div>
        <div class="progress-percent">{{ progressPercent }}%</div>
        <div class="progress-count">已完成：{{ progressCurrent }} / {{ progressTotal }} 个本子</div>
        <div v-if="progressCurrentItem" class="progress-file">{{ progressCurrentItem }}</div>
        <div class="progress-warning">请勿关闭应用</div>
      </div>
    </div>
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
import { useRoute, useRouter } from 'vue-router'
import { IonContent, IonHeader, IonIcon, IonPage, IonSpinner, IonToolbar } from '@ionic/vue'
import { createAppAlert } from '@/services/AppAlertService'
import {
  bookmarkOutline,
  bookOutline,
  chevronDownOutline,
  chevronUpOutline,
  createOutline,
  downloadOutline,
  ellipsisVertical,
  heartOutline,
  informationCircleOutline,
  trashOutline,
} from 'ionicons/icons'
import type { ScrollCustomEvent } from '@ionic/core'
import MenuToggleButton from '@/components/common/MenuToggleButton.vue'
import FavoriteFolderPicker from '@/components/favorite/FavoriteFolderPicker.vue'
import type { SearchResultDisplayItem } from '@/components/search/SearchResultContainer.vue'
import SearchResultContainer from '@/components/search/SearchResultContainer.vue'
import { JmcomicService, sanitizeError, showToast } from '@/services/JmcomicService'
import { OfflineDownloadService } from '@/services/OfflineDownloadService'
import { OfflineFavoriteService } from '@/services/OfflineFavoriteService'
import { useAuth } from '@/composables/useAuth'
import { useFavoriteFolderStore } from '@/composables/favoriteFolderStore'
import { invalidateFavoritePageCache } from '@/composables/favoritePageCache'
import type {
  AlbumDetail,
  FavoriteResult,
  FolderEntry,
  SearchResult,
  SearchResultItem,
} from '@/services/JmcomicTypes'

import type { InvalidIdItem, ParsedIdItem } from '@/utils/batchParse'
import { parseIdsFromText, splitIdsIntoLines } from '@/utils/batchParse'

defineOptions({ name: 'BatchParsePage' })

const STORAGE_PREFIX = 'batch-parse-text:'

interface LineSegment {
  text: string
  type: 'normal' | 'valid-id' | 'invalid-id' | 'failed-id'
  itemIndex?: number
}

interface SourceLine {
  segments: LineSegment[]
  hasOnlyFailed: boolean
}

const router = useRouter()
const route = useRoute()
const routeKey = computed(() => route.query.key as string)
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
const contentRef = ref<InstanceType<typeof IonContent> | null>(null)
const resultContainerRef = ref<InstanceType<typeof SearchResultContainer> | null>(null)
const sourceScrollRef = ref<HTMLElement | null>(null)
const scrollElementRef = ref<HTMLElement | null>(null)
const savedScrollTop = ref(0)
const savedKey = ref<string>('')

const originalText = ref('')
const sourceExpanded = ref(true)
const parsedItems = ref<ParsedIdItem[]>([])
const invalidIds = ref<InvalidIdItem[]>([])
const albumResults = ref<(AlbumDetail | null)[]>([])
const currentHighlightIndex = ref(-1)
const lockedHighlightIndex = ref<number | null>(null)

const currentHighlightLine = computed(() => {
  const item = parsedItems.value[currentHighlightIndex.value]
  return item?.lineIndex ?? -1
})

const activeEntryKey = computed(() => {
  const index = currentHighlightIndex.value
  const item = parsedItems.value[index]
  return item ? `1-${index}-${item.id}` : null
})

const loading = ref(true)
const errorMessage = ref('')

const failedItems = ref<Record<number, boolean>>({})
const displayMode = ref<'list' | 'grid'>('list')

// ---- 编辑模式 ----

const editing = ref(false)
const editText = ref('')
const findText = ref('')
const replaceText = ref('')
const canNormalizeEditText = computed(() => Boolean(splitIdsIntoLines(editText.value)))

function toggleEdit() {
  editing.value = !editing.value
  if (editing.value) {
    editText.value = originalText.value
    findText.value = ''
    replaceText.value = ''
  }
}

function replaceAll() {
  if (!findText.value) return
  const escaped = findText.value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  editText.value = editText.value.replace(new RegExp(escaped, 'g'), replaceText.value)
}

function removeSpaces() {
  editText.value = editText.value
    .split('\n')
    .map((line) => line.replace(/[ \t]+/g, ''))
    .join('\n')
}

function normalizeEditText() {
  const normalized = splitIdsIntoLines(editText.value)
  if (normalized) editText.value = normalized
}

async function applyEdit() {
  originalText.value = editText.value
  editing.value = false
  const key = routeKey.value
  if (key) {
    sessionStorage.setItem(STORAGE_PREFIX + key, editText.value)
  }
  await doParse()
}

// ---- 源文本渲染 ----

const sourceLines = computed<SourceLine[]>(() => {
  const lines = originalText.value.split('\n')
  const result: SourceLine[] = lines.map((text) => ({
    segments: [{ text, type: 'normal' as const }],
    hasOnlyFailed: false,
  }))

  for (const inv of invalidIds.value) {
    const line = result[inv.lineIndex]
    if (!line) continue
    line.segments = splitSegments(line.segments, inv.startIndex, inv.endIndex, 'invalid-id')
  }

  for (let i = 0; i < parsedItems.value.length; i++) {
    const item = parsedItems.value[i]
    if (!failedItems.value[i]) continue
    const line = result[item.lineIndex]
    if (!line) continue
    line.segments = splitSegments(line.segments, item.startIndex, item.endIndex, 'failed-id')
  }

  for (let i = 0; i < parsedItems.value.length; i++) {
    const item = parsedItems.value[i]
    if (failedItems.value[i]) continue
    const line = result[item.lineIndex]
    if (!line) continue
    line.segments = splitSegments(line.segments, item.startIndex, item.endIndex, 'valid-id', i)
  }

  for (const line of result) {
    const hasValid = line.segments.some((s) => s.type === 'valid-id')
    const hasFailed = line.segments.some((s) => s.type === 'failed-id' || s.type === 'invalid-id')
    line.hasOnlyFailed = hasFailed && !hasValid
  }

  return result
})

function splitSegments(
  segments: LineSegment[],
  targetStart: number,
  targetEnd: number,
  type: LineSegment['type'],
  itemIndex?: number,
): LineSegment[] {
  const out: LineSegment[] = []
  let cursor = 0

  for (const seg of segments) {
    const segEnd = cursor + seg.text.length
    if (segEnd <= targetStart || cursor >= targetEnd) {
      out.push(seg)
    } else {
      if (cursor < targetStart) {
        out.push({
          text: seg.text.slice(0, targetStart - cursor),
          type: seg.type,
          itemIndex: seg.itemIndex,
        })
      }
      const overlapStart = Math.max(cursor, targetStart)
      const overlapEnd = Math.min(segEnd, targetEnd)
      if (overlapEnd > overlapStart) {
        out.push({
          text: seg.text.slice(overlapStart - cursor, overlapEnd - cursor),
          type,
          itemIndex,
        })
      }
      if (segEnd > targetEnd) {
        out.push({
          text: seg.text.slice(targetEnd - cursor),
          type: seg.type,
          itemIndex: seg.itemIndex,
        })
      }
    }
    cursor = segEnd
  }

  return out
}

function segClass(type: LineSegment['type']): string {
  switch (type) {
    case 'valid-id':
      return 'hl-valid'
    case 'invalid-id':
      return 'hl-invalid'
    case 'failed-id':
      return 'hl-failed'
    default:
      return ''
  }
}

// ---- 结果数据 ----

const resultMeta = computed<SearchResult | null>(() => {
  if (!originalText.value) return null
  return {
    currentPage: 1,
    totalItems: parsedItems.value.length,
    totalPages: 1,
    content: [],
  }
})

function albumToSearchItem(a: AlbumDetail): SearchResultItem {
  return {
    id: a.id,
    title: a.title,
    coverUrl: a.image,
    authors: a.authors,
    tags: a.tags,
  }
}

const displayItems = computed<SearchResultDisplayItem[]>(() => {
  return albumResults.value
    .map((a, i) => (a ? { item: albumToSearchItem(a), page: 1, indexInPage: i } : null))
    .filter((x): x is SearchResultDisplayItem => x !== null)
})

// ---- 解析逻辑 ----

async function doParse() {
  const text = originalText.value
  currentHighlightIndex.value = -1
  lockedHighlightIndex.value = null
  failedItems.value = {}
  if (!text || !text.trim()) {
    errorMessage.value = '未接收到解析文本'
    loading.value = false
    return
  }

  const parseResult = parseIdsFromText(text)
  parsedItems.value = parseResult.items
  invalidIds.value = parseResult.invalidIds

  if (parseResult.items.length === 0) {
    errorMessage.value = '未发现有效 ID（需 3 位及以上数字）'
    loading.value = false
    return
  }

  loading.value = true
  errorMessage.value = ''
  const total = parseResult.items.length
  const results = new Array<AlbumDetail | null>(total).fill(null)
  const failed: Record<number, boolean> = {}
  albumResults.value = [...results]

  const concurrency = 5
  let cursor = 0

  async function worker() {
    while (cursor < total) {
      const i = cursor++
      try {
        const r = await JmcomicService.getAlbum(parseResult.items[i].id)
        if (r && r.id && r.title) {
          results[i] = r
        } else {
          failed[i] = true
        }
      } catch {
        failed[i] = true
      }
      albumResults.value = [...results]
      failedItems.value = { ...failed }
    }
  }

  const workers = Array.from({ length: Math.min(concurrency, total) }, () => worker())
  await Promise.all(workers)

  loading.value = false
  // 清除已收藏状态（解析结果变了）
  clearFavStatus()

  await nextTick()
  updateHighlightFromScroll()
}

async function resolveScrollElement() {
  if (scrollElementRef.value) return scrollElementRef.value
  const contentEl = contentRef.value?.$el as
    | { getScrollElement?: () => Promise<HTMLElement> }
    | undefined
  if (!contentEl?.getScrollElement) return null
  scrollElementRef.value = await contentEl.getScrollElement()
  return scrollElementRef.value
}

onDeactivated(() => {
  savedScrollTop.value = scrollElementRef.value?.scrollTop ?? 0
  scrollElementRef.value = null
})

onMounted(async () => {
  void resolveScrollElement()
  const key = routeKey.value
  const text = key ? sessionStorage.getItem(STORAGE_PREFIX + key) : null
  const fallback = text || sessionStorage.getItem('batch-parse-text')

  if (!fallback || !fallback.trim()) {
    errorMessage.value = '未接收到解析文本'
    loading.value = false
    return
  }

  savedKey.value = key || ''
  originalText.value = fallback
  await doParse()
})

onActivated(async () => {
  await nextTick()

  const currentKey = routeKey.value
  if (currentKey && currentKey !== savedKey.value) {
    const text = sessionStorage.getItem(STORAGE_PREFIX + currentKey)
    if (text && text.trim()) {
      savedKey.value = currentKey
      savedScrollTop.value = 0
      originalText.value = text
      editing.value = false
      await doParse()
      const scrollEl = scrollElementRef.value ?? (await resolveScrollElement())
      if (scrollEl) scrollEl.scrollTop = 0
      return
    }
  }

  const scrollEl = scrollElementRef.value ?? (await resolveScrollElement())
  if (scrollEl && savedScrollTop.value > 0) {
    scrollEl.scrollTop = savedScrollTop.value
  }
})

// ---- 双向联动 ----

let scrollTimer: ReturnType<typeof setTimeout> | null = null

function onContentScroll(_e: ScrollCustomEvent) {
  if (scrollTimer) clearTimeout(scrollTimer)
  scrollTimer = setTimeout(() => {
    updateHighlightFromScroll()
  }, 150)
}

function updateHighlightFromScroll() {
  const lockedIndex = lockedHighlightIndex.value
  if (lockedIndex !== null) {
    if (parsedItems.value[lockedIndex]) {
      currentHighlightIndex.value = lockedIndex
    } else {
      lockedHighlightIndex.value = null
    }
    return
  }

  if (!resultContainerRef.value) return

  const root = resultContainerRef.value.getRootElement()
  if (!root) return

  const cards = root.querySelectorAll<HTMLElement>('[data-entry-key]')
  if (cards.length === 0) {
    currentHighlightIndex.value = -1
    return
  }

  const scrollRect = scrollElementRef.value?.getBoundingClientRect()
  const viewportTop = scrollRect?.top ?? 0
  const viewportBottom = scrollRect?.bottom ?? window.innerHeight
  const viewportCenter = viewportTop + (viewportBottom - viewportTop) / 2
  let bestIdx = -1
  let bestDistance = Number.POSITIVE_INFINITY

  for (let i = 0; i < cards.length; i++) {
    const rect = cards[i].getBoundingClientRect()
    if (rect.bottom <= viewportTop || rect.top >= viewportBottom) continue
    const cardCenter = rect.top + rect.height / 2
    const distance = Math.abs(cardCenter - viewportCenter)
    if (distance < bestDistance) {
      bestIdx = i
      bestDistance = distance
    }
  }

  if (bestIdx < 0) {
    for (let i = 0; i < cards.length; i++) {
      const rect = cards[i].getBoundingClientRect()
      const cardCenter = rect.top + rect.height / 2
      const distance = Math.abs(cardCenter - viewportCenter)
      if (distance < bestDistance) {
        bestIdx = i
        bestDistance = distance
      }
    }
  }

  if (bestIdx >= 0) {
    const entryKey = cards[bestIdx].dataset.entryKey
    if (entryKey) {
      const parts = entryKey.split('-')
      const idx = parseInt(parts[1], 10)
      if (!isNaN(idx) && idx >= 0 && idx < parsedItems.value.length) {
        currentHighlightIndex.value = idx
      }
    }
  }
}

function onSourceItemClick(index: number) {
  const item = parsedItems.value[index]
  if (!item) return

  const entryKey = `1-${index}-${item.id}`
  const el = resultContainerRef.value?.getEntryElement(entryKey)
  if (el) {
    currentHighlightIndex.value = index
    lockedHighlightIndex.value = index
    el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  }
}

function releaseHighlightLock() {
  lockedHighlightIndex.value = null
}

function onSourceLineClick(lineIndex: number) {
  releaseHighlightLock()
  const idx = parsedItems.value.findIndex(
    (item, index) => item.lineIndex === lineIndex && albumResults.value[index] !== null,
  )
  if (idx >= 0) onSourceItemClick(idx)
}

watch(currentHighlightLine, async (lineIndex) => {
  if (lineIndex < 0 || !sourceScrollRef.value) return
  await nextTick()
  const el = sourceScrollRef.value.querySelector(`.source-line:nth-child(${lineIndex + 1})`)
  if (el) {
    el.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
  }
})

// ---- 生命周期 ----

onBeforeUnmount(() => {
  if (scrollTimer) clearTimeout(scrollTimer)
  document.removeEventListener('mousedown', handleCardMenuClickOutside)
  document.removeEventListener('touchstart', handleCardMenuClickOutside)
})

function handleItemClick(item: SearchResultItem) {
  router.push(`/album/${item.id}`)
}

// ========== 显示已收藏状态 ==========

const showFavStatus = ref(false)
const loadingFavStatus = ref(false)
const onlineFavIds = ref<Set<string>>(new Set())
const offlineFavIds = ref<Set<string>>(new Set())
const bothFavIds = ref<Set<string>>(new Set())

const favBorderClassMap = computed<Record<string, string>>(() => {
  if (!showFavStatus.value) return {}
  const map: Record<string, string> = {}
  for (const id of bothFavIds.value) {
    map[id] = 'fav-both'
  }
  for (const id of onlineFavIds.value) {
    map[id] = 'fav-online'
  }
  for (const id of offlineFavIds.value) {
    map[id] = 'fav-offline'
  }
  return map
})

function clearFavStatus() {
  showFavStatus.value = false
  onlineFavIds.value = new Set()
  offlineFavIds.value = new Set()
  bothFavIds.value = new Set()
}

async function fetchAllOnlineFavIds(): Promise<Set<string>> {
  const ids = new Set<string>()
  try {
    let page = 1
    let totalPages = 1
    while (page <= totalPages) {
      const result: FavoriteResult = await JmcomicService.favorites({ folderId: '0', page })
      result.content.forEach((item) => ids.add(item.id))
      totalPages = result.totalPages
      page++
      if (page <= totalPages) {
        await new Promise((r) => setTimeout(r, 100))
      }
    }
  } catch {
    // 获取失败返回空集合
  }
  return ids
}

async function fetchAllOfflineFavIds(): Promise<Set<string>> {
  const ids = new Set<string>()
  try {
    const items = await OfflineFavoriteService.getAllItemsMerged()
    items.forEach((item) => ids.add(item.id))
  } catch {
    // ignore
  }
  return ids
}

async function toggleFavStatus() {
  if (loadingFavStatus.value) return

  if (showFavStatus.value) {
    clearFavStatus()
    return
  }

  loadingFavStatus.value = true
  try {
    const [onlineIds, offlineIds] = await Promise.all([
      fetchAllOnlineFavIds(),
      fetchAllOfflineFavIds(),
    ])

    const both = new Set<string>()
    for (const id of onlineIds) {
      if (offlineIds.has(id)) both.add(id)
    }
    for (const id of both) {
      onlineIds.delete(id)
      offlineIds.delete(id)
    }

    onlineFavIds.value = onlineIds
    offlineFavIds.value = offlineIds
    bothFavIds.value = both
    showFavStatus.value = true
  } catch {
    await showToast('获取收藏状态失败', 'danger')
  } finally {
    loadingFavStatus.value = false
  }
}

// ========== 卡片操作菜单 ==========

interface CardMenuState {
  item: SearchResultItem
  x: number
  y: number
}

const cardMenu = ref<CardMenuState | null>(null)
const cardMenuRef = ref<HTMLElement | null>(null)

const cardMenuStyle = computed(() => {
  const m = cardMenu.value
  if (!m) return {}
  const menuH = 224
  const top = m.y + menuH > window.innerHeight ? m.y - menuH - 8 : m.y
  return {
    position: 'fixed' as const,
    top: `${top}px`,
    left: `${Math.min(m.x, window.innerWidth - 160)}px`,
  }
})

function openCardMenu(item: SearchResultItem, event: MouseEvent) {
  releaseHighlightLock()
  const rect = (event.currentTarget as HTMLElement).getBoundingClientRect()
  cardMenu.value = { item, x: rect.left, y: rect.bottom + 4 }
  setTimeout(() => {
    document.addEventListener('mousedown', handleCardMenuClickOutside)
    document.addEventListener('touchstart', handleCardMenuClickOutside)
  }, 0)
}

function closeCardMenu() {
  cardMenu.value = null
  document.removeEventListener('mousedown', handleCardMenuClickOutside)
  document.removeEventListener('touchstart', handleCardMenuClickOutside)
}

function handleCardMenuClickOutside(e: Event) {
  if (cardMenuRef.value?.contains(e.target as Node)) return
  closeCardMenu()
}

function handleCardDetail(item: SearchResultItem) {
  closeCardMenu()
  router.push(`/album/${item.id}`)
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
  pickerMode.value = 'single'
  pickerTargetItem.value = item
  openFolderPickerForMode()
}

async function handleCardRemove(item: SearchResultItem) {
  closeCardMenu()
  const idx = albumResults.value.findIndex((a) => a?.id === item.id)
  if (idx >= 0) {
    const wasHighlighted = currentHighlightIndex.value === idx || lockedHighlightIndex.value === idx
    const updated = [...albumResults.value]
    updated[idx] = null
    albumResults.value = updated

    if (wasHighlighted) {
      currentHighlightIndex.value = -1
      lockedHighlightIndex.value = null
      await nextTick()
      updateHighlightFromScroll()
    }
  }
}

// ========== 收藏夹选择弹窗 ==========

type PickerMode = 'batch' | 'single'

const showFolderPicker = ref(false)
const pickerMode = ref<PickerMode>('batch')
const pickerTargetItem = ref<SearchResultItem | null>(null)
const pickerOfflineFolders = ref<FolderEntry[]>([])

async function refreshOnlineFolderData() {
  if (!isLoggedIn.value) {
    clearFavoriteFolders()
    return
  }
  await refreshFavoriteFolders(accountId.value)
}

function openFolderPickerForMode() {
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

function openBatchSave() {
  const hasResults = albumResults.value.some((a) => a !== null)
  if (!hasResults) return
  pickerMode.value = 'batch'
  pickerTargetItem.value = null
  openFolderPickerForMode()
}

async function executeSingleFavorite(
  item: SearchResultItem,
  payload: { folderId: string; source: 'online' | 'offline' },
) {
  try {
    if (payload.source === 'online') {
      const album = await JmcomicService.getAlbum(item.id)
      if (album?.isFavorite && payload.folderId === '0') {
        showToast('该本子已在收藏夹中', 'medium')
        return
      }
      await JmcomicService.favoriteToFolder(item.id, payload.folderId)
      invalidateFavoritePageCache()
      invalidateFavoriteFolders()
      void refreshOnlineFolderData()
      showToast('已收藏到在线收藏夹', 'success')
    } else {
      if (offlineFavIds.value.has(item.id) || bothFavIds.value.has(item.id)) {
        showToast('该本子已在离线收藏夹中', 'medium')
        return
      }
      await OfflineFavoriteService.addItem(payload.folderId, item)
      invalidateFavoritePageCache()
      offlineFavIds.value = new Set([...offlineFavIds.value, item.id])
      showToast('已收藏到离线收藏夹', 'success')
    }
  } catch (e: any) {
    showToast(sanitizeError(e, '收藏失败'), 'danger')
  }
}

async function onPickerSelect(payload: { folderId: string; source: 'online' | 'offline' }) {
  showFolderPicker.value = false

  if (pickerMode.value === 'single' && pickerTargetItem.value) {
    const item = pickerTargetItem.value
    pickerTargetItem.value = null
    void executeSingleFavorite(item, payload)
    return
  }

  // 批量保存
  const validResults = albumResults.value.filter((a): a is AlbumDetail => a !== null)

  // 去重
  let alreadyFavIds: Set<string>
  if (payload.source === 'online') {
    if (showFavStatus.value) {
      alreadyFavIds = new Set([...onlineFavIds.value, ...bothFavIds.value])
    } else {
      alreadyFavIds = await fetchAllOnlineFavIds()
    }
  } else {
    if (showFavStatus.value) {
      alreadyFavIds = new Set([...offlineFavIds.value, ...bothFavIds.value])
    } else {
      alreadyFavIds = await fetchAllOfflineFavIds()
    }
  }

  const toAdd = validResults
    .map((a) => albumToSearchItem(a))
    .filter((item) => !alreadyFavIds.has(item.id))

  if (toAdd.length === 0) {
    await showToast('所有本子已收藏', 'medium')
    return
  }

  showProgressModal.value = true
  progressCurrent.value = 0
  progressCurrentItem.value = ''

  try {
    if (payload.source === 'offline') {
      progressTitle.value = '正在保存到离线收藏夹'
      progressTotal.value = 1
      await OfflineFavoriteService.addItems(payload.folderId, toAdd)
      invalidateFavoritePageCache()
      progressCurrent.value = 1
      await showToast(`已保存 ${toAdd.length} 个本子到离线`, 'success')
    } else {
      progressTitle.value = '正在保存到在线收藏夹'
      progressTotal.value = toAdd.length
      let ok = 0
      const failed: string[] = []
      for (const item of toAdd) {
        try {
          await JmcomicService.favoriteToFolder(item.id, payload.folderId)
          ok++
        } catch {
          failed.push(item.title || item.id)
        }
        progressCurrent.value = ok + failed.length
        progressCurrentItem.value = item.title || item.id
      }
      if (failed.length > 0) {
        await showToast(
          `已保存 ${ok}/${toAdd.length} 个，失败 ${failed.length} 项：${failed.slice(0, 3).join('、')}${failed.length > 3 ? ' 等' : ''}`,
          'medium',
        )
      } else {
        await showToast(`已保存 ${ok} 个本子到在线`, 'success')
      }
      if (ok > 0) {
        invalidateFavoriteFolders()
        invalidateFavoritePageCache()
        void refreshOnlineFolderData()
      }
    }
  } catch (e: any) {
    await showToast(sanitizeError(e, '保存失败'), 'danger')
  } finally {
    showProgressModal.value = false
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

// ========== 进度弹窗 ==========

const showProgressModal = ref(false)
const progressTitle = ref('')
const progressCurrent = ref(0)
const progressTotal = ref(0)
const progressCurrentItem = ref('')

const progressPercent = computed(() => {
  if (progressTotal.value <= 0) return 0
  return Math.round((progressCurrent.value / progressTotal.value) * 100)
})
</script>

<style scoped>
/* ---- Header ---- */

:deep(ion-toolbar) {
  --min-height: auto;
  --padding-top: 0;
  --padding-bottom: 0;
}

.toolbar-content {
  --desktop-page-max-width: 1000px;
  width: 100%;
  max-width: 1000px;
  margin-inline: auto;
}

.header-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 14px 6px;
}

.toolbar-start {
  flex: 1;
  padding-bottom: 0;
}

.header-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 10px;
  border: 1px solid var(--jq-border-accent-soft);
  border-radius: 999px;
  background: var(--jq-surface-action);
  color: var(--jq-action-label);
  font-size: 12px;
  cursor: pointer;
  transition: background-color 0.2s ease;
}

.header-btn:active {
  background: var(--jq-action-item-pressed-bg);
}

.header-btn.active {
  background: var(--jq-action-accent);
  color: var(--jq-action-primary-text);
  border-color: var(--jq-border-accent-selected);
}

.header-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.header-btn-label {
  font-size: 12px;
}

/* ---- 源文本下方操作行 ---- */

.source-actions-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 14px 8px;
  flex-wrap: wrap;
}

.fav-toggle-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  user-select: none;
}

.fav-toggle-text {
  font-size: 12px;
  color: var(--jq-action-label);
  font-weight: 600;
}

.fav-toggle {
  position: relative;
  width: 42px;
  height: 24px;
  border: 0;
  border-radius: 999px;
  background: var(--jq-control-toggle-track);
  cursor: pointer;
  transition: background-color 0.2s ease;
  flex-shrink: 0;
}

.fav-toggle:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.fav-toggle.on {
  background: var(--jq-favorite-online);
}

.fav-toggle-knob {
  position: absolute;
  top: 2px;
  left: 2px;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: var(--jq-control-toggle-thumb);
  box-shadow: 0 1px 4px var(--jq-shadow-toggle-thumb);
  transition: transform 0.2s ease;
}

.fav-toggle.on .fav-toggle-knob {
  transform: translateX(18px);
}

.fav-toggle-spinner {
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  --color: var(--jq-action-label);
  width: 14px;
  height: 14px;
}

.save-list-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 32px;
  padding: 0 14px;
  border: 1px solid var(--jq-border-save-list);
  border-radius: 999px;
  background: var(--jq-surface-content);
  color: var(--jq-action-label);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 0.2s ease;
}

.save-list-btn:active {
  background: var(--jq-action-item-pressed-bg);
}

.save-list-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.save-list-icon {
  font-size: 16px;
  flex-shrink: 0;
}

/* ---- 源文本区域 ---- */

.source-area {
  margin: 0 14px 8px;
  border-radius: 14px;
  background: var(--jq-surface-content);
  overflow: hidden;
}

.edit-toolbar {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 10px 4px;
}

.edit-fields,
.edit-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.edit-actions {
  overflow-x: auto;
  padding-bottom: 2px;
  scrollbar-width: none;
}

.edit-actions::-webkit-scrollbar {
  display: none;
}

.edit-input {
  flex: 1;
  min-width: 0;
  height: 28px;
  padding: 0 8px;
  border: 1px solid var(--jq-border-control);
  border-radius: 8px;
  font-size: 12px;
  color: var(--jq-text-field);
  background: var(--jq-surface-field);
  outline: none;
}

.edit-input:focus {
  border-color: var(--jq-focus-ring-control);
}

.edit-btn {
  flex-shrink: 0;
  min-height: 28px;
  padding: 0 10px;
  border: 1px solid var(--jq-border-accent-soft);
  border-radius: 999px;
  background: var(--jq-surface-action);
  color: var(--jq-action-label);
  font-size: 11px;
  cursor: pointer;
  white-space: nowrap;
}

.edit-btn:active {
  background: var(--jq-action-item-pressed-bg);
}

.edit-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.edit-btn.apply {
  background: var(--jq-action-accent);
  color: var(--jq-action-primary-text);
  border-color: var(--jq-border-accent-selected);
}

.source-textarea {
  display: block;
  width: 100%;
  padding: 8px 12px 10px;
  border: 0;
  resize: vertical;
  font-family: 'Courier New', Courier, monospace;
  font-size: 13px;
  line-height: 1.65;
  color: var(--jq-text-field);
  background: transparent;
  outline: none;
  box-sizing: border-box;
}

.source-scroll {
  max-height: 200px;
  overflow-y: auto;
  padding: 10px 14px;
}

.source-line {
  margin: 0;
  padding: 3px 8px;
  border-radius: 4px;
  font-family: 'Courier New', Courier, monospace;
  font-size: 13px;
  line-height: 1.65;
  color: var(--jq-text-label-strong);
  white-space: pre-wrap;
  word-break: break-all;
  cursor: pointer;
  transition: background-color 0.15s ease;
}

.source-line:hover {
  background: var(--jq-surface-chip-light);
}

.source-id {
  margin: 0;
  padding: 0;
  border: 0;
  border-radius: 2px;
  font: inherit;
  line-height: inherit;
  color: inherit;
  cursor: pointer;
}

.source-id:focus-visible {
  outline: 2px solid var(--jq-focus-ring-strong);
  outline-offset: 1px;
}

.source-line.current-line {
  background: var(--jq-action-current-bg);
  border-left: 3px solid var(--jq-border-accent-selected);
  padding-left: 5px;
}

.source-line.no-results {
  color: var(--jq-text-muted);
}

.hl-valid {
  background: var(--jq-parse-valid-bg);
  color: var(--jq-parse-valid-text);
  font-weight: 700;
  border-radius: 2px;
}

.hl-invalid {
  background: var(--jq-parse-invalid-bg);
  color: var(--jq-parse-invalid-text);
  text-decoration: line-through;
  border-radius: 2px;
}

.hl-failed {
  background: var(--jq-parse-failed-bg);
  color: var(--jq-parse-failed-text);
  font-weight: 600;
  border-radius: 2px;
}

/* ---- 收藏状态图例 ---- */
.fav-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  padding: 8px 14px;
  font-size: 11px;
}

.fav-legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--jq-text-metadata);
}

.fav-legend-dot {
  width: 12px;
  height: 12px;
  border-radius: 3px;
  flex-shrink: 0;
}

.fav-legend-dot.online {
  background: var(--jq-favorite-online);
}

.fav-legend-dot.offline {
  background: var(--jq-favorite-offline);
}

.fav-legend-dot.both {
  background: var(--jq-favorite-both);
}

/* ---- 结果区域 ---- */

.page-shell {
  /* 为末尾卡片保留半个视口的滚动空间，使其也能移动到高亮中心。 */
  padding-bottom: 50vh;
}

@media (min-width: 680px) {
  .page-shell {
    --desktop-page-max-width: 1000px;
    max-width: 1000px;
    margin-right: auto;
    margin-left: auto;
  }
}

/* ---- 收藏状态边框（:deep 穿透到 SearchResultContainer 内部） ---- */

:deep(.fav-online) {
  border: 2px solid var(--jq-favorite-online);
}

:deep(.fav-offline) {
  border: 2px solid var(--jq-favorite-offline);
}

:deep(.fav-both) {
  border: 2px solid var(--jq-favorite-both);
}

/* ---- 当前结果卡片 ---- */

:deep(.entry-highlighted) {
  background: var(--jq-action-tinted-bg);
  box-shadow:
    0 0 0 2px var(--jq-shadow-highlight-outline),
    5px 12px 28px var(--jq-shadow-content-card);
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

/* ---- 上下文菜单 ---- */

.card-context-menu {
  display: flex;
  flex-direction: column;
  min-width: 140px;
  padding: 6px;
  border-radius: 14px;
  background: var(--jq-surface-sheet);
  box-shadow: 0 12px 36px var(--jq-shadow-popup);
  z-index: 50;
  overflow: hidden;
}

.card-menu-item {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-height: 42px;
  padding: 10px 14px;
  border: 0;
  border-radius: 10px;
  background: transparent;
  color: var(--jq-text-body);
  font: inherit;
  font-size: 14px;
  font-weight: 600;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.12s ease;
}

.card-menu-item:active {
  background: var(--jq-action-item-pressed-bg);
}

.card-menu-item--danger {
  color: var(--jq-status-danger);
}

.card-menu-item--danger:active {
  background: var(--jq-action-destructive-menu-pressed-bg);
}

.card-menu-icon {
  flex-shrink: 0;
  font-size: 17px;
  color: var(--jq-text-label);
}

.card-menu-item--danger .card-menu-icon {
  color: var(--jq-status-danger);
}

/* ---- 进度弹窗 ---- */

.progress-overlay {
  position: fixed;
  inset: 0;
  z-index: 100;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--jq-backdrop-progress);
  backdrop-filter: blur(2px);
}

.progress-dialog {
  width: min(320px, 80vw);
  padding: 24px 22px 20px;
  border-radius: 20px;
  background: var(--jq-surface-sheet);
  box-shadow: 0 16px 40px var(--jq-shadow-modal);
  text-align: center;
}

.progress-title {
  margin-bottom: 16px;
  font-size: 15px;
  font-weight: 700;
  color: var(--jq-text-title);
}

.progress-bar {
  height: 8px;
  border-radius: 999px;
  background: var(--jq-progress-batch-track);
  overflow: hidden;
  margin-bottom: 8px;
}

.progress-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, var(--jq-progress-download-start), var(--jq-progress-fill-start));
  transition: width 0.25s ease;
}

.progress-percent {
  margin-bottom: 8px;
  font-size: 22px;
  font-weight: 700;
  color: var(--jq-progress-download-text);
}

.progress-count {
  margin-bottom: 6px;
  font-size: 12px;
  color: var(--jq-text-progress-detail);
}

.progress-file {
  margin-bottom: 10px;
  font-size: 11px;
  color: var(--jq-text-feedback-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.progress-warning {
  font-size: 11px;
  color: var(--jq-status-batch-progress-warning);
  font-weight: 600;
}
</style>
