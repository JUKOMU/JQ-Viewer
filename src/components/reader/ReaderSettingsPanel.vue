<template>
  <div class="panel-overlay" :class="{ show: visible }" @click.self="$emit('close')">
    <div class="panel-card" :class="{ show: visible }">
      <div class="panel-header">
        <span class="panel-title">阅读设置</span>
        <button type="button" class="close-btn" @click="$emit('close')">
          <ion-icon :icon="closeOutline" />
        </button>
      </div>

      <div class="panel-body">
        <!-- 显示模式 -->
        <div class="setting-row">
          <span class="setting-label">显示模式</span>
          <div class="segmented">
            <button :class="['seg-btn', { active: isVertical }]" @click="onDisplayModeChange(true)">
              纵向
            </button>
            <button
              :class="['seg-btn', { active: !isVertical }]"
              @click="onDisplayModeChange(false)"
            >
              横向
            </button>
          </div>
        </div>

        <div class="setting-row divider">
          <div class="setting-left">
            <span class="setting-label">显示宽度</span>
            <span class="setting-sub">{{
              widthPercent === null ? '自动适配' : `${widthPercent}%`
            }}</span>
          </div>
        </div>
        <div class="setting-row width-control">
          <input
            aria-label="显示宽度"
            type="range"
            min="0"
            max="100"
            step="1"
            :value="widthPercent ?? 100"
            :style="{ '--width-progress': `${widthPercent ?? 100}%` }"
            :aria-valuetext="widthPercent === null ? '自动适配' : `${widthPercent}%`"
            @input="onWidthInput"
            @change="onWidthChange"
          />
          <button type="button" class="reset-mini-btn" @click="$emit('save-width-percent', null)">
            重置为自动适配
          </button>
        </div>

        <!-- 屏幕方向 -->
        <div
          class="setting-row divider"
          :class="{ 'capability-unavailable': !readerCapabilities.orientation.available }"
        >
          <div class="setting-left">
            <span class="setting-label">屏幕方向</span>
            <span v-if="!readerCapabilities.orientation.available" class="setting-sub">
              {{ readerCapabilities.orientation.reason }}
            </span>
          </div>
          <div class="segmented">
            <button
              :class="['seg-btn', { active: localOrientation === 'auto' }]"
              :disabled="!readerCapabilities.orientation.available"
              @click="onOrientationChange('auto')"
            >
              自动
            </button>
            <button
              :class="['seg-btn', { active: localOrientation === 'portrait' }]"
              :disabled="!readerCapabilities.orientation.available"
              @click="onOrientationChange('portrait')"
            >
              竖屏
            </button>
            <button
              :class="['seg-btn', { active: localOrientation === 'landscape' }]"
              :disabled="!readerCapabilities.orientation.available"
              @click="onOrientationChange('landscape')"
            >
              横屏
            </button>
          </div>
        </div>

        <!-- 亮度 -->
        <div
          class="setting-row divider"
          :class="{ 'capability-unavailable': !readerCapabilities.brightness.available }"
        >
          <div class="setting-left">
            <span class="setting-label">亮度</span>
            <span class="setting-sub">
              {{
                readerCapabilities.brightness.available
                  ? '跟随系统'
                  : readerCapabilities.brightness.reason
              }}
            </span>
          </div>
          <div class="setting-right">
            <IonToggle
              :checked="isFollowSystem"
              :disabled="!readerCapabilities.brightness.available"
              color="jq-control"
              @ion-change="onFollowSystemChange"
            />
          </div>
        </div>
        <div
          v-if="readerCapabilities.brightness.available && !isFollowSystem"
          class="setting-row brightness-row"
        >
          <IonRange
            class="brightness-slider"
            :min="0"
            :max="1"
            :step="0.05"
            :value="localBrightness"
            color="jq-control"
            @ion-change="onBrightnessChange"
          />
        </div>

        <!-- 防止熄屏 -->
        <div
          class="setting-row divider"
          :class="{ 'capability-unavailable': !readerCapabilities.keepAwake.available }"
        >
          <div class="setting-left">
            <span class="setting-label">防止熄屏</span>
            <span v-if="!readerCapabilities.keepAwake.available" class="setting-sub">
              {{ readerCapabilities.keepAwake.reason }}
            </span>
          </div>
          <div class="setting-right">
            <IonToggle
              :checked="localKeepScreenOn"
              :disabled="!readerCapabilities.keepAwake.available"
              color="jq-control"
              @ion-change="onKeepScreenOnChange"
            />
          </div>
        </div>

        <!-- 音量键翻页 -->
        <div
          class="setting-row divider"
          :class="{ 'capability-unavailable': !readerCapabilities.volumeKeys.available }"
        >
          <div class="setting-left">
            <span class="setting-label">音量键翻页</span>
            <span v-if="!readerCapabilities.volumeKeys.available" class="setting-sub">
              {{ readerCapabilities.volumeKeys.reason }}
            </span>
          </div>
          <div class="setting-right">
            <IonToggle
              :checked="localVolumeNavigation"
              :disabled="!readerCapabilities.volumeKeys.available"
              color="jq-control"
              @ion-change="onVolumeNavigationChange"
            />
          </div>
        </div>

        <div class="setting-row divider">
          <div class="setting-left">
            <div class="setting-title-row">
              <span class="setting-label">自动播放速度</span>
              <button
                type="button"
                class="setting-help-btn"
                aria-label="自动播放使用帮助"
                @click="showAutoPlayHelp"
              >
                <IonIcon :icon="helpCircleOutline" />
              </button>
            </div>
            <span class="setting-sub">正数向下滚动，负数向上滚动，范围为 ±0.1 秒至 ±30 秒</span>
          </div>
          <div class="setting-right auto-play-speed-control">
            <div class="auto-play-slider-wrap">
              <input
                class="auto-play-slider"
                type="range"
                min="-300"
                max="300"
                step="1"
                :value="readerAutoPlaySliderPosition(localAutoPlayInterval)"
                :style="readerAutoPlaySliderFill(localAutoPlayInterval)"
                :aria-valuetext="`${localAutoPlayInterval} 秒`"
                aria-label="自动播放速度"
                @input="onAutoPlaySliderInput"
                @change="onAutoPlaySliderChange"
              />
            </div>
            <input
              class="num-input"
              type="number"
              :value="localAutoPlayInterval"
              min="-30"
              max="30"
              step="0.01"
              aria-label="自动播放速度（秒）"
              @change="onAutoPlayIntervalChange"
            />
            <span class="unit">秒</span>
          </div>
        </div>

        <div class="setting-row divider">
          <div class="setting-left">
            <span class="setting-label">页面全屏</span>
            <span class="setting-sub">
              {{
                readerCapabilities.fullscreen.available
                  ? '隐藏工具栏时进入浏览器全屏'
                  : readerCapabilities.fullscreen.reason
              }}
            </span>
          </div>
          <span
            class="capability-status"
            :class="{ unavailable: !readerCapabilities.fullscreen.available }"
          >
            {{ readerCapabilities.fullscreen.available ? '可用' : '不可用' }}
          </span>
        </div>

        <div class="setting-row divider">
          <div class="setting-left">
            <span class="setting-label">阅读器宿主状态</span>
            <span class="setting-sub">
              {{
                readerCapabilities.hostState.available
                  ? '离开阅读页时自动恢复宿主状态'
                  : readerCapabilities.hostState.reason
              }}
            </span>
          </div>
          <span
            class="capability-status"
            :class="{ unavailable: !readerCapabilities.hostState.available }"
          >
            {{ readerCapabilities.hostState.available ? '已接入' : '不可用' }}
          </span>
        </div>

        <!-- 阅读结束时展开工具栏 -->
        <div class="setting-row divider">
          <div class="setting-left">
            <span class="setting-label">阅读结束时展开工具栏</span>
            <span class="setting-sub">纵向到底或横向进入最后一页时自动展开</span>
          </div>
          <div class="setting-right">
            <IonToggle
              :checked="localAutoShowToolbarAtEnd"
              aria-label="阅读结束时展开工具栏"
              color="jq-control"
              @ion-change="onAutoShowToolbarAtEndChange"
            />
          </div>
        </div>

        <!-- 预加载页数 -->
        <div class="setting-row divider">
          <div class="setting-left">
            <span class="setting-label">预加载页数</span>
            <span class="setting-sub">阅读时前后预载图片数量</span>
          </div>
          <div class="setting-right">
            <input
              class="num-input"
              type="number"
              :value="localPreloadPages"
              min="5"
              max="50"
              step="5"
              @change="onPreloadPagesChange"
            />
            <span class="unit">页</span>
          </div>
        </div>

        <!-- 预加载并发数 -->
        <div class="setting-row divider">
          <div class="setting-left">
            <span class="setting-label">预加载并发数</span>
            <span class="setting-sub">同时加载图片的线程数，应用进程重启后生效</span>
          </div>
          <div class="setting-right">
            <input
              class="num-input"
              type="number"
              :value="localPreloadConcurrency"
              min="1"
              max="12"
              @change="onPreloadConcurrencyChange"
            />
            <span class="unit">线程</span>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import type { RangeCustomEvent } from '@ionic/vue'
