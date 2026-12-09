<template>
  <IonPage>
    <IonHeader class="ion-no-border">
      <IonToolbar class="toolbar desktop-page-content">
        <IonButtons slot="start">
          <IonBackButton default-href="/download" />
        </IonButtons>
        <IonTitle class="toolbar-title">导入</IonTitle>
        <IonButtons slot="end" class="toolbar-end-actions">
          <button class="confirm-btn" :disabled="loading || !hasAnyResolved" @click="onConfirm">
            确认导入
          </button>
        </IonButtons>
      </IonToolbar>
    </IonHeader>

    <IonContent>
      <div
        ref="desktopWorkspaceRef"
        class="import-workspace desktop-page-content"
        :class="{ 'split-dragging': desktopSplitDragging }"
        :style="desktopWorkspaceStyle"
      >
        <div class="page-container">
          <!-- 空状态 -->
          <div v-if="files.length === 0 && !loading" class="empty-state">
            <IonIcon :icon="documentTextOutline" class="empty-icon" />
            <p>所选文件夹中未找到 PDF 或 CBZ 文件</p>
          </div>

          <!-- 统计栏 -->
          <div v-if="files.length > 0" class="stats-card">
            <span class="stat resolved">已解析 {{ resolvedCount }}</span>
            <span class="stat ambiguous">多ID {{ ambiguousCount }}</span>
            <span class="stat missing">无ID {{ missingCount }}</span>
            <span v-if="duplicateCount > 0" class="stat duplicate">
              ID重复 {{ duplicateCount }}
            </span>
          </div>

          <!-- 文件卡片列表 -->
          <TransitionGroup v-if="files.length > 0" name="card-list" tag="div" class="file-list">
            <div
              v-for="(file, idx) in files"
              :key="file.fileRef"
              class="file-card"
              :class="[
                cardClass(file),
                { searchable: canSearchFile(file), selected: searchTargetIdx === idx },
              ]"
              @click="openSearchDrawer(idx)"
            >
              <!-- 封面区 -->
              <div class="cover-wrap">
                <LoadableImage
                  v-if="file.albumDetail?.image"
                  alt=""
                  album-cover
                  :src="file.albumDetail.image"
                  class="cover-img"
                />
                <LoadableImage
                  v-else-if="file.format === 'cbz' && file.cbzInfo"
                  alt=""
                  :src="cbzCoverUrl(file)"
                  class="cover-img"
                />
                <div v-else class="cover-placeholder">
                  <IonIcon :icon="canSearchFile(file) ? searchOutline : documentTextOutline" />
                </div>
              </div>

              <!-- 信息区 -->
              <div class="info" @click="editingIdx !== idx ? undefined : undefined">
                <h3 class="item-title">
                  {{
                    file.albumDetail?.title ||
                    file.cbzInfo?.series ||
                    file.cbzInfo?.title ||
                    '未识别本子'
                  }}
                </h3>
                <div class="item-meta file-name-line">
                  <span class="format-badge">{{ file.format.toUpperCase() }}</span>
                  {{ file.fileName }}
                </div>
                <div v-if="file.albumDetail?.authors?.length" class="item-meta">
                  作者：{{ file.albumDetail.authors.join(' / ') }}
                </div>
                <div v-else-if="file.cbzInfo?.authors" class="item-meta">
                  作者：{{ file.cbzInfo.authors }}
                </div>
                <div v-if="file.cbzInfo?.metadataWarning" class="item-meta metadata-warning">
                  {{ file.cbzInfo.metadataWarning }}
                </div>
                <div v-if="file.validationError" class="item-meta metadata-warning">
                  {{ file.validationError }}
                </div>
                <div v-if="file.albumDetail?.tags?.length" class="item-tags">
                  <span v-for="t in file.albumDetail.tags.slice(0, 10)" :key="t" class="tag-chip">{{
                    t
                  }}</span>
                  <span v-if="file.albumDetail.tags.length > 10" class="tag-chip tag-more"
                    >...</span
                  >
                </div>
                <div class="status-row">
                  <span class="status-tag" :class="statusTagClass(file)">{{
                    statusTagText(file)
                  }}</span>
                  <span v-if="shouldShowChapterTag(file)" class="status-tag chapter-tag">
                    第{{ file.chapterSortOrder }}话
                  </span>
                  <span
                    v-else-if="needsChapterSelection(file)"
                    class="status-tag chapter-tag pending"
                  >
                    {{ chapterSelectionText(file) }}
                  </span>
                </div>
                <div
                  v-if="file.status === 'ambiguous' && candidateIds(file).length > 1"
                  class="candidate-row"
                >
                  <button
                    v-for="id in candidateIds(file)"
                    :key="id"
                    type="button"
                    class="candidate-id-btn"
                    :disabled="resolvingCandidate"
                    @click.stop="selectParsedCandidate(idx, id)"
                  >
                    #{{ id }}
                  </button>
                </div>
              </div>

              <!-- 编辑按钮 -->
              <button class="edit-btn" @click.stop="toggleEdit(idx)">
                <IonIcon :icon="editingIdx === idx ? checkmarkOutline : createOutline" />
              </button>

              <!-- 编辑模式遮罩 -->
              <div v-show="editingIdx === idx" class="edit-overlay">
                <textarea
                  v-model="editText"
                  class="edit-textarea"
                  rows="2"
                  @keydown.enter.prevent="applyEdit(idx)"
                />
                <div class="edit-actions">
                  <span class="edit-hint">末尾空格+数字=章节序号，如 <code>123456 3</code></span>
                  <button class="apply-btn" @click="applyEdit(idx)">应用</button>
                </div>
              </div>
            </div>
          </TransitionGroup>
        </div>

        <div
          v-if="files.length > 0"
          class="desktop-splitter"
          :class="{ dragging: desktopSplitDragging }"
          role="separator"
          tabindex="0"
          aria-label="调整导入预览和搜索区宽度"
          aria-orientation="vertical"
          :aria-valuenow="Math.round(desktopPanePercent)"
          aria-valuemin="30"
          aria-valuemax="70"
          aria-valuetext="导入预览占页面宽度"
          @pointerdown="startDesktopSplitDrag"
          @keydown.left.prevent="adjustDesktopPane(-2)"
          @keydown.right.prevent="adjustDesktopPane(2)"
        />

        <section
          v-if="files.length > 0"
          class="search-drawer"
          :class="{ active: drawerState !== 'closed' }"
          :style="drawerStyle"
        >
          <div class="drawer-grip-zone" @pointerdown="startDrawerDrag">
            <Transition name="drawer-confirm">
              <button
                v-if="selectedCandidate"
                type="button"
                class="drawer-confirm-btn"
                :disabled="!canConfirmCandidate"
                @click.stop="confirmCandidate"
              >
                {{ confirmButtonLabel }}
              </button>
            </Transition>
            <div class="drawer-grip" />
          </div>

          <div class="drawer-body">
            <div class="drawer-target">
              <span class="drawer-title">搜索匹配</span>
              <span class="drawer-subtitle">{{ drawerTargetText }}</span>
            </div>
            <SearchHeaderBar
              ref="drawerSearchRef"
              :query="drawerQuery"
              :loading="drawerSearchLoading"
              @search="submitDrawerSearch"
            />
            <Transition name="chapter-panel">
              <section
                v-if="selectedCandidate && candidateChapters.length > 1"
                class="chapter-select-panel"
              >
                <div class="chapter-select-head">
                  <span class="chapter-select-title">选择章节</span>
                  <span v-if="candidateDetailLoading" class="chapter-select-loading"
                    >加载中...</span
                  >
                </div>
                <div class="chapter-list">
                  <button
                    v-for="chapter in candidateChapters"
                    :key="chapter.id"
                    type="button"
                    class="chapter-option"
                    :class="{ active: selectedChapterSortOrder === chapter.sortOrder }"
                    @click="selectedChapterSortOrder = chapter.sortOrder"
                  >
                    <span class="chapter-order">第{{ chapter.sortOrder }}话</span>
                    <span class="chapter-name">{{ chapter.title }}</span>
                  </button>
                </div>
              </section>
            </Transition>
            <SearchResultContainer
              :result="drawerResult"
              :items="drawerDisplayItems"
              :loading="drawerSearchLoading"
              :loading-next="false"
              :error-message="drawerError"
              :mode="drawerMode"
              idle-text="点击未解析卡片后自动搜索"
              empty-text="没有匹配结果"
              @mode-change="drawerMode = $event"
              @item-click="selectCandidate"
              @retry="retryDrawerSearch"
            >
              <template #item-actions="{ item }">
                <button
                  type="button"
                  class="drawer-detail-btn"
                  :class="{ active: drawerDetailVisible && selectedCandidate?.id === item.id }"
                  aria-label="查看详情"
                  @click.stop="openCandidateDetail(item)"
                >
                  <IonIcon :icon="informationCircleOutline" />
                </button>
              </template>
              <template #item-info-extra="{ item }">
                <Transition name="drawer-detail-panel">
                  <section
                    v-if="drawerDetailVisible && selectedCandidate?.id === item.id"
                    class="drawer-info-expanded"
                  >
                    <div v-if="candidateDetailLoading" class="drawer-detail-loading">
                      正在加载详情...
                    </div>
                    <div v-else>
                      <div v-if="candidateChapters.length > 0" class="drawer-detail-meta-row">
                        <span>章节：{{ candidateChapters.length }}</span>
                      </div>
                      <p v-if="selectedCandidateDetail?.description" class="drawer-detail-desc">
                        {{ selectedCandidateDetail.description }}
                      </p>
                      <p v-else class="drawer-detail-desc muted">暂无描述</p>
                    </div>
                  </section>
                </Transition>
              </template>
            </SearchResultContainer>
          </div>
        </section>
      </div>
    </IonContent>

    <!-- 收藏夹选择器 -->
    <FavoriteFolderPicker
      v-model="showFolderPicker"
      :online-folders="[]"
      :offline-folders="offlineFolders"
      :online-folder-counts="{}"
      :hide-online="true"
      @select="onFavFolderSelect"
      @add-folder="onAddFolder"
    />
  </IonPage>
