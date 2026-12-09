<template>
  <IonPage>
    <IonHeader class="ion-no-border">
      <IonToolbar>
        <div class="toolbar-start">
          <MenuToggleButton />
        </div>
        <div class="toolbar-title">设置</div>
      </IonToolbar>
    </IonHeader>
    <IonContent ref="contentRef" :scroll-events="true" @ion-scroll="handleScroll">
      <div class="settings-list desktop-page-content">
        <!-- 分组：图片缓存 -->
        <div class="section-label">图片缓存</div>
        <div class="card">
          <!-- 缓存用量 -->
          <button class="row action row-action" type="button" @click="goCache">
            <div class="row-left">
              <span class="row-title">缓存用量</span>
              <span class="row-subtitle"
                >已用 {{ cacheInfo.usedMb }}MB / 实际 {{ cacheEffectiveMb }}MB</span
              >
            </div>
            <div class="row-right">
              <div class="usage-bar">
                <div class="usage-fill" :style="{ width: usagePercent + '%' }" />
              </div>
              <span class="usage-text">{{ usagePercent }}%</span>
            </div>
            <IonIcon :icon="chevronForwardOutline" class="entry-arrow" aria-hidden="true" />
          </button>

          <!-- 缓存上限 -->
          <div class="row divider">
            <div class="row-left">
              <label class="row-title" for="cache-capacity-input">用户设置上限</label>
              <span v-if="cacheDiagnosticText" class="row-subtitle">{{ cacheDiagnosticText }}</span>
            </div>
            <div class="row-right">
              <input
                id="cache-capacity-input"
                class="num-input"
                type="number"
                :value="cacheInputMb"
                min="64"
                max="1024"
                step="64"
                @change="onCacheCapacityChange"
              />
              <span class="unit">MB</span>
            </div>
          </div>

          <!-- 清空缓存 -->
          <button class="row divider action row-action" type="button" @click="onClearCache">
            <span class="row-title">清空缓存</span>
            <IonIcon :icon="chevronForwardOutline" class="entry-arrow" aria-hidden="true" />
          </button>
        </div>

        <!-- 分组：阅读设置 -->
        <div class="section-label">阅读设置</div>
        <div class="card">
          <div class="row">
            <div class="row-left">
              <span class="row-title">预加载页数</span>
              <span class="row-subtitle">阅读时前后预载图片数量</span>
            </div>
            <div class="row-right">
              <input
                class="num-input"
                type="number"
                :value="preloadPages"
                min="5"
                max="50"
                step="5"
                @change="onPreloadPagesChange"
              />
              <span class="unit">页</span>
            </div>
          </div>

          <div class="row divider">
            <div class="row-left">
              <span class="row-title">预加载并发数</span>
              <span class="row-subtitle">阅读时同时加载图片的线程数，应用进程重启后生效</span>
            </div>
            <div class="row-right">
              <input
                class="num-input"
                type="number"
                :value="preloadConcurrency"
                min="1"
                max="12"
                @change="onPreloadConcurrencyChange"
              />
              <span class="unit">线程</span>
            </div>
          </div>

          <!-- 显示模式 -->
          <div class="row divider">
            <div class="row-left">
              <span class="row-title">显示模式</span>
            </div>
            <div class="row-right">
              <div class="segmented">
                <button
                  :class="['seg-btn', { active: displayMode === 'vertical' }]"
                  @click="onDisplayModeChange('vertical')"
                >
                  纵向
                </button>
                <button
                  :class="['seg-btn', { active: displayMode === 'horizontal' }]"
                  @click="onDisplayModeChange('horizontal')"
                >
                  横向
                </button>
              </div>
            </div>
          </div>

          <!-- 显示宽度 -->
          <div class="row divider">
            <div class="row-left">
              <span class="row-title">显示宽度</span>
              <span class="row-subtitle">
                {{ readerWidthPercent === null ? '自动适配' : `${readerWidthPercent}%` }}
              </span>
            </div>
          </div>
          <div class="row template-row reader-width-control">
            <input
              aria-label="显示宽度"
              type="range"
              min="0"
              max="100"
              step="1"
              :value="readerWidthPercent ?? 100"
              :style="{ '--width-progress': `${readerWidthPercent ?? 100}%` }"
              :aria-valuetext="readerWidthPercent === null ? '自动适配' : `${readerWidthPercent}%`"
              @input="onReaderWidthInput"
              @change="onReaderWidthChange"
            />
            <button type="button" class="reset-mini-btn" @click="saveReaderWidth(null)">
              重置为自动适配
            </button>
          </div>

          <!-- 屏幕方向 -->
          <div
            class="row divider"
            :class="{ 'capability-unavailable': !readerCapabilities.orientation.available }"
          >
            <div class="row-left">
              <span class="row-title">屏幕方向</span>
              <span v-if="!readerCapabilities.orientation.available" class="row-subtitle">
                {{ readerCapabilities.orientation.reason }}
              </span>
            </div>
            <div class="row-right">
              <div class="segmented">
                <button
                  :class="['seg-btn', { active: screenOrientation === 'auto' }]"
                  :disabled="!readerCapabilities.orientation.available"
                  @click="onScreenOrientationChange('auto')"
                >
                  自动
                </button>
                <button
                  :class="['seg-btn', { active: screenOrientation === 'portrait' }]"
                  :disabled="!readerCapabilities.orientation.available"
                  @click="onScreenOrientationChange('portrait')"
                >
                  竖屏
                </button>
                <button
                  :class="['seg-btn', { active: screenOrientation === 'landscape' }]"
                  :disabled="!readerCapabilities.orientation.available"
                  @click="onScreenOrientationChange('landscape')"
                >
                  横屏
                </button>
              </div>
            </div>
          </div>

          <!-- 亮度 -->
          <div
            class="row divider"
            :class="{ 'capability-unavailable': !readerCapabilities.brightness.available }"
          >
            <div class="row-left">
              <span class="row-title">跟随系统亮度</span>
              <span class="row-subtitle">
                {{
                  readerCapabilities.brightness.available
                    ? '关闭后可手动调节阅读亮度'
                    : readerCapabilities.brightness.reason
                }}
              </span>
            </div>
            <div class="row-right">
              <IonToggle
                :checked="brightnessFollowSystem"
                :disabled="!readerCapabilities.brightness.available"
                color="jq-control"
                @ion-change="onBrightnessFollowSystemChange"
              />
            </div>
          </div>
          <div
            v-if="readerCapabilities.brightness.available && !brightnessFollowSystem"
            class="row"
          >
            <IonRange
              class="brightness-slider"
              :min="0"
              :max="1"
              :step="0.05"
              :value="brightnessValue"
              color="jq-control"
              @ion-change="onBrightnessChange"
            />
          </div>

          <!-- 防止熄屏 -->
          <div
            class="row divider"
            :class="{ 'capability-unavailable': !readerCapabilities.keepAwake.available }"
          >
            <div class="row-left">
              <span class="row-title">防止熄屏</span>
              <span class="row-subtitle">
                {{
                  readerCapabilities.keepAwake.available
                    ? '阅读时保持屏幕常亮'
                    : readerCapabilities.keepAwake.reason
                }}
              </span>
            </div>
            <div class="row-right">
              <IonToggle
                :checked="keepScreenOn"
                :disabled="!readerCapabilities.keepAwake.available"
                color="jq-control"
                @ion-change="onKeepScreenOnChange"
              />
            </div>
          </div>

          <!-- 音量键翻页 -->
          <div
            class="row divider"
            :class="{ 'capability-unavailable': !readerCapabilities.volumeKeys.available }"
          >
            <div class="row-left">
              <span class="row-title">音量键翻页</span>
              <span class="row-subtitle">
                {{
                  readerCapabilities.volumeKeys.available
                    ? '横向模式翻页，纵向模式滚动'
                    : readerCapabilities.volumeKeys.reason
                }}
              </span>
            </div>
            <div class="row-right">
              <IonToggle
                :checked="volumeNavigation"
                :disabled="!readerCapabilities.volumeKeys.available"
                color="jq-control"
                @ion-change="onVolumeNavigationChange"
              />
            </div>
          </div>

          <div class="row divider">
            <div class="row-left">
              <div class="row-title-line">
                <span class="row-title">自动播放速度</span>
                <button
                  type="button"
                  class="setting-help-btn"
                  aria-label="自动播放使用帮助"
                  @click="showAutoPlayHelp"
                >
                  <IonIcon :icon="helpCircleOutline" />
                </button>
              </div>
              <span class="row-subtitle">正数向下滚动，负数向上滚动，范围为 ±0.1 秒至 ±30 秒</span>
            </div>
            <div class="row-right auto-play-speed-control">
              <div class="auto-play-slider-wrap">
                <input
                  class="auto-play-slider"
                  type="range"
                  min="-300"
                  max="300"
                  step="1"
                  :value="readerAutoPlaySliderPosition(autoPlayInterval)"
                  :style="readerAutoPlaySliderFill(autoPlayInterval)"
                  :aria-valuetext="`${autoPlayInterval} 秒`"
                  aria-label="自动播放速度"
                  @input="onAutoPlaySliderInput"
                  @change="onAutoPlaySliderChange"
                />
              </div>
              <input
                class="num-input"
                type="number"
                :value="autoPlayInterval"
                min="-30"
                max="30"
                step="0.01"
                aria-label="自动播放速度（秒）"
                @change="onAutoPlayIntervalChange"
              />
              <span class="unit">秒</span>
            </div>
          </div>

          <div class="row divider">
            <div class="row-left">
              <span class="row-title">页面全屏</span>
              <span class="row-subtitle">
                {{
                  readerCapabilities.fullscreen.available
                    ? '阅读页隐藏工具栏时进入浏览器全屏'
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

          <div class="row divider">
            <div class="row-left">
              <span class="row-title">阅读器宿主状态</span>
              <span class="row-subtitle">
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
          <div class="row divider">
            <div class="row-left">
              <span class="row-title">阅读结束时展开工具栏</span>
              <span class="row-subtitle">纵向到底或横向进入最后一页时自动展开</span>
            </div>
            <div class="row-right">
              <IonToggle
                :checked="autoShowToolbarAtEnd"
                aria-label="阅读结束时展开工具栏"
                color="jq-control"
                @ion-change="onAutoShowToolbarAtEndChange"
              />
            </div>
          </div>
        </div>

        <!-- 分组：下载设置 -->
        <div class="section-label">下载设置</div>
        <div class="card">
          <!-- 下载并发数 -->
          <div class="row">
            <div class="row-left">
              <span class="row-title">下载并发数</span>
              <span class="row-subtitle">章节下载同时进行的图片线程数，应用进程重启后生效</span>
            </div>
            <div class="row-right">
              <input
                class="num-input"
                type="number"
                :value="downloadConcurrency"
                min="1"
                max="12"
                @change="onConcurrencyChange"
              />
              <span class="unit">线程</span>
            </div>
          </div>

          <!-- 下载位置 -->
          <div class="row divider">
            <div class="row-left">
              <span class="row-title">{{ downloadLocationTitle }}</span>
              <span class="row-subtitle">{{ downloadLocationSubtitle }}</span>
            </div>
            <div class="row-right">
              <IonToggle
                :checked="downloadPublic"
                color="jq-control"
                @ion-change="onDownloadPublicChange"
              />
            </div>
          </div>
        </div>

        <!-- 分组：批量解析 -->
        <div class="section-label">批量解析</div>
        <div class="card">
          <div class="row">
            <div class="row-left">
              <span class="row-title">图片 OCR 识别</span>
              <span class="row-subtitle">开启后可在批量解析时通过图片上传识别 ID</span>
            </div>
            <div class="row-right">
              <IonToggle :checked="ocrEnabled" color="jq-control" @ion-change="onOcrEnabledChange" />
            </div>
          </div>
        </div>

        <!-- 分组：导出设置 -->
        <div class="section-label">收藏夹导出设置</div>
        <div class="card">
          <div class="row">
            <div class="row-left">
              <span class="row-title">导出格式模板</span>
              <span class="row-subtitle">收藏夹导出时每行文本的格式</span>
            </div>
            <div class="row-right">
              <input
                class="text-input"
                type="text"
                :value="exportFormat"
                @change="onExportFormatChange"
              />
            </div>
          </div>
          <!-- 预览 -->
          <div class="row divider">
            <div class="row-left">
              <span class="row-title">可用变量</span>
              <div class="var-tags">
                <span class="var-tag">{id}</span>
                <span class="var-tag">{title}</span>
                <span class="var-tag">{author}</span>
                <span class="var-tag">{authors}</span>
                <span class="var-tag">{tags}</span>
              </div>
            </div>
          </div>
          <div class="row divider">
            <div class="row-left">
              <span class="row-title">预览</span>
              <span class="row-subtitle preview-mono">{{ exportPreview }}</span>
            </div>
          </div>
          <button class="row divider action row-action" type="button" @click="resetExportFormat">
            <span class="row-title">重置为默认</span>
            <span class="row-subtitle">JM{id}{title}</span>
          </button>
        </div>

        <!-- 分组：导出设置 -->
        <div class="section-label">导出设置</div>
        <div class="card">
          <!-- 导出位置 -->
          <div class="row">
            <div class="row-left">
              <span class="row-title">导出位置</span>
              <span class="row-subtitle">导出文件的基础存储路径</span>
            </div>
          </div>
          <div class="row path-row">
            <span class="path-display">{{ exportPath }}</span>
            <button class="browse-btn" @click="onBrowseFolder">浏览</button>
            <button class="reset-mini-btn" @click="resetExportPath">重置</button>
          </div>

          <!-- 保存目录模板 -->
          <div class="row divider">
            <div class="row-left">
              <span class="row-title">保存目录模板</span>
              <span class="row-subtitle">导出文件存储子目录，"/" 表示子目录层级</span>
              <div class="var-tags">
                <span class="var-tag">{id}</span>
                <span class="var-tag">{title}</span>
                <span class="var-tag">{chapterId}</span>
                <span class="var-tag">{chapterName}</span>
                <span class="var-tag">{chapterRange}</span>
                <span class="var-tag">{index}</span>
                <span class="var-tag">{chapterTitle}</span>
                <span class="var-tag">{pageCount}</span>
                <span class="var-tag">{author}</span>
                <span class="var-tag">{authors}</span>
                <span class="var-tag">{tags}</span>
              </div>
              <div class="var-tags" style="margin-top: 4px">
                <span class="var-tag tag-cond">{tag=标签名}</span>
                <span class="var-tag tag-cond">{tag=标签A|标签B}</span>
                <span class="var-tag tag-cond">{tag=标签A&标签B}</span>
              </div>
            </div>
          </div>
          <div class="row template-row">
            <input
              class="text-input full-width"
              type="text"
              :value="exportDirTemplate"
              @change="onExportDirTemplateChange"
            />
            <button class="reset-mini-btn" @click="resetExportDirTemplate">重置</button>
          </div>
          <div class="render-row">
            <span class="render-label">→</span>
            <span class="render-value">{{ exportDirRender }}</span>
          </div>

          <!-- 保存名称模板 -->
          <div class="row divider">
            <div class="row-left">
              <span class="row-title">保存名称模板</span>
              <span class="row-subtitle">导出文件名（不含扩展名）</span>
            </div>
          </div>
          <div class="row template-row">
            <input
              class="text-input full-width"
              type="text"
              :value="exportNameTemplate"
              @change="onExportNameTemplateChange"
            />
            <button class="reset-mini-btn" @click="resetExportNameTemplate">重置</button>
          </div>
          <div class="render-row">
            <span class="render-label">→</span>
            <span class="render-value">{{ exportNameRender }}</span>
          </div>

          <!-- 预览 -->
          <div class="row divider">
            <div class="row-left">
              <span class="row-title">预览</span>
              <span class="row-subtitle preview-mono">{{ exportPathPreview }}</span>
            </div>
          </div>

          <!-- 食用方法 -->
          <button class="row divider action row-action" type="button" @click="goExportTemplateHelp">
            <span class="row-title">食用方法</span>
            <IonIcon :icon="chevronForwardOutline" class="entry-arrow" aria-hidden="true" />
          </button>
        </div>

        <!-- 分组：网络状态 -->
        <div class="section-label">网络状态</div>
        <div class="card">
          <button class="row action row-action" type="button" @click="goNetworkStatus">
            <span class="row-title">网络状态</span>
            <IonIcon :icon="chevronForwardOutline" class="entry-arrow" aria-hidden="true" />
          </button>
        </div>

        <!-- 分组：用户 -->
        <div class="section-label">用户</div>
        <div class="card">
          <button class="row action row-action" type="button" @click="goUser">
            <span class="row-title">用户</span>
            <span class="row-value">{{ userInfo?.username ?? '未登录' }}</span>
            <IonIcon :icon="chevronForwardOutline" class="entry-arrow" aria-hidden="true" />
          </button>
        </div>

        <!-- 分组：日志 -->
        <div class="section-label">诊断</div>
        <div class="card">
          <button class="row action row-action" type="button" @click="goLogs">
            <span class="row-title">应用日志</span>
            <IonIcon :icon="chevronForwardOutline" class="entry-arrow" aria-hidden="true" />
          </button>
        </div>

        <!-- 分组：关于 -->
        <div class="section-label">关于</div>
        <div class="card">
          <button class="row action row-action" type="button" @click="goAbout">
            <span class="row-title">关于</span>
            <IonIcon :icon="chevronForwardOutline" class="entry-arrow" aria-hidden="true" />
          </button>
        </div>
      </div>

      <!-- 搬迁进度遮罩（阻塞式，不可关闭） -->
      <div v-if="showRelocationModal" class="relocation-overlay">
        <div class="relocation-dialog">
          <div class="relocation-title">正在搬迁文件...</div>

          <div class="relocation-progress-bar">
            <div class="relocation-progress-fill" :style="{ width: relocationPercent + '%' }" />
          </div>
          <div class="relocation-percent">{{ relocationPercent }}%</div>

          <div class="relocation-count">
            已完成：{{ relocationCurrent }} / {{ relocationTotal }} 个文件
          </div>

          <div class="relocation-phase">{{ phaseLabel }}</div>
          <div v-if="relocationCurrentFile" class="relocation-file">
            {{ relocationCurrentFile }}
          </div>

          <div class="relocation-warning">请勿关闭应用</div>
        </div>
      </div>
    </IonContent>
  </IonPage>
</template>

<script setup lang="ts">
defineOptions({ name: 'SettingPage' })

import { computed, nextTick, onActivated, onDeactivated, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  IonContent,
  IonHeader,
  IonIcon,
  IonPage,
  IonRange,
  IonToggle,
  IonToolbar,
} from '@ionic/vue'
import { chevronForwardOutline, helpCircleOutline } from 'ionicons/icons'
import type { ListenerHandle } from '@/runtime/BackendEvents'
import { RuntimeError } from '@/runtime/errors'
import { getRuntime } from '@/runtime/runtimeContext'
import MenuToggleButton from '@/components/common/MenuToggleButton.vue'
import { useReaderWidth } from '@/composables/useReaderWidth'
import { createAppAlert } from '@/services/AppAlertService'
import { JmcomicService, sanitizeError, showToast } from '@/services/JmcomicService'
import { persistReaderSettingValue } from '@/services/ReaderSettingPersistence'
import {
  initSettings,
  persistDownloadConcurrency,
  persistPreloadConcurrency,
  persistReaderAutoPlayInterval,
  SettingsStore,
} from '@/services/SettingsService'
import {
  readerAutoPlayIntervalAtSliderPosition,
  readerAutoPlaySliderFill,
  readerAutoPlaySliderPosition,
} from '@/utils/readerAutoPlaySlider'
import { ExportFormatService } from '@/services/ExportFormatService'
import { EXPORT_SAMPLE_DATA, ExportService } from '@/services/ExportService'
import { useAuth } from '@/composables/useAuth'
import type { CacheCapacityInfo, RelocationProgress } from '@/services/JmcomicTypes'

const router = useRouter()
const runtime = getRuntime()
const isAndroidRuntime = runtime.platform === 'android'
const readerCapabilities = runtime.services.reader
const { userInfo } = useAuth()
const appVersion = ref('1.0.0')
const contentRef = ref<InstanceType<typeof IonContent> | null>(null)
let settingScrollTop = 0

type IonContentElement = HTMLElement & {
  getScrollElement?: () => Promise<HTMLElement | null>
}

const resolveSettingScrollElement = async (): Promise<HTMLElement | null> => {
  const ionContentEl = contentRef.value?.$el as IonContentElement | undefined
  if (!ionContentEl) return null
  return (await ionContentEl.getScrollElement?.()) ?? null
}

const saveScrollPosition = async () => {
  const el = await resolveSettingScrollElement()
  if (el) settingScrollTop = el.scrollTop
}

const restoreScrollPosition = async () => {
  await nextTick()
  const el = await resolveSettingScrollElement()
  if (el) el.scrollTop = Math.max(0, settingScrollTop)
}

const handleScroll = (event: CustomEvent<{ scrollTop?: number }>) => {
  const scrollTop = event.detail?.scrollTop
  if (typeof scrollTop === 'number') settingScrollTop = scrollTop
}

onActivated(() => {
  void restoreScrollPosition()
})

onDeactivated(() => {
  void saveScrollPosition()
})

function goNetworkStatus() {
  router.push('/network-status')
}

function goUser() {
  router.push('/user')
}

function goAbout() {
  router.push('/about')
}

function goLogs() {
  router.push('/logs')
}

function goExportTemplateHelp() {
  router.push('/pdf-template-help')
}

function goCache() {
  router.push('/cache')
}

const cacheInfo = ref<CacheCapacityInfo>({ capacityMb: 0, usedMb: 0 })
const cacheInputMb = ref(SettingsStore.getCacheCapacityMb())
const preloadPages = ref(SettingsStore.getReaderPreloadPages())
const preloadConcurrency = ref(SettingsStore.getPreloadConcurrency())
const downloadConcurrency = ref(SettingsStore.getDownloadConcurrency())
const downloadPublic = ref(SettingsStore.getDownloadPublic())
const downloadLocationPath = ref('')
const ocrEnabled = ref(SettingsStore.getOcrEnabled())
const exportFormat = ref(ExportFormatService.getExportFormat())
const displayMode = ref(SettingsStore.getReaderDisplayMode())
const { readerWidthPercent, widthPreview, saveReaderWidth } = useReaderWidth()
const screenOrientation = ref(SettingsStore.getReaderScreenOrientation())
const brightnessFollowSystem = ref(SettingsStore.getReaderBrightness() < 0)
const brightnessValue = ref(
  brightnessFollowSystem.value ? 0.5 : SettingsStore.getReaderBrightness(),
)
const keepScreenOn = ref(SettingsStore.getReaderKeepScreenOn())
const volumeNavigation = ref(SettingsStore.getReaderVolumeNavigation())
const autoShowToolbarAtEnd = ref(SettingsStore.getReaderAutoShowToolbarAtEnd())
const autoPlayInterval = ref(SettingsStore.getReaderAutoPlayInterval())

onActivated(() => {
  autoPlayIntervalSaveVersion++
  autoPlayInterval.value = SettingsStore.getReaderAutoPlayInterval()
})

const exportPreview = computed(() => ExportFormatService.previewExportFormat(exportFormat.value))
const downloadLocationTitle = computed(() => (isAndroidRuntime ? '公开下载内容' : '自定义下载位置'))
const downloadLocationSubtitle = computed(() => {
  if (isAndroidRuntime) return '开启后新下载的图片可在系统相册中查看'
  if (downloadPublic.value && downloadLocationPath.value) {
    return `当前目录：${downloadLocationPath.value}`
  }
  return '开启后选择上级文件夹，下载内容保存在其中的 JQViewer 目录'
})

// 文件导出设置
const exportPath = ref(ExportService.getExportPath())
const exportDirTemplate = ref(ExportService.getDirTemplate())
const exportNameTemplate = ref(ExportService.getNameTemplate())

const exportPathPreview = computed(() => ExportService.previewPath())

const exportDirRender = computed(() =>
  ExportService.renderDirectoryTemplate(exportDirTemplate.value, EXPORT_SAMPLE_DATA),
)
const exportNameRender = computed(() =>
  ExportService.sanitizeSegment(
    ExportService.renderTemplate(exportNameTemplate.value, EXPORT_SAMPLE_DATA),
  ),
)

// ---- 搬迁弹窗状态 ----
const showRelocationModal = ref(false)
const relocationCurrent = ref(0)
const relocationTotal = ref(0)
const relocationPhase = ref('')
const relocationCurrentFile = ref('')

const relocationPercent = computed(() => {
  if (relocationTotal.value <= 0) return 0
  return Math.round((relocationCurrent.value / relocationTotal.value) * 100)
})

const phaseLabel = computed(() => {
  switch (relocationPhase.value) {
    case 'copying':
      return '正在复制...'
    case 'verifying':
      return '正在校验...'
    case 'deleting':
      return '正在清理...'
    case 'scanning':
      return '正在通知系统相册...'
    default:
      return ''
  }
})

const usagePercent = computed(() => {
  if (cacheEffectiveMb.value <= 0) return 0
  const pct = Math.round((cacheInfo.value.usedMb / cacheEffectiveMb.value) * 100)
  return Math.min(pct, 100)
})

const cacheEffectiveMb = computed(() => cacheInfo.value.effectiveMb ?? cacheInfo.value.capacityMb)

const cacheDiagnosticText = computed(() => {
  if (isAndroidRuntime && cacheInfo.value.memoryCapacityMb !== undefined) {
    const reasonLabels: Record<string, string> = {
      'requested-limit': '按用户设置生效',
      'disk-space': '磁盘空间不足，已保留安全空间',
      'disk-unavailable': '磁盘缓存暂不可用',
      'memory-pressure': '系统内存压力临时收缩',
    }
    const reason = cacheInfo.value.limitReason
      ? reasonLabels[cacheInfo.value.limitReason] || cacheInfo.value.limitReason
      : ''
    return `内存 ${cacheInfo.value.memoryCapacityMb} MB · 磁盘 ${cacheInfo.value.diskCapacityMb ?? 0} MB${reason ? ` · ${reason}` : ''}`
  }
  const maxHeapMb = cacheInfo.value.maxHeapMb
  if (!maxHeapMb) return ''
  const reasonLabels: Record<string, string> = {
    'requested-limit': '按用户设置生效',
    'heap-budget': '受应用内存安全上限限制',
    'low-ram-heap-budget': '低内存设备安全预算',
    'memory-pressure': '系统内存压力临时收缩',
    'minimum-safe-capacity': '使用最低安全容量',
    'invalid-heap-fallback': '无法读取应用内存上限，使用安全容量',
  }
  const reason = cacheInfo.value.limitReason
    ? reasonLabels[cacheInfo.value.limitReason] || cacheInfo.value.limitReason
    : ''
  return `当前实际 ${cacheEffectiveMb.value} MB · 应用内存上限 ${maxHeapMb} MB${reason ? ` · ${reason}` : ''}`
})

onMounted(async () => {
  // 读取启动时初始化的设置缓存。
  await initSettings()

  // 获取应用版本
  try {
    const info = await runtime.services.app.getInfo()
    appVersion.value = info.version
  } catch {
    /* keep default */
  }

  // 加载缓存状态（从 ImageRegistry 运行时读取）
  try {
    const info = await JmcomicService.getCacheCapacityInfo()
    cacheInfo.value = info
  } catch (e) {
    /* ignore */
  }

  // 从缓存刷新 UI（SettingsStore 已被 initSettings 填充）
  preloadPages.value = SettingsStore.getReaderPreloadPages()
  preloadConcurrency.value = SettingsStore.getPreloadConcurrency()
  downloadConcurrency.value = SettingsStore.getDownloadConcurrency()
  downloadPublic.value = SettingsStore.getDownloadPublic()
  cacheInputMb.value = SettingsStore.getCacheCapacityMb()
  ocrEnabled.value = SettingsStore.getOcrEnabled()
  displayMode.value = SettingsStore.getReaderDisplayMode()
  screenOrientation.value = SettingsStore.getReaderScreenOrientation()
  brightnessFollowSystem.value = SettingsStore.getReaderBrightness() < 0
  brightnessValue.value = brightnessFollowSystem.value ? 0.5 : SettingsStore.getReaderBrightness()
  keepScreenOn.value = SettingsStore.getReaderKeepScreenOn()
  volumeNavigation.value = SettingsStore.getReaderVolumeNavigation()
  autoShowToolbarAtEnd.value = SettingsStore.getReaderAutoShowToolbarAtEnd()
  autoPlayInterval.value = SettingsStore.getReaderAutoPlayInterval()

  if (!isAndroidRuntime && runtime.services.storage.available) {
    try {
      const location = await JmcomicService.getDownloadPublic()
      downloadPublic.value = location.downloadPublic
      downloadLocationPath.value = location.displayPath ?? ''
      SettingsStore.setDownloadPublic(location.downloadPublic)
      if (location.cleanupPending) {
        await showToast(
          location.cleanupMessage ?? '旧下载目录仍待清理，应用稍后会自动重试',
          'medium',
        )
      }
    } catch {
      /* 保留启动设置快照 */
    }
  }
})

// ---- 缓存上限 ----
async function onCacheCapacityChange(e: Event) {
  const val = parseInt((e.target as HTMLInputElement).value, 10)
  if (!Number.isFinite(val)) return
  const mb = Math.max(64, Math.min(1024, val))
  const prev = cacheInputMb.value
  cacheInputMb.value = mb
  SettingsStore.setCacheCapacityMb(mb)
  try {
    const info = await JmcomicService.setCacheCapacity(mb)
    cacheInfo.value = info
  } catch {
    cacheInputMb.value = prev
    SettingsStore.setCacheCapacityMb(prev)
    await showToast('设置失败', 'danger')
  }
}

// ---- 清空缓存 ----
async function onClearCache() {
  const alert = await createAppAlert({
    header: '清空缓存',
    message: '确定清空全部图片缓存吗？',
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '清空',
        role: 'destructive',
        cssClass: 'danger-alert',
        handler: async () => {
          try {
            await JmcomicService.clearImageCache()
            cacheInfo.value = { ...cacheInfo.value, usedMb: 0 }
            await showToast('缓存已清空', 'success')
          } catch (e) {
            await showToast('清空失败', 'danger')
          }
        },
      },
    ],
  })
  await alert.present()
}

