/**
 * 模块级网络探活事件 store —— 应用启动时初始化一次，持续记录自启动以来的全部事件。
 * 页面切换不丢失，NetworkStatusPage 等组件只读。
 */
import { computed, ref } from 'vue'
import { JmcomicService } from '@/services/JmcomicService'
import { refreshImageRouteSettings, SettingsStore } from '@/services/SettingsService'
import type { ClientStateSnapshot, DomainState, NetworkProbeEvent } from '@/services/JmcomicTypes'
import type { JmcomicListenerHandle } from '@/services/jmcomic/JmcomicClient'
import { normalizeRuntimeError } from '@/runtime/errors'

interface LogEntry {
  phase: string
  message: string
  timestamp: number
}

const domains = ref<DomainState[]>([])
const measuring = ref(false)
const measuringDomain = ref('')
const clientState = ref<ClientStateSnapshot>({ state: 'initializing', timestamp: 0 })
const allDeadFallback = ref(false)
const events = ref<LogEntry[]>([])
const loading = ref(false)
const snapshotErrorMessage = ref('')
const listenerErrorMessage = ref('')
const probeErrorMessage = ref('')
const errorMessage = computed(
  () => listenerErrorMessage.value || probeErrorMessage.value || snapshotErrorMessage.value,
)

const LISTENER_RETRY_DELAY_MS = 1_000
const MAX_LISTENER_RETRIES = 2

let initiated = false
let generation = 0
let latestClientStateTimestamp = -Infinity
let refreshSequence = 0
let listenerRetryCount = 0
let listenerRetryTimer: ReturnType<typeof setTimeout> | null = null
let probeHandle: JmcomicListenerHandle | null = null
let invalidationHandle: JmcomicListenerHandle | null = null
let clientStateHandle: JmcomicListenerHandle | null = null

function syncImageRoute() {
  void refreshImageRouteSettings().catch((error) => console.warn('刷新图片线路设置失败', error))
}

export async function refreshDomainStates() {
  if (clientState.value.state !== 'ready') {
    refreshSequence++
    loading.value = false
    domains.value = []
    allDeadFallback.value = false
    snapshotErrorMessage.value = ''
    return
  }
  const sequence = ++refreshSequence
  loading.value = true
  try {
    const state = await JmcomicService.getDomainStates()
    if (sequence !== refreshSequence) return
    domains.value = state.domains
    allDeadFallback.value = state.allDeadFallback
    snapshotErrorMessage.value = ''
    probeErrorMessage.value = ''
  } catch (error) {
    if (sequence !== refreshSequence) return
    snapshotErrorMessage.value = normalizeRuntimeError(error, '获取域名状态失败').message
  } finally {
    if (sequence === refreshSequence) loading.value = false
  }
}

/** 两个线路入口共享同一轮测速，手动单测仅替换所选域名。 */
async function measureChapters(domain?: string, fallbackDomains: DomainState[] = []) {
  if (measuring.value || measuringDomain.value) return
  measuring.value = !domain
  measuringDomain.value = domain ?? ''
  const currentGeneration = generation
  const sequence = refreshSequence
  try {
    const results = domain
      ? [await JmcomicService.measureDomainLatency(domain)]
      : (await JmcomicService.measureLatency()).results
    if (generation !== currentGeneration) return
    if (sequence !== refreshSequence) {
      // 后台探活或客户端变化与测速重叠时，读取后端已发布的最新快照。
      await refreshDomainStates()
      return
    }
    refreshSequence++
    loading.value = false
    const measured = results.map((item) => ({
      ...item,
      reachable: item.reachable ?? !item.timedOut,
    }))
    // 选择器可独立取得候选列表，首次快照失败时也要保留未参与单测的线路。
    const candidates = domains.value.length ? domains.value : fallbackDomains
    domains.value = domain
      ? candidates.map((item) => (item.domain === domain ? measured[0] : item))
      : measured
    allDeadFallback.value = domains.value.length > 0 && !domains.value.some((item) => item.reachable)
    probeErrorMessage.value = ''
    snapshotErrorMessage.value = ''
  } finally {
    if (currentGeneration === generation) {
      measuring.value = false
      measuringDomain.value = ''
    }
  }
}

