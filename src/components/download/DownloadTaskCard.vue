<template>
  <div
    class="card"
    :class="{
      clickable: cardStatus === 'completed' && !selectionMode,
      'multi-unselected': selectionMode && !selected,
      'multi-selected': selected,
      'long-pressing': longPressActive,
    }"
    @pointerdown="startLongPress"
    @pointermove="handlePointerMove"
    @pointerup="endLongPress"
    @pointercancel="endLongPress"
    @click="onCardClick"
  >
    <div class="cover-wrap">
      <LoadableImage
        v-if="task.coverUrl || firstPageUrl"
        :src="task.coverUrl"
        :fallback-src="firstPageUrl"
        album-cover
        class="cover"
        referrerpolicy="no-referrer"
        alt=""
      />
      <div v-else class="cover-placeholder">
        <IonIcon :icon="documentOutline" />
      </div>
    </div>
    <div class="info">
      <div class="title-row">
        <div class="titles">
          <div class="album-title">{{ displayTitle }}</div>
          <div class="chapter-meta">
            <div class="chapter-title">{{ displayId }}</div>
            <div v-if="displayAuthor" class="chapter-title author-title">
              {{ displayAuthor }}
            </div>
          </div>
          <div v-if="displayTags.length > 0" class="tag-row">
            <span v-for="tag in displayTags" :key="tag" class="tag-chip">{{ tag }}</span>
          </div>
          <div v-if="chapterBubbleItems.length > 0" class="chapter-bubbles">
            <span v-for="ch in chapterBubbleItems" :key="ch.chapterId" class="bubble">
              {{ ch.chapterSortOrder }}
            </span>
          </div>
        </div>
      </div>

      <!-- 下载中：进度条 + 速度 -->
      <template v-if="showProgress && cardStatus === 'downloading'">
        <div class="progress-bar">
          <div class="progress-fill" :style="{ width: progressPct + '%' }" />
        </div>
        <div class="progress-text">
          {{ (task as DownloadTask).downloadedPages }}/{{ (task as DownloadTask).totalPages }}
          <span class="progress-pct">{{ progressPct }}%</span>
        </div>
        <div v-if="speedText" class="speed-text">{{ speedText }}</div>
      </template>

      <!-- 排队中 -->
      <div v-else-if="cardStatus === 'queued'" class="status-tag queued">排队中</div>

      <!-- 已暂停 -->
      <div v-else-if="cardStatus === 'paused'" class="status-tag paused">已暂停</div>

      <!-- 校验中 -->
      <div v-else-if="cardStatus === 'verifying'" class="status-tag verifying">校验中</div>

      <!-- 已完成 -->
      <div v-else-if="cardStatus === 'completed'" class="status-row">
        <span v-if="retainedFormat" class="tag export-format-tag">
          {{ retainedFormat }}
        </span>
        <span v-if="!isLocalFileEntry" class="tag completed">共 {{ displayTotalPages }} 页</span>
        <span v-if="isLocalFileEntry && displayLocalFilePageCount > 0" class="tag completed"
          >共 {{ displayLocalFilePageCount }} 页</span
        >
        <IonIcon
          v-if="isLocalFileEntry"
          :icon="documentOutline"
          class="tag-icon local-file-tag-icon"
        />
        <span v-if="sizeText && !retainedFormat" class="size-text">
          {{ sizeText }}
        </span>
        <span
          v-if="fileStatusText"
          :class="fileStatusText === '待校验' ? 'status-tag verifying' : 'tag retained-file-status'"
        >
          {{ fileStatusText }}
        </span>
      </div>
      <!-- 部分失败 -->
      <template v-else-if="cardStatus === 'failed' && (task as DownloadTask).downloadedPages > 0">
        <div class="progress-bar">
          <div class="progress-fill partial" :style="{ width: progressPct + '%' }" />
        </div>
        <div class="progress-text">
          已下载 {{ (task as DownloadTask).downloadedPages }}/{{
            (task as DownloadTask).totalPages
          }}
          <span class="failed-count">失败 {{ failedCount }}</span>
        </div>
        <div v-if="sizeText" class="size-text size-standalone">{{ sizeText }}</div>
      </template>

      <!-- 完全失败 -->
      <div v-else-if="cardStatus === 'failed'" class="status-row">
        <span class="tag failed">{{
          sanitizeError((task as DownloadTask).error, '下载失败')
        }}</span>
      </div>
    </div>

    <input
      v-if="selectionMode && selectionEligible"
      class="multi-select-checkbox"
      type="checkbox"
      :checked="selected"
      :aria-label="`${selected ? '取消选择' : '选择'}${displayTitle}`"
      @pointerdown.stop
      @click.stop
      @change.stop="$emit('select')"
    />
    <button
      v-else
      type="button"
      class="more-btn"
      :class="{ active: menuOpen }"
      aria-label="更多操作"
      :aria-expanded="menuOpen"
      @pointerdown.stop
      @click.stop="$emit('more', $event)"
    >
      <IonIcon :icon="ellipsisVertical" />
    </button>
  </div>