// ---- 预加载页数 ----
async function onPreloadPagesChange(e: Event) {
  const val = parseInt((e.target as HTMLInputElement).value, 10)
  if (!Number.isFinite(val)) return
  const n = Math.max(5, Math.min(50, val))
  preloadPages.value = n
  SettingsStore.setReaderPreloadPages(n)
  try {
    await JmcomicService.setReaderPreloadPages(n)
    await showToast('已保存，下次阅读生效', 'success')
  } catch {
    await showToast('保存失败', 'danger')
  }
}

// ---- 预加载并发数 ----
async function onPreloadConcurrencyChange(e: Event) {
  const val = parseInt((e.target as HTMLInputElement).value, 10)
  if (!Number.isFinite(val)) return
  const n = Math.max(1, Math.min(12, val))
  preloadConcurrency.value = n
  try {
    await persistPreloadConcurrency(n)
    await showToast('已保存，应用进程重启后生效', 'success')
  } catch {
    if (preloadConcurrency.value === n) {
      preloadConcurrency.value = SettingsStore.getPreloadConcurrency()
    }
    await showToast('保存失败', 'danger')
  }
}

// ---- 下载并发数 ----
async function onConcurrencyChange(e: Event) {
  const val = parseInt((e.target as HTMLInputElement).value, 10)
  if (!Number.isFinite(val)) return
  const n = Math.max(1, Math.min(12, val))
  downloadConcurrency.value = n
  try {
    await persistDownloadConcurrency(n)
    await showToast('已保存，应用进程重启后生效', 'success')
  } catch {
    if (downloadConcurrency.value === n) {
      downloadConcurrency.value = SettingsStore.getDownloadConcurrency()
    }
    await showToast('保存失败', 'danger')
  }
}

