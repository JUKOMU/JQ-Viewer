/* eslint-disable vue/one-component-per-file -- test-only Ionic fixtures */
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, nextTick, ref } from 'vue'
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest'

const mocks = vi.hoisted(() => ({
  addClientStateListener: vi.fn(),
  addNetworkProbeListener: vi.fn(),
  addStateInvalidatedListener: vi.fn(),
  getClientState: vi.fn(),
  getDomainStates: vi.fn(),
  getUsedDomain: vi.fn(),
  reprobeDomains: vi.fn(),
  measureLatency: vi.fn(),
  measureDomainLatency: vi.fn(),
  getImageRoutePreference: vi.fn(),
  getImageRouteCandidates: vi.fn(),
  getImageRouteStatus: vi.fn(),
  measureImageHosts: vi.fn(),
  measureImageHost: vi.fn(),
  applyImageRoute: vi.fn(),
  routeRefresh: vi.fn(),
  routeSelect: vi.fn(),
  routeState: null as null | {
    mode: ReturnType<typeof ref>
    selectedDomain: ReturnType<typeof ref>
    currentDomain: ReturnType<typeof ref>
    domains: ReturnType<typeof ref>
    loading: ReturnType<typeof ref>
  },
}))

vi.mock('@ionic/vue', () => {
  const withSlot = (name: string, tag = 'div') =>
    defineComponent({
      name,
      setup(_, { slots }) {
        return () => h(tag, slots.default?.())
      },
    })

  return {
    IonBackButton: withSlot('IonBackButton', 'button'),
    IonButtons: withSlot('IonButtons'),
    IonButton: withSlot('IonButton', 'button'),
    IonContent: withSlot('IonContent', 'main'),
    IonHeader: withSlot('IonHeader', 'header'),
    IonIcon: withSlot('IonIcon', 'span'),
    IonItem: withSlot('IonItem', 'div'),
    IonLabel: withSlot('IonLabel'),
    IonModal: withSlot('IonModal'),
    IonPage: withSlot('IonPage'),
    IonRadio: withSlot('IonRadio'),
    IonSpinner: withSlot('IonSpinner'),
    IonTitle: withSlot('IonTitle'),
    IonToolbar: withSlot('IonToolbar'),
  }
})

vi.mock('ionicons/icons', () => ({
  closeOutline: 'close',
  flashOutline: 'flash',
  refreshOutline: 'refresh',
  speedometerOutline: 'speedometer',
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({ path: '/home' }),
}))

vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: {
    addClientStateListener: mocks.addClientStateListener,
    addNetworkProbeListener: mocks.addNetworkProbeListener,
    addStateInvalidatedListener: mocks.addStateInvalidatedListener,
    getClientState: mocks.getClientState,
    getDomainStates: mocks.getDomainStates,
    getUsedDomain: mocks.getUsedDomain,
    reprobeDomains: mocks.reprobeDomains,
    measureLatency: mocks.measureLatency,
    measureDomainLatency: mocks.measureDomainLatency,
    getImageRoutePreference: mocks.getImageRoutePreference,
    getImageRouteCandidates: mocks.getImageRouteCandidates,
    getImageRouteStatus: mocks.getImageRouteStatus,
    measureImageHosts: mocks.measureImageHosts,
    measureImageHost: mocks.measureImageHost,
    applyImageRoute: mocks.applyImageRoute,
  },
}))

vi.mock('@/composables/useApiRoute', () => ({
  useApiRoute: () => mocks.routeState && {
    ...mocks.routeState,
    refresh: mocks.routeRefresh,
    select: mocks.routeSelect,
  },
}))

vi.mock('@/composables/useTimedReveal', () => ({
  useTimedReveal: () => ({
    visible: ref(true),
    reveal: vi.fn(),
    dispose: vi.fn(),
  }),
}))

import NetworkStatusPage from '@/views/NetworkStatusPage.vue'
import { manualOffline } from '@/runtime/onlineCapability'
import RouteSwitchButton from '@/components/common/RouteSwitchButton.vue'
import { disposeNetworkProbeStore, useNetworkProbeStore } from '@/composables/networkProbeStore'
import { SettingsStore } from '@/services/SettingsService'

