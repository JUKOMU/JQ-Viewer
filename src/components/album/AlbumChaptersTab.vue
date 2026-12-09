<!-- 章节 Tab -->
<template>
  <section class="chapters-section">
    <!-- 操作栏 -->
    <div v-if="photoMetas.length" class="chapters-toolbar">
      <div class="toolbar-left">
        <template v-if="batchMode">
          <button type="button" class="toolbar-btn" @click="selectAll">全选</button>
          <button type="button" class="toolbar-btn" @click="invertSelection">反选</button>
          <button type="button" class="toolbar-btn" @click="clearSelection">取消</button>
        </template>
      </div>
      <div class="toolbar-right">
        <button
          v-if="batchMode"
          type="button"
          class="toolbar-btn toolbar-btn-icon"
          @click="exitBatchMode"
        >
          <ion-icon :icon="closeOutline" />
        </button>
        <button type="button" class="toolbar-btn toolbar-btn-icon" @click="toggleDisplayMode">
          <ion-icon :icon="displayMode === 'grid' ? listOutline : gridOutline" />
        </button>
        <button
          type="button"
          class="toolbar-btn"
          :class="{
            'toolbar-btn-primary': !batchMode || hasSelection,
            disabled: batchMode && !hasSelection,
          }"
          @click="onBatchDownloadClick"
        >
          {{ batchMode ? `开始下载(${selectedIds.size})` : '批量下载' }}
        </button>
      </div>
    </div>

    <!-- 列表模式 -->
    <div v-if="photoMetas.length && displayMode === 'list'" class="chapter-list">
      <div
        v-for="meta in photoMetas"
        :key="meta.id"
        class="list-item"
        :class="{
          selected: selectedChapterId === meta.id && !batchMode,
          downloaded: chapterDownloadStatuses.get(meta.id) === 'completed',
          'batch-selected': batchMode && selectedIds.has(meta.id),
          'batch-disabled': batchMode && isDownloadDisabled(meta.id),
        }"
        @click="onCardClick(meta.id)"
      >
        <span class="list-item-text">第{{ meta.sortOrder }}话 {{ meta.title }}</span>
        <span
          v-if="
            chapterDownloadStatuses.get(meta.id) === 'completed' ||
            chapterCbzStatuses.get(meta.id) ||
            chapterPdfStatuses.get(meta.id)
          "
          class="list-item-chips"
        >
          <span
            v-if="chapterDownloadStatuses.get(meta.id) === 'completed'"
            class="chapter-source-chip source-chip-image"
          >
            <ion-icon :icon="imageOutline" />
          </span>
          <span v-if="chapterCbzStatuses.get(meta.id)" class="chapter-source-chip source-chip-cbz">
            <ion-icon :icon="archiveOutline" />
          </span>
          <span v-if="chapterPdfStatuses.get(meta.id)" class="chapter-source-chip source-chip-pdf">
            <ion-icon :icon="documentOutline" />
          </span>
        </span>
        <span
          v-if="batchMode"
          class="batch-check-inline"
          :class="{ checked: selectedIds.has(meta.id), disabled: isDownloadDisabled(meta.id) }"
          @click.stop="toggleSelect(meta.id)"
        >
          <ion-icon v-if="selectedIds.has(meta.id)" :icon="checkmark" />
          <span v-else class="check-empty" />
        </span>
      </div>
    </div>

    <!-- 网格模式 -->
    <div v-else-if="photoMetas.length" class="chapter-grid">
      <div v-for="meta in photoMetas" :key="meta.id" class="chapter-item">
        <div class="card-wrapper">
          <button
            type="button"
            class="chapter-card"
            :class="{
              selected: selectedChapterId === meta.id && !batchMode,
              downloaded: chapterDownloadStatuses.get(meta.id) === 'completed',
              'batch-selected': batchMode && selectedIds.has(meta.id),
              'batch-disabled': batchMode && isDownloadDisabled(meta.id),
            }"
            @click="onCardClick(meta.id)"
          >
            <Transition name="action-swap" mode="out-in">
              <span
                v-if="!(showActions && selectedChapterId === meta.id && !batchMode)"
                key="num"
                class="chapter-num"
              >
                第{{ meta.sortOrder }}话
              </span>
              <div v-else key="actions" class="chapter-actions">
                <button
                  type="button"
                  class="action-btn"
                  :class="{ disabled: isDownloadDisabled(meta.id) }"
                  :disabled="isDownloadDisabled(meta.id)"
                  @click.stop="$emit('download-chapter', meta.id)"
                >
                  <ion-icon :icon="cloudDownloadOutline" />
                </button>
                <button type="button" class="action-btn" @click.stop="$emit('dismiss-actions')">
                  <ion-icon :icon="arrowBack" />
                </button>
              </div>
            </Transition>
            <span class="chapter-title">{{ meta.title }}</span>
          </button>
          <span
            v-if="batchMode"
            class="batch-check"
            :class="{ checked: selectedIds.has(meta.id), disabled: isDownloadDisabled(meta.id) }"
            @click.stop="toggleSelect(meta.id)"
          >
            <ion-icon v-if="selectedIds.has(meta.id)" :icon="checkmark" />
            <span v-else class="check-empty" />
          </span>
        </div>
        <span
          v-if="
            chapterDownloadStatuses.get(meta.id) === 'completed' ||
            chapterCbzStatuses.get(meta.id) ||
            chapterPdfStatuses.get(meta.id)
          "
          class="chapter-source-row"
        >
          <span
            v-if="chapterDownloadStatuses.get(meta.id) === 'completed'"
            class="chapter-source-chip source-chip-image"
          >
            <ion-icon :icon="imageOutline" />
          </span>
          <span v-if="chapterCbzStatuses.get(meta.id)" class="chapter-source-chip source-chip-cbz">
            <ion-icon :icon="archiveOutline" />
          </span>
          <span v-if="chapterPdfStatuses.get(meta.id)" class="chapter-source-chip source-chip-pdf">
            <ion-icon :icon="documentOutline" />
          </span>
        </span>
      </div>
    </div>
    <div v-else-if="loading" class="chapter-grid">
      <div v-for="n in 6" :key="n" class="skeleton-card">
        <div class="sk-line sk-line--short" />
        <div class="sk-line" />
      </div>
    </div>
    <div v-else class="chapters-empty">暂无章节</div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { IonIcon } from '@ionic/vue'