import { IonIcon, IonRange, IonToggle } from '@ionic/vue'
import { closeOutline, helpCircleOutline } from 'ionicons/icons'
import { createAppAlert } from '@/services/AppAlertService'
import { getRuntime } from '@/runtime/runtimeContext'
import { JmcomicService, sanitizeError, showToast } from '@/services/JmcomicService'
import { persistReaderSettingValue } from '@/services/ReaderSettingPersistence'
import {
  persistPreloadConcurrency,
  persistReaderAutoPlayInterval,
  SettingsStore,
} from '@/services/SettingsService'
import {
  readerAutoPlayIntervalAtSliderPosition,
  readerAutoPlaySliderFill,
  readerAutoPlaySliderPosition,
} from '@/utils/readerAutoPlaySlider'

defineOptions({ name: 'ReaderSettingsPanel' })

withDefaults(defineProps<{ isVertical: boolean; widthPercent?: number | null }>(), {
  widthPercent: null,
})

const emit = defineEmits<{
  close: []
  'update:display-mode': [vertical: boolean]
  'update:width-percent': [value: number | null]
  'save-width-percent': [value: number | null]
  'update:auto-play-interval': [seconds: number]
}>()

const visible = ref(false)
const readerCapabilities = getRuntime().services.reader

// 本地状态
const localOrientation = ref(SettingsStore.getReaderScreenOrientation())
const localBrightness = ref(SettingsStore.getReaderBrightness())
const localKeepScreenOn = ref(SettingsStore.getReaderKeepScreenOn())
const localVolumeNavigation = ref(SettingsStore.getReaderVolumeNavigation())
const localAutoShowToolbarAtEnd = ref(SettingsStore.getReaderAutoShowToolbarAtEnd())
const localAutoPlayInterval = ref(SettingsStore.getReaderAutoPlayInterval())
const localPreloadPages = ref(SettingsStore.getReaderPreloadPages())
const localPreloadConcurrency = ref(SettingsStore.getPreloadConcurrency())

