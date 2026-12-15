<template>
  <div
    class="main-menu"
    :class="{
      interactive: isInteractive,
      'wide-menu': isWideMenuActive,
      'wide-menu-collapsed': isMenuCollapsed,
    }"
    :aria-hidden="menuAriaHidden ? 'true' : undefined"
  >
    <button
      v-if="!isWideMenuActive"
      type="button"
      class="main-menu-backdrop"
      aria-label="关闭侧边栏"
      :style="backdropStyle"
      tabindex="-1"
      @click="closeMenu"
    />

    <aside
      id="main-menu-panel"
      ref="panelRef"
      class="main-menu-panel"
      :role="isWideMenuActive ? 'navigation' : 'dialog'"
      :aria-modal="isWideMenuActive ? undefined : 'true'"
      aria-label="主菜单"
      tabindex="-1"
      :style="panelStyle"
    >
      <IonHeader class="ion-no-border menu-header">
        <div class="menu-header-row">
          <div class="menu-hero-layout">
            <button
              type="button"
              class="menu-hero"
              :aria-label="accountButtonLabel"
              @click="handleAccountClick"
            />
            <span class="menu-avatar-wrap">
              <LoadableImage
                v-if="isLoggedIn && userInfo"
                :src="userInfo.avatarUrl"
                class="user-avatar"
                alt="头像"
              />
              <LoadableImage
                v-else-if="pendingProfile"
                :src="pendingProfile.avatarUrl"
                class="user-avatar user-avatar--pending"
                alt="头像"
              />
              <IonIcon v-else :icon="personCircleOutline" class="user-avatar-placeholder" />
              <!-- 缓存头像只表示待确认的账号，灰化和状态图标避免误认为已登录。 -->
              <span v-if="pendingProfile" class="auth-avatar-state" aria-hidden="true">
                <IonSpinner v-if="authStatus === 'loading'" name="crescent" />
                <IonIcon
                  v-else-if="authStatus === 'retryable-error' || authStatus === 'state-check-error'"
                  :icon="refresh"
                />
              </span>
            </span>
            <div class="hero-copy">
              <div class="hero-title">
                {{
                  isLoggedIn && userInfo ? userInfo.username : pendingProfile?.username || '未登录'
                }}
              </div>
              <div v-if="isLoggedIn && userInfo" class="hero-subtitle hero-level">
                <span>Lv.{{ userInfo.level }}</span>
                <span class="hero-level-name">{{ userInfo.levelName }}</span>
              </div>
              <div v-else class="hero-subtitle">
                {{
                  authStatus === 'loading'
                    ? '正在登录'
                    : authStatus === 'retryable-error' || authStatus === 'state-check-error'
                      ? '登录失败，点击重试'
                      : authStatus === 'credentials-invalid'
                        ? '凭据已失效，点击登录'
                        : authStatus === 'no-credentials'
                          ? '没有可用的自动登录凭据，点击登录'
                          : '点击查看账号信息'
                }}
              </div>
            </div>
          </div>
          <div class="menu-header-actions">
            <button
              type="button"
              class="menu-action-button online-status-button"
              :class="onlineStatusClass"
              :aria-label="onlineStatusLabel"
              :disabled="onlineStatusBusy"
              @click="toggleOnlineCapability"
            >
              <IonSpinner v-if="onlineStatusBusy" name="crescent" aria-hidden="true" />
              <IonIcon v-else-if="onlineRecoveryFailed" :icon="onlineStatusIcon" aria-hidden="true" />
              <svg v-else class="online-wifi-mark" viewBox="0 0 24 24" aria-hidden="true">
                <path d="M2.5 8.5a14.5 14.5 0 0 1 19 0" />
                <path d="M5 12.55a9 9 0 0 1 14 0" />
                <path d="M8.5 16.05a4 4 0 0 1 7 0" />
                <circle cx="12" cy="20" r="1" />
              </svg>
            </button>
            <DailyCheckInEntry
              v-if="isLoggedIn && userInfo"
              class="menu-action-button"
              variant="icon"
              @click="closeMenu"
            />
          </div>
          <button
            v-if="isWideMenuActive"
            type="button"
            class="menu-collapse-button"
            :aria-controls="'main-menu-panel'"
            :aria-expanded="!wideMenuCollapsed"
            :aria-label="wideMenuCollapsed ? '展开主菜单' : '收起主菜单'"
            @click="toggleWideMenu"
          >
            <IonIcon
              :icon="wideMenuCollapsed ? chevronForwardOutline : chevronBackOutline"
              aria-hidden="true"
            />
            <span class="menu-collapse-text">{{ wideMenuCollapsed ? '展开' : '收起' }}</span>
          </button>
        </div>
      </IonHeader>
      <IonContent class="menu-content">
        <IonList lines="none" class="menu-list">
          <IonItem
            button
            expand="block"
            router-link="/home"
            router-direction="forward"
            class="menu-item"
            :class="{ selected: isActive('/home') }"
            @click="handleMenuClick"
          >
            <IonIcon slot="start" class="menu-icon" :icon="homeSharp" />
            <IonLabel>
              <div class="item-title">首页</div>
              <div class="item-subtitle">关键词搜索入口</div>
            </IonLabel>
          </IonItem>
          <IonItem
            button
            expand="block"
            router-link="/category"
            router-direction="root"
            class="menu-item"
            :class="{ selected: isActive('/category') }"
            @click="handleMenuClick"
          >
            <IonIcon slot="start" class="menu-icon" :icon="searchSharp" />
            <IonLabel>
              <div class="item-title">分类</div>
              <div class="item-subtitle">分类筛选与检索</div>
            </IonLabel>
          </IonItem>
          <IonItem
            button
            expand="block"
            router-link="/favorite"
            router-direction="root"
            class="menu-item"
            :class="{ selected: isActive('/favorite') }"
            @click="handleMenuClick"
          >
            <IonIcon slot="start" class="menu-icon" :icon="heart" />
            <IonLabel>
              <div class="item-title">收藏夹</div>
              <div class="item-subtitle">保存喜欢的内容</div>
            </IonLabel>
          </IonItem>
          <IonItem
            button
            expand="block"
            router-link="/download"
            router-direction="root"
            class="menu-item download-menu-item"
            :class="{ selected: isActive('/download') }"
            @click="handleMenuClick"
          >
            <div
              v-if="shouldShowTaskProgress"
              slot="start"
              class="task-progress-background"
              aria-hidden="true"
            >
              <div
                v-if="downloadProgress"
                class="task-progress-band download-progress-band"
                :style="downloadProgressBandStyle"
              />
              <div
                v-if="pdfProgress"
                class="task-progress-band pdf-progress-band"
                :style="pdfProgressBandStyle"
              />
            </div>
            <IonIcon slot="start" class="menu-icon" :icon="downloadSharp" />
            <IonLabel class="download-menu-label">
              <div class="item-title">下载和导出</div>
              <div class="item-subtitle">离线内容与管理</div>
            </IonLabel>
            <div v-if="shouldShowTaskProgress" class="task-progress-copy" aria-live="polite">
              <div v-if="downloadProgress" class="task-progress-row">
                <span>下载</span>
                <template v-if="downloadProgress.percent >= 100">
                  <IonSpinner name="crescent" class="task-progress-spinner" aria-hidden="true" />
                  <span class="task-progress-sr-only">完成，正在处理</span>
                </template>
                <span v-else>{{ Math.min(99, Math.round(downloadProgress.percent)) }}%</span>
              </div>
              <div v-if="pdfProgress" class="task-progress-row">
                <span>导出</span>
                <template v-if="pdfProgress.percent >= 100">
                  <IonSpinner name="crescent" class="task-progress-spinner" aria-hidden="true" />
                  <span class="task-progress-sr-only">导出完成，正在处理</span>
                </template>
                <span v-else>{{ Math.min(99, Math.round(pdfProgress.percent)) }}%</span>
              </div>
            </div>
          </IonItem>
          <IonItem
            button
            expand="block"
            router-link="/history"
            router-direction="root"
            class="menu-item"
            :class="{ selected: isActive('/history') }"
            @click="handleMenuClick"
          >
            <IonIcon slot="start" class="menu-icon" :icon="timeOutline" />
            <IonLabel>
              <div class="item-title">历史</div>
              <div class="item-subtitle">浏览与解析记录</div>
            </IonLabel>
          </IonItem>
          <IonItem
            button
            expand="block"
            router-link="/setting"
            router-direction="forward"
            class="menu-item"
            :class="{ selected: isActive('/setting') }"
            @click="handleMenuClick"
          >
            <IonIcon slot="start" class="menu-icon" :icon="settingsSharp" />
            <IonLabel>
              <div class="item-title">设置</div>
              <div class="item-subtitle">偏好与通用配置</div>
            </IonLabel>
          </IonItem>
        </IonList>
      </IonContent>
    </aside>
  </div>