import {
  archiveOutline,
  arrowBack,
  checkmark,
  closeOutline,
  cloudDownloadOutline,
  documentOutline,
  gridOutline,
  imageOutline,
  listOutline,
} from 'ionicons/icons'
import type { PhotoMeta } from '@/services/JmcomicTypes'

defineOptions({ name: 'AlbumChaptersTab' })
const props = defineProps<{
  photoMetas: PhotoMeta[]
  selectedChapterId: string
  loading?: boolean
  showActions: boolean
  chapterDownloadStatuses: Map<string, string>
  chapterCbzStatuses: Map<string, boolean>
  chapterPdfStatuses: Map<string, boolean>
}>()

const emit = defineEmits<{
  'select-chapter': [chapterId: string]
  'download-chapter': [chapterId: string]
  'dismiss-actions': []
  'batch-download': [chapterIds: string[]]
}>()

const isDownloadDisabled = (chapterId: string): boolean => {
  const status = props.chapterDownloadStatuses.get(chapterId)
  return (
    status === 'queued' || status === 'downloading' || status === 'paused' || status === 'completed'
  )
}

// ---- 批量选择 ----
const batchMode = ref(false)
const selectedIds = ref<Set<string>>(new Set())
const hasSelection = computed(() => selectedIds.value.size > 0)

const enterBatchMode = () => {
  batchMode.value = true
  selectedIds.value = new Set()
}

const exitBatchMode = () => {
  batchMode.value = false
  selectedIds.value = new Set()
}

const toggleSelect = (chapterId: string) => {
  if (isDownloadDisabled(chapterId)) return
  const next = new Set(selectedIds.value)
  if (next.has(chapterId)) {
    next.delete(chapterId)
  } else {
    next.add(chapterId)
  }
  selectedIds.value = next
}

const selectAll = () => {
  selectedIds.value = new Set(
    props.photoMetas.filter((m) => !isDownloadDisabled(m.id)).map((m) => m.id),
  )
}

const invertSelection = () => {
  const next = new Set<string>()
  for (const meta of props.photoMetas) {
    const wasSelected = selectedIds.value.has(meta.id)
    const disabled = isDownloadDisabled(meta.id)
    if (disabled) continue
    if (!wasSelected) next.add(meta.id)
  }
  selectedIds.value = next
}

const clearSelection = () => {
  selectedIds.value = new Set()
}

const onBatchDownloadClick = () => {
  if (!batchMode.value) {
    enterBatchMode()
    return
  }
  if (!hasSelection.value) return
  emit('batch-download', [...selectedIds.value])
  exitBatchMode()
}

