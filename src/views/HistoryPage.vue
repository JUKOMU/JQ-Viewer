<template>
  <IonPage>
    <IonHeader class="ion-no-border">
      <IonToolbar>
        <div class="toolbar-start">
          <MenuToggleButton />
        </div>
        <div class="tab-bar desktop-page-content">
          <button
            type="button"
            class="tab-btn"
            :class="{ active: activeTab === 'browse' }"
            :disabled="browseSelection.active.value || parseSelection.active.value"
            @click="switchTab('browse')"
          >
            浏览历史
          </button>
          <button
            type="button"
            class="tab-btn"
            :class="{ active: activeTab === 'parse' }"
            :disabled="browseSelection.active.value || parseSelection.active.value"
            @click="switchTab('parse')"
          >
            解析历史
          </button>
        </div>
      </IonToolbar>
    </IonHeader>
    <IonContent ref="contentRef" :scroll-events="true" @ion-scroll="onScroll">
      <div class="page-shell desktop-page-content">
        <div v-show="activeTab === 'browse'" class="tab-content">
          <div v-if="!browseOverviewLoaded && browseOverviewError" class="history-error">
            <IonIcon :icon="timeOutline" class="empty-icon" />
            <p>浏览历史加载失败</p>
            <button type="button" class="retry-btn" @click="retryBrowseOverview">重试</button>
          </div>
          <div v-else-if="!browseOverviewLoaded" class="empty-state">
            <IonSpinner name="dots" />
          </div>
          <div v-else-if="browseGroups.length === 0" class="empty-state">
            <IonIcon :icon="timeOutline" class="empty-icon" />
            <p>暂无浏览记录</p>
            <p class="empty-hint">开始浏览本子，记录将自动出现在这里</p>
          </div>
          <template v-else>
            <div class="section-header">
              <span class="section-title">共 {{ browseTotalCount }} 条记录</span>
              <div class="section-actions">
                <button
                  type="button"
                  class="clear-btn"
                  :disabled="browseSelection.active.value"
                  @click="confirmClearBrowse"
                >
                  清空
                </button>
                <button
                  type="button"
                  class="clear-btn"
                  :disabled="browseSelection.active.value"
                  @click="enterHistorySelection('browse')"
                >
                  多选
                </button>
              </div>
            </div>
            <div class="card-list">
              <section v-for="group in browseGroups" :key="group.key" class="date-group">
                <h2 class="date-group-heading">
                  <button
                    :id="browseGroupToggleId(group.key)"
                    type="button"
                    class="date-group-toggle"
                    :aria-expanded="!isBrowseGroupCollapsed(group.key)"
                    :disabled="browseSelection.active.value || historySelectionExecuting"
                    :aria-controls="browseGroupContentId(group.key)"
                    :aria-label="`${isBrowseGroupCollapsed(group.key) ? '展开' : '收起'}${group.label}`"
                    @click="toggleBrowseGroup(group.key, $event)"
                  >
                    <span>
                      {{ group.label }}
                      <span class="date-group-count">({{ group.totalCount }})</span>
                    </span>
                    <IonIcon
                      class="date-group-toggle-icon"
                      :class="{ collapsed: isBrowseGroupCollapsed(group.key) }"
                      :icon="chevronDownOutline"
                      aria-hidden="true"
                    />
                  </button>
                </h2>
                <div
                  v-show="!isBrowseGroupCollapsed(group.key)"
                  :id="browseGroupContentId(group.key)"
                  class="date-group-content"
                  role="region"
                  :aria-labelledby="browseGroupToggleId(group.key)"
                >
                  <div class="date-group-content-inner">
                    <div class="date-group-cards">
                      <div
                        v-for="item in group.items"
                        :key="item.id"
                        class="browse-card"
                        :class="{
                          'long-pressing': historyPressedCard === `browse:${item.id}`,
                          'multi-unselected':
                            browseSelection.active.value &&
                            !browseSelection.selected.value.has(item.id),
                          'multi-selected': browseSelection.selected.value.has(item.id),
                        }"
                        @pointerdown="startHistoryLongPress('browse', item.id, $event)"
                        @pointermove="handleHistoryPointerMove"
                        @pointerup="endHistoryLongPress"
                        @pointercancel="endHistoryLongPress"
                        @click="handleBrowseCardClick(item)"
                      >
                        <div class="card-cover-wrap">
                          <LoadableImage
                            :src="item.coverUrl"
                            class="card-cover"
                            alt=""
                            album-cover
                          />
                        </div>
                        <div class="card-body">
                          <h3 class="card-title">{{ item.albumTitle }}</h3>
                          <div class="card-id">ID: {{ item.albumId }}</div>
                          <div class="card-meta">作者：{{ item.authors }}</div>
                          <div class="card-meta">{{ formatRelativeTime(item.timestamp) }}</div>
                          <div v-if="item.chapterTitle" class="card-chapter">
                            <IonIcon :icon="bookOutline" class="chapter-icon" />
                            <span>{{ item.chapterTitle }}</span>
                          </div>
                        </div>
                        <button
                          v-if="!browseSelection.active.value"
                          type="button"
                          class="card-more-btn"
                          :class="{ active: contextMenu?.item.id === item.id }"
                          aria-label="更多操作"
                          @pointerdown.stop
                          @click.stop="openContextMenu(item, $event)"
                        >
                          <IonIcon :icon="ellipsisVertical" />
                        </button>
                        <input
                          v-else
                          type="checkbox"
                          class="history-select-mark"
                          :checked="browseSelection.selected.value.has(item.id)"
                          :aria-label="`${browseSelection.selected.value.has(item.id) ? '取消选择' : '选择'}${item.albumTitle}`"
                          @pointerdown.stop
                          @click.stop
                          @change.stop="browseSelection.toggle(item.id)"
                        />
                      </div>
                    </div>
                    <div
                      :ref="(element) => setBrowseGroupSentinel(group.key, element)"
                      class="browse-group-sentinel"
                      aria-hidden="true"
                    ></div>
                    <div v-if="group.loading" class="browse-group-loader">
                      <IonSpinner name="dots" />
                    </div>
                    <button
                      v-else-if="group.error"
                      type="button"
                      class="browse-group-retry"
                      @click="retryBrowseGroup(group.key)"
                    >
                      加载失败，点击重试
                    </button>
                  </div>
                </div>
              </section>
            </div>
          </template>
        </div>

        <div v-show="activeTab === 'parse'" class="tab-content">
          <div v-if="parseItems.length === 0" class="empty-state">
            <IonIcon :icon="documentTextOutline" class="empty-icon" />
            <p>暂无解析记录</p>
            <p class="empty-hint">解析搜索关键词后，记录会显示在这里</p>
          </div>
          <template v-else>
            <div class="section-header">
              <span class="section-title">共 {{ parseTotalCount }} 条记录</span>
              <div class="section-actions">
                <button
                  type="button"
                  class="clear-btn"
                  :disabled="parseSelection.active.value"
                  @click="confirmClearParse"
                >
                  清空
                </button>
                <button
                  type="button"
                  class="clear-btn"
                  :disabled="parseSelection.active.value"
                  @click="enterHistorySelection('parse')"
                >
                  多选
                </button>
              </div>
            </div>
            <TransitionGroup name="parse-history-list" tag="div" class="card-list">
              <div
                v-for="item in parseItems"
                :key="item.id"
                class="parse-card"
                :class="{
                  'long-pressing': historyPressedCard === `parse:${item.id}`,
                  'multi-unselected':
                    parseSelection.active.value && !parseSelection.selected.value.has(item.id),
                  'multi-selected': parseSelection.selected.value.has(item.id),
                }"
                @pointerdown="startHistoryLongPress('parse', item.id, $event)"
                @pointermove="handleHistoryPointerMove"
                @pointerup="endHistoryLongPress"
                @pointercancel="endHistoryLongPress"
                @click="handleParseCardClick(item)"
              >
                <div class="parse-icon-wrap">
                  <IonIcon :icon="documentTextOutline" />
                </div>
                <div class="parse-body">
                  <div class="parse-text">{{ item.text }}</div>
                  <div class="parse-meta">
                    <span
                      class="parse-mode-badge"
                      :class="item.mode === 'batch-mode' ? 'mode-batch' : 'mode-single'"
                    >
                      {{ item.mode === 'batch-mode' ? '批量解析' : '单个解析' }}
                    </span>
                    <span class="parse-time">{{ formatRelativeTime(item.timestamp) }}</span>
                  </div>
                </div>
                <button
                  v-if="!parseSelection.active.value"
                  type="button"
                  class="card-more-btn"
                  :class="{ active: contextMenu?.item.id === item.id }"
                  aria-label="更多操作"
                  @pointerdown.stop
                  @click.stop="openContextMenu(item, $event)"
                >
                  <IonIcon :icon="ellipsisVertical" />
                </button>
                <input
                  v-else
                  type="checkbox"
                  class="history-select-mark"
                  :checked="parseSelection.selected.value.has(item.id)"
                  :aria-label="`${parseSelection.selected.value.has(item.id) ? '取消选择' : '选择'}${item.text}`"
                  @pointerdown.stop
                  @click.stop
                  @change.stop="parseSelection.toggle(item.id)"
                />
              </div>
            </TransitionGroup>
          </template>
        </div>

        <div v-if="activeTab === 'parse' && loadingMoreByTab.parse" class="history-list-loader">
          <IonSpinner name="dots" />
        </div>
      </div>
    </IonContent>
    <CardContextMenu
      :visible="Boolean(contextMenu)"
      :anchor="contextMenu?.anchor ?? null"
      :actions="contextMenuActions"
      @close="closeContextMenu"
      @select="handleContextMenuAction"
    />
    <div
      v-if="activeHistorySelection.active.value"
      class="multi-select-overlay multi-select-overlay--flush"
    >
      <MultiSelectInfoBar
        :count="activeHistorySelection.count.value"
        :preparing="historySelectionPreparing"
        :preparing-action="historySelectionPreparingAction"
        :all-selected="activeHistorySelection.allSelected.value"
        @cancel="exitHistorySelection"
        @select-all="prepareHistorySelection(false)"
        @invert="prepareHistorySelection(true)"
      />
      <MultiSelectActionBar
        :actions="[{ id: 'delete', label: '删除' }]"
        :disabled="
          !activeHistorySelection.count.value ||
          historySelectionPreparing ||
          historySelectionExecuting
        "
        @action="executeHistoryDelete"
      />
    </div>
    <BatchProgressOverlay
      v-if="historySelectionExecuting"
      title="正在删除历史记录"
      :current="historySelectionCurrent"
      :total="historySelectionTotal"
      unit="条记录"
    />
  </IonPage>