</template>

<script setup lang="ts">
import LoadableImage from '@/components/common/LoadableImage.vue'
import DailyCheckInEntry from '@/components/account/DailyCheckInEntry.vue'
import {
  createGesture,
  type Gesture,
  IonContent,
  IonHeader,
  IonIcon,
  IonItem,
  IonLabel,
  IonList,
  IonSpinner,
  useBackButton,
} from '@ionic/vue'
import type { ListenerHandle } from '@/runtime/BackendEvents'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import {
  chevronBackOutline,
  chevronForwardOutline,
  downloadSharp,
  heart,
  homeSharp,
  personCircleOutline,
  refresh,
  searchSharp,
  settingsSharp,
  timeOutline,
} from 'ionicons/icons'
import { useRoute, useRouter } from 'vue-router'
import { useAuth, type AuthStatus } from '@/composables/useAuth'
import { useNetworkProbeStore } from '@/composables/networkProbeStore'
import { manualOffline } from '@/runtime/onlineCapability'
import {
  collapseWideMenu,
  closeLeftMenu,
  expandWideMenu,
  isWideMenu,
  leftMenuGestureEnabled,
  leftMenuOpen,
  isMenuNavigation,
  openLeftMenu,
  rightMenuOpen,
  startWideMenuTracking,
  stopWideMenuTracking,
  wideMenuCollapsed,
} from '@/composables/useSideMenuState'
import { JmcomicService, showToast } from '@/services/JmcomicService'
import type {
  DownloadProgressEvent,
  DownloadStatus,
  DownloadTask,
  ExportProgressEvent,
  ExportStatus,
  ExportTaskRecord,
} from '@/services/JmcomicTypes'
import { calculatePageProgress, type PageProgressInput } from '@/utils/pageProgress'

defineOptions({ name: 'MainMenu' })

const props = defineProps<{
  contentId: string
  disabled?: boolean
}>()

const route = useRoute()
const router = useRouter()
const { userInfo, isLoggedIn, savedProfile, authStatus, retryLogin } = useAuth()
const { clientState } = useNetworkProbeStore()
const panelRef = ref<HTMLElement | null>(null)
const dragProgress = ref(0)
const isDragging = ref(false)
let gesture: Gesture | undefined
let previouslyFocused: HTMLElement | null = null
const onlineStatusBusy = ref(false)
const onlineRecoveryFailed = ref(false)
let onlineRecoveryFailureTimer: ReturnType<typeof setTimeout> | null = null

const onlineStatus = computed(() => {
  if (onlineStatusBusy.value) return 'loading'
  if (onlineRecoveryFailed.value) return 'failed'
  if (manualOffline.value || clientState.value.state !== 'ready') return 'offline'
  return 'online'
})
const onlineStatusClass = computed(() => `online-status-button--${onlineStatus.value}`)
const onlineStatusIcon = refresh
const onlineStatusLabel = computed(() => {
  if (onlineStatus.value === 'loading') return '正在恢复在线能力'
  if (onlineStatus.value === 'failed') return '在线恢复失败，点击刷新重试'
  if (onlineStatus.value === 'offline') return '离线，点击切换为在线'
  return '在线，点击切换为离线'
})

const clearOnlineRecoveryFailure = () => {
  if (onlineRecoveryFailureTimer) clearTimeout(onlineRecoveryFailureTimer)
  onlineRecoveryFailureTimer = null
  onlineRecoveryFailed.value = false
}

const showOnlineRecoveryFailure = () => {
  onlineRecoveryFailed.value = true
  if (onlineRecoveryFailureTimer) clearTimeout(onlineRecoveryFailureTimer)
  onlineRecoveryFailureTimer = setTimeout(() => {
    onlineRecoveryFailureTimer = null
    onlineRecoveryFailed.value = false
  }, 5_000)
}