let clientStateListener: ((snapshot: { state: string; timestamp: number }) => void) | undefined

beforeEach(() => {
  vi.clearAllMocks()
  clientStateListener = undefined
  mocks.addClientStateListener.mockImplementation(async (listener) => {
    clientStateListener = listener
    return { remove: vi.fn().mockResolvedValue(undefined) }
  })
  mocks.addNetworkProbeListener.mockResolvedValue({
    remove: vi.fn().mockResolvedValue(undefined),
  })
  mocks.addStateInvalidatedListener.mockResolvedValue(null)
  mocks.getClientState.mockResolvedValue({ state: 'initializing', timestamp: 1 })
  mocks.getDomainStates.mockResolvedValue({
    domains: [{ domain: 'api.example', reachable: true }],
    alive: 1,
    total: 1,
    allDeadFallback: false,
  })
  mocks.getUsedDomain.mockResolvedValue({ domain: 'api.example' })
  mocks.reprobeDomains.mockResolvedValue({ success: true })
  mocks.measureLatency.mockResolvedValue({ results: [] })
  mocks.measureDomainLatency.mockResolvedValue({ domain: 'api.example', latencyMs: 42, timedOut: false })
  mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'auto', imageRouteHost: '' })
  mocks.getImageRouteCandidates.mockResolvedValue({ hosts: [] })
  mocks.getImageRouteStatus.mockResolvedValue({
    runId: 0,
    revision: 0,
    running: false,
    hosts: [],
  })
  mocks.measureImageHosts.mockResolvedValue({
    selectedHost: 'fast.example',
    hosts: [{ host: 'fast.example', available: true, elapsedMs: 100, bytes: 1000, bytesPerSecond: 10000 }],
    runId: 1,
    revision: 1,
  })
  mocks.measureImageHost.mockResolvedValue({
    host: 'fast.example',
    available: true,
    elapsedMs: 100,
    bytes: 1000,
    bytesPerSecond: 10000,
  })
  mocks.routeState = {
    mode: ref('auto'),
    selectedDomain: ref(''),
    currentDomain: ref(null),
    domains: ref([]),
    loading: ref(false),
  }
  mocks.routeRefresh.mockRejectedValue(new Error('在线客户端不可用'))
})

afterEach(async () => {
  manualOffline.value = false
  await disposeNetworkProbeStore()
})