</template>

<script setup lang="ts">
import LoadableImage from '@/components/common/LoadableImage.vue'
defineOptions({ name: 'LocalFileImportPage' })

import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import {
  IonBackButton,
  IonButtons,
  IonContent,
  IonHeader,
  IonIcon,
  IonPage,
  IonTitle,
  IonToolbar,
} from '@ionic/vue'
import { createAppAlert } from '@/services/AppAlertService'
import { useRouter } from 'vue-router'
import {
  checkmarkOutline,
  createOutline,
  documentTextOutline,
  informationCircleOutline,
  searchOutline,
} from 'ionicons/icons'
import { LocalFileImportService } from '@/services/LocalFileImportService'
import { getRuntime } from '@/runtime/runtimeContext'
import { JmcomicService, sanitizeError, showToast } from '@/services/JmcomicService'
import { OfflineFavoriteService } from '@/services/OfflineFavoriteService'
import { invalidateFavoritePageCache } from '@/composables/favoritePageCache'
import FavoriteFolderPicker from '@/components/favorite/FavoriteFolderPicker.vue'
import SearchHeaderBar from '@/components/search/SearchHeaderBar.vue'
import type { SearchResultDisplayItem } from '@/components/search/SearchResultContainer.vue'
import SearchResultContainer from '@/components/search/SearchResultContainer.vue'
import type { LocalFileParseItem } from '@/utils/importLocalFileParse'
import type {
  AlbumDetail,
  FolderEntry,
  PhotoMeta,
  SearchQuery,
  SearchResult,
  SearchResultItem,
} from '@/services/JmcomicTypes'

const router = useRouter()

// ---- 状态 ----
const files = ref<LocalFileParseItem[]>([])
const loading = ref(true)
const editingIdx = ref<number | null>(null)
const editText = ref('')

// ---- 收藏夹 ----
const showFolderPicker = ref(false)
const offlineFolders = ref<FolderEntry[]>([])
const pendingResolvedFiles = ref<LocalFileParseItem[]>([])
const selectedFolderId = ref<string | undefined>(undefined)

// ---- 抽屉搜索 ----
type DrawerState = 'closed' | 'half' | 'full'

const DRAWER_MAX_RATIO = 0.86
const DRAWER_HANDLE_HEIGHT = 54

const drawerState = ref<DrawerState>('closed')
const drawerDragOffset = ref<number | null>(null)
const drawerSearchRef = ref<{ focusInput: () => Promise<void> } | null>(null)
const searchTargetIdx = ref<number | null>(null)
const drawerQuery = ref<SearchQuery>({
  keyword: '',
  orderBy: 'mr',
  time: 'a',
  searchMainTag: 0,
  page: 1,
})
const drawerResult = ref<SearchResult | null>(null)
const drawerSearchLoading = ref(false)
const drawerError = ref('')
const drawerMode = ref<'list' | 'grid'>('list')
const selectedCandidate = ref<SearchResultItem | null>(null)
const selectedCandidateDetail = ref<AlbumDetail | null>(null)
const candidateDetailLoading = ref(false)
const selectedChapterSortOrder = ref<number | null>(null)
const drawerDetailVisible = ref(false)
const resolvingCandidate = ref(false)

// ---- 桌面端分栏 ----
const DESKTOP_SPLITTER_WIDTH = 32
const DESKTOP_MIN_PREVIEW_WIDTH = 360
const DESKTOP_MIN_SEARCH_WIDTH = 320

const desktopWorkspaceRef = ref<HTMLElement | null>(null)
const desktopPanePercent = ref(58)
const desktopSplitDragging = ref(false)

const desktopWorkspaceStyle = computed(
  () =>
    ({
      '--import-preview-percent': `${desktopPanePercent.value}%`,
    }) as Record<string, string>,
)

