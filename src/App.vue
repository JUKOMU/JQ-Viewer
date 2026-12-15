<template>
  <ion-app>
    <div class="app-shell">
      <MainMenu content-id="main-content" :disabled="mainMenuDisabled"></MainMenu>
      <div id="main-content" class="ion-page-container">
        <DesktopRouteTrail
          v-if="showDesktopRouteTrail"
          :route-stack="routeStack"
          :current-path="route.fullPath"
          @navigate="navigateFromDesktopRouteTrail"
        />
        <div class="page-view-container">
          <router-view v-slot="{ Component }">
            <transition :name="transitionName" mode="out-in" @after-enter="onAfterEnter">
              <keep-alive :include="keepAliveNames" :exclude="keepAliveExclude">
                <component :is="Component" :key="localReaderKey" />
              </keep-alive>
            </transition>
          </router-view>
        </div>
      </div>
      <RouteSwitchButton />
      <DailyCheckInPanel />
    </div>
  </ion-app>
</template>

<script setup lang="ts">
defineOptions({ name: 'App' })

import { IonApp } from '@ionic/vue'
import type { ListenerHandle } from '@/runtime/BackendEvents'
import { computed, nextTick, onBeforeUnmount, onMounted, provide, readonly, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import MainMenu from '@/components/menu/MainMenu.vue'
import { useSideMenuState } from '@/composables/useSideMenuState'
import { useAuth } from '@/composables/useAuth'
import { dailyCheckInKey, useDailyCheckIn } from '@/composables/useDailyCheckIn'
import DailyCheckInPanel from '@/components/account/DailyCheckInPanel.vue'
import { initSettings } from '@/services/SettingsService'
import { disposeNetworkProbeStore, initNetworkProbeStore } from '@/composables/networkProbeStore'
import { JmcomicService, showToast } from '@/services/JmcomicService'
import { UpdateService } from '@/services/UpdateService'
import { presentUpdatePrompt } from '@/services/UpdatePromptService'
import type { ClientStateSnapshot, UpdateManifest } from '@/services/JmcomicTypes'
import { useDesktopBackButton } from '@/composables/useDesktopBackButton'
import DesktopRouteTrail from '@/components/common/DesktopRouteTrail.vue'
import RouteSwitchButton from '@/components/common/RouteSwitchButton.vue'
import { useApiRoute } from '@/composables/useApiRoute'
import { truncateDesktopRouteStack, updateDesktopRouteStack } from '@/utils/desktopRouteTrail'
import { normalizeRuntimeError } from '@/runtime/errors'
import { useReaderSnapshotCover } from '@/composables/useReaderSnapshotCover'
import { readerResumeKey, type ReaderRouteSnapshot } from '@/composables/readerResume'
import {
  createReaderMetadataUpdaterKey,
  readerMetadataObjectKey,
  type ReaderMetadataPatch,
} from '@/composables/useReaderSnapshotMetadata'

useDesktopBackButton()

const { isMenuNavigation, isWideMenu } = useSideMenuState()
const auth = useAuth()
provide(dailyCheckInKey, useDailyCheckIn(computed(() => auth.userInfo.value?.uid)))

const route = useRoute()
const router = useRouter()
const apiRoute = useApiRoute()

// 同格式文件或章节范围切换时重建阅读器，重新取得对应文件和快照信息。
const localReaderKey = computed(() =>
  route.path === '/pdf-reader' || route.path === '/cbz-reader'
    ? readerMetadataObjectKey(route)
    : undefined,
)

const routeStack = ref<string[]>([])
const isBack = ref(false)
const keepAliveExclude = ref<string[]>([])
let initialReaderRestorePending = true
let pendingHistoryNavigation: 'back' | 'forward' | null = null
let pendingTrailTargetIndex: number | null = null

const READER_ROUTE_RESTORE_KEY = 'jq_reader_route_restore'
const READER_ROUTE_RESTORE_TTL_MS = 2 * 60 * 1000

const pendingReaderResume = ref<ReaderRouteSnapshot | null>(null)

let pendingReaderFromPath = ''
let pendingReaderMetadata: {
  route: typeof router.currentRoute.value
  metadata: ReaderMetadataPatch
} | null = null

const isReaderRoutePath = (path: string) =>
  path === '/pdf-reader' || path === '/cbz-reader' || /^\/album\/[^/]+\/read\/[^/]+$/.test(path)

const mainMenuDisabled = computed(
  () => isReaderRoutePath(route.path) || (!isWideMenu.value && route.meta.menu !== true),
)
const showDesktopRouteTrail = computed(
  () => import.meta.env.MODE === 'desktop' && isWideMenu.value && !mainMenuDisabled.value,
)

const navigateFromDesktopRouteTrail = (payload: { path: string; trailIndex: number }) => {
  pendingTrailTargetIndex = payload.trailIndex
  if (payload.path === route.fullPath) {
    isBack.value = true
    routeStack.value = truncateDesktopRouteStack(
      routeStack.value,
      route.fullPath,
      payload.trailIndex,
    )
    pendingTrailTargetIndex = null
    return
  }
  void router.push(payload.path)
}

const clearReaderRoute = () => {
  snapshotCover.cancel()
  localStorage.removeItem(READER_ROUTE_RESTORE_KEY)
  pendingReaderMetadata = null
}

const readReaderSnapshotRaw = (): Partial<ReaderRouteSnapshot> | null => {
  try {
    const raw = localStorage.getItem(READER_ROUTE_RESTORE_KEY)
    if (!raw) return null
    return JSON.parse(raw) as Partial<ReaderRouteSnapshot>
  } catch {
    return null
  }
}

const readReaderSnapshot = (): ReaderRouteSnapshot | null => {
  const snapshot = readReaderSnapshotRaw()
  if (!snapshot?.fullPath || !snapshot.savedAt) {
    clearReaderRoute()
    return null
  }
  if (Date.now() - snapshot.savedAt > READER_ROUTE_RESTORE_TTL_MS) {
    clearReaderRoute()
    return null
  }
  return snapshot as ReaderRouteSnapshot
}

const snapshotCover = useReaderSnapshotCover((objectKey, coverUrl, coverDataUrl) => {
  const active = router.currentRoute.value
  if (readerMetadataObjectKey(active) !== objectKey) return
  const snapshot = readReaderSnapshotRaw()
  if (snapshot?.fullPath !== active.fullPath || snapshot.coverUrl !== coverUrl) return
  localStorage.setItem(READER_ROUTE_RESTORE_KEY, JSON.stringify({ ...snapshot, coverDataUrl }))
})

const saveReaderRoute = (fullPath: string, fromPath?: string) => {
  const existing = readReaderSnapshotRaw()
  const target = router.resolve(fullPath)
  const objectKey = readerMetadataObjectKey(target)
  const previous = existing?.fullPath ? router.resolve(existing.fullPath) : null
  const sameReader = previous && readerMetadataObjectKey(previous) === objectKey
  const routePage = Number(target.query.page)
  const initialPage = Number.isSafeInteger(routePage) && routePage > 0 ? routePage : 0
  const metadata =
    pendingReaderMetadata?.route === router.currentRoute.value
      ? pendingReaderMetadata.metadata
      : undefined
  const sameRouteCover = sameReader && previous.query.coverUrl === target.query.coverUrl
  const coverUrl =
    metadata?.coverUrl ||
    (sameRouteCover && existing?.coverUrl) ||
    (target.query.coverUrl as string) ||
    undefined
  const snapshot: ReaderRouteSnapshot = {
    fullPath,
    fromPath: fromPath ?? existing?.fromPath ?? '',
    currentPage: (sameReader ? existing?.currentPage : undefined) ?? initialPage,
    savedAt: Date.now(),
    title:
      metadata?.title ||
      (sameReader && existing?.title) ||
      (target.query.title as string) ||
      undefined,
    coverUrl,
    coverDataUrl:
      sameReader && existing?.coverUrl === coverUrl ? existing?.coverDataUrl : undefined,
  }
  localStorage.setItem(READER_ROUTE_RESTORE_KEY, JSON.stringify(snapshot))
  const thumbnailUrl =
    pendingReaderMetadata && readerMetadataObjectKey(pendingReaderMetadata.route) === objectKey
      ? pendingReaderMetadata.metadata.thumbnailUrl
      : undefined
  snapshotCover.sync(objectKey, coverUrl, thumbnailUrl, snapshot.coverDataUrl)
}

const refreshReaderSavedAt = () => {
  try {
    const raw = localStorage.getItem(READER_ROUTE_RESTORE_KEY)
    if (!raw) return
    const snapshot = JSON.parse(raw)
    snapshot.savedAt = Date.now()
    localStorage.setItem(READER_ROUTE_RESTORE_KEY, JSON.stringify(snapshot))
  } catch {
    /* 忽略 */
  }
}

document.addEventListener('pagehide', refreshReaderSavedAt)

const HEARTBEAT_MS = 60_000
const heartbeatTimer = setInterval(refreshReaderSavedAt, HEARTBEAT_MS)

const buildReaderPathWithPage = (fullPath: string, currentPage: number): string => {
  if (currentPage <= 0) return fullPath
  const [path, queryString] = fullPath.split('?')
  const params = new URLSearchParams(queryString || '')
  params.set('page', String(currentPage))
  return `${path}?${params.toString()}`
}

provide(readerResumeKey, {
  snapshot: readonly(pendingReaderResume),
  dismiss: () => {
    pendingReaderResume.value = null
  },
  resume: async () => {
    const snapshot = pendingReaderResume.value!
    const targetPath = buildReaderPathWithPage(snapshot.fullPath, snapshot.currentPage)
    try {
      if (snapshot.fromPath) await router.replace(snapshot.fromPath)
      // 来源页导航会清理快照，进入阅读器前还原，让既有写入保留页码和封面。
      localStorage.setItem(READER_ROUTE_RESTORE_KEY, JSON.stringify(snapshot))
      const failure = snapshot.fromPath
        ? await router.push(targetPath)
        : await router.replace(targetPath)
      if (failure) clearReaderRoute()
    } catch (error) {
      clearReaderRoute()
      showToast(
        `继续阅读失败：${normalizeRuntimeError(error, '无法打开阅读内容').message}`,
        'danger',
      )
      await router.replace('/home')
    }
  },
})

const updateReaderCurrentPage = (page: number) => {
  try {
    const raw = localStorage.getItem(READER_ROUTE_RESTORE_KEY)
    if (!raw) return
    const snapshot = JSON.parse(raw) as ReaderRouteSnapshot
    if (!snapshot.fullPath) return
    snapshot.currentPage = page
    localStorage.setItem(READER_ROUTE_RESTORE_KEY, JSON.stringify(snapshot))
  } catch {
    /* 忽略解析错误 */
  }
}

provide('updateReaderCurrentPage', updateReaderCurrentPage)

provide(createReaderMetadataUpdaterKey, () => {
  const readerRoute = router.currentRoute.value
  return (metadata) => {
    // 路由对象随导航更换，退出后再次进入同一章节也会使旧请求失效。
    if (router.currentRoute.value !== readerRoute) return false
    pendingReaderMetadata = {
      route: readerRoute,
      metadata: {
        ...(pendingReaderMetadata?.route === readerRoute ? pendingReaderMetadata.metadata : {}),
        ...metadata,
      },
    }
    // 冷启动先暂存，待对应快照创建时一并写入。
    if (initialReaderRestorePending) return true
    saveReaderRoute(readerRoute.fullPath)
    return true
  }
})

const removeHistoryListener = router.options.history.listen((_to, _from, info) => {
  pendingHistoryNavigation =
    info.direction === 'back' || info.direction === 'forward' ? info.direction : null
})

const syncReaderRouteSnapshot = (path: string, fullPath: string) => {
  if (isReaderRoutePath(path)) {
    saveReaderRoute(fullPath, pendingReaderFromPath || undefined)
    pendingReaderFromPath = ''
    pendingReaderResume.value = null
    return
  }
  clearReaderRoute()
}

router.beforeEach((to, from) => {
  isMenuNavigation.value = false
  const historyNavigation = pendingHistoryNavigation
  const trailTargetIndex = pendingTrailTargetIndex
  pendingHistoryNavigation = null
  pendingTrailTargetIndex = null

  if (historyNavigation === 'back' || trailTargetIndex !== null) {
    isBack.value = true
    routeStack.value =
      trailTargetIndex !== null
        ? truncateDesktopRouteStack(routeStack.value, from.fullPath, trailTargetIndex)
        : updateDesktopRouteStack(routeStack.value, from.fullPath, to.fullPath, 'back')
  } else {
    isBack.value = false
    routeStack.value = updateDesktopRouteStack(
      routeStack.value,
      from.fullPath,
      to.fullPath,
      'forward',
    )

    // 前进导航：从 keepAlive 缓存排除，强制组件重建还原初始状态
    const name = to.name
    if (name && typeof name === 'string') {
      keepAliveExclude.value.push(name)
      nextTick(() => {
        keepAliveExclude.value = keepAliveExclude.value.filter((n) => n !== name)
      })
    }
  }

  // 记录进入阅读器前的来源页面（仅当从非阅读器页面进入时，避免章节间切换覆盖）
  if (isReaderRoutePath(to.path) && from.fullPath && !isReaderRoutePath(from.path)) {
    pendingReaderFromPath = from.fullPath
  } else if (!isReaderRoutePath(to.path)) {
    pendingReaderFromPath = ''
  }
})

router.afterEach((to, _from, failure) => {
  if (initialReaderRestorePending || failure) return
  syncReaderRouteSnapshot(to.path, to.fullPath)
})

const transitionName = computed(() => (isBack.value ? 'page-slide-back' : 'page-slide-forward'))

const onAfterEnter = (el: Element) => {
  const ht = el as HTMLElement
  ht.style.removeProperty('transform')
  ht.style.removeProperty('opacity')
}

const keepAliveNames = computed(() =>
  router
    .getRoutes()
    .filter((r) => r.meta?.keepAlive)
    .map((r) => String(r.name ?? ''))
    .filter(Boolean),
)

let activeToast: Awaited<ReturnType<typeof showToast>> | null = null
let clientStateHandle: ListenerHandle | null = null
let clientStatePollTimer: ReturnType<typeof setTimeout> | null = null
let clientStateObservationGeneration = 0
let launchRouteHandle: ListenerHandle | null = null
let networkRecoveryHandle: ListenerHandle | null = null
let launchRouteDrain: Promise<void> = Promise.resolve()
let launchRouteNavigationVersion = 0

const isSafeLaunchRoute = (value?: string): value is string =>
  !!value && value.startsWith('/') && !value.startsWith('//')

const navigateToLaunchRoute = async (target?: string, replace = false) => {
  if (!isSafeLaunchRoute(target)) return false
  if (router.currentRoute.value.fullPath === target) return true
  try {
    if (replace) {
      await router.replace(target)
    } else {
      await router.push(target)
    }
    return true
  } catch {
    return false
  }
}

const queueLaunchRouteDrain = (replaceFirst = false) => {
  const next = launchRouteDrain
    .catch(() => undefined)
    .then(async () => {
      let replace = replaceFirst
      let launch = await JmcomicService.consumeLaunchRoute()
      while (launch.route) {
        if (isSafeLaunchRoute(launch.route)) {
          if (await navigateToLaunchRoute(launch.route, replace)) {
            launchRouteNavigationVersion += 1
          }
          replace = false
        }
        launch = await JmcomicService.consumeLaunchRoute()
      }
    })
  launchRouteDrain = next
  return next
}

async function showStartupUpdatePrompt(update: UpdateManifest) {
  const confirmed = await presentUpdatePrompt(update, {
    cancelText: '稍后',
    confirmText: '查看更新',
  })
  if (confirmed) {
    await router.push('/about')
  }
}

onMounted(async () => {
  const launchRouteVersion = launchRouteNavigationVersion
  try {
    await queueLaunchRouteDrain(true)
  } catch {
    /* Web 调试时忽略 */
  }

  try {
    launchRouteHandle = await JmcomicService.addLaunchRouteListener(() => {
      void queueLaunchRouteDrain().catch(() => undefined)
    })
    await queueLaunchRouteDrain()
  } catch {
    /* Web 调试时忽略 */
  }

  const launchRouteHandled = launchRouteNavigationVersion > launchRouteVersion
  if (!launchRouteHandled && (route.path === '/' || route.path === '/home')) {
    // 先交给首页，再由下面的路由同步清理旧快照；提示不随心跳续期。
    pendingReaderResume.value = readReaderSnapshot()
  }
  initialReaderRestorePending = false
  syncReaderRouteSnapshot(route.path, route.fullPath)

  // 初始化网络探活事件 store（模块级，持续记录启动以来全部事件）
  initNetworkProbeStore()
  await initSettings()

  const observationGeneration = ++clientStateObservationGeneration
  let latestClientStateTimestamp = -Infinity
  let authGeneration = 0
  let authState: 'idle' | 'running' | 'complete' = 'idle'
  let networkRecoveryPending = false
  let recoveringAuth = false
  const handleClientState = async (state: ClientStateSnapshot) => {
    if (state.timestamp < latestClientStateTimestamp) return
    latestClientStateTimestamp = state.timestamp

    if (state.state === 'initializing') {
      authGeneration++
      authState = 'idle'
      if (!networkRecoveryPending && !activeToast) {
        activeToast = await showToast('正在初始化客户端', 'medium')
      }
      return
    }

    if (activeToast) {
      await activeToast.dismiss()
      activeToast = null
    }
    if (state.state !== 'ready') {
      authGeneration++
      authState = 'idle'
      return
    }
    if (authState !== 'idle') return

    authState = 'running'
    const currentAuthGeneration = ++authGeneration
    const authTimestamp = state.timestamp
    const canCommitAuth = () =>
      observationGeneration === clientStateObservationGeneration &&
      currentAuthGeneration === authGeneration &&
      latestClientStateTimestamp === authTimestamp
    const recovering = networkRecoveryPending
    networkRecoveryPending = false
    recoveringAuth = recovering
    if (!recovering) showToast('客户端初始化完成', 'success')
    const loginToast = await showToast(
      recovering ? '正在恢复登录状态' : '正在恢复登录状态',
      'medium',
    )
    if (!canCommitAuth()) {
      await loginToast?.dismiss()
      recoveringAuth = false
      return
    }
    activeToast = loginToast
    let result: Awaited<ReturnType<typeof auth.initAuth>>
    try {
      await apiRoute.applySavedPreference()
      result = recovering
        ? await auth.reauthenticate(canCommitAuth)
        : await auth.initAuth(canCommitAuth)
      await apiRoute.refresh().catch(() => undefined)
    } catch (error) {
      showToast(
        `线路设置应用失败：${normalizeRuntimeError(error, '无法应用线路').message}`,
        'danger',
      )
      result = 'retryable-error'
    }
    await loginToast?.dismiss()
    if (activeToast === loginToast) activeToast = null
    recoveringAuth = false
    if (!canCommitAuth()) return
    authState = result === 'retryable-error' ? 'idle' : 'complete'
    if (result === 'authenticated') {
      showToast(recovering ? '登录状态已恢复' : '登录成功', 'success')
    }
    if (recovering && result === 'retryable-error') {
      showToast('网络恢复后登录失败，请稍后重试', 'danger')
    }
    if (import.meta.env.MODE === 'desktop' && networkRecoveryPending && authState === 'complete') {
      void recoverDesktopNetwork()
    }
  }

  const recoverDesktopNetwork = async () => {
    if (authState === 'running') {
      if (!recoveringAuth) networkRecoveryPending = true
      return
    }
    networkRecoveryPending = false
    authState = 'running'
    recoveringAuth = true
    const currentGeneration = ++authGeneration
    let recoverAgain = false
    const canCommit = () =>
      observationGeneration === clientStateObservationGeneration &&
      currentGeneration === authGeneration
    try {
      await apiRoute.applySavedPreference()
      const result = await auth.reauthenticate(canCommit)
      if (result === 'authenticated') {
        showToast('登录状态已恢复', 'success')
      } else if (result === 'retryable-error') {
        showToast('网络恢复后登录失败，请稍后重试', 'danger')
      }
      await apiRoute.refresh().catch(() => undefined)
    } catch (error) {
      showToast(`网络恢复失败：${normalizeRuntimeError(error, '线路恢复失败').message}`, 'danger')
    } finally {
      recoveringAuth = false
      if (canCommit()) {
        authState = 'complete'
        recoverAgain = networkRecoveryPending
      }
    }
    if (recoverAgain) void recoverDesktopNetwork()
  }

  try {
    networkRecoveryHandle = await JmcomicService.addNetworkProbeListener((event) => {
      if (event.phase === 'route_auth_started') {
        void showToast('线路切换后正在恢复登录', 'medium')
        return
      }
      if (event.phase === 'route_auth_succeeded') {
        void showToast('线路切换后登录已恢复', 'success')
        return
      }
      if (event.phase === 'route_auth_failed') {
        void showToast('线路已切换，但登录恢复失败，请稍后重试', 'danger')
        return
      }
      if (event.phase === 'network_changed' || event.phase === 'network_lost') {
        networkRecoveryPending = true
        if (event.phase === 'network_changed') {
          void showToast('网络已切换，正在检查连接', 'medium')
        } else {
          void showToast('网络已断开', 'danger')
        }
      }
      if (import.meta.env.MODE === 'desktop' && event.phase === 'network_restored') {
        void showToast(
          event.allDeadFallback ? '网络已恢复，但线路暂不可用' : '网络已恢复，正在恢复服务',
          event.allDeadFallback ? 'danger' : 'medium',
        )
        void recoverDesktopNetwork()
      } else if (
        import.meta.env.MODE !== 'desktop' &&
        event.phase === 'network_restored' &&
        authState === 'idle'
      ) {
        void showToast(
          event.allDeadFallback ? '网络已恢复，但线路暂不可用' : '网络已恢复，正在恢复服务',
          event.allDeadFallback ? 'danger' : 'medium',
        )
        networkRecoveryPending = true
        void JmcomicService.getClientState()
          .then((state) => handleClientState(state))
          .catch(() => undefined)
      }
    })
  } catch {
    // 客户端状态变化仍可在移动端触发恢复流程。
  }

  let subscribed = false
  try {
    clientStateHandle = await JmcomicService.addClientStateListener((state) => {
      void handleClientState(state)
    })
    subscribed = true
  } catch {
    // 监听注册失败时由下方有限轮询继续观察初始化恢复。
  }
  let initialClientState: ClientStateSnapshot | null = null
  try {
    initialClientState = await JmcomicService.getClientState()
    await handleClientState(initialClientState)
  } catch {
    // 桥接失败不阻塞本地能力和页面挂载。
  }
  if (!subscribed && initialClientState?.state !== 'ready') {
    const delays = [250, 500, 1_000, 2_000, 4_000, 8_000]
    const poll = (index: number) => {
      if (index >= delays.length || observationGeneration !== clientStateObservationGeneration) {
        return
      }
      clientStatePollTimer = setTimeout(async () => {
        clientStatePollTimer = null
        if (observationGeneration !== clientStateObservationGeneration) return
        try {
          const state = await JmcomicService.getClientState()
          await handleClientState(state)
          if (state.state === 'ready') return
        } catch {
          // 下一次退避继续读取。
        }
        poll(index + 1)
      }, delays[index])
    }
    poll(0)
  }

  // 应用更新与 JMComic 客户端初始化相互独立。
  void (async () => {
    try {
      const result = await UpdateService.check()
      if (result.updateAvailable) {
        await UpdateService.runPrompt(() => showStartupUpdatePrompt(result.manifest))
      }
    } catch {
      // 静默忽略网络错误
    }
  })()
})

onBeforeUnmount(() => {
  snapshotCover.cancel()
  removeHistoryListener()
  clientStateObservationGeneration++
  if (clientStatePollTimer) clearTimeout(clientStatePollTimer)
  clientStatePollTimer = null
  clearInterval(heartbeatTimer)
  activeToast?.dismiss()
  activeToast = null
  clientStateHandle?.remove()
  clientStateHandle = null
  networkRecoveryHandle?.remove()
  networkRecoveryHandle = null
  launchRouteHandle?.remove()
  launchRouteHandle = null
  void disposeNetworkProbeStore()
})
</script>

<style>
.app-shell {
  position: relative;
  display: flex;
  flex: 1 1 auto;
  width: 100%;
  height: 100%;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.ion-page-container {
  position: relative;
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  width: auto;
  height: auto;
  min-width: 0;
  min-height: 0;
  contain: layout size style;
  container-type: inline-size;
  z-index: 0;
  overflow: hidden;
}

.page-view-container {
  position: relative;
  flex: 1 1 auto;
  width: 100%;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

@media (min-width: 1264px) {
  .ion-page-container .ion-page .desktop-page-content,
  .ion-page ion-header.ion-no-border ion-toolbar.desktop-page-content {
    --desktop-page-min-gap: 24px;
    --desktop-page-offset: clamp(150px, 15cqw, 300px);
    box-sizing: border-box;
    width: min(var(--desktop-page-max-width, 960px), calc(100% - var(--desktop-page-min-gap) * 2));
    margin-left: max(
      var(--desktop-page-min-gap),
      min(var(--desktop-page-offset), calc((100% - var(--desktop-page-max-width, 960px)) / 2))
    );
    margin-right: auto;
  }

  .ion-page-container .ion-page .multi-select-overlay--flush .multi-select-info,
  .ion-page-container .ion-page .multi-select-overlay--flush .multi-select-actions {
    padding-right: 0;
    padding-left: 0;
  }
}

/* 页面过渡动画 */
.page-slide-forward-enter-active,
.page-slide-forward-leave-active,
.page-slide-back-enter-active,
.page-slide-back-leave-active {
  transition:
    transform 0.22s cubic-bezier(0.22, 0, 0, 1),
    opacity 0.22s cubic-bezier(0.22, 0, 0, 1);
}

/* 前进：页面从右滑入，旧页向左退出 */
.page-slide-forward-enter-from {
  transform: translateX(36px);
  opacity: 0;
}

.page-slide-forward-leave-to {
  transform: translateX(-24px);
  opacity: 0;
}

/* 后退：页面从左滑入，旧页向右退出 */
.page-slide-back-enter-from {
  transform: translateX(-24px);
  opacity: 0;
}

.page-slide-back-leave-to {
  transform: translateX(36px);
  opacity: 0;
}
</style>
