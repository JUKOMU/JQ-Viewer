<template>
  <Teleport to="body">
    <div
      v-if="visible"
      ref="menuRef"
      class="card-context-menu"
      role="menu"
      :style="menuStyle"
      @mousedown.stop
      @touchstart.stop
    >
      <div v-if="title" class="card-context-menu-title">{{ title }}</div>
      <button
        v-for="action in actions"
        :key="action.id"
        type="button"
        class="card-menu-item"
        :class="{ 'card-menu-item--danger': action.danger }"
        :disabled="action.disabled"
        role="menuitem"
        @click="$emit('select', action.id)"
      >
        <IonSpinner v-if="action.loading" name="crescent" class="card-menu-spinner" />
        <IonIcon v-else :icon="action.icon" class="card-menu-icon" />
        <span>{{ action.label }}</span>
      </button>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { IonIcon, IonSpinner, useBackButton } from '@ionic/vue'

interface CardContextMenuAction {
  id: string
  label: string
  icon: string
  danger?: boolean
  disabled?: boolean
  loading?: boolean
}

const props = defineProps<{
  visible: boolean
  anchor: HTMLElement | null
  actions: CardContextMenuAction[]
  title?: string
}>()

const emit = defineEmits<{
  close: []
  select: [actionId: string]
}>()

const menuRef = ref<HTMLElement | null>(null)
const menuStyle = ref({
  position: 'fixed' as const,
  top: '8px',
  left: '8px',
})

async function updatePosition() {
  if (!props.visible || !props.anchor) return

  await nextTick()
  const menu = menuRef.value
  if (!menu) return

  const margin = 8
  const gap = 4
  const anchorRect = props.anchor.getBoundingClientRect()
  const menuRect = menu.getBoundingClientRect()
  const maxLeft = Math.max(margin, window.innerWidth - menuRect.width - margin)
  const maxTop = Math.max(margin, window.innerHeight - menuRect.height - margin)
  const belowTop = anchorRect.bottom + gap
  const aboveTop = anchorRect.top - gap - menuRect.height

  menuStyle.value = {
    position: 'fixed',
    left: `${Math.max(margin, Math.min(anchorRect.left, maxLeft))}px`,
    top: `${Math.max(margin, Math.min(belowTop + menuRect.height > window.innerHeight - margin ? aboveTop : belowTop, maxTop))}px`,
  }
}

function isInsideMenuOrAnchor(target: EventTarget | null) {
  if (!(target instanceof Node)) return false
  return Boolean(menuRef.value?.contains(target) || props.anchor?.contains(target))
}

function handlePointerDown(event: PointerEvent) {
  if (props.visible && !isInsideMenuOrAnchor(event.target)) emit('close')
}

useBackButton(10, (processNextHandler) => {
  if (props.visible) emit('close')
  else processNextHandler()
})

watch([() => props.visible, () => props.anchor], () => {
  void updatePosition()
})

onMounted(() => {
  document.addEventListener('pointerdown', handlePointerDown, true)
})

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', handlePointerDown, true)
})
</script>

<style scoped>
.card-context-menu {
  display: flex;
  flex-direction: column;
  min-width: 140px;
  max-width: calc(100vw - 16px);
  max-height: calc(100vh - 16px);
  padding: 6px;
  overflow-y: auto;
  border-radius: 14px;
  background: var(--jq-surface-sheet);
  box-shadow: 0 12px 36px var(--jq-shadow-popup);
  z-index: 1000;
}

.card-context-menu-title {
  max-width: 220px;
  padding: 4px 14px 6px;
  overflow: hidden;
  color: var(--jq-text-heading);
  font-size: 13px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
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

.card-menu-item:active:not(:disabled) {
  background: var(--jq-action-item-pressed-bg);
}

.card-menu-item:disabled {
  cursor: default;
  opacity: 0.6;
}

.card-menu-item--danger {
  color: var(--jq-status-danger);
}

.card-menu-icon,
.card-menu-spinner {
  flex-shrink: 0;
  width: 17px;
  height: 17px;
  color: var(--jq-text-label);
}

.card-menu-item--danger .card-menu-icon,
.card-menu-item--danger .card-menu-spinner {
  color: currentColor;
}

.card-menu-item:focus-visible {
  outline: 2px solid var(--jq-focus-ring-emphasis);
  outline-offset: 2px;
}
</style>