let drawerDragStartY = 0
let drawerDragStartOffset = 0
let candidateDetailRequestSeq = 0
let desktopSplitStartX = 0
let desktopSplitStartPercent = desktopPanePercent.value

const drawerDisplayItems = computed<SearchResultDisplayItem[]>(() =>
  (drawerResult.value?.content ?? []).map((item, indexInPage) => ({
    item,
    page: drawerResult.value?.currentPage ?? 1,
    indexInPage,
  })),
)

const drawerTargetText = computed(() => {
  if (searchTargetIdx.value === null) return '先点击需要补 ID 的文件卡片'
  return files.value[searchTargetIdx.value]?.fileName ?? '当前文件'
})

const candidateChapters = computed<PhotoMeta[]>(() =>
  [...(selectedCandidateDetail.value?.photoMetas ?? [])].sort((a, b) => a.sortOrder - b.sortOrder),
)

const resolveChapter = (detail?: AlbumDetail | null, sortOrder?: number): PhotoMeta | null => {
  const chapters = detail?.photoMetas ?? []
  if (sortOrder !== undefined) {
    return chapters.find((chapter) => chapter.sortOrder === sortOrder) ?? null
  }
  return chapters.length === 1 ? chapters[0] : null
}

const candidateIds = (file: LocalFileParseItem): string[] =>
  Array.from(new Set(file.editedIds?.length ? file.editedIds : file.extractedIds))

const resolvedId = (file: LocalFileParseItem): string | null => {
  const ids = candidateIds(file)
  return ids.length === 1 ? ids[0] : null
}

const resolveFileChapter = (
  detail: AlbumDetail | null | undefined,
  file: LocalFileParseItem,
  explicitSortOrder?: number,
): PhotoMeta | null =>
  resolveChapter(detail, explicitSortOrder ?? file.chapterSortOrder ?? file.chapterSortOrderHint)

const applyChapterFields = (file: LocalFileParseItem, chapter: PhotoMeta | null) => {
  file.chapterId = chapter?.id
  file.chapterTitle = chapter?.title
  file.chapterSortOrder = chapter?.sortOrder
}

const needsChapterSelection = (file: LocalFileParseItem): boolean =>
  !!resolvedId(file) &&
  !!file.albumDetail &&
  (file.albumDetail.photoMetas?.length ?? 0) > 1 &&
  !file.chapterId

const isImportReady = (file: LocalFileParseItem): boolean =>
  !file.validationError && !!resolvedId(file) && !needsChapterSelection(file)

const shouldShowChapterTag = (file: LocalFileParseItem): boolean =>
  file.chapterSortOrder != null && (file.albumDetail?.photoMetas?.length ?? 0) > 1

const chapterSelectionText = (file: LocalFileParseItem): string =>
  file.chapterSortOrderHint != null ? `未找到第${file.chapterSortOrderHint}话` : '待选章节'

const buildCandidateItem = (detail: AlbumDetail, id: string): SearchResultItem => ({
  id,
  title: detail.title,
  coverUrl: detail.image,
  authors: detail.authors,
  tags: detail.tags,
})

const selectedCandidateChapter = computed(() =>
  resolveChapter(selectedCandidateDetail.value, selectedChapterSortOrder.value ?? undefined),
)

const confirmButtonLabel = computed(() => {
  if (!selectedCandidate.value) return ''
  if (candidateChapters.value.length > 1) {
    return selectedChapterSortOrder.value
      ? `确定 #${selectedCandidate.value.id} 第${selectedChapterSortOrder.value}话`
      : '选择章节后确认'
  }
  return `确定 #${selectedCandidate.value.id}`
})

const canConfirmCandidate = computed(
  () =>
    !!selectedCandidate.value &&
    !drawerSearchLoading.value &&
    !candidateDetailLoading.value &&
    !resolvingCandidate.value &&
    (candidateChapters.value.length <= 1 || selectedChapterSortOrder.value !== null),
)

const drawerMaxHeight = () => Math.round(window.innerHeight * DRAWER_MAX_RATIO)

const drawerClosedOffset = () => Math.max(0, drawerMaxHeight() - DRAWER_HANDLE_HEIGHT)

const drawerHalfOffset = () => Math.round(drawerMaxHeight() * 0.42)

const drawerBaseOffset = () => {
  if (drawerState.value === 'full') return 0
  if (drawerState.value === 'half') return drawerHalfOffset()
  return drawerClosedOffset()
}

const drawerStyle = computed(() => ({
  '--drawer-offset': `${drawerDragOffset.value ?? drawerBaseOffset()}px`,
}))

const desktopPanePercentBounds = () => {
  const workspace = desktopWorkspaceRef.value
  const width = workspace ? workspace.clientWidth - 32 : 0
  if (width <= 0) return { min: 30, max: 70 }

  const min = Math.max(30, (DESKTOP_MIN_PREVIEW_WIDTH / width) * 100)
  const max = Math.min(
    70,
    ((width - DESKTOP_SPLITTER_WIDTH - DESKTOP_MIN_SEARCH_WIDTH) / width) * 100,
  )
  if (min > max) {
    const fixed = Math.min(70, min)
    return { min: fixed, max: fixed }
  }

  return { min, max }
}

const clampDesktopPanePercent = (percent: number) => {
  const { min, max } = desktopPanePercentBounds()
  return Math.min(max, Math.max(min, percent))
}

function startDesktopSplitDrag(event: PointerEvent) {
  if (event.pointerType === 'mouse' && event.button !== 0) return

  desktopSplitStartX = event.clientX
  desktopSplitStartPercent = desktopPanePercent.value
  desktopSplitDragging.value = true
  window.addEventListener('pointermove', handleDesktopSplitDrag)
  window.addEventListener('pointerup', endDesktopSplitDrag)
  window.addEventListener('pointercancel', endDesktopSplitDrag)
}

function handleDesktopSplitDrag(event: PointerEvent) {
  const width = (desktopWorkspaceRef.value?.clientWidth ?? 0) - 32
  if (width <= 0) return

  const nextPercent =
    desktopSplitStartPercent + ((event.clientX - desktopSplitStartX) / width) * 100
  desktopPanePercent.value = clampDesktopPanePercent(nextPercent)
}

function endDesktopSplitDrag() {
  desktopSplitDragging.value = false
  window.removeEventListener('pointermove', handleDesktopSplitDrag)
  window.removeEventListener('pointerup', endDesktopSplitDrag)
  window.removeEventListener('pointercancel', endDesktopSplitDrag)
}

function adjustDesktopPane(delta: number) {
  desktopPanePercent.value = clampDesktopPanePercent(desktopPanePercent.value + delta)
}

const canSearchFile = (file: LocalFileParseItem) =>
  !file.validationError &&
  (file.status !== 'resolved' ||
    file.duplicateIds.length > 0 ||
    candidateIds(file).length !== 1 ||
    needsChapterSelection(file))

const stripImportExtension = (fileName: string) => fileName.replace(/\.(?:pdf|cbz)$/i, '').trim()

