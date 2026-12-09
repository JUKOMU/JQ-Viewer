<template>
  <div
    v-if="visible && filteredItems.length > 0"
    class="history-dropdown"
    @mousedown.prevent
    @touchstart.stop
  >
    <div class="dropdown-header">
      <span class="dropdown-title">搜索历史</span>
      <button type="button" class="dropdown-clear" @click.stop="$emit('clear')">清除</button>
    </div>
    <div class="dropdown-list">
      <button
        v-for="(item, idx) in filteredItems"
        :key="item.timestamp"
        type="button"
        class="history-item"
        :class="{ 'last-item': idx === filteredItems.length - 1 }"
        @click.stop="$emit('select', item)"
      >
        <span class="item-keyword">{{ item.keyword }}</span>
      </button>
    </div>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'SearchHistoryDropdown' })

const props = defineProps<{
  visible: boolean
  items: SearchHistoryItem[]
  filterText?: string
}>()
defineEmits<{
  select: [item: SearchHistoryItem]
  clear: []
}>()
import { computed } from 'vue'
import type { SearchHistoryItem } from '@/services/HistoryService'

const filteredItems = computed(() => {
  const ft = (props.filterText ?? '').trim().toLowerCase()
  if (!ft) return props.items
  return props.items.filter((item) => item.keyword.toLowerCase().includes(ft))
})
</script>

<style scoped>
.history-dropdown {
  position: absolute;
  top: calc(100% + 4px);
  left: 0;
  right: 0;
  z-index: 100;
  background: var(--jq-surface-popup);
  border: 1px solid var(--jq-border-search);
  border-radius: 14px;
  box-shadow: 0 8px 22px var(--jq-shadow-toolbar);
  overflow: hidden;
}

.dropdown-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 14px;
  border-bottom: 1px solid var(--jq-border-toolbar);
}

.dropdown-title {
  font-size: 11px;
  font-weight: 600;
  color: var(--jq-text-label);
}

.dropdown-clear {
  border: 0;
  background: transparent;
  color: var(--jq-action-link-accent);
  font-size: 11px;
}

.dropdown-list {
  max-height: 240px;
  overflow-y: auto;
}

.history-item {
  display: flex;
  align-items: center;
  width: 100%;
  height: 40px;
  padding: 0 14px;
  border: 0;
  border-bottom: 1px solid var(--jq-border-item-divider);
  background: transparent;
  font-size: 13px;
  color: var(--jq-text-body);
  cursor: pointer;
}

.history-item.last-item {
  border-bottom: 0;
}

.history-item:active {
  background: var(--jq-action-history-pressed);
}

.item-keyword {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
