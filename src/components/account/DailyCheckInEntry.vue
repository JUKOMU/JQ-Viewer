<template>
  <button
    type="button"
    aria-haspopup="dialog"
    :aria-label="signedToday ? '每日签到，今日已签' : '每日签到'"
    class="check-in-entry"
    :class="{ compact, signed: signedToday }"
    @click="showPanel"
  >
    <IonIcon :icon="signedToday ? checkmarkCircleOutline : calendarOutline" aria-hidden="true" />
    <span v-if="compact">{{ signedToday ? '已签' : '签到' }}</span>
    <template v-else>
      <span>每日签到</span>
      <span class="entry-state">
        {{ signedToday ? '今日已签' : status && !error ? '去签到' : '查看' }}
      </span>
      <IonIcon class="arrow" :icon="chevronForwardOutline" aria-hidden="true" />
    </template>
  </button>
</template>

<script setup lang="ts">
import { inject, nextTick } from 'vue'
import { IonIcon } from '@ionic/vue'
import { calendarOutline, checkmarkCircleOutline, chevronForwardOutline } from 'ionicons/icons'
import { dailyCheckInKey } from '@/composables/useDailyCheckIn'

defineProps<{ compact?: boolean }>()
const emit = defineEmits<{ click: [] }>()
const { signedToday, status, error, open } = inject(dailyCheckInKey)!

/** 先让移动端侧栏归还焦点，再由 Ionic 接管弹窗焦点。 */
async function showPanel() {
  emit('click')
  await nextTick()
  open()
}
</script>

<style scoped>
.check-in-entry {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 48px;
  padding: 8px 14px;
  border: 1px solid var(--jq-border-menu-control);
  border-radius: 15px;
  background: var(--jq-surface-card);
  color: var(--jq-action-resume-text);
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
}

.check-in-entry.signed {
  color: var(--jq-status-file-completed-text);
  border-color: var(--jq-status-file-completed-bg);
}

.check-in-entry:is(:hover, :focus-visible) {
  border-color: currentColor;
}

.check-in-entry.compact {
  flex-direction: column;
  justify-content: center;
  gap: 3px;
  padding: 6px 0;
  font-size: 12px;
}

ion-icon {
  font-size: 20px;
}

.entry-state {
  margin-left: auto;
  font-size: 13px;
  font-weight: 500;
}

.arrow {
  font-size: 15px;
}
</style>