</template>

<script setup lang="ts">
import LoadableImage from '@/components/common/LoadableImage.vue'
defineOptions({ name: 'HistoryPage' })

import { computed, nextTick, onActivated, onDeactivated, onMounted, reactive, ref } from 'vue'
import type { ComponentPublicInstance } from 'vue'
import { useRouter } from 'vue-router'
import { IonContent, IonIcon, IonPage, IonSpinner, useBackButton } from '@ionic/vue'
import { createAppAlert } from '@/services/AppAlertService'
import { JmcomicService, showToast } from '@/services/JmcomicService'
import {
  bookOutline,
  chevronDownOutline,
  copyOutline,
  documentTextOutline,
  ellipsisVertical,
  informationCircleOutline,
  timeOutline,
  trashOutline,
  listOutline,
} from 'ionicons/icons'
import { HistoryService } from '@/services/HistoryService'
import type {
  BrowseHistoryItem,
  HistoryPageResult,
  ParseHistoryItem,
} from '@/services/JmcomicTypes'
import { BROWSE_GROUP_DEFINITIONS, createBrowseHistorySnapshot } from '@/utils/historyDateGroups'
import type { BrowseGroupKey, BrowseHistoryGroupSnapshot } from '@/utils/historyDateGroups'
import MenuToggleButton from '@/components/common/MenuToggleButton.vue'
import CardContextMenu from '@/components/common/CardContextMenu.vue'
import MultiSelectInfoBar from '@/components/common/MultiSelectInfoBar.vue'
import MultiSelectActionBar from '@/components/common/MultiSelectActionBar.vue'
import BatchProgressOverlay from '@/components/common/BatchProgressOverlay.vue'
import { useMultiSelect } from '@/composables/useMultiSelect'

const PAGE_SIZE = 50
const router = useRouter()
const contentRef = ref<InstanceType<typeof IonContent>>()
const scrollEl = ref<HTMLElement | null>(null)
type HistoryTab = 'browse' | 'parse'

const activeTab = ref<HistoryTab>('browse')
const browseSelection = useMultiSelect<number>()
const parseSelection = useMultiSelect<number>()
const activeHistorySelection = computed(() =>
  activeTab.value === 'browse' ? browseSelection : parseSelection,
)
const historySelectionPreparing = ref(false)
const historySelectionPreparingAction = ref<'select-all' | 'invert' | null>(null)
const historySelectionExecuting = ref(false)
const historySelectionCurrent = ref(0)
const historySelectionTotal = ref(0)
let historyLongPressTimer: ReturnType<typeof setTimeout> | null = null
let historyLongPressSuppressClick = false
let historyLongPressStartPoint: { x: number; y: number } | null = null
const historyPressedCard = ref<string | null>(null)
const parseItems = ref<ParseHistoryItem[]>([])
const browseTotalCount = ref(0)
const parseTotalCount = ref(0)
const parseHasMore = ref(true)
const loadingMoreByTab = reactive<Record<HistoryTab, boolean>>({ browse: false, parse: false })
let parseMorePromise: Promise<void> | null = null
let parseDeleteInProgress = false
const tabLoaded = reactive<Record<HistoryTab, boolean>>({ browse: false, parse: false })
const tabHasSnapshotMetadata = reactive<Record<HistoryTab, boolean>>({
  browse: true,
  parse: false,
})
const tabLoadPromises: Record<HistoryTab, Promise<void> | null> = {
  browse: null,
  parse: null,
}
const tabRequestGeneration = reactive<Record<HistoryTab, number>>({ browse: 0, parse: 0 })
const tabScrollPositions = reactive<Record<HistoryTab, number>>({ browse: 0, parse: 0 })
const isTabTransitioning = ref(false)
let tabTransitionId = 0
let wasDeactivated = false
const collapsedBrowseGroups = ref<Set<BrowseGroupKey>>(new Set())