// ---- OCR 开关 ----
async function onOcrEnabledChange(e: CustomEvent) {
  const enabled = e.detail.checked
  ocrEnabled.value = enabled
  SettingsStore.setOcrEnabled(enabled)
  try {
    await JmcomicService.setOcrEnabled(enabled)
  } catch {
    ocrEnabled.value = !enabled
    SettingsStore.setOcrEnabled(!enabled)
    await showToast('保存失败', 'danger')
  }
}

// ---- 导出格式 ----
function onExportFormatChange(e: Event) {
  const val = (e.target as HTMLInputElement).value.trim()
  exportFormat.value = val || ExportFormatService.getExportFormat()
  ExportFormatService.setExportFormat(val)
}

function resetExportFormat() {
  ExportFormatService.resetExportFormat()
  exportFormat.value = ExportFormatService.getExportFormat()
  showToast('已重置为默认格式', 'success')
}

// ---- 文件导出设置 ----
async function onBrowseFolder() {
  try {
    const result = await JmcomicService.pickFolder('export')
    if (result) {
      // 确保路径以 / 结尾
      const path = result.displayPath.endsWith('/') ? result.displayPath : result.displayPath + '/'
      await ExportService.setExportFolder({
        folderRef: result.ref,
        displayPath: path,
      })
      exportPath.value = path
    }
  } catch (e: any) {
    await showToast(sanitizeError(e, '选择文件夹失败'), 'danger')
  }
}