const waitForOnlineProbe = () => {
  let finishProbe: ((success: boolean) => void) | null = null
  let ready: Promise<unknown> = Promise.resolve()
  const promise = new Promise<boolean>((resolve) => {
    let handle: Awaited<ReturnType<typeof JmcomicService.addNetworkProbeListener>> | null = null
    let timer: ReturnType<typeof setTimeout> | null = null
    let settled = false
    function finish(success: boolean) {
      if (settled) return
      settled = true
      if (timer) clearTimeout(timer)
      timer = null
      void handle?.remove()
      resolve(success)
    }
    timer = setTimeout(() => finish(false), 5_000)
    finishProbe = finish
    ready = JmcomicService.addNetworkProbeListener((event) => {
      if (event.phase === 'error') finish(false)
      if (event.phase === 'result' || event.phase === 'network_restored') {
        finish(Boolean(event.domains?.some((domain) => domain.reachable)))
      }
    }).then((registered) => {
      handle = registered
      if (settled) void registered.remove()
    })
    void ready.catch(() => finish(false))
  })
  return {
    promise,
    ready: Promise.race([ready, promise.then(() => undefined)]),
    cancel: () => finishProbe?.(false),
  }
}

const toggleOnlineCapability = async () => {
  if (onlineStatusBusy.value) return
  if (onlineStatus.value === 'online') {
    clearOnlineRecoveryFailure()
    manualOffline.value = true
    await showToast('已切换为离线模式', 'medium')
    return
  }

  onlineStatusBusy.value = true
  const probe = waitForOnlineProbe()
  try {
    await probe.ready
    await JmcomicService.reprobeDomains()
    if (await probe.promise) {
      clearOnlineRecoveryFailure()
      manualOffline.value = false
      await showToast('在线能力已恢复', 'success')
    } else {
      showOnlineRecoveryFailure()
      await showToast('在线能力恢复失败，已保持离线', 'danger')
    }
  } catch {
    probe.cancel()
    showOnlineRecoveryFailure()
    await showToast('在线能力恢复失败，已保持离线', 'danger')
  } finally {
    onlineStatusBusy.value = false
  }
}

type DownloadProgressTask = PageProgressInput & {
  status: DownloadStatus
  eventSequence: number
}

type PdfProgressTask = PageProgressInput & {
  status: ExportStatus
  snapshotRevision: number
  eventSequence: number
}

const DOWNLOAD_PROGRESS_STATUSES = new Set<DownloadStatus>([
  'queued',
  'downloading',
  'paused',
  'verifying',
])
const PDF_PROGRESS_STATUSES = new Set<ExportStatus>(['queued', 'running', 'cancelling'])
const TASK_PROGRESS_TRANSITION_MS = 220
const TASK_PROGRESS_RENDER_INTERVAL_MS = 500
const MAIN_MENU_TRANSITION_MS = 220

const downloadProgressTasks = ref(new Map<string, DownloadProgressTask>())
const pdfProgressTasks = ref(new Map<string, PdfProgressTask>())
const downloadProgress = computed(() =>
  calculatePageProgress([...downloadProgressTasks.value.values()]),
)
const pdfProgress = computed(() => calculatePageProgress([...pdfProgressTasks.value.values()]))
const shouldShowTaskProgress = computed(
  () => !isActive('/download') && Boolean(downloadProgress.value || pdfProgress.value),
)
const hasBothProgress = computed(() => Boolean(downloadProgress.value && pdfProgress.value))
const downloadProgressBandStyle = computed(() => ({
  top: '0%',
  height: hasBothProgress.value ? '50%' : '100%',
  '--task-progress': `${downloadProgress.value?.percent ?? 0}%`,
}))
const pdfProgressBandStyle = computed(() => ({
  top: hasBothProgress.value ? '50%' : '0%',
  height: hasBothProgress.value ? '50%' : '100%',
  '--task-progress': `${pdfProgress.value?.percent ?? 0}%`,
}))

type PendingDownloadProgressEvent = {
  event: DownloadProgressEvent
  eventSequence: number
}

type PendingPdfProgressEvent = {
  event: ExportProgressEvent
  eventSequence: number
}

let downloadEventSequence = 0
let pdfEventSequence = 0
const downloadLatestEventSequences = new Map<string, number>()
const pdfLatestEvents = new Map<
  string,
  { eventSequence: number; snapshotRevision: number; status: ExportStatus }
>()
const pendingDownloadProgressEvents = new Map<string, PendingDownloadProgressEvent>()
const pendingPdfProgressEvents = new Map<string, PendingPdfProgressEvent>()
let downloadClearTimer: ReturnType<typeof setTimeout> | null = null
let pdfClearTimer: ReturnType<typeof setTimeout> | null = null
let taskProgressRenderTimer: ReturnType<typeof setTimeout> | null = null
let downloadProgressHandle: ListenerHandle | null = null
let pdfProgressHandle: ListenerHandle | null = null
let stateInvalidatedHandle: ListenerHandle | null = null
let downloadRefreshPromise: Promise<void> | null = null
let pdfRefreshPromise: Promise<void> | null = null
let downloadRefreshRequested = false
let pdfRefreshRequested = false
let progressUnmounted = false

const hasActiveDownloadTasks = (
  tasks: Map<string, DownloadProgressTask> = downloadProgressTasks.value,
) => [...tasks.values()].some((task) => DOWNLOAD_PROGRESS_STATUSES.has(task.status))

const hasActivePdfTasks = (tasks: Map<string, PdfProgressTask> = pdfProgressTasks.value) =>
  [...tasks.values()].some((task) => PDF_PROGRESS_STATUSES.has(task.status))

const clearDownloadTimer = () => {
  if (downloadClearTimer) {
    clearTimeout(downloadClearTimer)
    downloadClearTimer = null
  }
}

const clearPdfTimer = () => {
  if (pdfClearTimer) {
    clearTimeout(pdfClearTimer)
    pdfClearTimer = null
  }
}

const clearTaskProgressRenderTimer = () => {
  if (taskProgressRenderTimer) {
    clearTimeout(taskProgressRenderTimer)
    taskProgressRenderTimer = null
  }
}

const scheduleDownloadClear = () => {
  if (downloadProgressTasks.value.size === 0 || hasActiveDownloadTasks() || downloadClearTimer) {
    return
  }
  downloadClearTimer = setTimeout(() => {
    downloadClearTimer = null
    if (!hasActiveDownloadTasks()) downloadProgressTasks.value = new Map()
  }, TASK_PROGRESS_TRANSITION_MS)
}