</template>

<script setup lang="ts">
import { retainedDeletionFiles, retainedFileStatusLabel } from '@/services/RetainedDownloadService'
defineOptions({ name: 'DownloadTaskCard' })

const props = defineProps<{
  task: DownloadTask | CompletedEntry
  showProgress: boolean
  downloadedChapters?: CompletedEntry[]
  totalSize?: number
  menuOpen?: boolean
  selectionMode?: boolean
  selected?: boolean
  selectionEligible?: boolean
}>()
const emit = defineEmits<{
  more: [event: Event]
  click: []
  select: []
  'long-press': []
}>()
import { computed, onBeforeUnmount, ref } from 'vue'
import { IonIcon } from '@ionic/vue'
import { documentOutline, ellipsisVertical } from 'ionicons/icons'
import { getImageUrl, sanitizeError } from '@/services/JmcomicService'
import LoadableImage from '@/components/common/LoadableImage.vue'
import type { CompletedEntry, DownloadTask } from '@/services/JmcomicTypes'
const longPressActive = ref(false)
let longPressTimer: ReturnType<typeof setTimeout> | null = null
let suppressClick = false
let longPressStartPoint: { x: number; y: number } | null = null
const startLongPress = (event: PointerEvent) => {
  if (event.button !== 0 || !event.isPrimary) return
  cancelLongPress()
  longPressStartPoint = { x: event.clientX, y: event.clientY }
  longPressTimer = setTimeout(() => {
    suppressClick = true
    longPressActive.value = true
    emit('long-press')
    longPressTimer = null
  }, 500)
}
const cancelLongPress = () => {
  if (longPressTimer !== null) clearTimeout(longPressTimer)
  longPressTimer = null
  longPressStartPoint = null
  longPressActive.value = false
}
const handlePointerMove = (event: PointerEvent) => {
  if (
    longPressStartPoint &&
    Math.hypot(event.clientX - longPressStartPoint.x, event.clientY - longPressStartPoint.y) > 10
  )
    cancelLongPress()
}
const endLongPress = () => cancelLongPress()
onBeforeUnmount(cancelLongPress)

const isLocalFileEntry = computed(
  () => 'source' in props.task && props.task.source === 'local-file',
)

const cardStatus = computed(() => {
  if ('source' in props.task) return 'completed'
  return props.task.status
})

const hasGroupedChapters = computed(() => (props.downloadedChapters?.length ?? 0) > 1)

const shouldShowChapterBubble = (entry: CompletedEntry) =>
  entry.isSingleEpisode === false && (entry.chapterSortOrder ?? 0) > 0

const chapterBubbleItems = computed(() => {
  if (props.downloadedChapters?.length) {
    if (props.downloadedChapters.length > 1) {
      return props.downloadedChapters.filter((entry) => (entry.chapterSortOrder ?? 0) > 0)
    }
    return props.downloadedChapters.filter(shouldShowChapterBubble)
  }
  if ('source' in props.task && shouldShowChapterBubble(props.task)) {
    return [props.task]
  }
  return []
})

const displayId = computed(() => {
  if ('source' in props.task) {
    return props.task.displayId ?? props.task.chapterId
  }
  return props.task.chapterId
})

const sourceDownloadTask = computed(() => {
  if ('source' in props.task) return props.task.downloadTask
  return props.task
})

const sourceTasks = computed(() =>
  props.downloadedChapters?.length
    ? props.downloadedChapters.flatMap((entry) => (entry.downloadTask ? [entry.downloadTask] : []))
    : sourceDownloadTask.value
      ? [sourceDownloadTask.value]
      : [],
)
const retainedFormat = computed(() =>
  [
    ...new Set(
      sourceTasks.value.flatMap((task) =>
        retainedDeletionFiles(task)
          .slice(0, 1)
          .map((file) => file.format.toUpperCase()),
      ),
    ),
  ].join(' / '),
)
const fileStatusText = computed(() => {
  const labels = sourceTasks.value.map(retainedFileStatusLabel)
  const errors = labels.filter((label) => label && label !== '待校验')
  if (!errors.length) return labels.includes('待校验') ? '待校验' : ''
  if (sourceTasks.value.length === 1) return errors[0]
  return errors.length < sourceTasks.value.length
    ? `部分章节文件异常（${errors.length}/${sourceTasks.value.length}）`
    : `文件异常（${errors.length} 章）`
})