interface BrowseGroupState {
  key: BrowseGroupKey
  label: string
  startInclusive: number | null
  endExclusive: number | null
  items: BrowseHistoryItem[]
  totalCount: number
  offset: number
  hasMore: boolean
  loaded: boolean
  loading: boolean
  error: boolean
  generation: number
}

function createBrowseGroupState(key: BrowseGroupKey, label: string): BrowseGroupState {
  return {
    key,
    label,
    startInclusive: null,
    endExclusive: null,
    items: [],
    totalCount: 0,
    offset: 0,
    hasMore: false,
    loaded: false,
    loading: false,
    error: false,
    generation: 0,
  }
}

const browseGroupStates = reactive(
  Object.fromEntries(
    BROWSE_GROUP_DEFINITIONS.map(({ key, label }) => [key, createBrowseGroupState(key, label)]),
  ) as Record<BrowseGroupKey, BrowseGroupState>,
)
const browseSnapshot = ref<BrowseHistoryGroupSnapshot | null>(null)
const browseOverviewLoaded = ref(false)
const browseOverviewLoading = ref(false)
const browseOverviewError = ref(false)
const browseGroupPromises = new Map<BrowseGroupKey, Promise<void>>()
const browseGroupSentinels = new Map<BrowseGroupKey, HTMLElement>()

const browseGroups = computed(() => {
  const snapshot = browseSnapshot.value
  if (!snapshot) return []
  return snapshot.ranges
    .map((range) => browseGroupStates[range.key])
    .filter((group) => group.totalCount > 0)
})

function browseGroupToggleId(key: BrowseGroupKey): string {
  return `history-group-toggle-${key}`
}

function browseGroupContentId(key: BrowseGroupKey): string {
  return `history-group-content-${key}`
}

function isBrowseGroupCollapsed(key: BrowseGroupKey): boolean {
  return collapsedBrowseGroups.value.has(key)
}

function isContextMenuInBrowseGroup(key: BrowseGroupKey): boolean {
  const menu = contextMenu.value
  if (!menu || menu.type !== 'browse') return false
  return browseGroupStates[key].items.some((item) => item.id === menu.item.id)
}

async function toggleBrowseGroup(key: BrowseGroupKey, event: MouseEvent) {
  if (browseSelection.active.value) return
  const header = (event.currentTarget as HTMLElement).parentElement as HTMLElement
  const headerTop = header.getBoundingClientRect().top
  const next = new Set(collapsedBrowseGroups.value)
  if (next.has(key)) next.delete(key)
  else {
    if (isContextMenuInBrowseGroup(key)) closeContextMenu()
    next.add(key)
  }
  collapsedBrowseGroups.value = next
  await nextTick()
  if (!next.has(key)) {
    const group = browseGroupStates[key]
    if (group.totalCount > 0 && (!group.loaded || group.error)) {
      void loadBrowseGroup(key)
    }
    void checkBrowseGroupSentinels()
  } else {
    const scrollElement = await resolveScrollElement()
    if (scrollElement) {
      scrollElement.scrollTop += header.getBoundingClientRect().top - headerTop
    }
  }
}

type IonContentElement = HTMLElement & {
  getScrollElement?: () => Promise<HTMLElement | null>
}

async function resolveScrollElement(): Promise<HTMLElement | null> {
  if (scrollEl.value) return scrollEl.value
  const contentEl = contentRef.value?.$el as IonContentElement | undefined
  if (!contentEl?.getScrollElement) return null
  scrollEl.value = await contentEl.getScrollElement()
  return scrollEl.value
}

function setBrowseGroupSentinel(
  key: BrowseGroupKey,
  element: Element | ComponentPublicInstance | null,
) {
  if (element instanceof HTMLElement) browseGroupSentinels.set(key, element)
  else browseGroupSentinels.delete(key)
}

interface NormalizedHistoryPage<T> extends HistoryPageResult<T> {
  legacyArray: boolean
}

function normalizeHistoryPage<T>(
  result: HistoryPageResult<T> | T[] | null,
): NormalizedHistoryPage<T> | null {
  if (result === null) return null
  if (Array.isArray(result)) {
    return { items: result, totalCount: result.length, legacyArray: true }
  }
  const hasTotalCount = Number.isFinite(result.totalCount)
  return {
    items: result.items,
    totalCount: hasTotalCount ? Math.max(0, result.totalCount) : result.items.length,
    legacyArray: !hasTotalCount,
  }
}

function updateParseTotalCount(totalCount: number, hasMore = parseItems.value.length < totalCount) {
  parseTotalCount.value = Math.max(0, totalCount)
  parseHasMore.value = hasMore
}

function getBrowseGroupCount(
  groupCounts: Partial<Record<BrowseGroupKey, number>>,
  key: BrowseGroupKey,
): number {
  const count = groupCounts[key]
  return Number.isFinite(count) ? Math.max(0, count as number) : 0
}

function applyBrowseOverview(
  snapshot: BrowseHistoryGroupSnapshot,
  totalCount: number,
  groupCounts: Partial<Record<BrowseGroupKey, number>>,
) {
  browseSnapshot.value = snapshot
  browseTotalCount.value = Number.isFinite(totalCount) ? Math.max(0, totalCount) : 0

  for (const range of snapshot.ranges) {
    const group = browseGroupStates[range.key]
    group.label = BROWSE_GROUP_DEFINITIONS.find((definition) => definition.key === range.key)!.label
    group.startInclusive = range.startInclusive
    group.endExclusive = range.endExclusive
    group.totalCount = getBrowseGroupCount(groupCounts, range.key)
    if (group.totalCount === 0) {
      group.items.splice(0)
      group.offset = 0
      group.hasMore = false
      group.loaded = false
      group.loading = false
      group.error = false
    } else {
      group.hasMore = group.offset < group.totalCount
    }
  }
}

function isBrowseGroupLoadCurrent(
  key: BrowseGroupKey,
  groupGeneration: number,
  browseGeneration: number,
): boolean {
  return (
    browseGeneration === tabRequestGeneration.browse &&
    groupGeneration === browseGroupStates[key].generation
  )
}