const schedulePdfClear = () => {
  if (pdfProgressTasks.value.size === 0 || hasActivePdfTasks() || pdfClearTimer) return
  pdfClearTimer = setTimeout(() => {
    pdfClearTimer = null
    if (!hasActivePdfTasks()) pdfProgressTasks.value = new Map()
  }, TASK_PROGRESS_TRANSITION_MS)
}

const applyDownloadProgressEvent = (event: DownloadProgressEvent, eventSequence: number) => {
  const next = new Map(downloadProgressTasks.value)
  const existing = next.get(event.taskId)

  if (DOWNLOAD_PROGRESS_STATUSES.has(event.status)) {
    if (!hasActiveDownloadTasks(next)) next.clear()
    clearDownloadTimer()
    next.set(event.taskId, {
      currentPages: event.downloadedPages,
      totalPages: event.totalPages,
      status: event.status,
      eventSequence,
    })
  } else if (event.status === 'completed') {
    if (existing) {
      next.set(event.taskId, {
        currentPages: event.downloadedPages,
        totalPages: event.totalPages,
        status: event.status,
        eventSequence,
      })
    }
  } else {
    next.delete(event.taskId)
  }

  downloadProgressTasks.value = next
  scheduleDownloadClear()
}

const applyPdfProgressEvent = (event: ExportProgressEvent, eventSequence: number) => {
  const next = new Map(pdfProgressTasks.value)
  const existing = next.get(event.exportId)
  if (existing && event.snapshotRevision < existing.snapshotRevision) return

  if (PDF_PROGRESS_STATUSES.has(event.status)) {
    if (!hasActivePdfTasks(next)) next.clear()
    clearPdfTimer()
    next.set(event.exportId, {
      currentPages: event.currentPage,
      totalPages: event.totalPages,
      status: event.status,
      snapshotRevision: event.snapshotRevision,
      eventSequence,
    })
  } else if (event.status === 'completed') {
    if (existing) {
      next.set(event.exportId, {
        currentPages: event.currentPage,
        totalPages: event.totalPages,
        status: event.status,
        snapshotRevision: event.snapshotRevision,
        eventSequence,
      })
    }
  } else {
    next.delete(event.exportId)
  }

  pdfProgressTasks.value = next
  schedulePdfClear()
}

const flushPendingTaskProgress = () => {
  clearTaskProgressRenderTimer()
  const downloadEvents = [...pendingDownloadProgressEvents.values()].sort(
    (left, right) => left.eventSequence - right.eventSequence,
  )
  const pdfEvents = [...pendingPdfProgressEvents.values()].sort(
    (left, right) => left.eventSequence - right.eventSequence,
  )
  pendingDownloadProgressEvents.clear()
  pendingPdfProgressEvents.clear()

  for (const { event, eventSequence } of downloadEvents) {
    applyDownloadProgressEvent(event, eventSequence)
  }
  for (const { event, eventSequence } of pdfEvents) {
    applyPdfProgressEvent(event, eventSequence)
  }
}

const scheduleTaskProgressRender = () => {
  if (taskProgressRenderTimer) return
  taskProgressRenderTimer = setTimeout(() => {
    taskProgressRenderTimer = null
    flushPendingTaskProgress()
  }, TASK_PROGRESS_RENDER_INTERVAL_MS)
}

const queueDownloadProgressEvent = (event: DownloadProgressEvent) => {
  downloadEventSequence += 1
  const eventSequence = downloadEventSequence
  downloadLatestEventSequences.set(event.taskId, eventSequence)
  const isActive = DOWNLOAD_PROGRESS_STATUSES.has(event.status)
  if (isActive) clearDownloadTimer()

  const pendingEntry = pendingDownloadProgressEvents.get(event.taskId)
  const pending = pendingEntry?.event
  const current = downloadProgressTasks.value.get(event.taskId)
  if (
    (pending &&
      pending.downloadedPages === event.downloadedPages &&
      pending.totalPages === event.totalPages &&
      pending.status === event.status) ||
    (!pending &&
      current?.currentPages === event.downloadedPages &&
      current.totalPages === event.totalPages &&
      current.status === event.status)
  ) {
    return
  }

  if (!isActive && pendingEntry) {
    pendingDownloadProgressEvents.delete(event.taskId)
    applyDownloadProgressEvent(pendingEntry.event, pendingEntry.eventSequence)
  }
  pendingDownloadProgressEvents.set(event.taskId, { event, eventSequence })
  if (isActive) scheduleTaskProgressRender()
  else flushPendingTaskProgress()
}

const queuePdfProgressEvent = (event: ExportProgressEvent) => {
  pdfEventSequence += 1
  const eventSequence = pdfEventSequence
  const latestEvent = pdfLatestEvents.get(event.exportId)
  if (latestEvent && event.snapshotRevision < latestEvent.snapshotRevision) return

  const isActive = PDF_PROGRESS_STATUSES.has(event.status)
  if (isActive) clearPdfTimer()
  pdfLatestEvents.set(event.exportId, {
    eventSequence,
    snapshotRevision: event.snapshotRevision,
    status: event.status,
  })
  const pendingEntry = pendingPdfProgressEvents.get(event.exportId)
  if (!isActive && pendingEntry) {
    pendingPdfProgressEvents.delete(event.exportId)
    applyPdfProgressEvent(pendingEntry.event, pendingEntry.eventSequence)
  }
  pendingPdfProgressEvents.set(event.exportId, { event, eventSequence })
  if (isActive) scheduleTaskProgressRender()
  else flushPendingTaskProgress()
}

const seedDownloadProgress = (tasks: DownloadTask[]) => {
  const next = new Map<string, DownloadProgressTask>()
  const activeTasks = tasks.filter((task) => DOWNLOAD_PROGRESS_STATUSES.has(task.status))

  for (const task of activeTasks) {
    next.set(task.taskId, {
      currentPages: task.downloadedPages,
      totalPages: task.totalPages,
      status: task.status,
      eventSequence: downloadLatestEventSequences.get(task.taskId) ?? 0,
    })
  }

  downloadProgressTasks.value = next
  if (hasActiveDownloadTasks()) clearDownloadTimer()
  scheduleDownloadClear()
}

