<template>
  <button
    type="button"
    aria-haspopup="dialog"
    :aria-busy="busy === 'loading'"
    :aria-label="signedToday ? '每日签到，今日已签' : '每日签到'"
    class="check-in-entry"
    :class="[variant, { signed: signedToday }]"
    @click="showPanel"
  >
    <IonSpinner v-if="variant === 'icon' && busy === 'loading'" name="crescent" aria-hidden="true" />
    <IonIcon
      v-else
      :icon="variant === 'full' && signedToday ? checkmarkCircleOutline : calendarOutline"
      aria-hidden="true"
    />
    <template v-if="variant === 'full'">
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
import { IonIcon, IonSpinner } from '@ionic/vue'
import { calendarOutline, checkmarkCircleOutline, chevronForwardOutline } from 'ionicons/icons'
import { dailyCheckInKey } from '@/composables/useDailyCheckIn'

withDefaults(defineProps<{ variant?: 'full' | 'icon' }>(), { variant: 'full' })
const emit = defineEmits<{ click: [] }>()
const { signedToday, status, error, busy, open } = inject(dailyCheckInKey)!

/** 先让移动端侧栏归还焦点，再由 Ionic 接管弹窗焦点。 */
async function showPanel() {
  emit('click')
  await nextTick()
  open()
}
</script>

<style scoped>
.check-in-entry {
  color: var(--jq-action-resume-text);
  cursor: pointer;
}

.check-in-entry.full {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 48px;
  padding: 8px 14px;
  border: 1px solid var(--jq-border-menu-control);
  border-radius: 15px;
  background: var(--jq-surface-card);
  font-size: 15px;
  font-weight: 600;
}

.check-in-entry.signed {
  color: var(--jq-status-file-completed-text);
  border-color: var(--jq-status-file-completed-bg);
}

.check-in-entry:is(:hover, :focus-visible) {
  border-color: currentColor;
}

.check-in-entry.icon ion-icon {
  font-size: 17px;
}

.check-in-entry.icon ion-spinner {
  width: 16px;
  height: 16px;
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