function loadBrowseGroup(
  key: BrowseGroupKey,
  options: {
    reset?: boolean
    targetCount?: number
    browseGeneration?: number
  } = {},
): Promise<void> {
  const existingPromise = browseGroupPromises.get(key)
  if (existingPromise) return existingPromise

  const group = browseGroupStates[key]
  if (group.totalCount <= 0) return Promise.resolve()
  if (!options.reset && group.loaded && !group.hasMore && !group.error) {
    return Promise.resolve()
  }

  if (options.reset) {
    group.generation += 1
    group.items.splice(0)
    group.offset = 0
    group.loaded = false
    group.hasMore = group.totalCount > 0
    group.error = false
  }

  const groupGeneration = group.generation
  const browseGeneration = options.browseGeneration ?? tabRequestGeneration.browse
  const targetCount = Math.max(group.items.length + PAGE_SIZE, options.targetCount ?? 0)
  const task = (async () => {
    group.loading = true
    group.error = false
    try {
      while (
        isBrowseGroupLoadCurrent(key, groupGeneration, browseGeneration) &&
        group.hasMore &&
        group.items.length < targetCount
      ) {
        const page = normalizeHistoryPage(
          await HistoryService.getBrowseHistory(PAGE_SIZE, group.offset, {
            startInclusive: group.startInclusive,
            endExclusive: group.endExclusive,
          }),
        )
        if (!isBrowseGroupLoadCurrent(key, groupGeneration, browseGeneration)) return
        if (!page) {
          group.error = true
          return
        }

        if (!page.legacyArray) group.totalCount = Math.max(0, page.totalCount)
        const knownIds = new Set(group.items.map((item) => item.id))
        for (const item of page.items) {
          if (!knownIds.has(item.id)) {
            group.items.push(item)
            knownIds.add(item.id)
          }
        }
        group.offset += page.items.length
        group.loaded = true
        group.hasMore = page.legacyArray
          ? page.items.length === PAGE_SIZE
          : page.items.length > 0 && group.offset < group.totalCount
        if (page.items.length === 0) group.hasMore = false
      }
    } catch {
      if (isBrowseGroupLoadCurrent(key, groupGeneration, browseGeneration)) group.error = true
    } finally {
      if (isBrowseGroupLoadCurrent(key, groupGeneration, browseGeneration)) {
        group.loading = false
      }
    }

    if (isBrowseGroupLoadCurrent(key, groupGeneration, browseGeneration)) {
      await nextTick()
      const scrollElement = await resolveScrollElement()
      if (
        activeTab.value === 'browse' &&
        scrollElement &&
        (scrollElement.clientHeight > 0 || scrollElement.scrollHeight > 0)
      ) {
        void checkBrowseGroupSentinels()
      }
    }
  })()
  browseGroupPromises.set(key, task)
  void task.finally(() => {
    if (browseGroupPromises.get(key) === task) browseGroupPromises.delete(key)
  })
  return task
}

function reloadBrowseGroup(
  key: BrowseGroupKey,
  targetCount: number,
  browseGeneration: number,
): Promise<void> {
  return loadBrowseGroup(key, { reset: true, targetCount, browseGeneration })
}

function isSentinelNearViewport(sentinel: HTMLElement, scrollElement: HTMLElement): boolean {
  const containerRect = scrollElement.getBoundingClientRect()
  const sentinelRect = sentinel.getBoundingClientRect()
  const top = sentinelRect.top - containerRect.top
  const bottom = sentinelRect.bottom - containerRect.top
  return top < scrollElement.clientHeight + 200 && bottom > -200
}

async function checkBrowseGroupSentinels() {
  if (
    browseSelection.active.value ||
    historySelectionPreparing.value ||
    historySelectionExecuting.value
  )
    return
  if (activeTab.value !== 'browse' || isTabTransitioning.value || !tabLoaded.browse) return
  const scrollElement = await resolveScrollElement()
  if (!scrollElement) return

  const groups = browseGroups.value.slice(0, BROWSE_GROUP_DEFINITIONS.length)
  const hasLayout = scrollElement.clientHeight > 0 || scrollElement.scrollHeight > 0
  if (!hasLayout) {
    const firstGroup = groups.find(
      (group) =>
        !isBrowseGroupCollapsed(group.key) &&
        !group.loaded &&
        !group.loading &&
        !group.error &&
        group.hasMore,
    )
    if (firstGroup) void loadBrowseGroup(firstGroup.key)
    return
  }

  for (const group of groups) {
    if (isBrowseGroupCollapsed(group.key) || group.loading || group.error || !group.hasMore) {
      continue
    }
    const sentinel = browseGroupSentinels.get(group.key)
    if (sentinel && isSentinelNearViewport(sentinel, scrollElement)) {
      void loadBrowseGroup(group.key)
    }
  }
}

async function loadParse(generation = tabRequestGeneration.parse): Promise<boolean> {
  const page = normalizeHistoryPage(await HistoryService.getParseHistory(PAGE_SIZE, 0))
  if (!page || generation !== tabRequestGeneration.parse) return false
  parseItems.value = page.items
  tabHasSnapshotMetadata.parse = !page.legacyArray
  updateParseTotalCount(
    page.totalCount,
    page.legacyArray ? page.items.length === PAGE_SIZE : page.items.length < page.totalCount,
  )
  return true
}

function loadMoreParse(allowDuringDelete = false): Promise<void> {
  if (
    (!allowDuringDelete && parseSelection.active.value) ||
    historySelectionPreparing.value ||
    (!allowDuringDelete && historySelectionExecuting.value)
  )
    return parseMorePromise ?? Promise.resolve()
  if (parseDeleteInProgress && !allowDuringDelete) return parseMorePromise ?? Promise.resolve()
  if (!isTabReadyForPagination('parse') || loadingMoreByTab.parse || !parseHasMore.value) {
    return parseMorePromise ?? Promise.resolve()
  }
  loadingMoreByTab.parse = true
  const generation = tabRequestGeneration.parse
  const task = (async () => {
    try {
      const page = normalizeHistoryPage(
        await HistoryService.getParseHistory(PAGE_SIZE, parseItems.value.length),
      )
      if (!page || generation !== tabRequestGeneration.parse) return
      if (page.items.length > 0) parseItems.value.push(...page.items)
      updateParseTotalCount(
        page.totalCount,
        page.legacyArray
          ? page.items.length === PAGE_SIZE
          : parseItems.value.length < page.totalCount,
      )
    } finally {
      if (generation === tabRequestGeneration.parse) loadingMoreByTab.parse = false
    }
  })()
  parseMorePromise = task
  void task.finally(() => {
    if (parseMorePromise === task) parseMorePromise = null
  })
  return task
}

function updateBrowseStickyHeaders(scrollElement: HTMLElement) {
  const content = contentRef.value?.$el as HTMLElement | undefined
  const edge = scrollElement.getBoundingClientRect().top
  // 标题接触滚动区上沿时遮挡列表，直到被下一组完全推出。
  content?.querySelectorAll('.date-group-heading').forEach((header) => {
    const { top, bottom } = header.getBoundingClientRect()
    header.classList.toggle('is-stuck', top <= edge + 0.5 && bottom > edge)
  })
}

const onScroll = (event: CustomEvent<{ scrollTop?: number }>) => {
  const tab = activeTab.value
  if (isTabTransitioning.value) return

  const eventScrollTop = event.detail?.scrollTop
  if (typeof eventScrollTop === 'number') tabScrollPositions[tab] = Math.max(0, eventScrollTop)
  if (tab === 'browse' && scrollEl.value) updateBrowseStickyHeaders(scrollEl.value)

  if (!isTabReadyForPagination(tab)) return

  if (tab === 'browse') {
    void checkBrowseGroupSentinels()
    return
  }

  const el = scrollEl.value
  if (!el) return
  const threshold = 200
  if (el.scrollHeight - el.scrollTop - el.clientHeight < threshold) {
    void loadMoreParse().catch(() => undefined)
  }
}

function isTabReadyForPagination(tab: HistoryTab): boolean {
  return tabLoaded[tab] && tabLoadPromises[tab] === null
}