const seedPdfProgress = (tasks: ExportTaskRecord[]) => {
  const latestTasks = new Map<string, ExportTaskRecord>()
  for (const task of tasks) {
    if (!PDF_PROGRESS_STATUSES.has(task.status)) continue
    const existing = latestTasks.get(task.exportId)
    if (!existing || task.snapshotRevision >= existing.snapshotRevision) {
      latestTasks.set(task.exportId, task)
    }
  }

  const previous = pdfProgressTasks.value
  const next = new Map<string, PdfProgressTask>()

  for (const task of latestTasks.values()) {
    const existing = previous.get(task.exportId)
    const latestEvent = pdfLatestEvents.get(task.exportId)
    if (
      (latestEvent &&
        (task.snapshotRevision < latestEvent.snapshotRevision ||
          (task.snapshotRevision === latestEvent.snapshotRevision &&
            !PDF_PROGRESS_STATUSES.has(latestEvent.status)))) ||
      (existing && task.snapshotRevision < existing.snapshotRevision)
    ) {
      if (existing && PDF_PROGRESS_STATUSES.has(existing.status)) {
        next.set(task.exportId, existing)
      }
      continue
    }
    next.set(task.exportId, {
      currentPages: task.currentPage,
      totalPages: task.totalPages,
      status: task.status,
      snapshotRevision: task.snapshotRevision,
      eventSequence: existing?.eventSequence ?? 0,
    })
  }

  pdfProgressTasks.value = next
  if (hasActivePdfTasks()) clearPdfTimer()
  schedulePdfClear()
}

const refreshDownloadProgress = async (): Promise<void> => {
  downloadRefreshRequested = true
  if (downloadRefreshPromise) return downloadRefreshPromise

  downloadRefreshPromise = (async () => {
    while (downloadRefreshRequested && !progressUnmounted) {
      downloadRefreshRequested = false
      flushPendingTaskProgress()
      const requestSequence = downloadEventSequence
      try {
        const result = await JmcomicService.getActiveDownloadProgress()
        if (progressUnmounted) return
        if (requestSequence !== downloadEventSequence) {
          downloadRefreshRequested = true
          continue
        }
        seedDownloadProgress(
          result.tasks.map((task) => ({
            ...task,
            albumTitle: '',
            chapterTitle: '',
            coverUrl: '',
            createdAt: 0,
          })),
        )
      } catch {
        if (requestSequence !== downloadEventSequence) {
          downloadRefreshRequested = true
          continue
        }
        // Web 调试或原生桥接未就绪时保留已收到的实时进度。
      }
    }
  })()

  try {
    await downloadRefreshPromise
  } finally {
    downloadRefreshPromise = null
    if (downloadRefreshRequested && !progressUnmounted) void refreshDownloadProgress()
  }
}

const refreshPdfProgress = async (): Promise<void> => {
  pdfRefreshRequested = true
  if (pdfRefreshPromise) return pdfRefreshPromise

  pdfRefreshPromise = (async () => {
    while (pdfRefreshRequested && !progressUnmounted) {
      pdfRefreshRequested = false
      flushPendingTaskProgress()
      const requestSequence = pdfEventSequence
      const statuses: ExportStatus[] = ['queued', 'running', 'cancelling']
      const tasks: ExportTaskRecord[] = []
      try {
        for (const status of statuses) {
          let cursor: string | undefined
          do {
            const result = await JmcomicService.getExportTasks({ status, cursor, limit: 100 })
            tasks.push(...result.tasks)
            cursor = result.nextCursor || undefined
          } while (cursor && !progressUnmounted)
        }
        if (progressUnmounted) return
        if (requestSequence !== pdfEventSequence) {
          pdfRefreshRequested = true
          continue
        }
        seedPdfProgress(tasks)
      } catch {
        if (requestSequence !== pdfEventSequence) {
          pdfRefreshRequested = true
          continue
        }
        // Web 调试或原生桥接未就绪时保留已收到的实时进度。
      }
    }
  })()

  try {
    await pdfRefreshPromise
  } finally {
    pdfRefreshPromise = null
    if (pdfRefreshRequested && !progressUnmounted) void refreshPdfProgress()
  }
}

const registerProgressListeners = async () => {
  await Promise.all([
    (async () => {
      try {
        const handle = await JmcomicService.addDownloadProgressListener(queueDownloadProgressEvent)
        if (progressUnmounted) void handle.remove()
        else downloadProgressHandle = handle
      } catch {
        // Web 调试或旧版本原生插件可能没有该监听器。
      }
    })(),
    (async () => {
      try {
        const handle = await JmcomicService.addExportProgressListener(queuePdfProgressEvent)
        if (progressUnmounted) void handle.remove()
        else pdfProgressHandle = handle
      } catch {
        // Web 调试或旧版本原生插件可能没有该监听器。
      }
    })(),
    (async () => {
      try {
        const handle = await JmcomicService.addStateInvalidatedListener?.(() => {
          downloadEventSequence++
          pdfEventSequence++
          void refreshDownloadProgress()
          void refreshPdfProgress()
        })
        if (!handle) return
        if (progressUnmounted) void handle.remove()
        else stateInvalidatedHandle = handle
      } catch {
        // Android 没有断线重连失效通知，保持原有行为。
      }
    })(),
  ])
}

const setupTaskProgress = async () => {
  await registerProgressListeners()
  if (progressUnmounted) return
  await Promise.all([refreshDownloadProgress(), refreshPdfProgress()])
}

const isWideMenuActive = computed(() => isWideMenu.value && !props.disabled)
const isMenuCollapsed = computed(() => isWideMenuActive.value && wideMenuCollapsed.value)
const isInteractive = computed(
  () =>
    !isWideMenu.value &&
    !props.disabled &&
    (leftMenuOpen.value || (isDragging.value && dragProgress.value > 0)),
)
const menuAriaHidden = computed(
  () => props.disabled || (!isWideMenuActive.value && !isInteractive.value),
)
const accountButtonLabel = computed(() =>
  isLoggedIn.value && userInfo.value
    ? `查看账号信息（${userInfo.value.username}）`
    : authStatus.value === 'retryable-error' || authStatus.value === 'state-check-error'
      ? savedProfile.value
        ? `重试登录（${savedProfile.value.username}）`
        : '重试登录'
      : savedProfile.value
        ? `查看登录状态（${savedProfile.value.username}）`
        : '查看账号信息',
)
const pendingProfile = computed(() =>
  !isLoggedIn.value && savedProfile.value && authStatus.value !== 'idle'
    ? savedProfile.value
    : null,
)
const currentProgress = computed(() =>
  isInteractive.value ? (isDragging.value ? dragProgress.value : leftMenuOpen.value ? 1 : 0) : 0,
)
const panelStyle = computed(() => ({
  transform: isWideMenuActive.value
    ? 'none'
    : `translate3d(${(currentProgress.value - 1) * 100}%, 0, 0)`,
  transition: isWideMenuActive.value
    ? 'none'
    : isDragging.value
      ? 'none'
      : `transform ${MAIN_MENU_TRANSITION_MS}ms cubic-bezier(0.22, 0.61, 0.36, 1)`,
}))
const backdropStyle = computed(() => ({
  opacity: isInteractive.value ? 0.32 : 0,
  transition: 'none',
}))