const displayAuthor = computed(() => sourceDownloadTask.value?.author ?? '')
const displayTags = computed(() => sourceDownloadTask.value?.tags ?? [])

const displayTitle = computed(() => props.task.albumTitle || displayId.value)

const displayTotalPages = computed(() => {
  if (isLocalFileEntry.value) return 0
  if (hasGroupedChapters.value && props.downloadedChapters) {
    return props.downloadedChapters
      .filter((c) => c.source === 'download')
      .reduce((s, c) => s + (c.downloadTask?.totalPages ?? 0), 0)
  }
  return (props.task as CompletedEntry).downloadTask?.totalPages ?? 0
})

const displayLocalFilePageCount = computed(() => {
  if (!isLocalFileEntry.value) return 0
  if (hasGroupedChapters.value && props.downloadedChapters) {
    return props.downloadedChapters
      .filter((c) => c.source === 'local-file')
      .reduce((s, c) => s + (c.localFileData?.pageCount ?? 0), 0)
  }
  return (props.task as CompletedEntry).localFileData?.pageCount ?? 0
})

// 作品封面的线路耗尽后，使用该任务已下载的章节首图。
const firstPageUrl = computed(() => {
  const t = props.task
  const firstSort = ('source' in t ? t.downloadTask : t)?.firstImageSortOrder
  return firstSort ? getImageUrl(t.chapterId, firstSort, 'image') : undefined
})

const progressPct = computed(() => {
  if (isLocalFileEntry.value) return 0
  const t = props.task as DownloadTask
  if (t.totalPages <= 0) return 0
  return Math.round((t.downloadedPages / t.totalPages) * 100)
})

const failedCount = computed(() => {
  if (isLocalFileEntry.value) return 0
  const t = props.task as DownloadTask
  return t.totalPages - t.downloadedPages
})

const speedText = computed(() => {
  if (isLocalFileEntry.value) return ''
  const s = (props.task as DownloadTask).speed
  if (!s || s <= 0) return ''
  if (s >= 1024 * 1024) {
    return (s / (1024 * 1024)).toFixed(1) + ' MB/s'
  }
  if (s >= 1024) {
    return (s / 1024).toFixed(1) + ' KB/s'
  }
  return s + ' B/s'
})

const sizeText = computed(() => {
  const s = props.totalSize ?? (isLocalFileEntry.value ? 0 : (props.task as DownloadTask).totalSize)
  if (!s || s <= 0) return ''
  if (s >= 1024 * 1024 * 1024) {
    return (s / (1024 * 1024 * 1024)).toFixed(1) + ' GB'
  }
  if (s >= 1024 * 1024) {
    return (s / (1024 * 1024)).toFixed(1) + ' MB'
  }
  if (s >= 1024) {
    return (s / 1024).toFixed(1) + ' KB'
  }
  return s + ' B'
})

const onCardClick = () => {
  if (suppressClick) {
    suppressClick = false
    return
  }
  if (props.selectionMode) {
    if (props.selectionEligible !== false) emit('select')
    return
  }
  if (cardStatus.value === 'completed') {
    emit('click')
  }
}
</script>

<style scoped>
.card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-height: 108px;
  padding: 0 10px 0 0;
  background: var(--jq-surface-content-card);
  border-radius: 12px;
  box-shadow: 5px 12px 28px var(--jq-shadow-content-card);
  position: relative;
  user-select: none;
  transition: transform 0.16s ease;
}
.card.long-pressing {
  transform: scale(0.98);
}
.multi-unselected {
  opacity: 0.5;
}
.multi-selected {
  opacity: 1;
}
.multi-select-checkbox {
  position: absolute;
  z-index: 2;
  top: 50%;
  right: 5px;
  width: 18px;
  height: 18px;
  flex-shrink: 0;
  transform: translateY(-50%);
  accent-color: var(--jq-control-checkbox-accent);
}

.card.clickable {
  cursor: pointer;
}

.cover-wrap {
  width: 80px;
  aspect-ratio: 3 / 4;
  flex-shrink: 0;
  align-self: flex-start;
  border-radius: 6px;
  overflow: hidden;
  background: linear-gradient(145deg, var(--jq-cover-placeholder-start), var(--jq-cover-placeholder-end));
}