function saveActiveTabScrollPosition() {
  const el = scrollEl.value
  if (el) tabScrollPositions[activeTab.value] = Math.max(0, el.scrollTop)
}

async function restoreTabScrollPosition(tab: HistoryTab) {
  await nextTick()
  if (activeTab.value !== tab) return
  const el = await resolveScrollElement()
  if (!el || activeTab.value !== tab) return
  el.scrollTop = Math.max(0, tabScrollPositions[tab])
  if (tab === 'browse') updateBrowseStickyHeaders(el)
}

function beginTabTransition(): number {
  const id = ++tabTransitionId
  isTabTransitioning.value = true
  return id
}

function endTabTransition(id: number) {
  if (id === tabTransitionId) isTabTransitioning.value = false
}

async function loadBrowseOverview(
  generation: number,
  reloadGroupCounts?: ReadonlyMap<BrowseGroupKey, number>,
): Promise<boolean> {
  const nowMs = Date.now()
  const snapshot = createBrowseHistorySnapshot(nowMs)
  browseOverviewLoading.value = true
  try {
    const overview = await HistoryService.getBrowseHistoryOverview(snapshot.ranges)
    if (!overview) {
      if (generation === tabRequestGeneration.browse && !browseOverviewLoaded.value) {
        browseOverviewError.value = true
      }
      return false
    }
    if (generation !== tabRequestGeneration.browse) return false

    applyBrowseOverview(snapshot, overview.totalCount, overview.groupCounts ?? {})
    browseOverviewLoaded.value = true
    browseOverviewError.value = false

    if (reloadGroupCounts) {
      const reloads: Promise<void>[] = []
      for (const [key, targetCount] of reloadGroupCounts) {
        const group = browseGroupStates[key]
        if (targetCount > 0 && group.totalCount > 0) {
          reloads.push(reloadBrowseGroup(key, targetCount, generation))
        }
      }
      await Promise.all(reloads)
    }

    await nextTick()
    if (activeTab.value === 'browse') void checkBrowseGroupSentinels()
    return true
  } catch {
    if (generation === tabRequestGeneration.browse && !browseOverviewLoaded.value) {
      browseOverviewError.value = true
    }
    return false
  } finally {
    if (generation === tabRequestGeneration.browse) browseOverviewLoading.value = false
  }
}

function retryBrowseOverview() {
  browseOverviewError.value = false
  invalidateTab('browse')
  void ensureTabLoaded('browse')
}

function retryBrowseGroup(key: BrowseGroupKey) {
  void loadBrowseGroup(key)
}

interface EnsureTabOptions {
  browseGroupCounts?: ReadonlyMap<BrowseGroupKey, number>
}

function ensureTabLoaded(tab: HistoryTab, options: EnsureTabOptions = {}): Promise<void> {
  if (tabLoaded[tab]) return Promise.resolve()
  if (tabLoadPromises[tab]) return tabLoadPromises[tab]!

  const generation = tabRequestGeneration[tab]
  const promise = (async () => {
    try {
      const loaded =
        tab === 'browse'
          ? await loadBrowseOverview(generation, options.browseGroupCounts)
          : await loadParse(generation)
      if (loaded && generation === tabRequestGeneration[tab]) {
        tabLoaded[tab] = true
        if (tab === 'browse') {
          await nextTick()
          void checkBrowseGroupSentinels()
        }
      }
    } finally {
      if (generation === tabRequestGeneration[tab]) tabLoadPromises[tab] = null
    }
  })()
  tabLoadPromises[tab] = promise
  return promise
}

async function refreshTabOnActivation(tab: HistoryTab) {
  if (tab === 'browse') {
    if (!tabLoaded.browse) {
      if (activeTab.value === 'browse') await ensureTabLoaded('browse')
      return
    }

    const loadedGroupCounts = new Map<BrowseGroupKey, number>()
    for (const definition of BROWSE_GROUP_DEFINITIONS) {
      const group = browseGroupStates[definition.key]
      if (group.loaded && group.items.length > 0) {
        loadedGroupCounts.set(group.key, group.items.length)
      }
    }
    invalidateTab('browse')
    await ensureTabLoaded('browse', { browseGroupCounts: loadedGroupCounts })
    return
  }

  if (!tabLoaded[tab]) {
    if (activeTab.value === tab) await ensureTabLoaded(tab)
    return
  }
  if (!tabHasSnapshotMetadata[tab]) return
  invalidateTab(tab)
  await ensureTabLoaded(tab)
}

function invalidateTab(tab: HistoryTab) {
  tabRequestGeneration[tab] += 1
  tabLoaded[tab] = false
  tabLoadPromises[tab] = null
  loadingMoreByTab[tab] = false
  if (tab === 'browse') {
    browseGroupPromises.clear()
    for (const definition of BROWSE_GROUP_DEFINITIONS) {
      const group = browseGroupStates[definition.key]
      group.generation += 1
      group.loading = false
    }
  }
}

function browseGroupKeyForItem(
  itemId: number,
  preferredKey?: BrowseGroupKey,
): BrowseGroupKey | null {
  if (preferredKey && browseGroupStates[preferredKey].items.some((item) => item.id === itemId)) {
    return preferredKey
  }
  return (
    BROWSE_GROUP_DEFINITIONS.find((definition) =>
      browseGroupStates[definition.key].items.some((item) => item.id === itemId),
    )?.key ?? null
  )
}

async function reloadTabFromFirstPage(tab: HistoryTab, removedIds: number[]) {
  if (tab === 'browse') {
    const removedIdSet = new Set(removedIds)
    const reloadGroupCounts = new Map<BrowseGroupKey, number>()
    for (const definition of BROWSE_GROUP_DEFINITIONS) {
      const group = browseGroupStates[definition.key]
      const previousLength = group.items.length
      const remainingItems = group.items.filter((item) => !removedIdSet.has(item.id))
      if (remainingItems.length === previousLength) continue
      group.items = remainingItems
      group.offset = Math.max(0, group.offset - (previousLength - remainingItems.length))
      if (group.loaded && previousLength > 0) {
        reloadGroupCounts.set(definition.key, previousLength)
      }
    }
    invalidateTab('browse')
    await ensureTabLoaded('browse', { browseGroupCounts: reloadGroupCounts })
    return
  }

  if (!tabHasSnapshotMetadata[tab]) {
    const previousLength = parseItems.value.length
    const removedIdSet = new Set(removedIds)
    parseItems.value = parseItems.value.filter((item) => !removedIdSet.has(item.id))
    if (parseItems.value.length !== previousLength) {
      updateParseTotalCount(
        Math.max(0, parseTotalCount.value - (previousLength - parseItems.value.length)),
      )
    }
    return
  }

  const removedIdSet = new Set(removedIds)
  parseItems.value = parseItems.value.filter((item) => !removedIdSet.has(item.id))
  updateParseTotalCount(Math.max(0, parseTotalCount.value - removedIds.length))
  if (parseHasMore.value) await loadMoreParse(true)
}

