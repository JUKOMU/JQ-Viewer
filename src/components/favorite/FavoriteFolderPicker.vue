<template>
  <div v-if="modelValue" class="picker-backdrop" @click.self="close">
    <div class="picker-panel">
      <div class="picker-header">
        <div class="picker-title">
          <span>选择收藏夹</span>
          <IonSpinner
            v-if="!hideOnline && (onlineRefreshing || onlineLoading)"
            name="circular"
            class="folder-loading-spinner"
            aria-label="正在更新收藏夹"
          />
        </div>
        <div class="picker-header-actions">
          <button type="button" class="picker-close-btn" @click="close">
            <IonIcon :icon="closeOutline" />
          </button>
        </div>
      </div>

      <div class="picker-body">
        <template v-if="!hideOnline">
          <div class="section-header">
            <span class="section-title">在线收藏夹</span>
            <button
              type="button"
              class="section-add-btn"
              aria-label="新建在线收藏夹"
              @click="emit('add-folder', 'online')"
            >
              <IonIcon :icon="addCircleOutline" />
            </button>
          </div>
          <div
            v-if="onlineLoading && !hasOnlineData"
            class="folder-status loading-state"
            role="status"
          >
            <IonSpinner name="dots" aria-hidden="true" />
            <span>正在加载收藏夹</span>
          </div>
          <div
            v-else-if="onlineErrorMessage && !hasOnlineData"
            class="folder-status error-state"
            role="alert"
          >
            <span>{{ onlineErrorMessage }}</span>
            <button type="button" class="retry-btn" @click="emit('retry-online')">重试</button>
          </div>
          <div v-else class="folder-list">
            <button
              v-for="folder in onlineFolders"
              :key="'online-' + folder.id"
              type="button"
              class="folder-item"
              @click="select(folder.id, 'online')"
            >
              <IonIcon :icon="folderOpenOutline" class="folder-icon" />
              <span class="folder-name">{{ folder.name }}</span>
              <span v-if="onlineFolderCounts[folder.id] !== undefined" class="folder-count">
                {{ onlineFolderCounts[folder.id] }}
              </span>
            </button>
          </div>
          <div v-if="onlineErrorMessage && hasOnlineData" class="refresh-error" role="status">
            <span>更新失败，正在显示上次结果：{{ onlineErrorMessage }}</span>
            <button type="button" class="retry-btn" @click="emit('retry-online')">重试</button>
          </div>
        </template>

        <div class="section-header">
          <span class="section-title">离线收藏夹</span>
          <button
            type="button"
            class="section-add-btn"
            aria-label="新建离线收藏夹"
            @click="emit('add-folder', 'offline')"
          >
            <IonIcon :icon="addCircleOutline" />
          </button>
        </div>
        <div class="folder-list">
          <button
            v-for="folder in offlineFolders"
            :key="'offline-' + folder.id"
            type="button"
            class="folder-item"
            @click="select(folder.id, 'offline')"
          >
            <IonIcon :icon="folderOpenOutline" class="folder-icon" />
            <span class="folder-name">{{ folder.name }}</span>
            <span class="folder-count">{{ folder.count }}</span>
          </button>
        </div>

        <div
          v-if="
            !onlineLoading &&
            !onlineErrorMessage &&
            (hideOnline || hasOnlineData) &&
            (hideOnline ? offlineFolders.length === 0 : onlineFolders.length === 0) &&
            offlineFolders.length === 0
          "
          class="empty-state"
        >
          暂无收藏夹
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { IonIcon, IonSpinner, useBackButton } from '@ionic/vue'
import { addCircleOutline, closeOutline, folderOpenOutline } from 'ionicons/icons'
import type { FolderEntry } from '@/services/JmcomicTypes'

defineOptions({ name: 'FavoriteFolderPicker' })

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    onlineFolders: FolderEntry[]
    offlineFolders: FolderEntry[]
    onlineFolderCounts: Record<string, number>
    hideOnline?: boolean
    onlineHasSuccessfulData?: boolean
    onlineLoading?: boolean
    onlineRefreshing?: boolean
    onlineErrorMessage?: string
  }>(),
  {
    hideOnline: false,
    onlineHasSuccessfulData: undefined,
    onlineLoading: false,
    onlineRefreshing: false,
    onlineErrorMessage: '',
  },
)
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  'add-folder': [source: 'online' | 'offline']
  'retry-online': []
  select: [payload: { folderId: string; source: 'online' | 'offline' }]
}>()