const cbzCoverUrl = (file: LocalFileParseItem) =>
  getRuntime().resources.cbzPageUrl({
    file: file.fileRef,
    page: file.cbzInfo?.coverPage || 1,
  })

// ---- 统计 ----
const resolvedCount = computed(() => files.value.filter(isImportReady).length)
const ambiguousCount = computed(() => files.value.filter((f) => f.status === 'ambiguous').length)
const missingCount = computed(() => files.value.filter((f) => f.status === 'missing').length)
const duplicateCount = computed(() => files.value.filter((f) => f.duplicateIds.length > 0).length)
const hasAnyResolved = computed(() => files.value.some(isImportReady))

// ---- 初始化 ----
onMounted(async () => {
  const cached = LocalFileImportService.getCachedParseResult()
  if (!cached || cached.files.length === 0) {
    loading.value = false
    await showToast('未接收到扫描数据，请返回重新选择文件夹', 'danger')
    return
  }
  files.value = cached.files
  loading.value = true

  // 加载离线收藏夹列表（备用）
  try {
    await OfflineFavoriteService.ensureInit()
    offlineFolders.value = OfflineFavoriteService.getFolders()
  } catch {
    // 离线收藏夹加载失败不影响导入
  }

  // 并发获取相册详情（网络失败不阻塞）
  await LocalFileImportService.fetchAlbumDetails(files.value)
  loading.value = false
})

// ---- 编辑 ----
function toggleEdit(idx: number) {
  if (editingIdx.value === idx) {
    editingIdx.value = null
    return
  }
  const file = files.value[idx]
  // 用原始文件名 + ID 信息初始化编辑框
  if (file.editedLine) {
    editText.value = file.editedLine
  } else if (file.extractedIds.length > 0) {
    editText.value = file.extractedIds.join(' ')
    const chapterSortOrder = file.chapterSortOrder ?? file.chapterSortOrderHint
    if (chapterSortOrder != null) {
      editText.value += ` ${chapterSortOrder}`
    }
  } else {
    editText.value = ''
  }
  editingIdx.value = idx
}

async function applyEdit(idx: number) {
  const { parseEditedLine } = await import('@/utils/importLocalFileParse')
  const file = files.value[idx]
  const { ids, chapterSortOrderHint } = parseEditedLine(editText.value.trim())

  const updated: LocalFileParseItem = {
    ...file,
    editedLine: editText.value.trim(),
    editedIds: ids,
    chapterSortOrderHint,
    chapterId: undefined,
    chapterTitle: undefined,
    chapterSortOrder: undefined,
  }

  // 编辑后重新判断状态
  if (ids.length === 0) {
    updated.status = 'missing'
  } else if (ids.length === 1) {
    updated.status = 'resolved'
  } else {
    updated.status = 'ambiguous'
  }

  // 如果用户编辑后只剩一个 ID，且详情缺失或与当前 ID 不一致，则重新获取。
  if (ids.length === 1 && updated.albumDetail?.id !== ids[0]) {
    try {
      const detail = await JmcomicService.getAlbum(ids[0])
      updated.albumDetail = detail && detail.id ? detail : null
    } catch {
      updated.albumDetail = null
    }
  }

  applyChapterFields(updated, resolveFileChapter(updated.albumDetail, updated))

  files.value[idx] = updated
  editingIdx.value = null
}

async function applyResolvedId(
  idx: number,
  id: string,
  chapter?: PhotoMeta | null,
  albumDetail?: AlbumDetail | null,
): Promise<LocalFileParseItem> {
  const file = files.value[idx]
  const updated: LocalFileParseItem = {
    ...file,
    editedLine: chapter?.sortOrder ? `${id} ${chapter.sortOrder}` : id,
    editedIds: [id],
    chapterId: undefined,
    chapterTitle: undefined,
    chapterSortOrder: undefined,
    status: 'resolved' as const,
  }

  if (albumDetail !== undefined) {
    updated.albumDetail = albumDetail
  } else {
    try {
      const detail = await JmcomicService.getAlbum(id)
      updated.albumDetail = detail && detail.id ? detail : null
    } catch {
      updated.albumDetail = null
    }
  }

  applyChapterFields(updated, chapter ?? resolveFileChapter(updated.albumDetail, updated))
  if (updated.chapterSortOrder != null) {
    updated.editedLine = `${id} ${updated.chapterSortOrder}`
  } else if (updated.chapterSortOrderHint != null) {
    updated.editedLine = `${id} ${updated.chapterSortOrderHint}`
  }

  files.value[idx] = updated
  return updated
}

async function selectParsedCandidate(idx: number, id: string) {
  resolvingCandidate.value = true
  try {
    const updated = await applyResolvedId(idx, id)
    if (needsChapterSelection(updated)) {
      openChapterPickerForResolvedFile(idx)
      return
    }
    await showToast('已选择候选 ID', 'success')
  } catch (error) {
    await showToast(sanitizeError(error, '候选 ID 回填失败'), 'danger')
  } finally {
    resolvingCandidate.value = false
  }
}

function openChapterPickerForResolvedFile(idx: number) {
  const file = files.value[idx]
  const id = resolvedId(file)
  if (!id || !file.albumDetail) return

  const item = buildCandidateItem(file.albumDetail, id)
  searchTargetIdx.value = idx
  selectedCandidate.value = item
  selectedCandidateDetail.value = file.albumDetail
  selectedChapterSortOrder.value = resolveFileChapter(file.albumDetail, file)?.sortOrder ?? null
  drawerDetailVisible.value = false
  drawerError.value = ''
  drawerSearchLoading.value = false
  drawerResult.value = {
    currentPage: 1,
    totalItems: 1,
    totalPages: 1,
    content: [item],
  }
  drawerQuery.value = {
    keyword: id,
    orderBy: 'mr',
    time: 'a',
    searchMainTag: 0,
    page: 1,
  }
  drawerState.value = 'half'
}

// ---- 抽屉搜索行为 ----
async function openSearchDrawer(idx: number) {
  const file = files.value[idx]
  if (!file || !canSearchFile(file) || editingIdx.value === idx) return

  if (needsChapterSelection(file)) {
    openChapterPickerForResolvedFile(idx)
    return
  }

  searchTargetIdx.value = idx
  selectedCandidate.value = null
  selectedCandidateDetail.value = null
  selectedChapterSortOrder.value = null
  drawerDetailVisible.value = false
  drawerQuery.value = {
    keyword: file.cbzInfo?.series || file.cbzInfo?.title || stripImportExtension(file.fileName),
    orderBy: 'mr',
    time: 'a',
    searchMainTag: 0,
    page: 1,
  }
  drawerState.value = 'half'
  await nextTick()
  void drawerSearchRef.value?.focusInput?.()
  await performDrawerSearch(drawerQuery.value)
}

async function submitDrawerSearch(query: SearchQuery) {
  const nextQuery = { ...query, page: 1 }
  drawerQuery.value = nextQuery
  await performDrawerSearch(nextQuery)
}

