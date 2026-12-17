import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest'

const mocks = vi.hoisted(() => ({
  addClientStateListener: vi.fn(),
  addNetworkProbeListener: vi.fn(),
  addStateInvalidatedListener: vi.fn(),
  getClientState: vi.fn(),
  getDomainStates: vi.fn(),
  measureLatency: vi.fn(),
  measureDomainLatency: vi.fn(),
  getImageRoutePreference: vi.fn(),
  removeClientState: vi.fn(),
  removeProbe: vi.fn(),
  removeInvalidation: vi.fn(),
}))

vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: {
    addClientStateListener: mocks.addClientStateListener,
    addNetworkProbeListener: mocks.addNetworkProbeListener,
    addStateInvalidatedListener: mocks.addStateInvalidatedListener,
    getClientState: mocks.getClientState,
    getDomainStates: mocks.getDomainStates,
    measureLatency: mocks.measureLatency,
    measureDomainLatency: mocks.measureDomainLatency,
    getImageRoutePreference: mocks.getImageRoutePreference,
  },
}))

beforeEach(() => {
  mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'auto', albumCoverHost: 'default.test' })
  mocks.addClientStateListener.mockResolvedValue({ remove: mocks.removeClientState })
  mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 1 })
  mocks.removeClientState.mockResolvedValue(undefined)
  mocks.removeProbe.mockResolvedValue(undefined)
  mocks.removeInvalidation.mockResolvedValue(undefined)
})

afterEach(async () => {
  const { disposeNetworkProbeStore } = await import('@/composables/networkProbeStore')
  await disposeNetworkProbeStore()
  vi.useRealTimers()
  vi.resetAllMocks()
})