const isFollowSystem = ref(localBrightness.value < 0)

onMounted(() => {
  nextTick(() => {
    visible.value = true
  })
})

onBeforeUnmount(() => emit('update:width-percent', null))

function onWidthInput(event: Event) {
  const value = Number((event.target as HTMLInputElement).value)
  emit('update:width-percent', value)
}

function onWidthChange(event: Event) {
  const value = Number((event.target as HTMLInputElement).value)
  emit('save-width-percent', value)
}

// ---- 显示模式 ----
function onDisplayModeChange(vertical: boolean) {
  SettingsStore.setReaderDisplayMode(vertical ? 'vertical' : 'horizontal')
  JmcomicService.setReaderDisplayMode(vertical ? 'vertical' : 'horizontal').catch(() => {})
  emit('update:display-mode', vertical)
}

// ---- 屏幕方向 ----
async function onOrientationChange(orientation: string) {
  if (!readerCapabilities.orientation.available) return
  const operation = persistReaderSettingValue(
    'orientation',
    orientation,
    SettingsStore.getReaderScreenOrientation(),
    () => JmcomicService.setReaderScreenOrientation(orientation),
  )
  localOrientation.value = orientation
  SettingsStore.setReaderScreenOrientation(orientation)
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    localOrientation.value = confirmed
    SettingsStore.setReaderScreenOrientation(confirmed)
    await showToast(sanitizeError(error, '切换屏幕方向失败'), 'danger')
  }
}