describe('在线客户端初始化后的线路状态恢复', () => {
  test('网络状态页清除初始化期间的线路错误并重新读取线路', async () => {
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()

    expect(wrapper.text()).toContain('在线客户端不可用')
    mocks.routeRefresh.mockResolvedValue(undefined)
    clientStateListener?.({ state: 'ready', timestamp: 2 })
    await flushPromises()

    expect(mocks.routeRefresh).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('在线客户端不可用')
    wrapper.unmount()
  })

  test('线路弹窗清除初始化期间的错误并重新读取线路', async () => {
    const wrapper = mount(RouteSwitchButton)
    await flushPromises()
    await wrapper.find('button.route-switch-button').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('在线客户端不可用')
    const refreshCallsBeforeReady = mocks.routeRefresh.mock.calls.length
    mocks.routeRefresh.mockResolvedValue(undefined)
    clientStateListener?.({ state: 'ready', timestamp: 2 })
    await flushPromises()

    expect(mocks.routeRefresh).toHaveBeenCalledTimes(refreshCallsBeforeReady + 1)
    expect(wrapper.text()).not.toContain('在线客户端不可用')
    wrapper.unmount()
  })

  test('API 线路选择入口在切换期间禁用', async () => {
    mocks.routeState!.loading.value = true
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()

    expect(wrapper.find('.domain-card:not(.image-route-card) .route-choice').attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })

  test('图片线路候选加载期间显示加载态而不是空列表', async () => {
    let resolveCandidates!: (result: { hosts: string[] }) => void
    mocks.getImageRouteCandidates.mockReturnValue(new Promise<{ hosts: string[] }>((resolve) => {
      resolveCandidates = resolve
    }))
    const wrapper = mount(NetworkStatusPage)

    expect(wrapper.find('.domain-card.image-route-card').text()).toContain('正在读取图片线路...')
    expect(wrapper.find('.domain-card.image-route-card').text()).not.toContain('暂无图片线路')

    resolveCandidates({ hosts: ['fast.example'] })
    await flushPromises()

    expect(wrapper.find('.domain-card.image-route-card').text()).toContain('fast.example')
    wrapper.unmount()
  })

  test('API 客户端不可用时仍能单测和批量测量图片线路', async () => {
    mocks.getClientState.mockResolvedValue({
      state: 'unavailable',
      reason: 'no_network',
      timestamp: 2,
    })
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fast.example'] })
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()

    expect(wrapper.find('button[aria-label="测量线路延迟"]').attributes('disabled')).toBeDefined()
    expect(wrapper.get('.image-route-card .latency').text()).toBe('未测速')
    await wrapper.get('button[aria-label="测速 fast.example"]').trigger('click')
    await flushPromises()
    expect(mocks.measureImageHost).toHaveBeenCalledWith('fast.example')
    expect(wrapper.get('.image-route-card .latency').text()).toBe('9.8 KB/s')

    await wrapper.get('button[aria-label="测量图片线路"]').trigger('click')
    await flushPromises()
    expect(mocks.measureImageHosts).toHaveBeenCalledOnce()
    expect(mocks.applyImageRoute).toHaveBeenCalledWith({ mode: 'auto', host: 'fast.example' })
    wrapper.unmount()
  })

  test('空闲图片测速状态不会清除本次测速错误', async () => {
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fast.example'] })
    mocks.measureImageHosts.mockRejectedValue(new Error('在线客户端不可用'))
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()

    await wrapper.find('button[aria-label="测量图片线路"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('.domain-card.image-route-card').text()).toContain('在线客户端不可用')
    wrapper.unmount()
  })

  test('ready 状态下未测量的图片线路明确显示未测速', async () => {
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fast.example'] })
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()

    expect(wrapper.find('.image-route-card .latency').text()).toBe('未测速')
    wrapper.unmount()
  })

  test('域名消失后重新出现时清除之前的成功测速结果', async () => {
    mocks.getDomainStates.mockResolvedValue({
      domains: [{ domain: 'api.example', reachable: true }],
      alive: 1,
      total: 1,
      allDeadFallback: false,
    })
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()
    await wrapper.find('button[aria-label="测速 api.example"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('.domain-card:not(.image-route-card) .latency').text()).toBe('42 ms')
    const store = useNetworkProbeStore()
    store.domains.value = []
    await nextTick()
    store.domains.value = [{ domain: 'api.example', reachable: false }]
    await nextTick()

    expect(wrapper.find('.domain-card:not(.image-route-card) .latency').text()).toBe('不可用')
    wrapper.unmount()
  })

  test('全部回退时超时和不可用使用不同的圆点与文字颜色', async () => {
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    mocks.getDomainStates.mockResolvedValue({
      domains: [
        { domain: 'slow.example', reachable: false, timedOut: true, latencyMs: 0 },
        { domain: 'dead.example', reachable: false, timedOut: false, latencyMs: 0 },
      ],
      alive: 0,
      total: 2,
      allDeadFallback: true,
    })
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()
    expect(wrapper.find('.domain-dot.timeout').exists()).toBe(true)
    expect(wrapper.get('.latency.timeout').text()).toBe('超时')
    expect(wrapper.find('.domain-dot.unavailable').exists()).toBe(true)
    expect(wrapper.get('.latency.unavailable').text()).toBe('不可用')
    mocks.measureDomainLatency.mockResolvedValueOnce({
      domain: 'slow.example', reachable: true, timedOut: false, latencyMs: 42,
    })
    await wrapper.get('button[aria-label="测速 slow.example"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('.latency.available').text()).toBe('42 ms')
    expect(wrapper.get('.latency.unavailable').text()).toBe('不可用')
    wrapper.unmount()
  })
})

describe('线路弹窗测速能力', () => {
  test('首次快照和全量测速失败时，单测回退线路保留其他候选', async () => {
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    mocks.getDomainStates.mockRejectedValue(new Error('快照读取失败'))
    mocks.routeRefresh.mockResolvedValue(undefined)
    mocks.routeState!.domains.value = [
      { domain: 'api.example', reachable: false },
      { domain: 'other.example', reachable: true, latencyMs: 87 },
    ]
    mocks.measureLatency.mockRejectedValueOnce(new Error('批量测速失败'))
    const wrapper = mount(RouteSwitchButton)
    await wrapper.get('button.route-switch-button').trigger('click')
    await flushPromises()
    await wrapper.get('button[aria-label="测速 api.example"]').trigger('click')
    await flushPromises()

    expect(wrapper.findAll('.chapter-status').map((row) => row.text())).toEqual(['42 ms', '87 ms'])
    wrapper.unmount()
  })

  test('API 线路支持批量和单项测速', async () => {
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    mocks.routeState!.domains.value = [{ domain: 'api.example', reachable: true }]
    mocks.measureLatency.mockResolvedValue({
      results: [{ domain: 'api.example', latencyMs: 35, timedOut: false }],
    })
    const wrapper = mount(RouteSwitchButton)
    await flushPromises()
    await wrapper.find('button.route-switch-button').trigger('click')
    await flushPromises()

    expect(mocks.reprobeDomains).not.toHaveBeenCalled()
    expect(mocks.measureLatency).toHaveBeenCalledTimes(1)
    await wrapper.find('button[aria-label="测量线路延迟"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('.chapter-status.available').text()).toBe('35 ms')
    expect(mocks.measureLatency).toHaveBeenCalledTimes(2)

    await wrapper.find('button[aria-label="测速 api.example"]').trigger('click')
    expect(mocks.measureDomainLatency).toHaveBeenCalledWith('api.example')
    wrapper.unmount()
  })

  test('弹窗在 API 探活尚未返回时即可测量全部或单条图片线路', async () => {
    mocks.measureLatency.mockReturnValueOnce(new Promise(() => {}))
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fast.example'] })
    mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'manual', imageRouteHost: 'fast.example' })
    const wrapper = mount(RouteSwitchButton)
    await flushPromises()
    await wrapper.find('button.route-switch-button').trigger('click')
    await flushPromises()

    await wrapper.find('button[aria-label="测量图片线路"]').trigger('click')
    expect(mocks.measureImageHosts).toHaveBeenCalledTimes(1)
    expect(mocks.applyImageRoute).not.toHaveBeenCalled()

    await wrapper.find('button[aria-label="测速 fast.example"]').trigger('click')
    expect(mocks.measureImageHost).toHaveBeenCalledWith('fast.example')
    wrapper.unmount()
  })

  test.each(['线路弹窗', '网络状态页'])('%s 同时展示两条在测线路，完成一条后立即补位', async (entry) => {
    const hosts = ['a.test', 'b.test', 'c.test']
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts })
    const picker = entry === '线路弹窗'
    const wrapper = picker ? mount(RouteSwitchButton) : mount(NetworkStatusPage)
    if (picker) await wrapper.get('button.route-switch-button').trigger('click')
    await flushPromises()

    const row = (host: string) => wrapper.get(`button[aria-label="测速 ${host}"]`).element.parentElement!
    const spinner = picker ? '.status-spinner' : '.host-spinner'
    for (const [listener] of mocks.addNetworkProbeListener.mock.calls) {
      listener({ phase: 'image_route_progress', runId: 1, revision: 1, running: true,
        currentHosts: ['a.test', 'b.test'], hosts: [] })
    }
    await nextTick()
    expect(hosts.map(host => !!row(host).querySelector(spinner))).toEqual([true, true, false])

    for (const [listener] of mocks.addNetworkProbeListener.mock.calls) {
      listener({ phase: 'image_route_progress', runId: 1, revision: 2, running: true,
        currentHosts: ['a.test', 'c.test'],
        hosts: [{ host: 'b.test', available: true, elapsedMs: 1000, bytes: 2048, bytesPerSecond: 2048 }] })
    }
    await nextTick()
    expect(hosts.map(host => !!row(host).querySelector(spinner))).toEqual([true, false, true])
    expect(row('b.test').textContent).toContain('2.0 KB/s')
    wrapper.unmount()
  })

  test.each(['线路弹窗', '网络状态页'])('%s 全部测速失败时展示逐条结果并保留选线', async (entry) => {
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'auto', imageRouteHost: 'saved.test' })
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['saved.test', 'other.test'] })
    const hosts = ['saved.test', 'other.test'].map(host => ({
      host, available: false, elapsedMs: 12, bytes: 0, bytesPerSecond: 0, error: 'HTTP 503',
    }))
    mocks.measureImageHosts.mockResolvedValue({ runId: 1, revision: 3, selectedHost: null, hosts })
    const picker = entry === '线路弹窗'
    const wrapper = picker ? mount(RouteSwitchButton) : mount(NetworkStatusPage)
    if (picker) await wrapper.get('button.route-switch-button').trigger('click')
    await flushPromises()
    await wrapper.get('button[aria-label="测量图片线路"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('本次测速没有可用线路')
    for (const { host } of hosts) {
      expect(wrapper.get(`button[aria-label="测速 ${host}"]`).element.parentElement!.textContent).toContain('本次测速失败')
    }
    expect(mocks.applyImageRoute).not.toHaveBeenCalled()
    expect(SettingsStore.getImageRouteHost()).toBe('saved.test')
    wrapper.unmount()
  })

  test('图片批量测速期间仍允许切换线路', async () => {
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fixed.example', 'fast.example'] })
    mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'manual', imageRouteHost: 'fixed.example' })
    mocks.measureImageHosts.mockReturnValue(new Promise(() => {}))
    const wrapper = mount(RouteSwitchButton)
    await flushPromises()
    await wrapper.find('button.route-switch-button').trigger('click')
    await flushPromises()
    await wrapper.find('button[aria-label="测量图片线路"]').trigger('click')
    expect(mocks.measureImageHosts).toHaveBeenCalledTimes(1)
    await wrapper.findAllComponents({ name: 'IonItem' }).find((item) => item.text().includes('fast.example'))!.trigger('click')
    expect(mocks.applyImageRoute).toHaveBeenCalledWith({ mode: 'manual', host: 'fast.example' })
    wrapper.unmount()
  })

  test('图片线路支持选择自动模式和手动 Host', async () => {
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fixed.example', 'fast.example'] })
    mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'manual', imageRouteHost: 'fixed.example' })
    const wrapper = mount(RouteSwitchButton)
    await flushPromises()
    await wrapper.find('button.route-switch-button').trigger('click')
    await flushPromises()

    await wrapper.findAllComponents({ name: 'IonItem' }).find((item) => item.text().includes('fast.example'))!.trigger('click')
    expect(mocks.applyImageRoute).toHaveBeenCalledWith({ mode: 'manual', host: 'fast.example' })
    wrapper.unmount()
  })

})