const getPanelWidth = () => panelRef.value?.offsetWidth || (window.innerWidth <= 340 ? 264 : 304)

const isBlockedTarget = (target: EventTarget | null) => {
  if (!(target instanceof Element)) return false
  return Boolean(
    target.closest(
      'input, textarea, select, ion-range, [contenteditable="true"], [data-menu-gesture-block], .sheet-backdrop, .panel-overlay, .picker-backdrop',
    ),
  )
}

const canStartGesture = (detail: { event: UIEvent }) => {
  if (isWideMenu.value) return false
  const menuIsOpen = leftMenuOpen.value
  if (!menuIsOpen && (props.disabled || !leftMenuGestureEnabled.value || rightMenuOpen.value)) {
    return false
  }
  if (
    !menuIsOpen &&
    document.querySelector(
      'ion-modal.show-modal, ion-alert.show-alert, ion-action-sheet.show-action-sheet',
    )
  ) {
    return false
  }
  return !isBlockedTarget(detail.event?.target)
}

const settleGesture = (wasOpen: boolean, velocityX: number) => {
  const shouldOpen =
    Math.abs(velocityX) >= 0.12 ? velocityX > 0 : dragProgress.value >= (wasOpen ? 0.82 : 0.18)

  if (shouldOpen) openLeftMenu()
  else closeLeftMenu()

  void nextTick(() => {
    isDragging.value = false
    dragProgress.value = shouldOpen ? 1 : 0
  })
}

const setupGesture = () => {
  gesture?.destroy()
  gesture = createGesture({
    el: document,
    gestureName: 'main-left-menu-swipe',
    gesturePriority: 30,
    threshold: 6,
    maxAngle: 30,
    direction: 'x',
    passive: true,
    disableScroll: true,
    canStart: canStartGesture,
    onStart: () => {
      isDragging.value = true
      dragProgress.value = leftMenuOpen.value ? 1 : 0
    },
    onMove: (detail) => {
      const startProgress = leftMenuOpen.value ? 1 : 0
      const progress = startProgress + detail.deltaX / getPanelWidth()
      dragProgress.value = Math.max(0, Math.min(1, progress))
    },
    onEnd: (detail) => {
      settleGesture(leftMenuOpen.value, detail.velocityX)
    },
  })
  gesture.enable(true)
}

const closeMenu = () => {
  closeLeftMenu()
}

const toggleWideMenu = () => {
  if (wideMenuCollapsed.value) expandWideMenu()
  else collapseWideMenu()
}

const updateContentAccessibility = (open: boolean) => {
  const content = document.getElementById(props.contentId)
  if (open) {
    previouslyFocused =
      document.activeElement instanceof HTMLElement ? document.activeElement : null
    content?.setAttribute('aria-hidden', 'true')
    content?.setAttribute('inert', '')
    void nextTick(() => panelRef.value?.focus({ preventScroll: true }))
    return
  }

  content?.removeAttribute('aria-hidden')
  content?.removeAttribute('inert')
  if (previouslyFocused?.isConnected) previouslyFocused.focus({ preventScroll: true })
  previouslyFocused = null
}

useBackButton(10, (processNextHandler) => {
  if (leftMenuOpen.value) closeMenu()
  else processNextHandler()
})

async function handleAccountClick() {
  isMenuNavigation.value = true
  closeMenu()
  if (isLoggedIn.value) {
    await router.push('/user')
    return
  }
  // 只有一次重试已经确认凭据不可用后，点击才进入登录页。
  if (authStatus.value === 'credentials-invalid' || authStatus.value === 'no-credentials') {
    await router.push('/login')
    return
  }
  if (authStatus.value === 'idle') {
    await router.push('/user')
    return
  }
  if (authStatus.value !== 'retryable-error' && authStatus.value !== 'state-check-error') return
  const result = await retryLogin()
  const retryStatus = authStatus.value as AuthStatus
  if (result === 'authenticated') {
    void showToast('登录状态已恢复', 'success')
  } else if (retryStatus === 'credentials-invalid') {
    void showToast('用户名或密码已失效，请重新登录', 'danger')
  } else if (retryStatus === 'no-credentials') {
    void showToast('没有可用的自动登录凭据', 'medium')
  } else if (retryStatus === 'state-check-error') {
    void showToast('检查登录状态失败，请稍后点击头像重试', 'danger')
  } else if (retryStatus === 'retryable-error') {
    void showToast('登录失败，请稍后点击头像重试', 'danger')
  }
}

function isActive(path: string) {
  return getTopPath(route.path) === getTopPath(path)
}

function getTopPath(path: string) {
  if (!path || path === '/') return '/'

  const first = path.split('/').filter(Boolean)[0]
  return first ? first : '/'
}

function handleMenuClick() {
  isMenuNavigation.value = true
  closeMenu()
}

watch([leftMenuOpen, isWideMenu, () => props.disabled], ([open, wide, disabled]) =>
  updateContentAccessibility(Boolean(open && !wide && !disabled)),
)
watch(isWideMenu, (wide) => {
  if (wide) closeLeftMenu()
})
watch(
  () => props.disabled,
  (disabled) => {
    if (disabled) closeMenu()
  },
)

onMounted(() => {
  progressUnmounted = false
  startWideMenuTracking()
  void setupTaskProgress()
  setupGesture()
})

onUnmounted(() => {
  progressUnmounted = true
  if (onlineRecoveryFailureTimer) clearTimeout(onlineRecoveryFailureTimer)
  onlineRecoveryFailureTimer = null
  clearDownloadTimer()
  clearPdfTimer()
  clearTaskProgressRenderTimer()
  void downloadProgressHandle?.remove()
  void pdfProgressHandle?.remove()
  void stateInvalidatedHandle?.remove()
  downloadProgressHandle = null
  pdfProgressHandle = null
  stateInvalidatedHandle = null
  downloadRefreshRequested = false
  pdfRefreshRequested = false
  downloadProgressTasks.value = new Map()
  pdfProgressTasks.value = new Map()
  downloadLatestEventSequences.clear()
  pdfLatestEvents.clear()
  pendingDownloadProgressEvents.clear()
  pendingPdfProgressEvents.clear()
  downloadEventSequence = 0
  pdfEventSequence = 0
  gesture?.destroy()
  stopWideMenuTracking()
  updateContentAccessibility(false)
})
</script>