// ---- 亮度 ----
async function onFollowSystemChange(e: CustomEvent) {
  if (!readerCapabilities.brightness.available) return
  const follow = e.detail.checked
  const brightness = follow ? -1 : 0.5
  const operation = persistReaderSettingValue(
    'brightness',
    brightness,
    SettingsStore.getReaderBrightness(),
    () => JmcomicService.setReaderBrightness(brightness),
  )
  isFollowSystem.value = follow
  localBrightness.value = brightness
  SettingsStore.setReaderBrightness(brightness)
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    localBrightness.value = confirmed
    isFollowSystem.value = confirmed < 0
    SettingsStore.setReaderBrightness(confirmed)
    await showToast(sanitizeError(error, '调整亮度失败'), 'danger')
  }
}

async function onBrightnessChange(e: RangeCustomEvent) {
  if (!readerCapabilities.brightness.available) return
  const val = Number(e.detail.value)
  const operation = persistReaderSettingValue(
    'brightness',
    val,
    SettingsStore.getReaderBrightness(),
    () => JmcomicService.setReaderBrightness(val),
  )
  localBrightness.value = val
  SettingsStore.setReaderBrightness(val)
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    localBrightness.value = confirmed
    isFollowSystem.value = confirmed < 0
    SettingsStore.setReaderBrightness(confirmed)
    await showToast(sanitizeError(error, '调整亮度失败'), 'danger')
  }
}

// ---- 防止熄屏 ----
async function onKeepScreenOnChange(e: CustomEvent) {
  if (!readerCapabilities.keepAwake.available) return
  const enabled = e.detail.checked
  const operation = persistReaderSettingValue(
    'keepAwake',
    enabled,
    SettingsStore.getReaderKeepScreenOn(),
    () => JmcomicService.setReaderKeepScreenOn(enabled),
  )
  localKeepScreenOn.value = enabled
  SettingsStore.setReaderKeepScreenOn(enabled)
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    localKeepScreenOn.value = confirmed
    SettingsStore.setReaderKeepScreenOn(confirmed)
    await showToast(sanitizeError(error, '切换屏幕常亮失败'), 'danger')
  }
}

// ---- 音量键翻页 ----
async function onVolumeNavigationChange(e: CustomEvent) {
  if (!readerCapabilities.volumeKeys.available) return
  const enabled = e.detail.checked
  const operation = persistReaderSettingValue(
    'volumeNavigation',
    enabled,
    SettingsStore.getReaderVolumeNavigation(),
    () => JmcomicService.setReaderVolumeNavigation(enabled),
  )
  localVolumeNavigation.value = enabled
  SettingsStore.setReaderVolumeNavigation(enabled)
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    localVolumeNavigation.value = confirmed
    SettingsStore.setReaderVolumeNavigation(confirmed)
    await showToast(sanitizeError(error, '切换音量键翻页失败'), 'danger')
  }
}