async function deleteParseHistoryItem(id: number) {
  if (parseDeleteInProgress) return
  parseDeleteInProgress = true
  try {
    if (parseMorePromise) await parseMorePromise
    const deleted = await HistoryService.deleteParseItem(id)
    if (!deleted) {
      await showToast('删除解析记录失败，请重试', 'danger')
      return
    }
    await reloadTabFromFirstPage('parse', [id])
  } finally {
    parseDeleteInProgress = false
  }
}

async function switchTab(tab: HistoryTab) {
  if (browseSelection.active.value || parseSelection.active.value) return
  if (activeTab.value === tab) return
  const wasTransitioning = isTabTransitioning.value
  const transitionId = beginTabTransition()
  if (!wasTransitioning) saveActiveTabScrollPosition()
  activeTab.value = tab
  try {
    await ensureTabLoaded(tab)
    await restoreTabScrollPosition(tab)
    if (tab === 'browse') void checkBrowseGroupSentinels()
  } finally {
    endTabTransition(transitionId)
  }
}

onMounted(async () => {
  await resolveScrollElement()
  await ensureTabLoaded('browse')
})

onActivated(() => {
  const shouldRefreshTotals = wasDeactivated
  wasDeactivated = false
  const transitionId = beginTabTransition()
  void (async () => {
    try {
      const tab = activeTab.value
      await restoreTabScrollPosition(tab)
      if (shouldRefreshTotals) {
        await Promise.all([refreshTabOnActivation('browse'), refreshTabOnActivation('parse')])
        await restoreTabScrollPosition(tab)
      }
    } finally {
      endTabTransition(transitionId)
    }
  })()
})

onDeactivated(() => {
  exitHistorySelection()
  cancelHistoryLongPress()
  wasDeactivated = true
  saveActiveTabScrollPosition()
})

function openAlbumDetail(item: BrowseHistoryItem) {
  const authorsParam = item.authors.replace(/\s*\/\s*/g, ',')
  const chapterId = item.chapterId.trim()
  void router.push({
    path: `/album/${item.albumId}`,
    query: {
      title: item.albumTitle,
      coverUrl: item.coverUrl,
      authors: authorsParam,
      ...(chapterId ? { chapterId } : {}),
    },
  })
}

function openParseItem(item: ParseHistoryItem) {
  if (item.mode === 'batch-mode') {
    const key = `bp-${Date.now()}`
    sessionStorage.setItem(`batch-parse-text:${key}`, item.text)
    void router.push({ path: '/batch-parse', query: { key } })
  } else {
    const digits = item.text.replace(/\D/g, '')
    void router.push({ path: '/search', query: { keyword: digits } })
  }
}

// ---- 上下文菜单 ----

interface ContextMenuState {
  type: 'browse' | 'parse'
  item: BrowseHistoryItem | ParseHistoryItem
  anchor: HTMLElement
  browseGroupKey?: BrowseGroupKey
}

const contextMenu = ref<ContextMenuState | null>(null)
const contextMenuActions = computed(() => {
  if (contextMenu.value?.type === 'browse') {
    return [
      { id: 'detail', label: '进入详情页', icon: informationCircleOutline },
      { id: 'delete', label: '删除此记录', icon: trashOutline, danger: true },
      { id: 'multi-select', label: '多选', icon: listOutline },
    ]
  }
  return [
    { id: 'copy', label: '复制文本', icon: copyOutline },
    { id: 'delete', label: '删除此记录', icon: trashOutline, danger: true },
    { id: 'multi-select', label: '多选', icon: listOutline },
  ]
})

function openContextMenu(item: BrowseHistoryItem | ParseHistoryItem, event: MouseEvent) {
  const anchor = event.currentTarget as HTMLElement
  const type = 'albumId' in item ? 'browse' : 'parse'
  if (contextMenu.value?.anchor === anchor) {
    closeContextMenu()
    return
  }
  const browseGroupKey =
    type === 'browse' ? (browseGroupKeyForItem(item.id) ?? undefined) : undefined
  contextMenu.value = { type, item, anchor, browseGroupKey }
}

function closeContextMenu() {
  contextMenu.value = null
}

function handleContextMenuAction(action: string) {
  if (action === 'multi-select') {
    const menu = contextMenu.value
    closeContextMenu()
    if (menu) enterHistorySelection(menu.type, menu.item.id)
    return
  }
  if (action === 'detail') handleMenuDetail()
  else if (action === 'copy') void handleMenuCopy()
  else if (action === 'delete') void handleMenuDelete()
}

function enterHistorySelection(tab: HistoryTab, id?: number) {
  if (tab === 'browse') browseSelection.enter(id)
  else parseSelection.enter(id)
}

function exitHistorySelection() {
  activeHistorySelection.value.exit()
  historySelectionPreparing.value = false
  historySelectionPreparingAction.value = null
  selectionRequestToken++
}

useBackButton(5, (processNextHandler) => {
  if (historySelectionExecuting.value) return
  if (browseSelection.active.value || parseSelection.active.value) exitHistorySelection()
  else processNextHandler()
})

let selectionRequestToken = 0

function startHistoryLongPress(tab: HistoryTab, id: number, event: PointerEvent) {
  if (event.button !== 0 || !event.isPrimary) return
  cancelHistoryLongPress()
  historyLongPressStartPoint = { x: event.clientX, y: event.clientY }
  historyLongPressTimer = setTimeout(() => {
    historyLongPressSuppressClick = true
    historyPressedCard.value = `${tab}:${id}`
    enterHistorySelection(tab, id)
    historyLongPressTimer = null
  }, 500)
}

function cancelHistoryLongPress() {
  if (historyLongPressTimer !== null) clearTimeout(historyLongPressTimer)
  historyLongPressTimer = null
  historyLongPressStartPoint = null
  historyPressedCard.value = null
}

function handleHistoryPointerMove(event: PointerEvent) {
  if (
    historyLongPressStartPoint &&
    Math.hypot(
      event.clientX - historyLongPressStartPoint.x,
      event.clientY - historyLongPressStartPoint.y,
    ) > 10
  )
    cancelHistoryLongPress()
}

function endHistoryLongPress() {
  cancelHistoryLongPress()
}

function handleBrowseCardClick(item: BrowseHistoryItem) {
  if (historyLongPressSuppressClick) {
    historyLongPressSuppressClick = false
    return
  }
  if (browseSelection.active.value) browseSelection.toggle(item.id)
  else openAlbumDetail(item)
}

function handleParseCardClick(item: ParseHistoryItem) {
  if (historyLongPressSuppressClick) {
    historyLongPressSuppressClick = false
    return
  }
  if (parseSelection.active.value) parseSelection.toggle(item.id)
  else openParseItem(item)
}