<style scoped>
.main-menu {
  position: fixed;
  inset: 0;
  z-index: 1000;
  pointer-events: none;
}

.main-menu.interactive {
  pointer-events: auto;
}

.main-menu.wide-menu {
  position: relative;
  top: auto;
  right: auto;
  bottom: auto;
  left: auto;
  z-index: 1;
  flex: 0 0 304px;
  width: 304px;
  height: 100%;
  pointer-events: auto;
  transition:
    flex-basis 220ms cubic-bezier(0.22, 0.61, 0.36, 1),
    width 220ms cubic-bezier(0.22, 0.61, 0.36, 1);
}

.main-menu.wide-menu.wide-menu-collapsed {
  flex-basis: 80px;
  width: 80px;
}

.main-menu-backdrop {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  padding: 0;
  border: 0;
  background: var(--jq-backdrop-main-menu);
  will-change: opacity;
}

.main-menu-panel {
  position: absolute;
  top: 0;
  right: auto;
  bottom: 0;
  left: 0;
  width: 304px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background-color: var(--jq-surface-menu);
  background-image:
    radial-gradient(ellipse at 10% 8%, var(--jq-surface-menu-highlight), transparent 36%),
    radial-gradient(ellipse at 92% 42%, var(--jq-surface-menu-glow), transparent 43%),
    radial-gradient(ellipse at 18% 92%, var(--jq-surface-menu-highlight-soft), transparent 38%),
    linear-gradient(148deg, var(--jq-surface-menu) 0%, var(--jq-surface-menu-gradient-end) 48%, var(--jq-surface-menu) 100%);
  background-blend-mode: soft-light, normal, normal, normal;
  background-size: 100% 100%;
  box-shadow: 4px 0 16px var(--jq-shadow-menu);
  touch-action: pan-y;
  will-change: transform;
}

.main-menu.wide-menu .main-menu-panel {
  position: relative;
  top: auto;
  right: auto;
  bottom: auto;
  left: auto;
  width: 100%;
  height: 100%;
  transform: none;
  box-shadow: none;
  touch-action: pan-y;
}

.main-menu-panel:focus {
  outline: none;
}

@media (max-width: 340px) {
  .main-menu-panel {
    width: 264px;
  }
}

.menu-hero {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  border: 0;
  padding: 0;
  background: transparent;
  cursor: pointer;
}

.menu-hero-layout {
  position: relative;
  width: 100%;
  padding: calc(18px + var(--ion-safe-area-top)) 18px 14px;
  border: 0;
  background: transparent;
  display: flex;
  align-items: center;
  gap: 14px;
  cursor: pointer;
  text-align: left;
  font: inherit;
}

.menu-header-row {
  display: flex;
  align-items: flex-start;
}

.menu-hero-layout {
  flex: 1 1 auto;
  min-width: 0;
}

.menu-collapse-button {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  margin: calc(18px + var(--ion-safe-area-top)) 12px 0 0;
  padding: 0;
  border: 1px solid var(--jq-border-menu-control);
  border-radius: 13px;
  background: var(--jq-surface-menu-control);
  color: var(--jq-action-menu-collapse-text);
  font-size: 18px;
  box-shadow: -3px -2px 8px var(--jq-shadow-card-raised);
}

.menu-collapse-text {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.menu-collapse-button:focus-visible,
.menu-action-button:focus-visible,
.menu-hero:focus-visible,
.menu-item:focus-visible {
  outline: 3px solid var(--jq-focus-ring-menu);
  outline-offset: 2px;
}

.user-avatar {
  width: 60px;
  height: 60px;
  border-radius: 50%;
  object-fit: cover;
  border: 0.5px solid var(--jq-border-menu-avatar);
  flex-shrink: 0;
}

.user-avatar--pending {
  filter: grayscale(1);
  opacity: 0.56;
}

.user-avatar-placeholder {
  font-size: 48px;
  color: var(--jq-text-avatar-placeholder);
  flex-shrink: 0;
}

.menu-avatar-wrap {
  pointer-events: none;
  position: relative;
  display: flex;
  flex: 0 0 auto;
}

.auth-avatar-state {
  position: absolute;
  right: -2px;
  bottom: -2px;
  display: grid;
  place-items: center;
  width: 22px;
  height: 22px;
  border: 2px solid var(--jq-status-avatar-border);
  border-radius: 50%;
  background: var(--jq-status-avatar-unknown);
  color: var(--jq-text-on-badge);
}

.auth-avatar-state ion-spinner,
.auth-avatar-state ion-icon {
  width: 14px;
  height: 14px;
}

/* 让网络开关和签到入口共用一列，未登录时网络开关仍与头像垂直居中。 */
.menu-header-actions {
  display: flex;
  flex-direction: column;
  align-self: stretch;
  justify-content: center;
  gap: 4px;
  margin: calc(18px + var(--ion-safe-area-top)) 14px 14px 8px;
}

.menu-action-button {
  position: relative;
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: var(--jq-network-indicator-bg);
  font-size: 15px;
  cursor: pointer;
  box-shadow: inset 0 0 0 0.5px var(--jq-shadow-network-button);
}

.online-status-button {
  color: var(--jq-network-online-text);
}

.online-status-button--offline {
  color: var(--jq-network-offline-text);
}

.online-status-button--offline::after {
  position: absolute;
  width: 19px;
  height: 1.5px;
  border-radius: 0.75px;
  background: currentColor;
  content: '';
  transform: rotate(-45deg);
}

.online-status-button--failed {
  color: var(--jq-network-failed-text);
  opacity: 0.62;
}

.online-status-button--loading {
  color: var(--jq-network-pending-text);
}

.online-status-button ion-spinner {
  width: 16px;
  height: 16px;
}

.online-status-button--failed ion-icon {
  width: 16px;
  height: 16px;
  --ionicon-stroke-width: 40px;
}

.online-wifi-mark {
  display: block;
  width: 18px;
  height: 18px;
  color: currentColor;
}

.online-wifi-mark path {
  fill: none;
  stroke: currentColor;
  stroke-linecap: round;
  stroke-width: 1.5;
}

.online-wifi-mark circle {
  fill: currentColor;
}

.online-status-button:disabled {
  cursor: wait;
}

.hero-copy {
  position: relative;
  flex: 1;
  pointer-events: none;
  min-width: 0;
}

.hero-title {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--jq-text-title);
  font-size: 22px;
  font-weight: 700;
}