const hasOnlineData = computed(
  () => props.onlineHasSuccessfulData ?? (!props.onlineLoading && !props.onlineErrorMessage),
)

const close = () => {
  emit('update:modelValue', false)
}

useBackButton(10, (processNextHandler) => {
  if (props.modelValue) close()
  else processNextHandler()
})

const select = (folderId: string, source: 'online' | 'offline') => {
  emit('select', { folderId, source })
}
</script>

<style scoped>
.picker-backdrop {
  position: fixed;
  inset: 0;
  z-index: 60;
  background: var(--jq-backdrop-sheet);
  backdrop-filter: blur(2px);
  display: flex;
  align-items: flex-end;
  justify-content: center;
}

.picker-panel {
  width: 100%;
  max-width: 480px;
  max-height: min(60vh, 480px);
  display: flex;
  flex-direction: column;
  background: linear-gradient(180deg, var(--jq-surface-sheet) 0%, var(--jq-surface-sheet-gradient-end) 100%);
  border-radius: 20px 20px 0 0;
  box-shadow: 0 -8px 36px var(--jq-shadow-sheet);
  padding-bottom: var(--ion-safe-area-bottom);
}

.picker-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 16px 12px;
  border-bottom: 1px solid var(--jq-border-panel-divider);
  flex-shrink: 0;
}

.picker-title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 18px;
  font-weight: 700;
  color: var(--jq-text-title);
}

.folder-loading-spinner {
  flex: 0 0 20px;
  width: 20px;
  height: 20px;
  margin-left: 8px;
  color: var(--jq-loading-spinner);
}

.picker-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.picker-close-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border: 0;
  border-radius: 999px;
  background: var(--jq-surface-action);
  color: var(--jq-action-label);
  font-size: 18px;
  box-shadow: 0 4px 12px var(--jq-shadow-control);
  cursor: pointer;
}

.picker-body {
  flex: 1;
  overflow-y: auto;
  padding: 14px 16px 18px;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  margin-top: 10px;
}

.section-title {
  color: var(--jq-text-section);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.section-add-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border: 0;
  border-radius: 999px;
  background: transparent;
  color: var(--jq-action-emphasis-text);
  font-size: 18px;
  cursor: pointer;
  transition: transform 0.12s ease;
}

.section-add-btn:active {
  transform: scale(0.8);
  background: var(--jq-action-add-pressed);
  box-shadow: 0 2px 8px var(--jq-shadow-action-raised);
}

.folder-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.folder-status,
.refresh-error {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 56px;
  color: var(--jq-text-feedback-muted);
  font-size: 13px;
}

.error-state {
  flex-direction: column;
  color: var(--jq-status-load-error);
}

.refresh-error {
  justify-content: flex-start;
  min-height: 36px;
  padding: 4px 8px 0;
  color: var(--jq-status-load-error);
  font-size: 12px;
}

.retry-btn {
  border: 0;
  border-radius: 999px;
  padding: 4px 10px;
  background: var(--jq-action-tinted-bg);
  color: var(--jq-action-retry-text);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.folder-item {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  min-height: 48px;
  padding: 12px 14px;
  border: 1px solid var(--jq-border-option);
  border-radius: 20px;
  background: var(--jq-surface-action);
  color: var(--jq-text-body);
  font: inherit;
  font-size: 14px;
  font-weight: 700;
  text-align: left;
  box-shadow: 0 12px 28px var(--jq-shadow-card-raised);
  cursor: pointer;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}

.folder-item:hover,
.folder-item:active {
  background: var(--jq-action-item-pressed-bg);
}

.folder-icon {
  flex-shrink: 0;
  font-size: 16px;
  color: var(--jq-action-emphasis-text);
}

.folder-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.folder-count {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--jq-text-folder-count);
  background: var(--jq-surface-tag);
  padding: 2px 8px;
  border-radius: 999px;
}

.empty-state {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 80px;
  color: var(--jq-text-feedback-muted);
  font-size: 13px;
}

.picker-close-btn:focus-visible,
.section-add-btn:focus-visible,
.folder-item:focus-visible,
.retry-btn:focus-visible {
  outline: 3px solid var(--jq-focus-ring-soft);
  outline-offset: 2px;
}
</style>