async function onExportDirTemplateChange(e: Event) {
  const val = (e.target as HTMLInputElement).value.trim()
  const previous = exportDirTemplate.value
  exportDirTemplate.value = val
  try {
    await ExportService.setDirTemplate(val)
  } catch (error) {
    exportDirTemplate.value = previous
    await showToast(sanitizeError(error, '保存目录模板失败'), 'danger')
  }
}

async function onExportNameTemplateChange(e: Event) {
  const val = (e.target as HTMLInputElement).value.trim()
  const previous = exportNameTemplate.value
  exportNameTemplate.value = val
  try {
    await ExportService.setNameTemplate(val)
  } catch (error) {
    exportNameTemplate.value = previous
    await showToast(sanitizeError(error, '保存名称模板失败'), 'danger')
  }
}

async function resetExportPath() {
  try {
    await ExportService.resetExportPath()
    exportPath.value = ExportService.getExportPath()
  } catch (error) {
    await showToast(sanitizeError(error, '重置导出目录失败'), 'danger')
  }
}

async function resetExportDirTemplate() {
  try {
    await ExportService.resetDirTemplate()
    exportDirTemplate.value = ExportService.getDirTemplate()
  } catch (error) {
    await showToast(sanitizeError(error, '重置目录模板失败'), 'danger')
  }
}