// ---- 阅读结束时展开工具栏 ----
function onAutoShowToolbarAtEndChange(e: CustomEvent) {
  const enabled = e.detail.checked
  localAutoShowToolbarAtEnd.value = enabled
  SettingsStore.setReaderAutoShowToolbarAtEnd(enabled)
  JmcomicService.setReaderAutoShowToolbarAtEnd(enabled).catch(() => {})
}

function onAutoPlaySliderInput(event: Event) {
  const position = Number((event.target as HTMLInputElement).value)
  localAutoPlayInterval.value = readerAutoPlayIntervalAtSliderPosition(
    position,
    localAutoPlayInterval.value,
  )
}

async function showAutoPlayHelp() {
  const alert = await createAppAlert({
    tone: 'info',
    header: '自动播放使用帮助',
    message: [
      '【开始与暂停】',
      '在阅读页轻触画面唤出自动播放按钮，点击播放开始；播放时点击暂停停止。',
      '',
      '【调整速度】',
      '自动播放中，按音量减键或方向下/右键会增加向下滚动或向后翻页的速度；按音量加键或方向上/左键会增加向上滚动或向前翻页的速度。按相反按键会减慢当前方向的速度。也可在设置中拖动滑块或输入数值。',
      '',
      '【播放方向】',
      '持续调速到当前方向的速度边界后，会自动切换到相反方向；切换后，按键对应的加速、减速方向也会改变。',
      '',
      '【速度环】',
      '圆环上半部分表示向上滚动或向前翻页，下半部分表示向下滚动或向后翻页。填充从中线向对应方向延伸；填充越多，滚动或翻页越快。',
    ].join('\n'),
    buttons: [{ text: '知道了', role: 'cancel' }],
  })
  await alert.present()
}

async function onAutoPlaySliderChange() {
  await saveAutoPlayInterval(localAutoPlayInterval.value)
}

async function onAutoPlayIntervalChange(event: Event) {
  const input = event.target as HTMLInputElement
  await saveAutoPlayInterval(Number(input.value), input)
}

async function saveAutoPlayInterval(value: number, input?: HTMLInputElement) {
  const seconds = Math.round(value * 100) / 100
  if (!Number.isFinite(seconds) || Math.abs(seconds) < 0.1 || Math.abs(seconds) > 30) {
    if (input) input.value = String(localAutoPlayInterval.value)
    return
  }
  try {
    await persistReaderAutoPlayInterval(seconds)
    localAutoPlayInterval.value = seconds
    emit('update:auto-play-interval', seconds)
  } catch (error) {
    localAutoPlayInterval.value = SettingsStore.getReaderAutoPlayInterval()
    if (input) input.value = String(localAutoPlayInterval.value)
    await showToast(sanitizeError(error, '保存自动播放速度失败'), 'danger')
  }
}

// ---- 预加载页数 ----
function onPreloadPagesChange(e: Event) {
  const val = parseInt((e.target as HTMLInputElement).value, 10)
  if (!Number.isFinite(val)) return
  const n = Math.max(5, Math.min(50, val))
  localPreloadPages.value = n
  SettingsStore.setReaderPreloadPages(n)
  JmcomicService.setReaderPreloadPages(n)
    .then(() => showToast('已保存，下次阅读生效', 'success'))
    .catch(() => showToast('保存失败', 'danger'))
}

// ---- 预加载并发数 ----
function onPreloadConcurrencyChange(e: Event) {
  const val = parseInt((e.target as HTMLInputElement).value, 10)
  if (!Number.isFinite(val)) return
  const n = Math.max(1, Math.min(12, val))
  localPreloadConcurrency.value = n
  persistPreloadConcurrency(n)
    .then(() => showToast('已保存，应用进程重启后生效', 'success'))
    .catch(() => {
      if (localPreloadConcurrency.value === n) {
        localPreloadConcurrency.value = SettingsStore.getPreloadConcurrency()
      }
      return showToast('保存失败', 'danger')
    })
}
</script>