const onCardClick = (chapterId: string) => {
  if (batchMode.value) {
    toggleSelect(chapterId)
  } else {
    emit('select-chapter', chapterId)
  }
}

// ---- 显示模式 ----
const displayMode = ref<'grid' | 'list'>('grid')

const toggleDisplayMode = () => {
  displayMode.value = displayMode.value === 'grid' ? 'list' : 'grid'
}
</script>

<style scoped>
/* ---- 操作栏 ---- */
.chapters-toolbar {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 0 10px;
}

.toolbar-left {
  display: flex;
  gap: 4px;
  flex: 1;
}

.toolbar-right {
  display: flex;
  gap: 4px;
  margin-left: auto;
}

.toolbar-btn {
  height: 28px;
  padding: 0 10px;
  border: 1px solid var(--jq-border-toolbar);
  border-radius: 6px;
  background: var(--jq-surface-content);
  color: var(--jq-action-label);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
  transition:
    background-color 0.18s ease,
    opacity 0.18s ease;
  white-space: nowrap;
}

.toolbar-btn:active {
  background: var(--jq-action-current-bg);
}

.toolbar-btn-icon {
  width: 28px;
  padding: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 16px;
}

.toolbar-btn-primary {
  background: linear-gradient(145deg, var(--jq-action-accent), var(--jq-action-gradient-active-end));
  color: var(--jq-action-primary-text);
  border-color: transparent;
}

.toolbar-btn-primary:active {
  background: linear-gradient(145deg, var(--jq-action-gradient-active-end), var(--jq-action-accent-pressed));
}

.toolbar-btn-primary.disabled,
.toolbar-btn.disabled {
  background: var(--jq-action-disabled-bg);
  color: var(--jq-control-unavailable-text);
  border-color: transparent;
  pointer-events: none;
}

/* ---- 列表模式 ---- */
.chapter-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.list-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--jq-border-toolbar);
  border-radius: 8px;
  background: var(--jq-surface-content-card);
  cursor: pointer;
  transition:
    background-color 0.18s ease,
    border-color 0.18s ease;
}

.list-item:active {
  background: var(--jq-action-item-pressed-bg);
}

.list-item.selected {
  border-color: var(--jq-border-accent-selected);
}

.list-item.downloaded {
  background: var(--jq-download-chapter-bg);
  border-color: var(--jq-download-chapter-border);
}

.list-item.batch-selected {
  border-color: var(--jq-border-accent-selected);
  background: var(--jq-control-selected-tinted-bg);
}

.list-item.batch-disabled {
  opacity: 0.45;
}

.list-item-text {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  color: var(--jq-text-list-item);
  min-width: 0;
}

.list-item-chips {
  display: flex;
  gap: 4px;
  flex-shrink: 0;
}

.batch-check-inline {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  flex-shrink: 0;
  cursor: pointer;
  color: var(--jq-control-unchecked);
  font-size: 20px;
  border-radius: 50%;
}

.batch-check-inline.checked {
  color: var(--jq-action-primary-text);
}

.batch-check-inline.checked ion-icon {
  background-color: var(--jq-control-check-selected-bg);
  border-radius: 50%;
  font-size: 16px;
  padding: 1px;
}

.batch-check-inline.disabled {
  opacity: 0.3;
  pointer-events: none;
}

.check-empty {
  width: 18px;
  height: 18px;
  border: 2px solid var(--jq-control-unchecked);
  border-radius: 50%;
  box-sizing: border-box;
}

/* ---- 网格模式 ---- */
.chapter-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 8px;
}

.card-wrapper {
  position: relative;
  width: 85%;
}

.chapter-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  width: 100%;
  min-height: 76px;
  box-sizing: border-box;
  padding: 10px 8px;
  border: 1px solid var(--jq-border-chapter-card);
  border-radius: 12px;
  background: var(--jq-surface-content-card);
  color: var(--jq-text-list-item);
  text-align: center;
  transition:
    background-color 0.18s ease,
    border-color 0.18s ease;
}

.chapter-card.selected {
  background: var(--jq-control-selected-tinted-bg);
  border-color: var(--jq-border-accent-selected);
}

.chapter-card.downloaded {
  background: var(--jq-download-chapter-bg);
  border-color: var(--jq-download-chapter-border);
}

.chapter-card.selected.downloaded {
  background: var(--jq-control-selected-tinted-bg);
  border-color: var(--jq-border-accent-selected);
}

.chapter-card.batch-selected {
  background: var(--jq-control-selected-tinted-bg);
  border-color: var(--jq-border-accent-selected);
  box-shadow: 0 0 0 1px var(--jq-shadow-selection-outline);
}