async function resetExportNameTemplate() {
  try {
    await ExportService.resetNameTemplate()
    exportNameTemplate.value = ExportService.getNameTemplate()
  } catch (error) {
    await showToast(sanitizeError(error, '重置名称模板失败'), 'danger')
  }
}

// ---- 下载位置 ----
const isSwitchingDownloadPublic = ref(false)

async function onDownloadPublicChange(e: CustomEvent) {
  if (isSwitchingDownloadPublic.value) return
  isSwitchingDownloadPublic.value = true

  const previous = SettingsStore.getDownloadPublic()
  const open = e.detail.checked
  downloadPublic.value = open

  // 开启时根据 API 版本申请合适的权限
  if (open && isAndroidRuntime) {
    try {
      const result = await JmcomicService.requestManageStorage()
      if (!result.granted) {
        downloadPublic.value = false
        if (result.permissionType === 'not_supported') {
          await showToast('Android 10 不支持公开下载', 'danger')
        } else if (result.permissionType === 'WRITE_EXTERNAL_STORAGE') {
          await showToast('请在弹出对话框中授予存储权限后重新开启', 'danger')
        } else {
          await showToast('请在系统设置中授予"所有文件访问权限"后重新开启', 'danger')
        }
        return
      }
    } catch (e: any) {
      downloadPublic.value = false
      await showToast(sanitizeError(e, '权限检查失败'), 'danger')
      return
    }
  }

  // 显示阻塞弹窗
  showRelocationModal.value = true
  relocationCurrent.value = 0
  relocationTotal.value = 0
  relocationPhase.value = ''
  relocationCurrentFile.value = ''

  // 注册进度监听
  let handle: ListenerHandle | null = null
  try {
    handle = await JmcomicService.addRelocationProgressListener((data: RelocationProgress) => {
      relocationCurrent.value = data.current
      relocationTotal.value = data.total
      relocationPhase.value = data.phase
      if (data.currentFile) {
        relocationCurrentFile.value = data.currentFile
      }
    })
  } catch {
    /* 监听注册失败不影响搬迁 */
  }

  try {
    const result = await JmcomicService.setDownloadPublic(open)
    downloadPublic.value = result.downloadPublic
    downloadLocationPath.value = result.displayPath ?? ''
    SettingsStore.setDownloadPublic(result.downloadPublic)
    const msg = isAndroidRuntime
      ? result.moved > 0
        ? `已搬迁 ${result.moved} 个文件` + (open ? '，系统相册可查看' : '')
        : open
          ? '已设为公开，无文件需搬迁'
          : '已设为仅应用内可见'
      : open
        ? result.moved > 0
          ? `已迁移 ${result.moved} 个文件，下载位置：${result.displayPath}`
          : `下载位置已设为：${result.displayPath}`
        : '已恢复应用内部下载位置'
    await showToast(
      result.cleanupPending ? (result.cleanupMessage ?? '下载位置已切换，但旧目录仍待清理') : msg,
      result.cleanupPending ? 'medium' : 'success',
    )
  } catch (e: any) {
    downloadPublic.value = previous
    SettingsStore.setDownloadPublic(previous)
    await showToast(
      sanitizeError(e, '切换失败'),
      e instanceof RuntimeError && e.code === 'cancelled' ? 'medium' : 'danger',
    )
  } finally {
    handle?.remove()
    showRelocationModal.value = false
    isSwitchingDownloadPublic.value = false
  }
}