.hero-subtitle {
  margin-top: 5px;
  color: var(--jq-text-hero-subtitle);
  font-size: 12px;
}

.hero-level {
  display: flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
}

.hero-level-name {
  overflow: hidden;
  text-overflow: ellipsis;
}

.menu-header {
  --background: transparent;
  background: transparent;
}

.main-menu.wide-menu.wide-menu-collapsed .menu-header-row {
  flex-direction: column;
  align-items: stretch;
}

.main-menu.wide-menu.wide-menu-collapsed .menu-hero-layout {
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  gap: 4px;
  padding: calc(14px + var(--ion-safe-area-top)) 4px 8px;
  text-align: center;
}

.main-menu.wide-menu.wide-menu-collapsed .user-avatar {
  width: 42px;
  height: 42px;
}

.main-menu.wide-menu.wide-menu-collapsed .user-avatar-placeholder {
  font-size: 38px;
}

.main-menu.wide-menu.wide-menu-collapsed .hero-copy {
  display: none;
}

.main-menu.wide-menu.wide-menu-collapsed .menu-header-actions {
  align-self: center;
  gap: 8px;
  margin: 0 auto 8px;
}

.main-menu.wide-menu.wide-menu-collapsed .menu-collapse-button {
  align-self: center;
  margin: 0 auto 10px;
}

.menu-content {
  --background: transparent;
  flex: 1;
  min-height: 0;
}

.menu-list {
  --ion-item-background: transparent;
  padding: 14px 14px 0;
  background: transparent !important;
}

.main-menu.wide-menu.wide-menu-collapsed .menu-list {
  padding: 8px 6px 0;
}

.menu-item {
  position: relative;
  overflow: hidden;
  --background: var(--jq-surface-menu-item);
  --border-radius: 20px;
  --padding-start: 14px;
  --inner-padding-end: 14px;
  --min-height: 64px;
  margin-bottom: 10px;
  border: 1px solid var(--jq-border-option);
  border-radius: 20px;
  box-shadow: -6px -4px 12px var(--jq-shadow-control);
}

.main-menu.wide-menu.wide-menu-collapsed .menu-item {
  --padding-start: 6px;
  --inner-padding-end: 6px;
  --min-height: 58px;
  margin-bottom: 8px;
  border-radius: 16px;
}

.main-menu.wide-menu.wide-menu-collapsed .menu-icon {
  margin-right: 6px;
  font-size: 17px;
}

.main-menu.wide-menu.wide-menu-collapsed .item-title {
  font-size: 12px;
}

.main-menu.wide-menu.wide-menu-collapsed .item-subtitle {
  display: none;
}

.main-menu.wide-menu.wide-menu-collapsed .task-progress-copy {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.task-progress-background {
  position: absolute;
  inset: 0;
  z-index: 0;
  margin: 0;
  overflow: hidden;
  border-radius: inherit;
  pointer-events: none;
}

.task-progress-band {
  position: absolute;
  left: 0;
  width: 100%;
  min-width: 0;
  overflow: hidden;
  transform: translate3d(calc(var(--task-progress) - 100%), 0, 0);
  will-change: transform;
  transition:
    top 220ms ease,
    transform 180ms ease,
    height 220ms ease,
    opacity 180ms ease;
}

.task-progress-band::after {
  position: absolute;
  top: 0;
  bottom: 0;
  left: calc(100% - var(--task-progress));
  width: 100%;
  background-image: linear-gradient(
    90deg,
    transparent 0%,
    var(--jq-progress-sheen-edge) 20%,
    var(--jq-progress-sheen-center) 50%,
    var(--jq-progress-sheen-edge) 80%,
    transparent 100%
  );
  background-position: left;
  background-repeat: no-repeat;
  background-size: 34px 100%;
  content: '';
  opacity: 0;
  pointer-events: none;
}

.main-menu.interactive .task-progress-band::after {
  animation: task-progress-glint 1.65s ease-in-out infinite;
}

@keyframes task-progress-glint {
  0% {
    transform: translate3d(-34px, 0, 0);
    opacity: 0;
  }

  8% {
    opacity: 1;
  }

  68% {
    transform: translate3d(var(--task-progress), 0, 0);
    opacity: 1;
  }

  76%,
  100% {
    transform: translate3d(var(--task-progress), 0, 0);
    opacity: 0;
  }
}

.download-progress-band {
  background: var(--jq-progress-download-band);
}

.pdf-progress-band {
  background: var(--jq-progress-pdf-band);
}

.download-menu-label,
.download-menu-item > .menu-icon,
.task-progress-copy {
  position: relative;
  z-index: 1;
}

.download-menu-label {
  min-width: 0;
}

.task-progress-copy {
  flex: 0 0 auto;
  min-width: 54px;
  margin-left: 8px;
  color: var(--jq-text-progress-caption);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  line-height: 1.4;
  text-align: right;
  white-space: nowrap;
}

.task-progress-row {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
  min-height: 15px;
}

.task-progress-spinner {
  width: 12px;
  height: 12px;
  color: currentColor;
}

.task-progress-sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.menu-item.selected {
  --background: linear-gradient(145deg, var(--jq-action-menu-selected-start), var(--jq-action-gradient-active-end));
  border-color: transparent;
  box-shadow: -6px -4px 16px var(--jq-shadow-menu-selected);
  color: var(--jq-action-primary-text);
}

.menu-icon {
  font-size: 18px;
  margin-right: 12px;
  flex-shrink: 0;
  color: var(--jq-action-emphasis-text);
}

.menu-item.selected .menu-icon {
  color: var(--jq-action-primary-text);
}

.item-title {
  font-size: 14px;
  font-weight: 700;
}

.item-subtitle {
  margin-top: 3px;
  color: var(--jq-text-menu-caption);
  font-size: 11px;
}

.menu-item.selected .item-subtitle {
  color: var(--jq-text-menu-selected-caption);
}

@media (prefers-reduced-motion: reduce) {
  .main-menu.wide-menu {
    transition: none;
  }

  .task-progress-band {
    transition: none;
  }

  .main-menu.interactive .task-progress-band::after {
    animation: none;
  }
}
</style>