/** 状态文字与颜色始终来自同一份章节探测结果。 */
export function chapterStatus(item: DomainState, pending: boolean) {
  if (pending) return { tone: 'pending', text: '测速中' }
  if (item.timedOut) return { tone: 'timeout', text: '超时' }
  if (!item.reachable) return { tone: 'unavailable', text: '不可用' }
  if (item.latencyMs == null) return { tone: 'pending', text: '未测速' }
  return { tone: 'available', text: `${item.latencyMs} ms` }
}

export function initNetworkProbeStore() {
  startNetworkProbeStore(true)
}

function startNetworkProbeStore(resetRetries: boolean) {
  if (initiated) return
  if (resetRetries) listenerRetryCount = 0
  initiated = true
  const currentGeneration = ++generation
  latestClientStateTimestamp = -Infinity

  const clientStateRegistration = JmcomicService.addClientStateListener((snapshot) => {
    applyClientStateForGeneration(currentGeneration, snapshot)
  })

  const probeRegistration = JmcomicService.addNetworkProbeListener((data: NetworkProbeEvent) => {
    if (!initiated || generation !== currentGeneration) return
    if (
      data.phase === 'route_auth_started' ||
      data.phase === 'route_auth_succeeded' ||
      data.phase === 'route_auth_failed'
    ) {
      return
    }
    if (data.phase === 'image_route_progress' || data.phase === 'image_route_status') return
    if (data.phase === 'image_route_applied' && data.imageRouteMode && data.selectedHost) {
      SettingsStore.setImageRoute(data.imageRouteMode, data.selectedHost)
    }
    if (data.phase === 'image_route_result') syncImageRoute()
    if (data.domains) {
      refreshSequence++
      loading.value = false
      domains.value = data.domains
      allDeadFallback.value = !!data.allDeadFallback
    }
    if (data.phase === 'result') probeErrorMessage.value = ''
    if (data.phase === 'error') probeErrorMessage.value = data.message
    events.value.push({
      phase: data.phase,
      message: data.message,
      timestamp: data.timestamp || Date.now(),
    })
    if (events.value.length > 50) {
      events.value = events.value.slice(-50)
    }
  })

  const invalidationRegistration = JmcomicService.addStateInvalidatedListener(() => {
    if (initiated && generation === currentGeneration) {
      syncImageRoute()
      void refreshClientState(currentGeneration)
    }
  })

  void finishListenerRegistration(
    currentGeneration,
    clientStateRegistration,
    probeRegistration,
    invalidationRegistration,
  )

  void refreshClientState(currentGeneration)
}

async function refreshClientState(currentGeneration: number) {
  try {
    applyClientStateForGeneration(currentGeneration, await JmcomicService.getClientState())
  } catch {
    // 旧 Desktop 后端没有状态事件时仍由其 ready 快照兼容层提供结果。
  }
}

function applyClientStateForGeneration(currentGeneration: number, snapshot: ClientStateSnapshot) {
  if (
    !initiated ||
    generation !== currentGeneration ||
    snapshot.timestamp <= latestClientStateTimestamp
  ) {
    return
  }
  latestClientStateTimestamp = snapshot.timestamp
  applyClientState(snapshot)
}

function applyClientState(snapshot: ClientStateSnapshot) {
  if (probeHandle && snapshot.state === 'ready' && clientState.value.state !== 'ready')
    syncImageRoute()
  clientState.value = snapshot
  if (snapshot.state === 'ready') {
    void refreshDomainStates()
  } else {
    refreshSequence++
    loading.value = false
    domains.value = []
    allDeadFallback.value = false
    snapshotErrorMessage.value = ''
  }
}

