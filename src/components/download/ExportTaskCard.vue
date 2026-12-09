<template>
  <article
    class="card"
    :class="{
      'multi-unselected': selectionMode && !selected,
      'multi-selected': selected,
      'long-pressing': longPressActive,
    }"
    @pointerdown="startLongPress"
    @pointermove="handlePointerMove"
    @pointerup="cancelLongPress"
    @pointercancel="cancelLongPress"
    @click="handleCardClick"
  >
    <div class="icon-wrap"><IonIcon :icon="documentOutline" /></div>
    <div class="info">
      <div class="title">{{ task.displayTitle }}</div>
      <div class="subtitle">
        <span class="format-label">{{ task.format.toUpperCase() }}</span>
        {{ task.mode === 'merged' ? '合并导出' : task.chapterId }}
      </div>
      <div v-if="showProgress" class="progress-bar">
        <div class="progress-fill" :style="{ width: progressPercent + '%' }" />
      </div>
      <div class="status-row">
        <span class="status" :class="task.status">{{ statusLabel }}</span>
        <span v-if="task.totalPages > 0" class="page-count">
          {{ task.currentPage }}/{{ task.totalPages }} 页
        </span>
        <span v-if="task.totalVolumes > 1" class="page-count">
          分卷 {{ task.currentVolume }}/{{ task.totalVolumes }}
        </span>
      </div>
      <div v-if="errorMessage" class="error">{{ errorMessage }}</div>
    </div>
    <input
      v-if="selectionMode && selectable"
      class="multi-select-checkbox"
      type="checkbox"
      :checked="selected"
      :aria-label="`${selected ? '取消选择' : '选择'}${task.displayTitle}`"
      @pointerdown.stop
      @click.stop
      @change.stop="$emit('select')"
    />
    <div v-else class="actions">
      <button
        v-if="cancelable"
        type="button"
        :aria-label="`取消 ${task.format.toUpperCase()} 导出`"
        title="取消"
        @pointerdown.stop
        @click.stop="$emit('cancel')"
      >
        <IonIcon :icon="closeCircleOutline" />
      </button>
      <button
        v-if="retryable"
        type="button"
        :aria-label="`重试整个 ${task.format.toUpperCase()} 导出任务`"
        title="重试整个任务"
        @pointerdown.stop
        @click.stop="$emit('retry')"
      >
        <IonIcon :icon="refreshOutline" />
      </button>
      <button
        v-if="deletable"
        type="button"
        :aria-label="`删除 ${task.format.toUpperCase()} 导出任务记录`"
        title="删除任务记录"
        @pointerdown.stop
        @click.stop="$emit('delete')"
      >
        <IonIcon :icon="trashOutline" />
      </button>
    </div>
  </article>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { IonIcon } from '@ionic/vue'
import { closeCircleOutline, documentOutline, refreshOutline, trashOutline } from 'ionicons/icons'
import type { ExportTaskRecord } from '@/services/JmcomicTypes'
import { getExportErrorMessage } from '@/services/ExportErrorService'

const props = defineProps<{ task: ExportTaskRecord; selectionMode?: boolean; selected?: boolean }>()
const emit = defineEmits<{
  cancel: []
  retry: []
  delete: []
  select: []
  'long-press': []
}>()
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
const handleCardClick = () => {
  if (suppressClick) {
    suppressClick = false
    return
  }
  if (props.selectionMode && selectable.value) emit('select')
}
onBeforeUnmount(cancelLongPress)

const showProgress = computed(() => ['queued', 'running', 'cancelling'].includes(props.task.status))
const cancelable = computed(() => ['queued', 'running'].includes(props.task.status))
const retryable = computed(() =>
  ['failed', 'partial', 'interrupted', 'cancelled'].includes(props.task.status),
)
const deletable = computed(() => !['queued', 'running', 'cancelling'].includes(props.task.status))
const selectable = computed(() => deletable.value)
const progressPercent = computed(() => {
  if (props.task.totalPages <= 0) return 0
  return Math.min(100, Math.round((props.task.currentPage / props.task.totalPages) * 100))
})
const errorMessage = computed(() =>
  props.task.errorCode || props.task.errorMessage
    ? getExportErrorMessage(props.task.errorCode, 'task')
    : '',
)
const statusLabel = computed(() => {
  const labels: Record<string, string> = {
    queued: '排队中',
    running: '导出中',
    cancelling: '取消中',
    cancelled: '已取消',
    completed: '已完成',
    partial: '部分完成',
    failed: '失败',
    interrupted: '已中断',
  }
  return labels[props.task.status] || props.task.status
})
</script>

<style scoped>
.card {
  display: flex;
  gap: 12px;
  min-height: 86px;
  padding: 12px 8px 12px 12px;
  background: var(--jq-surface-content-card);
  border-radius: 12px;
  box-shadow: 5px 12px 28px var(--jq-shadow-content-card);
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
  align-self: center;
  margin-left: auto;
  width: 18px;
  height: 18px;
  flex: 0 0 18px;
  accent-color: var(--jq-control-checkbox-accent);
}
.icon-wrap {
  display: grid;
  flex: 0 0 42px;
  place-items: center;
  height: 42px;
  border-radius: 10px;
  background: var(--jq-action-tinted-bg);
  color: var(--jq-action-primary);
  font-size: 24px;
}
.info {
  min-width: 0;
  flex: 1;
}
.title,
.subtitle {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.title {
  color: var(--jq-text-heading);
  font-size: 14px;
  font-weight: 600;
}
.subtitle {
  margin-top: 3px;
  color: var(--jq-text-label);
  font-size: 11px;
}
.format-label {
  margin-right: 6px;
  color: var(--jq-text-format-emphasis);
  font-weight: 700;
}
.progress-bar {
  height: 5px;
  margin-top: 9px;
  overflow: hidden;
  border-radius: 3px;
  background: var(--jq-progress-export-track);
}
.progress-fill {
  height: 100%;
  background: var(--jq-progress-export-fill);
  transition: width 0.2s ease;
}
.status-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  margin-top: 8px;
  color: var(--jq-text-label);
  font-size: 11px;
}
.status {
  padding: 2px 6px;
  border-radius: 4px;
  background: var(--jq-surface-status-badge);
}
.status.failed,
.status.interrupted,
.status.partial {
  color: var(--jq-status-file-partial-text);
  background: var(--jq-status-file-partial-bg);
}
.status.completed {
  color: var(--jq-status-file-completed-text);
  background: var(--jq-status-file-completed-bg);
}
.error {
  margin-top: 5px;
  color: var(--jq-status-file-error);
  font-size: 11px;
  overflow-wrap: anywhere;
}
.actions {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  gap: 3px;
}
.actions button {
  width: 32px;
  height: 32px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--jq-action-label);
  font-size: 18px;
}
.actions button:first-child {
  color: var(--jq-status-file-error);
}
.actions button:disabled {
  cursor: default;
  opacity: 0.45;
}
.actions button:focus-visible {
  outline: 2px solid var(--jq-focus-ring-emphasis);
  outline-offset: 1px;
}
@media (prefers-reduced-motion: reduce) {
  .progress-fill {
    transition: none;
  }
}
</style>