async function retryDrawerSearch() {
  await performDrawerSearch(drawerQuery.value)
}

async function performDrawerSearch(query: SearchQuery) {
  const keyword = (query.keyword ?? '').trim()
  selectedCandidate.value = null
  selectedCandidateDetail.value = null
  selectedChapterSortOrder.value = null
  drawerDetailVisible.value = false
  drawerError.value = ''
  drawerResult.value = null

  if (!keyword) return

  drawerSearchLoading.value = true
  try {
    if (/^\d+$/.test(keyword)) {
      const album = await JmcomicService.getAlbum(keyword)
      drawerResult.value = {
        currentPage: 1,
        totalItems: 1,
        totalPages: 1,
        content: [
          {
            id: album.id,
            title: album.title,
            coverUrl: album.image,
            authors: album.authors,
            tags: album.tags,
          },
        ],
      }
    } else {
      drawerResult.value = await JmcomicService.search({ ...query, keyword, page: 1 })
    }

    const onlyResult =
      drawerResult.value.content.length === 1 ? drawerResult.value.content[0] : null
    if (onlyResult) {
      await selectCandidate(onlyResult)
    }
  } catch (error) {
    drawerResult.value = null
    drawerError.value = sanitizeError(error, '搜索失败')
  } finally {
    drawerSearchLoading.value = false
  }
}

async function selectCandidate(item: SearchResultItem) {
  selectedCandidate.value = item
  selectedCandidateDetail.value = null
  selectedChapterSortOrder.value = null
  candidateDetailLoading.value = true
  const requestSeq = ++candidateDetailRequestSeq
  try {
    const detail = await JmcomicService.getAlbum(item.id)
    if (requestSeq !== candidateDetailRequestSeq) return
    selectedCandidateDetail.value = detail && detail.id ? detail : null
    const targetFile = searchTargetIdx.value !== null ? files.value[searchTargetIdx.value] : null
    selectedChapterSortOrder.value =
      targetFile && selectedCandidateDetail.value
        ? (resolveFileChapter(selectedCandidateDetail.value, targetFile)?.sortOrder ?? null)
        : null
  } catch {
    if (requestSeq !== candidateDetailRequestSeq) return
    selectedCandidateDetail.value = null
  } finally {
    if (requestSeq === candidateDetailRequestSeq) {
      candidateDetailLoading.value = false
    }
  }
}

async function openCandidateDetail(item: SearchResultItem) {
  if (drawerDetailVisible.value && selectedCandidate.value?.id === item.id) {
    drawerDetailVisible.value = false
    return
  }

  drawerDetailVisible.value = true
  if (selectedCandidate.value?.id !== item.id || !selectedCandidateDetail.value) {
    await selectCandidate(item)
  }
}

async function confirmCandidate() {
  if (searchTargetIdx.value === null || !selectedCandidate.value || !canConfirmCandidate.value)
    return

  resolvingCandidate.value = true
  try {
    await applyResolvedId(
      searchTargetIdx.value,
      selectedCandidate.value.id,
      selectedCandidateChapter.value,
      selectedCandidateDetail.value,
    )
    selectedCandidate.value = null
    selectedCandidateDetail.value = null
    selectedChapterSortOrder.value = null
    drawerDetailVisible.value = false
    drawerState.value = 'closed'
    await showToast('已回填 ID', 'success')
  } catch (error) {
    await showToast(sanitizeError(error, '回填失败'), 'danger')
  } finally {
    resolvingCandidate.value = false
  }
}

function startDrawerDrag(event: PointerEvent) {
  drawerDragStartY = event.clientY
  drawerDragStartOffset = drawerDragOffset.value ?? drawerBaseOffset()
  drawerDragOffset.value = drawerDragStartOffset
  window.addEventListener('pointermove', handleDrawerDrag)
  window.addEventListener('pointerup', endDrawerDrag)
  window.addEventListener('pointercancel', endDrawerDrag)
}

function handleDrawerDrag(event: PointerEvent) {
  const nextOffset = drawerDragStartOffset + event.clientY - drawerDragStartY
  drawerDragOffset.value = Math.min(drawerClosedOffset(), Math.max(0, nextOffset))
}

function endDrawerDrag() {
  const offset = drawerDragOffset.value ?? drawerBaseOffset()
  const half = drawerHalfOffset()
  const closed = drawerClosedOffset()

  if (offset < half * 0.55) {
    drawerState.value = 'full'
  } else if (offset > (half + closed) / 2) {
    drawerState.value = 'closed'
  } else {
    drawerState.value = 'half'
  }

  drawerDragOffset.value = null
  window.removeEventListener('pointermove', handleDrawerDrag)
  window.removeEventListener('pointerup', endDrawerDrag)
  window.removeEventListener('pointercancel', endDrawerDrag)
}

// ---- 卡片样式 ----
function cardClass(file: LocalFileParseItem) {
  const effectiveLen = file.editedIds?.length ?? file.extractedIds.length
  return {
    'card-resolved':
      file.status === 'resolved' && effectiveLen === 1 && file.duplicateIds.length === 0,
    'card-ambiguous': file.status === 'ambiguous',
    'card-missing': file.status === 'missing',
    'card-invalid': !!file.validationError,
    'card-duplicate': file.duplicateIds.length > 0,
  }
}

function statusTagText(file: LocalFileParseItem): string {
  if (file.validationError) return '文件不可导入'
  const id = resolvedId(file) || candidateIds(file)[0]
  if (file.status === 'missing') return '未识别ID'
  if (file.status === 'ambiguous') {
    const ids = candidateIds(file)
    return `候选: ${ids.slice(0, 3).join(', ')}${ids.length > 3 ? '...' : ''}`
  }
  if (needsChapterSelection(file)) return `已解析 #${id}`
  if (file.duplicateIds.length > 0) return `ID重复 #${id}`
  return `已解析 #${id}`
}

function statusTagClass(file: LocalFileParseItem): string {
  if (file.validationError) return 'tag-missing'
  if (file.status === 'missing') return 'tag-missing'
  if (file.status === 'ambiguous') return 'tag-ambiguous'
  if (file.duplicateIds.length > 0) return 'tag-duplicate'
  return 'tag-resolved'
}

// ---- 确认流程 ----
async function onConfirm() {
  const resolved = files.value.filter(isImportReady)

  // 确保 resolved 文件有 editedIds
  for (const f of resolved) {
    if (!f.editedIds || f.editedIds.length !== 1) {
      const id = resolvedId(f)
      if (id) f.editedIds = [id]
    }
  }

  const unresolved = files.value.filter((f) => !isImportReady(f))

  if (resolved.length === 0) {
    await showToast('没有可导入的文件，请补充 ID 后重试', 'danger')
    return
  }

  if (unresolved.length > 0) {
    const alert = await createAppAlert({
      header: '未解决的文件',
      message: `${unresolved.length} 个文件缺少有效 ID 或章节，将被忽略。仅导入 ${resolved.length} 个已解析的文件。`,
      buttons: [
        { text: '取消', role: 'cancel' },
        {
          text: '继续导入',
          handler: () => proceedToImport(resolved),
        },
      ],
    })
    await alert.present()
  } else {
    await proceedToImport(resolved)
  }
}

