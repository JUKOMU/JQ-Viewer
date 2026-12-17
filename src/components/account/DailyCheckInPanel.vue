<template>
  <IonModal
    class="daily-check-in-modal"
    aria-labelledby="daily-check-in-title"
    :is-open="isOpen"
    :breakpoints="sheetBreakpoints"
    :initial-breakpoint="sheetBreakpoints ? 1 : undefined"
    :expand-to-scroll="false"
    @did-dismiss="isOpen = false"
  >
    <section class="check-in-panel ion-content-scroll-host">
      <header>
        <h2 id="daily-check-in-title">每日签到</h2>
        <button type="button" class="close" aria-label="关闭签到面板" @click="isOpen = false">
          <IonIcon :icon="closeOutline" aria-hidden="true" />
        </button>
      </header>
      <template v-if="status">
        <div class="summary">
          <strong v-if="status.eventName">{{ status.eventName }}</strong>
          <span>本月已签 <b>{{ count }}</b> 天</span>
        </div>
        <h3>{{ year }} 年 {{ month }} 月</h3>
        <div class="calendar" role="list" aria-label="本月签到记录">
          <span v-for="label in weekdays" :key="label" class="weekday" aria-hidden="true">
            {{ label }}
          </span>
          <span
            v-for="item in days"
            :key="item.number"
            role="listitem"
            class="day"
            :class="{
              today: item.number === day,
              past: item.number < day,
              signed: item.signed,
            }"
            :style="item.number === 1 ? { gridColumnStart: firstColumn } : undefined"
            :aria-current="item.number === day ? 'date' : undefined"
            :aria-label="dayLabel(item.number, item.signed)"
          >
            {{ item.number }}
            <IonIcon v-if="item.signed" :icon="checkmarkCircle" aria-hidden="true" />
          </span>
        </div>
      </template>

      <div class="feedback" role="status" aria-live="polite">
        <span v-if="receipt && (receipt.coin != null || receipt.exp != null)" class="rewards">
          <span v-if="receipt.coin != null">
            <IonIcon :icon="walletOutline" aria-hidden="true" />金币 <b>+{{ receipt.coin }}</b>
          </span>
          <span v-if="receipt.exp != null">
            <IonIcon :icon="starOutline" aria-hidden="true" />经验 <b>+{{ receipt.exp }}</b>
          </span>
        </span>
        <span v-else-if="receipt">签到成功</span>
        <span v-else-if="busy === 'loading'">正在读取签到记录…</span>
        <span v-else-if="status">今天是 {{ month }} 月 {{ day }} 日，星期{{ weekday }}</span>
      </div>
      <p v-if="manualOffline" class="error" role="alert">请先在侧栏开启在线功能</p>
      <p v-else-if="error" class="error" role="alert">{{ error }}</p>
      <button
        v-if="error && !manualOffline && !signedToday"
        type="button"
        class="action"
        :disabled="!!busy"
        @click="refresh"
      >
        <IonIcon :icon="refreshOutline" aria-hidden="true" />
        刷新签到状态
      </button>
      <button
        v-else
        type="button"
        class="action"
        :class="{ done: signedToday }"
        :disabled="!status || signedToday || !!busy || manualOffline"
        @click="submit"
      >
        <IonSpinner v-if="busy && !signedToday" name="crescent" aria-hidden="true" />
        <IonIcon
          v-else
          :icon="signedToday ? checkmarkCircleOutline : calendarOutline"
          aria-hidden="true"
        />
        {{ actionLabel }}
      </button>
    </section>
  </IonModal>
</template>

<script setup lang="ts">
import { computed, inject } from 'vue'
import { IonIcon, IonModal, IonSpinner } from '@ionic/vue'
import {
  calendarOutline,
  checkmarkCircle,
  checkmarkCircleOutline,
  closeOutline,
  refreshOutline,
  starOutline,
  walletOutline,
} from 'ionicons/icons'
import { dailyCheckInKey } from '@/composables/useDailyCheckIn'
import { getRuntime } from '@/runtime/runtimeContext'
import { manualOffline } from '@/runtime/onlineCapability'

const sheetBreakpoints = getRuntime().platform === 'android' ? [0, 1] : undefined
const {
  isOpen,
  refresh,
  submit,
  busy,
  error,
  status,
  receipt,
  signedToday,
  days,
  count,
  day,
  month,
  year,
  firstColumn,
} = inject(dailyCheckInKey)!