// ---- 显示模式 ----
function onDisplayModeChange(mode: string) {
  displayMode.value = mode
  SettingsStore.setReaderDisplayMode(mode)
  JmcomicService.setReaderDisplayMode(mode).catch(() => {})
}

// ---- 显示宽度 ----
function onReaderWidthInput(event: Event) {
  widthPreview.value = Number((event.target as HTMLInputElement).value)
}

async function onReaderWidthChange(event: Event) {
  await saveReaderWidth(Number((event.target as HTMLInputElement).value))
}

// ---- 屏幕方向 ----
async function onScreenOrientationChange(orientation: string) {
  if (!readerCapabilities.orientation.available) return
  const operation = persistReaderSettingValue(
    'orientation',
    orientation,
    SettingsStore.getReaderScreenOrientation(),
    () => JmcomicService.setReaderScreenOrientation(orientation),
  )
  screenOrientation.value = orientation
  SettingsStore.setReaderScreenOrientation(orientation)
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    screenOrientation.value = confirmed
    SettingsStore.setReaderScreenOrientation(confirmed)
    await showToast(sanitizeError(error, '切换屏幕方向失败'), 'danger')
  }
}

// ---- 亮度跟随系统 ----
async function onBrightnessFollowSystemChange(e: CustomEvent) {
  if (!readerCapabilities.brightness.available) return
  const follow = e.detail.checked
  const brightness = follow ? -1 : brightnessValue.value
  const operation = persistReaderSettingValue(
    'brightness',
    brightness,
    SettingsStore.getReaderBrightness(),
    () => JmcomicService.setReaderBrightness(brightness),
  )
  brightnessFollowSystem.value = follow
  SettingsStore.setReaderBrightness(brightness)
  if (follow) {
    brightnessValue.value = 0.5
  }
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    brightnessFollowSystem.value = confirmed < 0
    brightnessValue.value = confirmed < 0 ? 0.5 : confirmed
    SettingsStore.setReaderBrightness(confirmed)
    await showToast(sanitizeError(error, '调整亮度失败'), 'danger')
  }
}