<style scoped>
.setting-row.width-control {
  gap: 8px;
  min-height: 0;
  padding-top: 0;
}

.width-control input[type='range'] {
  flex: 1;
  min-width: 0;
  appearance: none;
  -webkit-appearance: none;
  border: 0;
  outline: 0;
  box-shadow: none;
  background: transparent;
  accent-color: var(--jq-control-range-fill);
}

.width-control input[type='range']::-webkit-slider-runnable-track {
  height: 4px;
  border-radius: 3px;
  background: linear-gradient(
    to right,
    var(--jq-control-range-fill) 0%,
    var(--jq-control-range-fill) var(--width-progress),
    var(--jq-control-range-track) var(--width-progress),
    var(--jq-control-range-track) 100%
  );
}

.width-control input[type='range']::-webkit-slider-thumb {
  width: 18px;
  height: 18px;
  margin-top: -7px;
  appearance: none;
  -webkit-appearance: none;
  border: 0;
  border-radius: 50%;
  background: var(--jq-control-range-fill);
  box-shadow: none;
}

.width-control input[type='range']::-moz-range-track {
  height: 4px;
  border-radius: 3px;
  background: var(--jq-control-range-track);
}

.width-control input[type='range']::-moz-range-progress {
  height: 4px;
  border-radius: 3px;
  background: var(--jq-control-range-fill);
}

.width-control input[type='range']::-moz-range-thumb {
  width: 18px;
  height: 18px;
  border: 0;
  border-radius: 50%;
  background: var(--jq-control-range-fill);
  box-shadow: none;
}

.width-control input[type='range']:focus-visible {
  outline: 2px solid var(--jq-focus-ring-control);
  outline-offset: 2px;
}

.panel-overlay {
  position: fixed;
  inset: 0;
  z-index: 100;
  background: var(--jq-reader-settings-backdrop);
  display: flex;
  align-items: flex-end;
  justify-content: center;
}

.panel-card {
  width: 100%;
  max-width: 720px;
  max-height: 80vh;
  background: var(--jq-surface-panel);
  border-radius: 16px 16px 0 0;
  overflow-y: auto;
  padding-bottom: calc(16px + var(--ion-safe-area-bottom, 0px));
}

.panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 18px 20px 12px;
}

.panel-title {
  font-size: 17px;
  font-weight: 600;
  color: var(--jq-text-heading);
}

.close-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border: 0;
  border-radius: 50%;
  background: var(--jq-action-secondary-bg);
  color: var(--jq-text-secondary);
  font-size: 20px;
  cursor: pointer;
}

.panel-body {
  padding: 0 16px;
}

.setting-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 4px;
  min-height: 48px;
}

.setting-row.divider {
  border-top: 1px solid var(--jq-border-divider);
}

.setting-left {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1;
  min-width: 0;
  margin-right: 12px;
}

.setting-label {
  font-size: 15px;
  color: var(--jq-text-label-strong);
  font-weight: 500;
}

.setting-title-row {
  display: flex;
  align-items: center;
  gap: 4px;
}

.setting-help-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  padding: 0;
  color: var(--jq-text-secondary);
  background: transparent;
  font-size: 16px;
}

.setting-sub {
  font-size: 12px;
  color: var(--jq-text-muted);
}

.setting-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.auto-play-speed-control {
  max-width: 62%;
}

.auto-play-slider-wrap {
  position: relative;
  width: 150px;
  height: 32px;
  max-width: 30vw;
  flex: 0 1 150px;
}

.auto-play-slider-wrap::after {
  position: absolute;
  z-index: 2;
  top: 50%;
  left: 50%;
  width: 2px;
  height: 16px;
  background: var(--jq-control-range-tick);
  content: '';
  pointer-events: none;
  transform: translate(-50%, -50%);
}