async function prepareHistorySelection(invert: boolean) {
  if (historySelectionPreparing.value || historySelectionExecuting.value) return
  const token = ++selectionRequestToken
  const tab = activeTab.value
  historySelectionPreparing.value = true
  historySelectionPreparingAction.value = invert ? 'invert' : 'select-all'
  try {
    let ids: number[]
    if (tab === 'browse') {
      const ranges = browseSnapshot.value?.ranges ?? []
      const items: BrowseHistoryItem[] = []
      for (const range of ranges) {
        let offset = 0
        while (offset < browseGroupStates[range.key].totalCount) {
          const page = await JmcomicService.getBrowseHistory(PAGE_SIZE, offset, range)
          if (token !== selectionRequestToken) return
          items.push(...page.items)
          offset += page.items.length
          if (!page.items.length) break
        }
      }
      ids = items.map((item) => item.id)
    } else {
      const all: ParseHistoryItem[] = []
      let offset = 0
      while (offset < parseTotalCount.value) {
        const page = await JmcomicService.getParseHistory(PAGE_SIZE, offset)
        if (token !== selectionRequestToken) return
        all.push(...page.items)
        offset += page.items.length
        if (!page.items.length) break
      }
      ids = all.map((item) => item.id)
    }
    if (token !== selectionRequestToken) return
    const selection = activeHistorySelection.value
    if (invert) selection.invert(ids)
    else selection.selectAll(ids)
  } catch {
    if (token === selectionRequestToken)
      await showToast('读取完整历史失败，本次选择未生效', 'danger')
  } finally {
    if (token === selectionRequestToken) {
      historySelectionPreparing.value = false
      historySelectionPreparingAction.value = null
    }
  }
}

async function executeHistoryDelete() {
  const ids = [...activeHistorySelection.value.selected.value]
  if (!ids.length || historySelectionExecuting.value) return
  const tab = activeTab.value
  const alert = await createAppAlert({
    header: '确认删除',
    message: `确定删除选中的 ${ids.length} 条${tab === 'browse' ? '浏览' : '解析'}记录吗？此操作不可撤销。`,
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '删除',
        role: 'destructive',
        handler: () => {
          void (async () => {
            historySelectionExecuting.value = true
            historySelectionCurrent.value = 0
            historySelectionTotal.value = ids.length
            const deletedIds: number[] = []
            let succeeded = 0
            let failed = 0
            for (const id of ids) {
              try {
                const result =
                  tab === 'browse'
                    ? await JmcomicService.deleteBrowseItem(id)
                    : await JmcomicService.deleteParseItem(id)
                if (result.success) {
                  succeeded++
                  deletedIds.push(id)
                } else {
                  failed++
                }
              } catch {
                failed++
              }
              historySelectionCurrent.value++
            }
            if (deletedIds.length) await reloadTabFromFirstPage(tab, deletedIds)
            historySelectionExecuting.value = false
            exitHistorySelection()
            await showToast(
              `删除完成：成功 ${succeeded} 条，失败 ${failed} 条`,
              failed ? 'medium' : 'success',
            )
          })()
        },
      },
    ],
  })
  await alert.present()
}

function handleMenuDetail() {
  const item = contextMenu.value?.item as BrowseHistoryItem
  closeContextMenu()
  if (item) openAlbumDetail(item)
}

async function handleMenuCopy() {
  const item = contextMenu.value?.item as ParseHistoryItem
  const text = item?.text
  closeContextMenu()
  if (text) {
    try {
      await navigator.clipboard.writeText(text)
    } catch {
      /* ignore */
    }
  }
}

async function handleMenuDelete() {
  const m = contextMenu.value
  if (!m) return
  closeContextMenu()

  const isBrowse = m.type === 'browse'
  const alert = await createAppAlert({
    header: '确认删除',
    message: isBrowse ? '确定要删除这条浏览记录吗？' : '确定要删除这条解析记录吗？',
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '删除',
        role: 'destructive',
        handler: async () => {
          if (isBrowse) {
            await HistoryService.deleteBrowseItem(m.item.id)
            await reloadTabFromFirstPage('browse', [m.item.id])
          } else {
            await deleteParseHistoryItem(m.item.id)
          }
        },
      },
    ],
  })
  await alert.present()
}

async function confirmClearBrowse() {
  const alert = await createAppAlert({
    header: '确认清空',
    message: '确定要清空所有浏览记录吗？此操作不可撤销。',
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '清空',
        role: 'destructive',
        handler: async () => {
          invalidateTab('browse')
          await HistoryService.clearBrowseHistory()
          closeContextMenu()
          browseOverviewLoaded.value = true
          browseOverviewLoading.value = false
          browseOverviewError.value = false
          browseSnapshot.value = null
          browseTotalCount.value = 0
          for (const definition of BROWSE_GROUP_DEFINITIONS) {
            const group = browseGroupStates[definition.key]
            group.items.splice(0)
            group.totalCount = 0
            group.offset = 0
            group.hasMore = false
            group.loaded = false
            group.loading = false
            group.error = false
          }
          tabLoaded.browse = false
          tabHasSnapshotMetadata.browse = true
          collapsedBrowseGroups.value = new Set()
        },
      },
    ],
  })
  await alert.present()
}

async function confirmClearParse() {
  const alert = await createAppAlert({
    header: '确认清空',
    message: '确定要清空所有解析记录吗？此操作不可撤销。',
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '清空',
        role: 'destructive',
        handler: async () => {
          invalidateTab('parse')
          await HistoryService.clearParseHistory()
          parseItems.value = []
          updateParseTotalCount(0)
          parseHasMore.value = true
        },
      },
    ],
  })
  await alert.present()
}

function formatRelativeTime(timestamp: number): string {
  const diff = Date.now() - timestamp
  if (diff < 60_000) return '刚刚'
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)}分钟前`
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)}小时前`
  if (diff < 604_800_000) return `${Math.floor(diff / 86_400_000)}天前`
  const d = new Date(timestamp)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}
</script>

<style scoped>
.toolbar-start {
  width: 100%;
  box-sizing: border-box;
  padding: 0 0 8px 14px;
}

/* 页面容器 */
.page-shell {
  --desktop-page-max-width: 960px;
  width: calc(100% - 28px);
  max-width: 960px;
  margin: 0 auto 86px;
}

/* Tab 栏 */
.tab-bar {
  --desktop-page-max-width: 960px;
  display: flex;
  width: 100%;
  max-width: 960px;
  box-sizing: border-box;
  gap: 2px;
  margin-inline: auto;
  margin-bottom: 10px;
  padding: 4px 14px;
  border-radius: 18px;
  background: var(--jq-surface-toolbar);
}

.tab-btn {
  flex: 1;
  height: 34px;
  border: 0;
  border-radius: 14px;
  background: transparent;
  color: var(--jq-tab-text);
  font-size: 12px;
  font-weight: 600;
  transition:
    background-color 0.18s ease,
    color 0.18s ease;
}

.tab-btn.active {
  background: linear-gradient(145deg, var(--jq-action-accent), var(--jq-action-gradient-active-end));
  color: var(--jq-tab-selected-text);
}

/* Empty state */
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding-top: 36vh;
  color: var(--jq-text-muted);
}

.empty-icon {
  font-size: 56px;
  margin-bottom: 12px;
}

.empty-state p {
  margin: 0;
  font-size: 14px;
}

.empty-hint {
  margin-top: 6px !important;
  font-size: 12px !important;
  color: var(--jq-text-placeholder);
}

.history-error {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding-top: 30vh;
  color: var(--jq-status-history-error);
}

.history-error p {
  margin: 0 0 12px;
  font-size: 14px;
}

.retry-btn,
.browse-group-retry {
  border: 0;
  border-radius: 6px;
  background: var(--jq-action-retry-bg);
  color: var(--jq-action-emphasis-text);
  cursor: pointer;
}