describe('networkProbeStore', () => {
  test('监听失效释放测速状态，旧请求结束不会解除新请求的锁定', async () => {
    vi.useFakeTimers()
    mocks.addNetworkProbeListener
      .mockRejectedValueOnce(new Error('连接超时'))
      .mockResolvedValue({ remove: mocks.removeProbe })
    mocks.addStateInvalidatedListener.mockResolvedValue(null)
    mocks.getDomainStates.mockResolvedValue({
      domains: [{ domain: 'api.test', reachable: false }], allDeadFallback: true,
    })
    let finishOld!: () => void
    let finishNew!: () => void
    mocks.measureLatency.mockImplementation(() => new Promise((resolve) => {
      finishOld = () => resolve({ results: [] })
    }))
    mocks.measureDomainLatency.mockImplementation(() => new Promise((resolve) => {
      finishNew = () => resolve({ domain: 'api.test', timedOut: false, latencyMs: 28 })
    }))
    const { initNetworkProbeStore, useNetworkProbeStore } = await import('@/composables/networkProbeStore')
    initNetworkProbeStore()
    const store = useNetworkProbeStore()
    const old = store.measureChapters()
    expect(store.measuring.value).toBe(true)
    await vi.advanceTimersByTimeAsync(1_000)
    expect(store.measuring.value).toBe(false)
    const current = store.measureChapters('api.test')
    finishOld()
    await old
    expect(store.measuringDomain.value).toBe('api.test')
    finishNew()
    await current
    expect(store.measuringDomain.value).toBe('')
    expect(store.domains.value[0].latencyMs).toBe(28)
  })

  test('测速结果只刷新后端已生效的线路', async () => {
    let notify!: (event: Record<string, unknown>) => void
    mocks.addNetworkProbeListener.mockImplementation(async listener => {
      notify = listener
      return { remove: mocks.removeProbe }
    })
    mocks.addStateInvalidatedListener.mockResolvedValue(null)
    mocks.getDomainStates.mockResolvedValue({ domains: [], allDeadFallback: false })
    const { initNetworkProbeStore } = await import('@/composables/networkProbeStore')
    const { SettingsStore } = await import('@/services/SettingsService')
    initNetworkProbeStore()
    await vi.waitFor(() => expect(SettingsStore.getAlbumCoverHost()).toBe('default.test'))
    mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'manual', imageRouteHost: 'chosen.test', albumCoverHost: 'chosen.test' })
    notify({ phase: 'image_route_result', selectedHost: 'fastest.test' })
    await vi.waitFor(() => expect(SettingsStore.getAlbumCoverHost()).toBe('chosen.test'))
  })

  test('线路认证事件只供 Toast 消费，不进入网络事件日志', async () => {
    let probeListener: ((event: Record<string, unknown>) => void) | undefined
    mocks.addNetworkProbeListener.mockImplementation(async (listener) => {
      probeListener = listener
      return { remove: mocks.removeProbe }
    })
    mocks.addStateInvalidatedListener.mockResolvedValue(null)
    mocks.getDomainStates.mockResolvedValue({
      domains: [],
      alive: 0,
      total: 0,
      allDeadFallback: false,
    })
    const { initNetworkProbeStore, useNetworkProbeStore } =
      await import('@/composables/networkProbeStore')

    initNetworkProbeStore()
    await vi.waitFor(() => expect(probeListener).toBeTypeOf('function'))
    probeListener?.({
      phase: 'route_auth_succeeded',
      message: '线路切换后登录已恢复',
      timestamp: 1,
    })
    expect(useNetworkProbeStore().events.value).toEqual([])

    probeListener?.({ phase: 'result', message: '探活完成', timestamp: 2 })
    expect(useNetworkProbeStore().events.value).toHaveLength(1)
  })

  test('初始化读取快照、消费事件并在重连后恢复权威状态', async () => {
    let probeListener: ((event: Record<string, unknown>) => void) | undefined
    let invalidationListener: (() => void) | undefined
    mocks.addNetworkProbeListener.mockImplementation(async (listener) => {
      probeListener = listener
      return { remove: mocks.removeProbe }
    })
    mocks.addStateInvalidatedListener.mockImplementation(async (listener) => {
      invalidationListener = listener
      return { remove: mocks.removeInvalidation }
    })
    mocks.getClientState
      .mockResolvedValueOnce({ state: 'ready', timestamp: 1 })
      .mockResolvedValueOnce({ state: 'ready', timestamp: 2 })
    mocks.getDomainStates
      .mockResolvedValueOnce({
        domains: [{ domain: 'https://first.invalid', reachable: true }],
        alive: 1,
        total: 1,
        allDeadFallback: false,
      })
      .mockResolvedValueOnce({
        domains: [{ domain: 'https://restored.invalid', reachable: false }],
        alive: 0,
        total: 1,
        allDeadFallback: true,
      })
    const { initNetworkProbeStore, useNetworkProbeStore } =
      await import('@/composables/networkProbeStore')

    initNetworkProbeStore()
    const store = useNetworkProbeStore()
    await vi.waitFor(() => expect(store.domains.value[0]?.domain).toBe('https://first.invalid'))

    probeListener?.({
      phase: 'error',
      message: '探活异常 · offline',
      timestamp: 1,
    })
    expect(store.errorMessage.value).toBe('探活异常 · offline')
    expect(store.events.value).toHaveLength(1)

    invalidationListener?.()
    await vi.waitFor(() => expect(store.domains.value[0]?.domain).toBe('https://restored.invalid'))
    expect(store.allDeadFallback.value).toBe(true)
    expect(store.errorMessage.value).toBe('')
  })

  test('快照失败可观察，释放时移除全部共享订阅', async () => {
    mocks.addNetworkProbeListener.mockResolvedValue({ remove: mocks.removeProbe })
    mocks.addStateInvalidatedListener.mockResolvedValue({ remove: mocks.removeInvalidation })
    mocks.getDomainStates.mockRejectedValue(new Error('backend unavailable'))
    const { disposeNetworkProbeStore, initNetworkProbeStore, useNetworkProbeStore } =
      await import('@/composables/networkProbeStore')

    expect(() => initNetworkProbeStore()).not.toThrow()
    const store = useNetworkProbeStore()
    await vi.waitFor(() => expect(store.errorMessage.value).toBe('backend unavailable'))

    await disposeNetworkProbeStore()
    expect(mocks.removeClientState).toHaveBeenCalledOnce()
    expect(mocks.removeProbe).toHaveBeenCalledOnce()
    expect(mocks.removeInvalidation).toHaveBeenCalledOnce()
  })

  test('客户端不可用时保留页面可用状态且不读取在线域名', async () => {
    mocks.addNetworkProbeListener.mockResolvedValue({ remove: mocks.removeProbe })
    mocks.addStateInvalidatedListener.mockResolvedValue({ remove: mocks.removeInvalidation })
    mocks.getClientState.mockResolvedValue({
      state: 'unavailable',
      reason: 'initialization_failed',
      timestamp: 1,
    })
    const { initNetworkProbeStore, useNetworkProbeStore } =
      await import('@/composables/networkProbeStore')

    expect(() => initNetworkProbeStore()).not.toThrow()
    const store = useNetworkProbeStore()
    await vi.waitFor(() => expect(store.clientState.value.state).toBe('unavailable'))

    expect(store.loading.value).toBe(false)
    expect(store.domains.value).toEqual([])
    expect(store.errorMessage.value).toBe('')
    expect(mocks.getDomainStates).not.toHaveBeenCalled()
  })

  test('较旧的客户端状态查询不会覆盖较新的状态事件', async () => {
    let clientStateListener: ((snapshot: Record<string, unknown>) => void) | undefined
    let resolveClientState: ((snapshot: Record<string, unknown>) => void) | undefined
    mocks.addClientStateListener.mockImplementation(async (listener) => {
      clientStateListener = listener
      return { remove: mocks.removeClientState }
    })
    mocks.addNetworkProbeListener.mockResolvedValue({ remove: mocks.removeProbe })
    mocks.addStateInvalidatedListener.mockResolvedValue(null)
    mocks.getClientState.mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveClientState = resolve
        }),
    )
    mocks.getDomainStates.mockResolvedValue({
      domains: [],
      alive: 0,
      total: 0,
      allDeadFallback: false,
    })
    const { initNetworkProbeStore, useNetworkProbeStore } =
      await import('@/composables/networkProbeStore')

    initNetworkProbeStore()
    await vi.waitFor(() => expect(clientStateListener).toBeTypeOf('function'))
    clientStateListener?.({ state: 'ready', timestamp: 2 })
    resolveClientState?.({ state: 'unavailable', reason: 'no_network', timestamp: 1 })
    await Promise.resolve()

    expect(useNetworkProbeStore().clientState.value).toEqual({ state: 'ready', timestamp: 2 })
  })

  test('较新的探活事件不会被启动时的旧快照覆盖', async () => {
    let probeListener: ((event: Record<string, unknown>) => void) | undefined
    let resolveSnapshot: ((value: unknown) => void) | undefined
    mocks.addNetworkProbeListener.mockImplementation(async (listener) => {
      probeListener = listener
      return { remove: mocks.removeProbe }
    })
    mocks.addStateInvalidatedListener.mockResolvedValue(null)
    mocks.getDomainStates.mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveSnapshot = resolve
        }),
    )
    const { initNetworkProbeStore, useNetworkProbeStore } =
      await import('@/composables/networkProbeStore')

    initNetworkProbeStore()
    const store = useNetworkProbeStore()
    await vi.waitFor(() => expect(probeListener).toBeTypeOf('function'))
    probeListener?.({
      phase: 'result',
      message: '探活完成',
      timestamp: 2,
      domains: [{ domain: 'https://new.invalid', reachable: true }],
      alive: 1,
      total: 1,
      allDeadFallback: false,
    })
    resolveSnapshot?.({
      domains: [{ domain: 'https://stale.invalid', reachable: false }],
      alive: 0,
      total: 1,
      allDeadFallback: false,
    })
    await Promise.resolve()

    expect(store.domains.value[0]?.domain).toBe('https://new.invalid')
    expect(store.loading.value).toBe(false)
  })

  test.each(['client', 'probe', 'invalidation'] as const)(
    '%s 监听首次注册失败时清理另一句柄并自动恢复',
    async (failedRegistration) => {
      vi.useFakeTimers()
      let probeListener: ((event: Record<string, unknown>) => void) | undefined
      mocks.addClientStateListener.mockImplementation(async () => {
        if (
          failedRegistration === 'client' &&
          mocks.addClientStateListener.mock.calls.length === 1
        ) {
          throw new Error('client listener unavailable')
        }
        return { remove: mocks.removeClientState }
      })
      mocks.addNetworkProbeListener.mockImplementation(async (listener) => {
        if (
          failedRegistration === 'probe' &&
          mocks.addNetworkProbeListener.mock.calls.length === 1
        ) {
          throw new Error('probe listener unavailable')
        }
        probeListener = listener
        return { remove: mocks.removeProbe }
      })
      mocks.addStateInvalidatedListener.mockImplementation(async () => {
        if (
          failedRegistration === 'invalidation' &&
          mocks.addStateInvalidatedListener.mock.calls.length === 1
        ) {
          throw new Error('invalidation listener unavailable')
        }
        return { remove: mocks.removeInvalidation }
      })
      mocks.getDomainStates.mockResolvedValue({
        domains: [{ domain: 'https://snapshot.invalid', reachable: true }],
        alive: 1,
        total: 1,
        allDeadFallback: false,
      })
      const { initNetworkProbeStore, useNetworkProbeStore } =
        await import('@/composables/networkProbeStore')

      initNetworkProbeStore()
      await vi.advanceTimersByTimeAsync(0)
      const store = useNetworkProbeStore()
      expect(store.errorMessage.value).toContain('listener unavailable')
      if (failedRegistration !== 'client') expect(mocks.removeClientState).toHaveBeenCalledOnce()
      if (failedRegistration !== 'probe') expect(mocks.removeProbe).toHaveBeenCalledOnce()
      if (failedRegistration !== 'invalidation') {
        expect(mocks.removeInvalidation).toHaveBeenCalledOnce()
      }

      await vi.advanceTimersByTimeAsync(1_000)
      expect(mocks.addClientStateListener).toHaveBeenCalledTimes(2)
      expect(mocks.addNetworkProbeListener).toHaveBeenCalledTimes(2)
      expect(mocks.addStateInvalidatedListener).toHaveBeenCalledTimes(2)
      expect(store.errorMessage.value).toBe('')

      probeListener?.({
        phase: 'result',
        message: '探活完成',
        timestamp: 3,
        domains: [{ domain: 'https://recovered.invalid', reachable: true }],
        alive: 1,
        total: 1,
        allDeadFallback: false,
      })
      expect(store.domains.value[0]?.domain).toBe('https://recovered.invalid')
    },
  )

  test('监听持续注册失败时只自动重试两次，之后仍可显式重新初始化', async () => {
    vi.useFakeTimers()
    mocks.addClientStateListener.mockResolvedValue({ remove: mocks.removeClientState })
    mocks.addNetworkProbeListener.mockRejectedValue(new Error('listener unavailable'))
    mocks.addStateInvalidatedListener.mockResolvedValue({ remove: mocks.removeInvalidation })
    mocks.getDomainStates.mockResolvedValue({
      domains: [],
      alive: 0,
      total: 0,
      allDeadFallback: false,
    })
    const { initNetworkProbeStore, useNetworkProbeStore } =
      await import('@/composables/networkProbeStore')

    initNetworkProbeStore()
    await vi.advanceTimersByTimeAsync(2_100)

    const store = useNetworkProbeStore()
    expect(mocks.addNetworkProbeListener).toHaveBeenCalledTimes(3)
    expect(mocks.removeClientState).toHaveBeenCalledTimes(3)
    expect(mocks.removeInvalidation).toHaveBeenCalledTimes(3)
    expect(vi.getTimerCount()).toBe(0)
    expect(store.errorMessage.value).toBe('listener unavailable')

    initNetworkProbeStore()
    await vi.advanceTimersByTimeAsync(0)
    expect(mocks.addNetworkProbeListener).toHaveBeenCalledTimes(4)
    expect(vi.getTimerCount()).toBe(1)
  })
})