// ---- 亮度滑块 ----
async function onBrightnessChange(e: CustomEvent) {
  if (!readerCapabilities.brightness.available) return
  const val = Number(e.detail.value)
  const operation = persistReaderSettingValue(
    'brightness',
    val,
    SettingsStore.getReaderBrightness(),
    () => JmcomicService.setReaderBrightness(val),
  )
  brightnessValue.value = val
  SettingsStore.setReaderBrightness(val)
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    brightnessFollowSystem.value = confirmed < 0
    brightnessValue.value = confirmed < 0 ? 0.5 : confirmed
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
  keepScreenOn.value = enabled
  SettingsStore.setReaderKeepScreenOn(enabled)
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    keepScreenOn.value = confirmed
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
  volumeNavigation.value = enabled
  SettingsStore.setReaderVolumeNavigation(enabled)
  try {
    await operation.promise
  } catch (error) {
    if (!operation.isLatest()) return
    const confirmed = operation.getConfirmedValue()
    volumeNavigation.value = confirmed
    SettingsStore.setReaderVolumeNavigation(confirmed)
    await showToast(sanitizeError(error, '切换音量键翻页失败'), 'danger')
  }
}

// ---- 阅读结束时展开工具栏 ----
function onAutoShowToolbarAtEndChange(e: CustomEvent) {
  const enabled = e.detail.checked
  autoShowToolbarAtEnd.value = enabled
  SettingsStore.setReaderAutoShowToolbarAtEnd(enabled)
  JmcomicService.setReaderAutoShowToolbarAtEnd(enabled).catch(() => {})
}

function onAutoPlaySliderInput(event: Event) {
  autoPlayDraftEditVersion++
  const position = Number((event.target as HTMLInputElement).value)
  autoPlayInterval.value = readerAutoPlayIntervalAtSliderPosition(position, autoPlayInterval.value)
}

async function onAutoPlaySliderChange() {
  await saveAutoPlayInterval(autoPlayInterval.value)
}

async function onAutoPlayIntervalChange(event: Event) {
  const input = event.target as HTMLInputElement
  await saveAutoPlayInterval(Number(input.value), input)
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

let autoPlayIntervalSaveVersion = 0
let autoPlayDraftEditVersion = 0

async function saveAutoPlayInterval(value: number, input?: HTMLInputElement) {
  const seconds = Math.round(value * 100) / 100
  if (!Number.isFinite(seconds) || Math.abs(seconds) < 0.1 || Math.abs(seconds) > 30) {
    if (input) input.value = String(autoPlayInterval.value)
    return
  }
  const saveVersion = ++autoPlayIntervalSaveVersion
  const draftEditVersion = autoPlayDraftEditVersion
  try {
    await persistReaderAutoPlayInterval(seconds)
    if (saveVersion !== autoPlayIntervalSaveVersion) return
    autoPlayInterval.value = seconds
  } catch (error) {
    if (draftEditVersion === autoPlayDraftEditVersion) {
      autoPlayInterval.value = SettingsStore.getReaderAutoPlayInterval()
    }
    if (saveVersion !== autoPlayIntervalSaveVersion) return
    if (input) input.value = String(autoPlayInterval.value)
    await showToast(sanitizeError(error, '保存自动播放速度失败'), 'danger')
  }
}
</script>

<style scoped>
.toolbar-start {
  box-sizing: border-box;
  width: 100%;
  padding: 0 0 8px 14px;
}

.toolbar-title {
  position: absolute;
  left: 50%;
  transform: translateX(-50%);
  font-size: 16px;
  font-weight: 600;
  color: var(--jq-text-heading);
}

:deep(ion-header),
:deep(ion-toolbar) {
  overflow: visible;
}

:deep(ion-toolbar) {
  --min-height: auto;
}

.settings-list {
  --desktop-page-max-width: 960px;
  box-sizing: border-box;
  width: 100%;
  max-width: 960px;
  margin-inline: auto;
  padding: 8px 16px 32px;
}

.section-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--jq-text-muted);
  text-transform: uppercase;
  letter-spacing: 0.5px;
  margin: 20px 0 8px 6px;
}

.card {
  background: var(--jq-surface-card);
  border-radius: 14px;
  box-shadow: 0 2px 12px var(--jq-shadow-card);
  overflow: hidden;
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 16px;
  min-height: 48px;
}

.row.divider {
  border-top: 1px solid var(--jq-border-divider);
}

.capability-unavailable {
  opacity: 0.68;
}

.row.action {
  cursor: pointer;
  user-select: none;
}

.row-action {
  width: 100%;
  appearance: none;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  text-align: left;
}

.row-action:focus-visible {
  outline: 2px solid var(--jq-focus-ring);
  outline-offset: -2px;
}

.row.action:active {
  background: var(--jq-action-row-pressed);
}

.row-left {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1;
  margin-right: 12px;
}

.row-title {
  font-size: 15px;
  color: var(--jq-text-heading);
  font-weight: 500;
}