async function proceedToImport(resolvedFiles: LocalFileParseItem[]) {
  pendingResolvedFiles.value = resolvedFiles

  // 询问是否添加到离线收藏夹
  try {
    await OfflineFavoriteService.ensureInit()
    offlineFolders.value = OfflineFavoriteService.getFolders()
  } catch {
    // 忽略
  }

  const favAlert = await createAppAlert({
    header: '添加到离线收藏夹？',
    message: `是否将这 ${resolvedFiles.length} 个文件添加到离线收藏夹？`,
    buttons: [
      {
        text: '跳过',
        handler: () => doImport(resolvedFiles, undefined),
      },
      {
        text: '选择收藏夹',
        handler: () => {
          showFolderPicker.value = true
        },
      },
    ],
  })
  await favAlert.present()
}

async function onFavFolderSelect(payload: { folderId: string; source: string }) {
  showFolderPicker.value = false
  selectedFolderId.value = payload.folderId
  await doImport(pendingResolvedFiles.value, payload.folderId)
}

async function onAddFolder() {
  // 创建新离线收藏夹
  const alert = await createAppAlert({
    header: '新建收藏夹',
    inputs: [{ name: 'name', placeholder: '收藏夹名称' }],
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '创建',
        handler: async (data) => {
          if (data.name) {
            try {
              await OfflineFavoriteService.createFolder(data.name)
              offlineFolders.value = await OfflineFavoriteService.getFolders()
            } catch {
              await showToast('创建收藏夹失败', 'danger')
            }
          }
        },
      },
    ],
  })
  await alert.present()
}

async function doImport(resolvedFiles: LocalFileParseItem[], folderId?: string) {
  loading.value = true
  try {
    const result = await LocalFileImportService.confirmImport(resolvedFiles, folderId)
    // 同步写入离线收藏夹
    if (folderId) {
      const favItems: SearchResultItem[] = resolvedFiles
        .filter((f) => resolvedId(f))
        .map((f) => ({
          id: resolvedId(f)!,
          title: f.albumDetail?.title || f.fileName,
          coverUrl: f.albumDetail?.image || '',
          authors: f.albumDetail?.authors || [],
          tags: [],
        }))
      await OfflineFavoriteService.addItems(folderId, favItems)
      if (favItems.length > 0) invalidateFavoritePageCache()
    }
    const parts = [`已导入 ${result.imported} 个文件`]
    if (result.duplicateCount > 0) parts.push(`${result.duplicateCount} 个已存在`)
    if (result.errorCount > 0) parts.push(`${result.errorCount} 个错误`)
    await showToast(parts.join('，'), 'success')
    LocalFileImportService.clearCachedParseResult()
    router.replace('/download')
  } catch (e: any) {
    await showToast(sanitizeError(e, '导入失败'), 'danger')
  } finally {
    loading.value = false
  }
}

onBeforeUnmount(() => {
  window.removeEventListener('pointermove', handleDrawerDrag)
  window.removeEventListener('pointerup', endDrawerDrag)
  window.removeEventListener('pointercancel', endDrawerDrag)
  endDesktopSplitDrag()
  LocalFileImportService.clearCachedParseResult()
})
</script>

<style scoped>
.toolbar {
  --desktop-page-max-width: 920px;
  width: 100%;
  max-width: 920px;
  margin-inline: auto;
  box-sizing: border-box;
}

IonHeader {
  --ion-background-color: var(--jq-surface-page);
}

.toolbar-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--jq-text-heading);
}

.toolbar-end-actions {
  margin-right: 8px;
}

/* ---- 页面容器 ---- */
.page-container {
  box-sizing: border-box;
  width: 100%;
  max-width: 1000px;
  margin-inline: auto;
  padding: 12px 14px 132px;
}

.import-workspace {
  min-width: 0;
}

/* ---- 确认按钮 ---- */
.confirm-btn {
  background: var(--jq-action-primary);
  color: var(--jq-action-primary-text);
  border: none;
  border-radius: 6px;
  padding: 6px 14px;
  font-size: 14px;
  font-weight: 500;
  cursor: pointer;
}

.confirm-btn:disabled {
  opacity: 0.4;
}

/* ---- 空状态 ---- */
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 80px 20px;
  color: var(--jq-text-empty-neutral);
}

.empty-icon {
  font-size: 48px;
  margin-bottom: 12px;
}

/* ---- 统计栏 ---- */
.stats-card {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding: 12px 16px;
  background: var(--jq-surface-card);
  border-radius: 14px;
  box-shadow: 0 2px 12px var(--jq-shadow-card);
  margin-bottom: 14px;
}

.stat {
  font-size: 13px;
  padding: 4px 10px;
  border-radius: 12px;
  font-weight: 500;
}

.stat.resolved {
  background: var(--jq-import-resolved-bg);
  color: var(--jq-import-resolved-text);
}

.stat.ambiguous {
  background: var(--jq-import-ambiguous-bg);
  color: var(--jq-import-ambiguous-summary);
}

.stat.missing {
  background: var(--jq-import-missing-bg);
  color: var(--jq-import-missing-text);
}

.stat.duplicate {
  background: var(--jq-import-duplicate-bg);
  color: var(--jq-import-duplicate-text);
}

/* ---- 文件列表 ---- */
.file-list {
}

/* TransitionGroup 动画 */
.card-list-enter-active,
.card-list-leave-active {
  transition: all 0.3s ease;
}

.card-list-enter-from {
  opacity: 0;
  transform: translateY(16px);
}

.card-list-leave-to {
  opacity: 0;
  transform: translateX(-20px);
}

.card-list-move {
  transition: transform 0.3s ease;
}

/* ---- 文件卡片 ---- */
.file-card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  background: var(--jq-surface-card);
  border-radius: 12px;
  box-shadow: 0 2px 12px var(--jq-shadow-card-raised);
  margin-bottom: 10px;
  padding: 0 10px 0 0;
  overflow: hidden;
  border-left: 4px solid transparent;
  position: relative;
  min-height: 108px;
}

.file-card.searchable {
  cursor: pointer;
}

.file-card.searchable:active {
  transform: scale(0.99);
}

.file-card.selected {
  box-shadow: 0 4px 18px var(--jq-shadow-card-selected);
}

.file-card.card-resolved {
  border-left-color: var(--jq-import-resolved-border);
}

.file-card.card-ambiguous {
  border-left-color: var(--jq-import-ambiguous-border);
}

.file-card.card-missing {
  border-left-color: var(--jq-import-missing-border);
}

.file-card.card-invalid {
  border-left-color: var(--jq-import-invalid-border);
  background: var(--jq-import-invalid-bg);
}