.cover {
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.cover-placeholder {
  width: 100%;
  height: 100%;
  background: linear-gradient(145deg, var(--jq-cover-placeholder-start), var(--jq-cover-placeholder-end));
  color: var(--jq-text-muted);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 24px;
}

.info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: flex-start;
  gap: 4px;
  overflow: hidden;
  padding: 0 2px 0 4px;
}

.title-row {
  display: flex;
  align-items: flex-start;
  gap: 4px;
}

.titles {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.album-title {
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

.chapter-title {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 10px;
  color: var(--jq-text-label);
  background: var(--jq-surface-chip-neutral);
  padding: 2px 8px;
  border-radius: 4px;
  margin-top: 0;
  max-width: 100%;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  font-family: monospace;
}

.chapter-meta {
  display: flex;
  min-width: 0;
  max-width: 100%;
  align-items: center;
  gap: 5px;
  overflow: hidden;
}

.author-title {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: inherit;
}

.tag-row {
  display: flex;
  max-width: 100%;
  gap: 5px;
  overflow: hidden;
  flex-wrap: nowrap;
}

.tag-chip {
  max-width: 120px;
  flex: 0 0 auto;
  overflow: hidden;
  padding: 3px 7px;
  border-radius: 999px;
  background: var(--jq-surface-tag);
  color: var(--jq-text-tag);
  font-size: 10px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pdf-icon {
  font-size: 11px;
  color: var(--jq-source-pdf-icon);
  flex-shrink: 0;
}

.local-file-tag-icon {
  font-size: 15px;
  color: var(--jq-source-local-file-icon);
}

.chapter-bubbles {
  display: flex;
  gap: 4px;
  max-width: 100%;
  overflow: hidden;
}

.bubble {
  display: inline-block;
  font-size: 10px;
  color: var(--jq-text-label);
  background: var(--jq-surface-chip-neutral);
  padding: 2px 6px;
  border-radius: 4px;
  font-family: monospace;
  white-space: nowrap;
  flex-shrink: 0;
}

.more-btn {
  position: absolute;
  right: 2px;
  top: 50%;
  width: 28px;
  height: 28px;
  transform: translateY(-50%);
  border: 0;
  background: transparent;
  color: var(--jq-action-label);
  font-size: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  cursor: pointer;
}

.more-btn:active,
.more-btn.active {
  background: var(--jq-action-menu-active-bg);
  color: var(--jq-action-emphasis-text);
}

.progress-bar {
  height: 5px;
  background: var(--jq-progress-download-track);
  border-radius: 3px;
  margin-top: 0;
  overflow: hidden;
}

.progress-fill {
  height: 100%;
  background: linear-gradient(90deg, var(--jq-progress-download-start), var(--jq-progress-download-end));
  border-radius: 3px;
  transition: width 0.3s ease;
}

.progress-fill.partial {
  background: linear-gradient(90deg, var(--jq-progress-download-start), var(--jq-progress-partial-end));
}

.progress-text {
  font-size: 11px;
  color: var(--jq-text-label);
  margin-top: 0;
}

.progress-pct {
  color: var(--jq-progress-download-text-strong);
  margin-left: 6px;
}

.failed-count {
  color: var(--jq-download-failed-text);
  margin-left: 8px;
  font-weight: 600;
}

.speed-text {
  font-size: 11px;
  color: var(--jq-text-muted);
  margin-top: 0;
}

.status-tag {
  font-size: 11px;
  margin-top: 0;
  padding: 2px 8px;
  border-radius: 4px;
  align-self: flex-start;
}

.status-tag.queued {
  background: var(--jq-download-queued-bg);
  color: var(--jq-download-queued-text);
}

.status-tag.paused {
  background: var(--jq-download-paused-bg);
  color: var(--jq-download-paused-text);
}

.status-tag.verifying {
  background: var(--jq-download-verifying-bg);
  color: var(--jq-download-verifying-text);
}

.status-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 0;
}

.tag {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 4px;
}

.tag.completed {
  background: var(--jq-download-completed-bg);
  color: var(--jq-download-completed-text);
}

.tag.export-format-tag {
  background: var(--jq-surface-tag);
  color: var(--jq-text-format-emphasis);
  font-weight: 700;
}

.tag.failed {
  background: var(--jq-download-failed-bg);
  color: var(--jq-download-failed-text);
}

.tag.retained-file-status {
  flex: 0 0 auto;
  white-space: nowrap;
  padding: 2px 6px;
  background: var(--jq-download-retained-bg);
  color: var(--jq-download-retained-text);
}

.size-text {
  font-size: 11px;
  color: var(--jq-text-muted);
}

.size-standalone {
  margin-top: 0;
}
</style>