async function finishListenerRegistration(
  currentGeneration: number,
  clientStateRegistration: Promise<JmcomicListenerHandle>,
  probeRegistration: Promise<JmcomicListenerHandle>,
  invalidationRegistration: Promise<JmcomicListenerHandle | null>,
) {
  const [clientStateResult, probeResult, invalidationResult] = await Promise.allSettled([
    clientStateRegistration,
    probeRegistration,
    invalidationRegistration,
  ])
  const handles = [
    clientStateResult.status === 'fulfilled' ? clientStateResult.value : null,
    probeResult.status === 'fulfilled' ? probeResult.value : null,
    invalidationResult.status === 'fulfilled' ? invalidationResult.value : null,
  ].filter((handle): handle is JmcomicListenerHandle => handle !== null)

  if (!initiated || generation !== currentGeneration) {
    await removeListenerHandles(handles)
    return
  }

  if (clientStateResult.status === 'rejected') {
    await handleListenerRegistrationFailure(currentGeneration, handles, clientStateResult.reason)
    return
  }
  if (probeResult.status === 'rejected') {
    await handleListenerRegistrationFailure(currentGeneration, handles, probeResult.reason)
    return
  }
  if (invalidationResult.status === 'rejected') {
    await handleListenerRegistrationFailure(currentGeneration, handles, invalidationResult.reason)
    return
  }

  clientStateHandle = clientStateResult.value
  probeHandle = probeResult.value
  invalidationHandle = invalidationResult.value
  // 补上读取启动设置到监听生效之间可能完成的后台优选。
  syncImageRoute()
  listenerErrorMessage.value = ''
  listenerRetryCount = 0
}

async function handleListenerRegistrationFailure(
  currentGeneration: number,
  handles: JmcomicListenerHandle[],
  reason: unknown,
) {
  await removeListenerHandles(handles)
  if (!initiated || generation !== currentGeneration) return
  listenerErrorMessage.value = normalizeRuntimeError(reason, '网络状态监听失败').message
  initiated = false
  generation++
  // 旧一代请求的 finally 不再拥有测速状态，换代时主动释放按钮。
  measuring.value = false
  measuringDomain.value = ''
  latestClientStateTimestamp = -Infinity
  scheduleListenerRetry()
}

function scheduleListenerRetry() {
  if (listenerRetryTimer || listenerRetryCount >= MAX_LISTENER_RETRIES) return
  listenerRetryCount++
  listenerRetryTimer = setTimeout(() => {
    listenerRetryTimer = null
    startNetworkProbeStore(false)
  }, LISTENER_RETRY_DELAY_MS)
}

async function removeListenerHandles(handles: JmcomicListenerHandle[]) {
  await Promise.allSettled(handles.map((handle) => handle.remove()))
}

export async function disposeNetworkProbeStore() {
  initiated = false
  measuring.value = false
  measuringDomain.value = ''
  generation++
  refreshSequence++
  if (listenerRetryTimer) {
    clearTimeout(listenerRetryTimer)
    listenerRetryTimer = null
  }
  listenerRetryCount = 0
  const handles = [probeHandle, invalidationHandle, clientStateHandle].filter(
    (handle): handle is JmcomicListenerHandle => handle !== null,
  )
  probeHandle = null
  invalidationHandle = null
  clientStateHandle = null
  loading.value = false
  domains.value = []
  clientState.value = { state: 'initializing', timestamp: 0 }
  allDeadFallback.value = false
  events.value = []
  snapshotErrorMessage.value = ''
  listenerErrorMessage.value = ''
  probeErrorMessage.value = ''
  await removeListenerHandles(handles)
}

export function useNetworkProbeStore() {
  return {
    domains,
    measuring,
    measuringDomain,
    measureChapters,
    clientState,
    allDeadFallback,
    events,
    loading,
    errorMessage,
    refreshDomainStates,
  }
}