.chapter-num {
  font-size: 11px;
  font-weight: 700;
  color: var(--jq-text-item-caption);
  line-height: 28px; /* 与 .action-btn 高度一致，消除切换时高度跳变 */
}

.chapter-card.selected .chapter-num {
  color: var(--jq-download-chapter-selected-text);
}

.chapter-card.downloaded .chapter-num {
  color: var(--jq-download-chapter-text);
}

.chapter-card.selected.downloaded .chapter-num {
  color: var(--jq-download-chapter-accent);
}

.chapter-card.batch-selected .chapter-num {
  color: var(--jq-download-chapter-accent);
}

.chapter-card.batch-disabled {
  opacity: 0.45;
}

.chapter-title {
  font-size: 11px;
  line-height: 1.3;
  min-height: 29px;
  overflow: hidden;
  display: -webkit-box;
  -webkit-box-orient: vertical;
}

.chapter-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 5px;
}

.chapter-source-row {
  display: flex;
  justify-content: center;
  gap: 5px;
  min-height: 18px;
}

.chapter-source-chip {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border: 1px solid var(--jq-source-unavailable-border);
  border-radius: 6px;
  background: var(--jq-source-unavailable-bg);
  color: var(--jq-source-unavailable-text);
  font-size: 11px;
}

.source-chip-image {
  border-color: var(--jq-source-image-border);
  background: var(--jq-source-image-bg);
  color: var(--jq-source-image-text);
}

.source-chip-pdf {
  border-color: var(--jq-source-pdf-border);
  background: var(--jq-source-pdf-bg);
  color: var(--jq-source-pdf-text);
}

.source-chip-cbz {
  border-color: var(--jq-source-cbz-border);
  background: var(--jq-source-cbz-bg);
  color: var(--jq-source-cbz-text);
}

/* ---- 批量勾选框（网格模式） ---- */
.batch-check {
  position: absolute;
  top: -6px;
  right: -6px;
  width: 22px;
  height: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: var(--jq-control-unchecked);
  font-size: 20px;
  z-index: 1;
  transition: color 0.18s ease;
  border-radius: 50%;
}

.batch-check.checked {
  color: var(--jq-action-primary-text);
}

.batch-check.checked ion-icon {
  background-color: var(--jq-control-check-selected-bg);
  border-radius: 50%;
  font-size: 16px;
  padding: 1px;
}

.batch-check.disabled {
  opacity: 0.3;
  pointer-events: none;
}

/* ---- 操作按钮 ---- */
.chapter-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
}

.action-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border: 0;
  border-radius: 50%;
  background: var(--jq-action-current-bg);
  color: var(--jq-action-accent-text);
  font-size: 16px;
  transition:
    background-color 0.18s ease,
    opacity 0.18s ease,
    transform 0.12s ease;
  cursor: pointer;
}

.action-btn:active {
  transform: scale(0.92);
}

.action-btn.disabled,
.action-btn:disabled {
  opacity: 0.3;
  pointer-events: none;
}

/* action-swap 过渡 */
.action-swap-enter-active,
.action-swap-leave-active {
  transition: opacity 0.2s ease;
}

.action-swap-enter-from,
.action-swap-leave-to {
  opacity: 0;
}

.chapters-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 120px;
  color: var(--jq-text-label);
  font-size: 13px;
}

/* 骨架卡片 */
.skeleton-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 14px 10px;
  border: 1px solid var(--jq-border-skeleton);
  border-radius: 12px;
  background: var(--jq-surface-content-card);
}

.skeleton-card .sk-line {
  height: 12px;
  width: 70%;
  border-radius: 6px;
  background: linear-gradient(90deg, var(--jq-skeleton-base) 25%, var(--jq-skeleton-highlight) 50%, var(--jq-skeleton-base) 75%);
  background-size: 200% 100%;
  animation: shimmer 1.4s ease infinite;
}

.skeleton-card .sk-line--short {
  width: 45%;
  height: 11px;
}

@keyframes shimmer {
  0% {
    background-position: 200% 0;
  }
  100% {
    background-position: -200% 0;
  }
}

@media (min-width: 680px) {
  .chapter-grid {
    grid-template-columns: repeat(3, 1fr);
  }
}

@container (min-width: 960px) {
  .chapter-grid {
    grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
    gap: 12px;
  }

  .chapter-item {
    align-items: stretch;
    min-width: 0;
  }

  .card-wrapper {
    width: 100%;
  }

  .chapter-card {
    height: 100%;
  }
}
</style>