describe('图片线路手动模式', () => {
  test.each(['线路弹窗', '网络状态页'])('%s 的旧偏好读取不会覆盖后到的切线事件', async (entry) => {
    let finish!: (value: unknown) => void
    mocks.getImageRoutePreference.mockReturnValue(new Promise(resolve => { finish = resolve }))
    const picker = entry === '线路弹窗'
    const wrapper = picker ? mount(RouteSwitchButton) : mount(NetworkStatusPage)
    if (picker) await wrapper.get('button.route-switch-button').trigger('click')
    await flushPromises()
    for (const [listener] of mocks.addNetworkProbeListener.mock.calls) {
      listener({ phase: 'image_route_applied', imageRouteMode: 'manual', selectedHost: 'new.example' })
    }
    finish({ imageRouteMode: 'manual', imageRouteHost: 'old.example', albumCoverHost: 'old.example' })
    await flushPromises()
    const host = picker ? wrapper.findAll('.route-modal-intro strong').at(-1)! : wrapper.get('.image-route-card .summary-domain')
    expect(host.text()).toBe('new.example')
    expect(SettingsStore.getAlbumCoverHost()).toBe('new.example')
    wrapper.unmount()
  })

  test('切线响应迟于另一标签页的应用事件时，弹窗和封面都保留后端当前线路', async () => {
    let finish!: () => void
    mocks.applyImageRoute.mockReturnValueOnce(new Promise<void>(resolve => { finish = resolve }))
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['a.test', 'b.test', 'c.test'] })
    const wrapper = mount(RouteSwitchButton)
    await wrapper.get('button.route-switch-button').trigger('click')
    await flushPromises()
    await wrapper.findAllComponents({ name: 'IonItem' }).find(item => item.text().includes('b.test'))!.trigger('click')
    expect(mocks.applyImageRoute).toHaveBeenCalledWith({ mode: 'manual', host: 'b.test' })
    for (const host of ['b.test', 'c.test']) {
      for (const [listener] of mocks.addNetworkProbeListener.mock.calls) {
        listener({ phase: 'image_route_applied', imageRouteMode: 'manual', selectedHost: host })
      }
    }
    mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'manual', imageRouteHost: 'c.test', albumCoverHost: 'c.test' })
    finish()
    await flushPromises()
    expect(wrapper.findAll('.route-modal-intro strong').at(-1)!.text()).toBe('c.test')
    expect(SettingsStore.getAlbumCoverHost()).toBe('c.test')
    wrapper.unmount()
  })

  test.each(['', 'expired.example', 'fixed.example'])('离线自动优选按已选 Host 决定能否切换：%s', async (host) => {
    manualOffline.value = true
    mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'manual', imageRouteHost: host })
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fixed.example'] })
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()
    const button = wrapper.get('.image-route-card .route-mode-row')
    if (host === 'fixed.example') {
      expect(button.attributes('disabled')).toBeUndefined()
      await button.trigger('click')
      expect(mocks.applyImageRoute).toHaveBeenCalledWith({ mode: 'auto', host })
    } else {
      expect(button.attributes('disabled')).toBeDefined()
    }
    expect(mocks.measureImageHosts).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test('点击选择文字会应用对应的图片 Host', async () => {
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fixed.example', 'fast.example'] })
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()

    await wrapper.findAll('.domain-card.image-route-card .domain-list .route-choice')[1].trigger('click')
    await flushPromises()

    expect(mocks.applyImageRoute).toHaveBeenCalledWith({ mode: 'manual', host: 'fast.example' })
    wrapper.unmount()
  })

  test('手动模式点击测速只展示结果，不应用测速选出的 Host', async () => {
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    mocks.getImageRoutePreference.mockResolvedValue({ imageRouteMode: 'manual', imageRouteHost: 'fixed.example' })
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fixed.example', 'fast.example'] })
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()

    await wrapper.find('button[aria-label="测量图片线路"]').trigger('click')
    await flushPromises()

    expect(mocks.measureImageHosts).toHaveBeenCalledTimes(1)
    expect(mocks.applyImageRoute).not.toHaveBeenCalled()
    expect(wrapper.find('.image-route-card .summary-domain').text()).toBe('fixed.example')
    expect(wrapper.find('.image-route-card .route-row-select[aria-pressed="true"]').exists()).toBe(true)
    wrapper.unmount()
  })

  test('图片测速期间禁用线路选择入口', async () => {
    mocks.getClientState.mockResolvedValue({ state: 'ready', timestamp: 2 })
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fast.example'] })
    mocks.measureImageHosts.mockReturnValue(new Promise(() => {}))
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()
    await wrapper.find('button[aria-label="测量图片线路"]').trigger('click')
    await nextTick()

    expect(mocks.measureImageHosts).toHaveBeenCalledTimes(1)
    expect(wrapper.find('.image-route-card .domain-list .route-choice').attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })


  test('设置读取失败时保留错误并禁用图片线路操作', async () => {
    mocks.getImageRoutePreference.mockRejectedValue(new Error('设置读取失败'))
    mocks.getImageRouteCandidates.mockResolvedValue({ hosts: ['fast.example'] })
    const wrapper = mount(NetworkStatusPage)
    await flushPromises()

    expect(wrapper.text()).toContain('设置读取失败')
    expect(wrapper.find('button[aria-label="测量图片线路"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('.image-route-card button.route-mode-row').attributes('disabled')).toBeDefined()

    await wrapper.find('button[aria-label="测量图片线路"]').trigger('click')
    expect(mocks.measureImageHosts).not.toHaveBeenCalled()
    expect(mocks.applyImageRoute).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