const weekdays = ['一', '二', '三', '四', '五', '六', '日']
const weekday = computed(() => weekdays[(firstColumn.value + day.value - 2) % 7])
const actionLabel = computed(() => {
  if (signedToday.value) return '今日已签到'
  if (busy.value === 'submitting') return '签到中…'
  if (busy.value === 'loading') return '读取中…'
  return '立即签到'
})

function dayLabel(number: number, signed: boolean) {
  const date = `${month.value} 月 ${number} 日`
  if (signed) return `${date}，已签到`
  if (number < day.value) return `${date}，未签到`
  return number === day.value ? `${date}，待签到` : date
}
</script>

<style scoped>
.check-in-panel {
  box-sizing: border-box;
  max-height: calc(100vh - 48px);
  max-height: calc(100dvh - 48px);
  padding: 18px clamp(16px, 5vw, 24px) calc(22px + var(--ion-safe-area-bottom, 0px));
  overflow-y: auto;
  overscroll-behavior: contain;
  color: var(--jq-text-heading);
  font-variant-numeric: tabular-nums;
}

header,
.summary,
.feedback,
.rewards,
.rewards span,
.action {
  display: flex;
  align-items: center;
  gap: 8px;
}

header {
  justify-content: space-between;
}

h2,
h3 {
  margin: 0;
  font-weight: 700;
}

h2 {
  font-size: 23px;
}

h3 {
  font-size: 16px;
  margin-block: 18px 12px;
}

.close {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  margin-right: -8px;
  background: transparent;
  color: var(--jq-text-description);
  cursor: pointer;
}

.close ion-icon {
  padding: 5px;
  border-radius: 50%;
  background: var(--jq-surface-chip-neutral);
  font-size: 19px;
}

.summary {
  flex-wrap: wrap;
  padding: 4px 0 16px;
  border-bottom: 1px solid var(--jq-border-divider);
  font-size: 14px;
  color: var(--jq-text-description);
}

.summary strong {
  padding-right: 10px;
  border-right: 1px solid var(--jq-border-menu-control);
  overflow-wrap: anywhere;
}

strong,
b,
.rewards ion-icon {
  color: var(--jq-action-resume-text);
}

.summary b {
  font-size: 18px;
}

.calendar {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  place-items: center;
  gap: 5px 0;
}

.weekday {
  color: var(--jq-text-label);
  line-height: 26px;
  font-size: 13px;
}

.day {
  position: relative;
  display: grid;
  place-items: center;
  width: min(39px, 94%);
  aspect-ratio: 1;
  border-radius: 12px;
  font-size: 15px;
  font-weight: 500;
}

.day.past {
  color: var(--jq-text-caption);
}

.day.today {
  box-shadow: inset 0 0 0 1.5px currentColor;
  background: var(--jq-surface-chip);
  color: var(--jq-action-resume-text);
  font-weight: 700;
}

.day.signed,
.action.done {
  color: var(--jq-status-file-completed-text);
  background: var(--jq-status-file-completed-bg);
}

.day ion-icon {
  position: absolute;
  right: -2px;
  bottom: -2px;
  background: var(--jq-surface-card);
  border-radius: 50%;
  font-size: 16px;
}

.feedback {
  justify-content: center;
  min-height: 54px;
  color: var(--jq-text-label);
  font-size: 13px;
}

.feedback:empty {
  min-height: 0;
}

.rewards {
  flex-wrap: wrap;
  justify-content: center;
  gap: 18px;
  font-size: 14px;
}

.rewards span {
  gap: 5px;
}

.rewards ion-icon {
  font-size: 18px;
}

.error {
  margin: 0 0 14px;
  font-size: 14px;
  text-align: center;
  color: var(--jq-status-danger-title);
  overflow-wrap: anywhere;
}

.action {
  justify-content: center;
  width: 100%;
  min-height: 50px;
  border-radius: 15px;
  background: var(--jq-action-resume-text);
  color: var(--jq-action-primary-text);
  font-size: 16px;
  font-weight: 600;
}

.action:enabled {
  cursor: pointer;
}

.action:disabled:not(.done) {
  background: var(--jq-action-disabled-bg);
  color: var(--jq-text-description);
}

.action ion-icon,
.action ion-spinner {
  width: 20px;
  height: 20px;
}
</style>