.retry-btn {
  padding: 7px 18px;
  font-size: 12px;
}

/* Section header */
.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 4px 10px;
}

.section-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--jq-text-label);
  text-transform: uppercase;
  letter-spacing: 0.5px;
}

.clear-btn {
  font-size: 12px;
  border: 0;
  background: transparent;
  color: var(--jq-action-destructive-text);
  cursor: pointer;
  padding: 2px 8px;
  border-radius: 4px;
}

.section-actions {
  display: flex;
  gap: 8px;
}
.multi-select-overlay {
  --desktop-page-max-width: 960px;
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  left: 0;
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
.multi-unselected {
  opacity: 0.5;
}
.multi-selected {
  opacity: 1 !important;
}
.history-select-mark {
  position: absolute;
  right: 12px;
  top: 50%;
  width: 18px;
  height: 18px;
  flex-shrink: 0;
  transform: translateY(-50%);
  accent-color: var(--jq-control-checkbox-accent);
}
.clear-btn:active {
  background: var(--jq-action-destructive-tinted);
}

/* Card list */
.card-list {
  display: flex;
  flex-direction: column;
  gap: 0;
}

.history-list-loader {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 52px;
  color: var(--jq-loading-indicator);
}

.date-group + .date-group {
  padding-top: 4px;
}

.date-group-heading {
  position: sticky;
  top: 0;
  margin: 0;
}

.date-group-heading.is-stuck {
  z-index: 10;
}

.date-group-heading.is-stuck::before {
  position: absolute;
  z-index: -1;
  /* 背景覆盖标题上沿的像素接缝，不改变吸顶位置。 */
  top: -1px;
  right: auto;
  bottom: 0;
  left: 50%;
  width: 100vw;
  transform: translateX(-50%);
  background: var(--jq-surface-page);
  pointer-events: none;
  content: '';
}

.date-group-toggle {
  display: flex;
  width: 100%;
  min-height: 44px;
  align-items: center;
  gap: 8px;
  padding: 4px;
  border: 0;
  background: transparent;
  color: var(--jq-action-label);
  font: inherit;
  font-size: 13px;
  font-weight: 600;
  text-align: left;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}

.date-group-count {
  color: var(--jq-text-count);
  font-size: 13px;
  font-weight: 500;
}

.date-group-toggle:focus-visible {
  outline: 2px solid var(--jq-focus-ring);
  outline-offset: 1px;
  border-radius: 6px;
}

.date-group-toggle-icon {
  flex-shrink: 0;
  margin-left: auto;
  font-size: 16px;
  transition: transform 0.24s ease;
}

.date-group-toggle-icon.collapsed {
  transform: rotate(-90deg);
}

.date-group-content {
  overflow: visible;
}

.date-group-content-inner {
  min-height: 0;
}

.date-group-cards {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.browse-group-sentinel {
  height: 1px;
  pointer-events: none;
}

.browse-group-loader,
.browse-group-retry {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  color: var(--jq-action-accent);
}

.browse-group-retry {
  width: 100%;
  padding: 10px;
  font-size: 12px;
}

/* Browse card */
.browse-card {
  position: relative;
  display: flex;
  align-items: stretch;
  gap: 0;
  height: 108px;
  padding: 0 10px 0 0;
  background: var(--jq-surface-content-card);
  border-radius: 12px;
  box-shadow: 5px 12px 28px var(--jq-shadow-content-card);
  cursor: pointer;
  transition: transform 0.16s ease;
}

.browse-card.long-pressing {
  transform: scale(0.98);
}

.card-cover-wrap {
  flex-shrink: 0;
  aspect-ratio: 3 / 4;
  height: 100%;
  overflow: hidden;
  border-radius: 6px;
  background: linear-gradient(145deg, var(--jq-cover-placeholder-start), var(--jq-cover-placeholder-end));
}

.card-cover {
  width: 100%;
  height: 100%;
  object-fit: contain;
  display: block;
}

.card-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: start;
  gap: 4px;
  padding: 0 2px 0 10px;
  overflow: hidden;
}

.card-title {
  display: -webkit-box;
  overflow: hidden;
  margin: 0;
  color: var(--jq-text-content-title);
  font-size: 11px;
  font-weight: 700;
  line-height: 1.4;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
}

.card-id {
  color: var(--jq-text-metadata);
  font-size: 11px;
  line-height: 1.35;
}

.card-meta {
  color: var(--jq-text-metadata);
  font-size: 11px;
  line-height: 1.35;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.card-chapter {
  display: flex;
  align-items: center;
  gap: 3px;
  padding: 2px 6px;
  background: var(--jq-surface-chip);
  border-radius: 4px;
  font-size: 10px;
  color: var(--jq-action-emphasis-text);
  align-self: flex-start;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chapter-icon {
  font-size: 11px;
  flex-shrink: 0;
}

/* Parse card */
.parse-card {
  position: relative;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 12px;
  background: var(--jq-surface-content-card);
  border-radius: 12px;
  box-shadow: 5px 12px 28px var(--jq-shadow-content-card);
  cursor: pointer;
  transition: transform 0.16s ease;
  margin-bottom: 6px;
}

.parse-card.long-pressing {
  transform: scale(0.98);
}

.parse-icon-wrap {
  flex-shrink: 0;
  width: 36px;
  height: 36px;
  border-radius: 10px;
  background: var(--jq-surface-chip);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--jq-action-emphasis-text);
  font-size: 18px;
}

.parse-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.parse-text {
  font-size: 13px;
  color: var(--jq-text-content-title);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.parse-meta {
  display: flex;
  align-items: center;
  gap: 8px;
}

.parse-mode-badge {
  font-size: 9px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 4px;
  line-height: 1.6;
}

.mode-single {
  background: var(--jq-parse-single-bg);
  color: var(--jq-parse-single-text);
}

.mode-batch {
  background: var(--jq-parse-batch-bg);
  color: var(--jq-parse-batch-text);
}

.parse-time {
  font-size: 10px;
  color: var(--jq-text-parse-time);
}

/* More button */
.card-more-btn {
  position: absolute;
  right: 2px;
  top: 50%;
  transform: translateY(-50%);
  width: 28px;
  height: 28px;
  border: 0;
  background: transparent;
  color: var(--jq-action-label);
  font-size: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  cursor: pointer;
  flex-shrink: 0;
}

.card-more-btn:active,
.card-more-btn.active {
  background: var(--jq-action-menu-active-bg);
  color: var(--jq-action-emphasis-text);
}

/* Parse history TransitionGroup */
.parse-history-list-enter-active,
.parse-history-list-leave-active {
  transition:
    opacity 0.28s ease,
    transform 0.28s ease;
}

.parse-history-list-enter-from {
  opacity: 0;
  transform: translateY(12px) scale(0.97);
}

.parse-history-list-leave-to {
  opacity: 0;
  transform: translateX(-20px);
}

.parse-history-list-move {
  transition: transform 0.28s ease;
}

@media (prefers-reduced-motion: reduce) {
  .date-group-toggle-icon,
  .parse-history-list-enter-active,
  .parse-history-list-leave-active,
  .parse-history-list-move {
    transition-duration: 0.01ms;
  }
}
</style>