.file-card.card-duplicate {
  border-left-color: var(--jq-import-duplicate-border);
}

/* ---- 封面 ---- */
.cover-wrap {
  width: 80px;
  aspect-ratio: 3 / 4;
  flex-shrink: 0;
  border-radius: 6px;
  overflow: hidden;
  background: linear-gradient(145deg, var(--jq-cover-placeholder-start), var(--jq-cover-placeholder-end));
}

.cover-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  display: block;
}

.cover-placeholder {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--jq-text-import-cover-placeholder);
  font-size: 28px;
}

.file-card.searchable .cover-placeholder {
  color: var(--jq-action-accent);
  background: linear-gradient(145deg, var(--jq-cover-searchable-start), var(--jq-cover-searchable-end));
}

/* ---- 信息区 ---- */
.info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 8px 2px 8px 4px;
}

.item-title {
  font-size: 11px;
  font-weight: 700;
  line-height: 1.4;
  color: var(--jq-text-content-title);
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
  margin: 0;
}

.item-meta {
  font-size: 11px;
  line-height: 1.35;
  color: var(--jq-text-metadata);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.file-name-line {
  word-break: break-all;
  white-space: normal;
}

.format-badge {
  display: inline-flex;
  align-items: center;
  min-height: 16px;
  margin-right: 4px;
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--jq-source-format-badge-bg);
  color: var(--jq-text-on-badge);
  font-size: 9px;
  font-weight: 700;
  line-height: 1;
}

.metadata-warning {
  color: var(--jq-import-metadata-warning);
  white-space: normal;
}