.row-title-line {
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

.row-subtitle {
  font-size: 12px;
  color: var(--jq-text-muted);
}

.row-value {
  font-size: 14px;
  color: var(--jq-text-secondary);
}

.capability-status {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--jq-status-capability-available);
}

.capability-status.unavailable {
  color: var(--jq-status-capability-unavailable);
}

.row-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.auto-play-speed-control {
  max-width: 68%;
}

.auto-play-slider-wrap {
  position: relative;
  width: 150px;
  height: 32px;
  max-width: 30vw;
  min-width: 75px;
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

.entry-arrow {
  flex: 0 0 20px;
  width: 20px;
  height: 20px;
  margin-left: 8px;
  font-size: 20px;
  color: var(--jq-text-placeholder);
}

.num-input {
  width: 60px;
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

.reader-width-control input[type='range'] {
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

.reader-width-control input[type='range']::-webkit-slider-runnable-track {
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

.reader-width-control input[type='range']::-moz-range-track {
  height: 4px;
  border-radius: 3px;
  background: var(--jq-control-range-track);
}

.reader-width-control input[type='range']::-moz-range-progress {
  height: 4px;
  border-radius: 3px;
  background: var(--jq-control-range-fill);
}

.reader-width-control input[type='range']::-webkit-slider-thumb {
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

.reader-width-control input[type='range']::-moz-range-thumb {
  width: 18px;
  height: 18px;
  border: 0;
  border-radius: 50%;
  background: var(--jq-control-range-fill);
  box-shadow: none;
}

.reader-width-control input[type='range']:focus-visible {
  outline: 2px solid var(--jq-focus-ring-control);
  outline-offset: 2px;
}

/* 缓存用量条 */
.usage-bar {
  width: 80px;
  height: 6px;
  background: var(--jq-progress-track);
  border-radius: 3px;
  overflow: hidden;
}

.usage-fill {
  height: 100%;
  background: linear-gradient(135deg, var(--jq-progress-fill-start), var(--jq-progress-fill-end));
  border-radius: 3px;
  transition: width 0.3s ease;
}

.usage-text {
  font-size: 12px;
  color: var(--jq-text-muted);
  width: 30px;
  text-align: right;
}

/* 导出格式 */
.text-input {
  width: 160px;
  height: 32px;
  border: 1px solid var(--jq-border-control);
  border-radius: 8px;
  padding: 0 10px;
  text-align: left;
  font-size: 13px;
  color: var(--jq-text-field);
  background: var(--jq-surface-control);
  outline: none;
  font-family: monospace;
}

.text-input:focus {
  border-color: var(--jq-focus-ring-control);
}

.var-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 4px;
}

.var-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--jq-surface-tag);
  color: var(--jq-text-tag);
  font-size: 11px;
  font-family: monospace;
}

.var-tag.tag-cond {
  background: var(--jq-template-condition-bg);
  color: var(--jq-template-condition-text);
  font-style: italic;
}

.preview-mono {
  font-family: monospace;
  word-break: break-all;
}

/* 搬迁进度遮罩 */
.relocation-overlay {
  position: fixed;
  inset: 0;
  background: var(--jq-backdrop-dialog);
  z-index: 9999;
  display: flex;
  align-items: center;
  justify-content: center;
}

.relocation-dialog {
  background: var(--jq-surface-panel);
  border-radius: 16px;
  padding: 32px 28px 24px;
  width: 300px;
  text-align: center;
  box-shadow: 0 8px 30px var(--jq-shadow-dialog);
}

.relocation-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--jq-text-heading);
  margin-bottom: 20px;
}

.relocation-progress-bar {
  height: 8px;
  background: var(--jq-progress-track);
  border-radius: 4px;
  overflow: hidden;
}

.relocation-progress-fill {
  height: 100%;
  background: linear-gradient(135deg, var(--jq-progress-fill-start), var(--jq-progress-fill-end));
  border-radius: 4px;
  transition: width 0.25s ease;
}

.relocation-percent {
  font-size: 28px;
  font-weight: 700;
  color: var(--jq-progress-accent);
  margin: 12px 0 8px;
}

.relocation-count {
  font-size: 13px;
  color: var(--jq-text-secondary);
  margin-bottom: 4px;
}

.relocation-phase {
  font-size: 12px;
  color: var(--jq-text-muted);
  margin-bottom: 2px;
}

.relocation-file {
  font-size: 11px;
  color: var(--jq-text-placeholder);
  margin-bottom: 16px;
  word-break: break-all;
  max-height: 32px;
  overflow: hidden;
}

.relocation-warning {
  font-size: 12px;
  color: var(--jq-status-progress-warning);
  margin-top: 8px;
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

/* 文件导出设置 */
.path-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 16px 12px;
}

.path-display {
  flex: 1;
  min-width: 0;
  display: block;
  height: 32px;
  line-height: 32px;
  padding: 0 10px;
  background: var(--jq-surface-inset);
  border: 1px solid var(--jq-border-inset);
  border-radius: 8px;
  font-size: 12px;
  font-family: monospace;
  color: var(--jq-text-label-strong);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.browse-btn {
  height: 32px;
  padding: 0 12px;
  border: 1px solid var(--jq-border-accent);
  border-radius: 8px;
  background: var(--jq-action-tinted-bg);
  color: var(--jq-action-primary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
  flex-shrink: 0;
}

.browse-btn:active {
  background: var(--jq-action-tinted-pressed);
}

.reset-mini-btn {
  height: 32px;
  padding: 0 8px;
  border: 1px solid var(--jq-border-control);
  border-radius: 8px;
  background: var(--jq-surface-control);
  color: var(--jq-text-muted);
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
  flex-shrink: 0;
}

.reset-mini-btn:active {
  background: var(--jq-action-neutral-bg);
}

.template-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 16px 8px;
}

.render-row {
  display: flex;
  align-items: flex-start;
  gap: 4px;
  padding: 0 16px 10px;
}

.render-label {
  font-size: 11px;
  color: var(--jq-text-placeholder);
  font-family: monospace;
  flex-shrink: 0;
  padding-top: 1px;
}

.render-value {
  font-size: 12px;
  font-family: monospace;
  color: var(--jq-text-label);
  word-break: break-all;
}

.text-input.full-width {
  flex: 1;
  width: auto;
  min-width: 0;
}

/* 亮度滑块 */
.brightness-slider {
  flex: 1;
  --bar-background: var(--jq-control-range-track);
  --bar-background-active: var(--jq-control-range-fill);
  --knob-background: var(--jq-control-range-fill);
  --knob-size: 18px;
  --height: 4px;
}
</style>
