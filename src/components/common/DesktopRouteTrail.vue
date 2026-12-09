<template>
  <nav class="desktop-route-trail" aria-label="页面路径">
    <ol class="desktop-route-trail-list">
      <li
        v-for="(item, index) in items"
        :key="item.isEllipsis ? `ellipsis-${index}` : `${item.path}-${index}`"
        class="desktop-route-trail-item"
      >
        <span v-if="index > 0" class="desktop-route-trail-separator" aria-hidden="true">›</span>
        <span
          v-if="item.isEllipsis"
          class="desktop-route-trail-ellipsis"
          aria-label="省略的历史路径"
        >
          {{ item.label }}
        </span>
        <RouterLink
          v-else
          :class="[
            'desktop-route-trail-link',
            { 'desktop-route-trail-current': index === items.length - 1 },
          ]"
          :to="item.path"
          :aria-label="`返回${item.label}`"
          :aria-current="index === items.length - 1 ? 'page' : undefined"
          @click="onTrailItemClick($event, item.path, item.trailIndex)"
        >
          {{ item.label }}
        </RouterLink>
      </li>
    </ol>
  </nav>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { buildDesktopRouteTrail } from '@/utils/desktopRouteTrail'

defineOptions({ name: 'DesktopRouteTrail' })

const props = defineProps<{
  routeStack: readonly string[]
  currentPath: string
}>()

const emit = defineEmits<{
  navigate: [payload: { path: string; trailIndex: number }]
}>()

const items = computed(() => buildDesktopRouteTrail(props.routeStack, props.currentPath))

const onTrailItemClick = (event: MouseEvent, path: string | null, trailIndex: number | null) => {
  if (!path || trailIndex === null) return
  event.preventDefault()
  emit('navigate', { path, trailIndex })
}
</script>

<style scoped>
.desktop-route-trail {
  box-sizing: border-box;
  flex: 0 0 38px;
  width: 100%;
  min-width: 0;
  padding: 0 20px;
  border-bottom: 1px solid var(--jq-desktop-trail-divider);
  background: var(--jq-desktop-trail-bg);
  color: var(--jq-desktop-trail-text);
  overflow-x: auto;
  overflow-y: hidden;
}

.desktop-route-trail-list {
  display: flex;
  align-items: center;
  width: max-content;
  min-width: 100%;
  height: 100%;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
  white-space: nowrap;
}

.desktop-route-trail-item {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  font-size: 13px;
}

.desktop-route-trail-separator {
  color: var(--jq-desktop-trail-separator);
  font-size: 17px;
  line-height: 1;
}

.desktop-route-trail-link,
.desktop-route-trail-current,
.desktop-route-trail-ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
}

.desktop-route-trail-link {
  display: inline-block;
  max-width: 180px;
  padding: 3px 5px;
  border-radius: 4px;
  color: var(--jq-desktop-trail-link);
  font: inherit;
  text-decoration: none;
}

.desktop-route-trail-link:hover {
  background: var(--jq-action-tinted-bg);
  color: var(--jq-desktop-trail-hover);
}

.desktop-route-trail-link:focus-visible {
  outline: 2px solid var(--jq-focus-ring);
  outline-offset: 2px;
}

.desktop-route-trail-current {
  max-width: 240px;
  color: var(--jq-text-label-strong);
  font-weight: 600;
}

.desktop-route-trail-current:hover {
  background: var(--jq-action-tinted-bg);
  color: var(--jq-text-label-strong);
}

.desktop-route-trail-ellipsis {
  color: var(--jq-text-muted);
  font-size: 16px;
}
</style>