/* ---- 标签 chips ---- */
.item-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.tag-chip {
  max-width: 120px;
  padding: 3px 7px;
  border-radius: 999px;
  background: var(--jq-surface-tag);
  color: var(--jq-text-tag);
  font-size: 10px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.tag-chip.tag-more {
  background: transparent;
  color: var(--jq-text-tag);
  padding: 3px 4px;
}

/* ---- 状态标签行 ---- */
.status-row {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 2px;
}

.status-tag {
  font-size: 10px;
  padding: 3px 7px;
  border-radius: 999px;
  font-weight: 500;
  white-space: nowrap;
}

.status-tag.tag-resolved {
  background: var(--jq-import-resolved-bg);
  color: var(--jq-import-resolved-text);
}

.status-tag.tag-ambiguous {
  background: var(--jq-import-ambiguous-bg);
  color: var(--jq-import-ambiguous-text);
}

.status-tag.tag-missing {
  background: var(--jq-import-missing-bg);
  color: var(--jq-import-missing-text);
}

.status-tag.tag-duplicate {
  background: var(--jq-import-duplicate-bg);
  color: var(--jq-import-duplicate-text);
}

.status-tag.chapter-tag {
  background: var(--jq-import-chapter-bg);
  color: var(--jq-import-chapter-text);
}

.status-tag.chapter-tag.pending {
  background: var(--jq-import-chapter-pending-bg);
  color: var(--jq-import-chapter-pending-text);
}

.candidate-row {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 2px;
  padding-right: 28px;
}

.candidate-id-btn {
  max-width: 112px;
  padding: 3px 8px;
  border: 1px solid var(--jq-border-candidate);
  border-radius: 999px;
  background: var(--jq-surface-candidate-action);
  color: var(--jq-text-tag);
  font-size: 10px;
  font-weight: 700;
  line-height: 1.3;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.candidate-id-btn:disabled {
  opacity: 0.55;
}

/* ---- 编辑按钮 ---- */
.edit-btn {
  position: absolute;
  right: 2px;
  top: 50%;
  transform: translateY(-50%);
  background: var(--jq-surface-edit-action);
  border: 1px solid var(--jq-border-edit-action);
  border-radius: 999px;
  padding: 6px;
  cursor: pointer;
  color: var(--jq-action-edit-text);
  font-size: 16px;
  z-index: 1;
  box-shadow: 0 3px 10px var(--jq-shadow-toolbar);
}

/* ---- 编辑遮罩 ---- */
.edit-overlay {
  position: absolute;
  inset: 0;
  background: var(--jq-surface-panel);
  border-radius: 12px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  z-index: 2;
}

.edit-textarea {
  flex: 1;
  width: 100%;
  border: 1px solid var(--jq-border-editor);
  border-radius: 6px;
  padding: 8px;
  font-size: 13px;
  font-family: monospace;
  resize: none;
  min-height: 40px;
  background: var(--jq-surface-field);
  color: var(--jq-text-field);
}

.edit-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.edit-hint {
  font-size: 11px;
  color: var(--jq-text-editor-hint);
}

.edit-hint code {
  background: var(--jq-surface-chip-neutral);
  padding: 1px 4px;
  border-radius: 3px;
  font-size: 10px;
}

.apply-btn {
  background: var(--jq-action-primary);
  color: var(--jq-action-primary-text);
  border: none;
  border-radius: 6px;
  padding: 5px 12px;
  font-size: 12px;
  cursor: pointer;
  flex-shrink: 0;
}

/* ---- 底部搜索抽屉 ---- */
.search-drawer {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 30;
  height: 86vh;
  padding-bottom: var(--ion-safe-area-bottom);
  border-radius: 18px 18px 0 0;
  background: var(--jq-surface-sheet);
  box-shadow: 0 -10px 28px var(--jq-shadow-sheet);
  transform: translateY(var(--drawer-offset, 0px));
  transition: transform 0.24s ease;
  will-change: transform;
}

.search-drawer.active {
  box-shadow: 0 -12px 34px var(--jq-shadow-popup);
}

.drawer-grip-zone {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  height: 54px;
  touch-action: none;
  user-select: none;
}

.drawer-grip {
  width: 48px;
  height: 5px;
  border-radius: 999px;
  background: var(--jq-control-drag-handle);
}

.drawer-confirm-btn {
  position: absolute;
  left: 50%;
  bottom: 42px;
  transform: translateX(-50%);
  height: 34px;
  max-width: calc(100vw - 32px);
  padding: 0 16px;
  border: 0;
  border-radius: 999px;
  background: var(--jq-action-accent);
  color: var(--jq-action-primary-text);
  box-shadow: 0 6px 16px var(--jq-shadow-action-selected);
  font-size: 13px;
  font-weight: 700;
  white-space: nowrap;
}

.drawer-confirm-btn:disabled {
  opacity: 0.6;
}

.drawer-confirm-enter-active,
.drawer-confirm-leave-active {
  transition:
    opacity 0.18s ease,
    transform 0.18s ease;
}

.drawer-confirm-enter-from,
.drawer-confirm-leave-to {
  opacity: 0;
  transform: translate(-50%, 8px);
}

.drawer-body {
  height: calc(100% - 54px);
  overflow-y: auto;
  padding: 0 8px 18px;
}

.drawer-target {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
  padding: 0 6px;
}

.drawer-title {
  flex-shrink: 0;
  color: var(--jq-text-heading);
  font-size: 14px;
  font-weight: 700;
}

.drawer-subtitle {
  min-width: 0;
  overflow: hidden;
  color: var(--jq-text-detail-muted);
  font-size: 11px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.drawer-body :deep(.result-shell) {
  margin: 10px 0 86px;
  padding-top: 0;
}

.drawer-body :deep(.result-toolbar) {
  position: static;
}

.drawer-body :deep(.result-list),
.drawer-body :deep(.result-grid) {
  padding-bottom: 24px;
}

.drawer-detail-btn {
  position: absolute;
  right: 8px;
  top: 8px;
  z-index: 2;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border: 0;
  border-radius: 999px;
  background: var(--jq-surface-detail-action);
  color: var(--jq-text-tag);
  box-shadow: 0 4px 12px var(--jq-shadow-floating);
  font-size: 17px;
}

.drawer-detail-btn.active {
  background: var(--jq-action-accent);
  color: var(--jq-action-primary-text);
  box-shadow: 0 5px 14px var(--jq-shadow-action-selected);
}

.drawer-info-expanded {
  margin-top: -2px;
  padding-top: 0;
}

.drawer-detail-loading {
  display: flex;
  align-items: center;
  min-height: 36px;
  color: var(--jq-loading-detail-text);
  font-size: 11px;
}

.drawer-detail-desc {
  margin: 5px 0 0;
  color: var(--jq-text-description);
  font-size: 11px;
  line-height: 1.45;
  white-space: pre-wrap;
  word-break: break-word;
}

.drawer-detail-desc.muted {
  color: var(--jq-text-editor-hint);
}

.drawer-detail-meta-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
  color: var(--jq-text-metadata);
  font-size: 11px;
}

.drawer-detail-panel-enter-active,
.drawer-detail-panel-leave-active {
  transition:
    opacity 0.18s ease,
    transform 0.18s ease;
}

.drawer-detail-panel-enter-from,
.drawer-detail-panel-leave-to {
  opacity: 0;
  transform: translateY(8px);
}

.chapter-select-panel {
  margin: 10px 0 0;
  padding: 10px;
  border-radius: 14px;
  background: var(--jq-surface-panel);
  box-shadow: 0 8px 22px var(--jq-shadow-toolbar);
}

.chapter-select-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.chapter-select-title {
  color: var(--jq-text-heading);
  font-size: 13px;
  font-weight: 700;
}

.chapter-select-loading {
  color: var(--jq-loading-detail-text);
  font-size: 11px;
}

.chapter-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 190px;
  overflow-y: auto;
}

.chapter-option {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  align-items: center;
  gap: 8px;
  min-height: 38px;
  padding: 7px 9px;
  border: 1px solid var(--jq-border-option);
  border-radius: 10px;
  background: var(--jq-surface-content);
  color: var(--jq-text-option);
  text-align: left;
}

.chapter-option.active {
  border-color: var(--jq-border-accent-selected);
  background: var(--jq-control-selected-tinted-bg);
  box-shadow: inset 0 0 0 1px var(--jq-shadow-chapter-option-selected);
}

.chapter-order {
  flex-shrink: 0;
  padding: 3px 7px;
  border-radius: 999px;
  background: var(--jq-action-accent);
  color: var(--jq-action-primary-text);
  font-size: 10px;
  font-weight: 700;
}

.chapter-name {
  min-width: 0;
  overflow: hidden;
  font-size: 12px;
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chapter-panel-enter-active,
.chapter-panel-leave-active {
  transition:
    opacity 0.18s ease,
    transform 0.18s ease;
}

.chapter-panel-enter-from,
.chapter-panel-leave-to {
  opacity: 0;
  transform: translateY(8px);
}

@media (min-width: 680px) and (max-width: 1079px) {
  .search-drawer {
    left: max(0px, calc((100vw - 720px) / 2));
    right: max(0px, calc((100vw - 720px) / 2));
  }
}

@media (min-width: 1080px) {
  :global(.ion-page-container .ion-page .import-workspace.desktop-page-content) {
    width: 100%;
    max-width: none;
    margin-inline: 0;
  }

  :global(.ion-page ion-header.ion-no-border ion-toolbar.toolbar.desktop-page-content) {
    width: 100%;
    max-width: none;
    margin-inline: 0;
  }

  .import-workspace {
    display: grid;
    grid-template-columns:
      minmax(360px, var(--import-preview-percent, 58%))
      32px
      minmax(320px, 1fr);
    gap: 0;
    height: 100%;
    min-height: 0;
    margin-inline: 0;
    padding: 12px 16px 16px;
    overflow: hidden;
  }

  .page-container {
    min-width: 0;
    min-height: 0;
    max-width: none;
    margin: 0;
    padding: 0 12px 24px 0;
    overflow-y: auto;
  }

  .desktop-splitter {
    position: relative;
    z-index: 1;
    cursor: col-resize;
    touch-action: none;
    outline: none;
  }

  .desktop-splitter::before {
    position: absolute;
    top: 50%;
    left: 50%;
    width: 5px;
    height: 48px;
    border-radius: 999px;
    background: var(--jq-desktop-splitter);
    content: '';
    transform: translate(-50%, -50%);
    transition:
      background-color 0.15s ease,
      width 0.15s ease;
  }

  .desktop-splitter:hover::before,
  .desktop-splitter:focus-visible::before,
  .desktop-splitter.dragging::before {
    height: 56px;
    background: var(--jq-desktop-splitter-active);
  }

  .desktop-splitter.dragging {
    cursor: col-resize;
  }

  .import-workspace.split-dragging {
    user-select: none;
  }

  .search-drawer {
    position: relative;
    top: auto;
    right: auto;
    bottom: auto;
    left: auto;
    z-index: auto;
    display: flex;
    flex-direction: column;
    min-width: 0;
    min-height: 0;
    height: 100%;
    padding: 0;
    border: 1px solid var(--jq-border-drawer);
    border-radius: 8px;
    box-shadow: 0 2px 12px var(--jq-shadow-card);
    transform: none;
    transition: none;
    will-change: auto;
    overflow: hidden;
  }

  .search-drawer.active {
    box-shadow: 0 2px 12px var(--jq-shadow-card);
  }

  .drawer-grip-zone {
    flex: 0 0 42px;
    justify-content: flex-end;
    height: 42px;
    padding: 0 12px;
    touch-action: auto;
  }

  .drawer-grip {
    display: none;
  }

  .drawer-confirm-btn {
    position: static;
    max-width: 100%;
    transform: none;
  }

  .drawer-confirm-enter-active,
  .drawer-confirm-leave-active {
    transition:
      opacity 0.18s ease,
      transform 0.18s ease;
  }

  .drawer-confirm-enter-from,
  .drawer-confirm-leave-to {
    transform: translateY(8px);
  }

  .drawer-body {
    flex: 1 1 auto;
    min-height: 0;
    height: auto;
    padding: 0 12px 16px;
  }

  .drawer-body :deep(.result-shell) {
    margin-bottom: 24px;
  }
}
</style>