.auto-play-slider {
  width: 100%;
  height: 32px;
  appearance: none;
  -webkit-appearance: none;
  border: 0;
  outline: 0;
  box-shadow: none;
  background: transparent;
  accent-color: var(--jq-control-range-fill);
}

.auto-play-slider::-webkit-slider-runnable-track {
  height: 4px;
  border-radius: 3px;
  background: linear-gradient(
    to right,
    var(--jq-control-range-track) 0%,
    var(--jq-control-range-track) var(--slider-fill-start),
    var(--jq-control-range-fill) var(--slider-fill-start),
    var(--jq-control-range-fill) var(--slider-fill-end),
    var(--jq-control-range-track) var(--slider-fill-end),
    var(--jq-control-range-track) 100%
  );
}

.auto-play-slider::-moz-range-track {
  height: 4px;
  border-radius: 3px;
  background: var(--jq-control-range-track);
}

.auto-play-slider::-moz-range-progress {
  height: 4px;
  border-radius: 3px;
  background: transparent;
}

.auto-play-slider::-webkit-slider-thumb {
  width: 18px;
  height: 18px;
  margin-top: -7px;
  appearance: none;
  -webkit-appearance: none;
  border: 0;
  border-radius: 50%;
  background: var(--jq-control-range-fill);
  box-shadow: none;
}

.auto-play-slider::-moz-range-thumb {
  width: 18px;
  height: 18px;
  border: 0;
  border-radius: 50%;
  background: var(--jq-control-range-fill);
  box-shadow: none;
}

.auto-play-slider:focus-visible {
  outline: 2px solid var(--jq-focus-ring-control);
  outline-offset: 2px;
}

.capability-unavailable {
  opacity: 0.68;
}

.capability-status {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--jq-status-capability-available);
}

.capability-status.unavailable {
  color: var(--jq-status-capability-unavailable);
}

/* 分段按钮 */
.segmented {
  display: flex;
  border: 1px solid var(--jq-border-control);
  border-radius: 8px;
  overflow: hidden;
}

.seg-btn {
  padding: 6px 14px;
  border: 0;
  background: var(--jq-surface-control);
  color: var(--jq-text-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition:
    background 0.15s,
    color 0.15s;
}

.seg-btn:not(:last-child) {
  border-right: 1px solid var(--jq-border-control);
}

.seg-btn.active {
  background: var(--jq-control-segment-selected-bg);
  color: var(--jq-action-primary-text);
}

.reset-mini-btn {
  height: 32px;
  padding: 0 8px;
  border: 1px solid var(--jq-border-control);
  border-radius: 8px;
  background: var(--jq-surface-control);
  color: var(--jq-text-muted);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
  flex-shrink: 0;
}

.reset-mini-btn:active {
  background: var(--jq-action-neutral-bg);
}

.seg-btn:disabled {
  cursor: not-allowed;
}

/* 亮度滑块 */
.brightness-row {
  padding-top: 0;
  padding-bottom: 8px;
}

.brightness-slider {
  width: 100%;
  --bar-background: var(--jq-control-range-track);
  --bar-background-active: var(--jq-control-range-fill);
  --knob-background: var(--jq-control-range-fill);
  --knob-size: 18px;
  --height: 4px;
  padding: 0;
}

/* 数字输入 */
.num-input {
  width: 56px;
  height: 32px;
  border: 1px solid var(--jq-border-control);
  border-radius: 8px;
  text-align: center;
  font-size: 14px;
  color: var(--jq-text-field);
  background: var(--jq-surface-control);
  outline: none;
}

.num-input:focus {
  border-color: var(--jq-focus-ring-control);
}

.unit {
  font-size: 13px;
  color: var(--jq-text-muted);
}

/* 过渡动画 */
.panel-overlay {
  opacity: 0;
  transition: opacity 0.25s ease;
}

.panel-overlay.show {
  opacity: 1;
}

.panel-card {
  transform: translateY(100%);
  transition: transform 0.3s ease;
}

.panel-card.show {
  transform: translateY(0);
}
</style>
