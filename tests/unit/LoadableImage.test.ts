import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { h, KeepAlive, ref } from 'vue'
import { afterAll, afterEach, beforeAll, beforeEach, expect, test, vi } from 'vitest'
import type LoadableImageComponent from '@/components/common/LoadableImage.vue'
import type DownloadTaskCardComponent from '@/components/download/DownloadTaskCard.vue'
import type * as NetworkProbe from '@/composables/networkProbeStore'
import type * as Routes from '@/services/ImageRoutePreference'
import type * as Settings from '@/services/SettingsService'

// 被测模块的运行时实例由 beforeEach 在重置模块缓存后加载。
let LoadableImage: typeof LoadableImageComponent
let DownloadTaskCard: typeof DownloadTaskCardComponent
let forgetImageHost: typeof Routes.forgetImageHost
let nextImageHost: typeof Routes.nextImageHost
let rememberImageHost: typeof Routes.rememberImageHost
let SettingsStore: typeof Settings.SettingsStore
let initImageRoute: typeof Settings.initImageRoute
let initNetworkProbeStore: typeof NetworkProbe.initNetworkProbeStore
let disposeNetworkProbeStore: typeof NetworkProbe.disposeNetworkProbeStore

const mocks = vi.hoisted(() => ({
  candidates: vi.fn(),
  route: vi.fn(),
  listen: vi.fn(),
  reader: { available: false, api: { getBlob: vi.fn() } },
}))
vi.mock('@/services/JmcomicService', () => ({
  getImageUrl: (chapter: string, page: number) => `/image/${chapter}/${page}`,
  JmcomicService: {
    getImageRouteCandidates: mocks.candidates, getImageRoutePreference: mocks.route,
    addNetworkProbeListener: mocks.listen,
    addStateInvalidatedListener: async () => null,
    addClientStateListener: async () => ({ remove: vi.fn() }),
    getClientState: async () => ({ state: 'initializing', timestamp: 1 }),
  },
}))
vi.mock('@/runtime/runtimeContext', () => ({
  getRuntime: () => ({ resources: { readRemoteImage: mocks.reader } }),
}))

let notify: (entries: { target: Element; isIntersecting: boolean }[]) => void
beforeAll(() => {
  vi.stubGlobal('IntersectionObserver', class {
    constructor(callback: typeof notify) { notify = callback }
    observe() {}
    unobserve() {}
  })
})
enableAutoUnmount(afterEach)
afterAll(() => vi.unstubAllGlobals())
afterEach(() => {
  vi.restoreAllMocks()
  vi.useRealTimers()
})

const hosts = ['a.test', 'b.test', 'c.test', 'd.test', 'e.test']
const path = '/media/albums/123_3x4.jpg?size=small'
const cover = (host: string) => `https://${host}${path}`
function mountCover(host: string) {
  return mount(LoadableImage, { props: { src: cover(host), alt: '示例封面', albumCover: true } })
}
async function visibility(target: Element, isIntersecting: boolean) {
  notify([{ target, isIntersecting }])
  await flushPromises()
}
beforeEach(async () => {
  // 每个用例从独立的前端实例开始，覆盖同一用例中跨组件共享的线路状态。
  vi.resetModules()
  ;({ default: LoadableImage } = await import('@/components/common/LoadableImage.vue'))
  ;({ default: DownloadTaskCard } = await import('@/components/download/DownloadTaskCard.vue'))
  ;({ forgetImageHost, nextImageHost, rememberImageHost } = await import('@/services/ImageRoutePreference'))
  ;({ SettingsStore, initImageRoute } = await import('@/services/SettingsService'))
  ;({ initNetworkProbeStore, disposeNetworkProbeStore } = await import('@/composables/networkProbeStore'))
  mocks.candidates.mockReset().mockResolvedValue({ hosts })
  SettingsStore.setImageRoute('auto', '')
  mocks.reader.available = false
  mocks.reader.api.getBlob.mockReset()
})

test('启动时本地图片立即展示，首个远程封面等待轻量线路读取', async () => {
  let finish!: (value: unknown) => void
  mocks.route.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
  initImageRoute()
  const remote = mountCover('old.test')
  const local = mount(LoadableImage, { props: { src: 'data:image/png;base64,YQ==', alt: '' } })
  await visibility(local.element, true)
  await visibility(remote.element, true)
  expect(local.get('img').attributes('src')).toBe('data:image/png;base64,YQ==')
  expect(remote.find('img').exists()).toBe(false)
  finish({ imageRouteMode: 'manual', imageRouteHost: 'dynamic.test', albumCoverHost: 'dynamic.test' })
  await flushPromises()
  expect(remote.get('img').attributes('src')).toBe(cover('dynamic.test'))
})

test('立即加载的封面取得地址后直接显示，失败后无需进入视口即可重试', async () => {
  const observe = vi.spyOn(IntersectionObserver.prototype, 'observe')
  mocks.candidates.mockResolvedValue({ hosts: ['a.test'] })
  const image = mount(LoadableImage, {
    props: { src: '', alt: '详情封面', albumCover: true, eager: true },
  })
  expect(image.find('img').exists()).toBe(false)
  await image.setProps({ src: cover('a.test') })
  expect(image.get('img').attributes('src')).toBe(cover('a.test'))
  expect(image.attributes('aria-busy')).toBe('true')
  await image.get('img').trigger('error')
  await flushPromises()
  await image.get('button').trigger('click')
  await image.get('img').trigger('load')
  await flushPromises()
  expect(image.attributes('data-state')).toBe('loaded')
  expect(observe).not.toHaveBeenCalled()
})

test('缓存页面离开时取消立即加载的请求，返回时只恢复未完成的封面', async () => {
  mocks.reader.available = true
  mocks.reader.api.getBlob.mockImplementation((_url, { signal }) => new Promise((_resolve, reject) => {
    signal.addEventListener('abort', () => reject(signal.reason), { once: true })
  }))
  const active = ref(true)
  const page = {
    setup: () => () => h('div', [
      h(LoadableImage, { src: 'data:image/png;base64,YQ==', alt: '主封面', eager: true }),
      h(LoadableImage, { src: cover('a.test'), alt: '相关作品', albumCover: true, eager: true }),
    ]),
  }
  const wrapper = mount({
    setup: () => () => h(KeepAlive, null, () => active.value ? h(page) : null),
  })
  await flushPromises()
  const main = wrapper.get('img')
  await main.trigger('load')
  await flushPromises()
  const calls = mocks.reader.api.getBlob.mock.calls
  expect(calls).toHaveLength(1)
  active.value = false
  await flushPromises()
  expect(calls[0][1].signal.aborted).toBe(true)
  active.value = true
  await flushPromises()
  expect(wrapper.get('img').element).toBe(main.element)
  expect(calls).toHaveLength(2)
  expect(calls[1][1].signal.aborted).toBe(false)
  wrapper.unmount()
  await flushPromises()
  expect(calls[1][1].signal.aborted).toBe(true)
})

test('另一标签页切线后，本页下一张首载和失败封面的手动重试都使用新线路', async () => {
  mocks.route.mockResolvedValue({ imageRouteMode: 'manual', imageRouteHost: 'a.test', albumCoverHost: 'a.test' })
  mocks.listen.mockResolvedValue({ remove: vi.fn() })
  initNetworkProbeStore()
  try {
    await flushPromises()
    mocks.candidates.mockResolvedValue({ hosts: ['a.test'] })
    const failed = mountCover('a.test')
    await visibility(failed.element, true)
    await failed.get('img').trigger('error')
    await flushPromises()
    const notifyTab = mocks.listen.mock.calls[0][0]
    notifyTab({ phase: 'image_route_applied', imageRouteMode: 'manual', selectedHost: 'b.test' })
    const next = mountCover('b.test')
    await visibility(next.element, true)
    expect(next.get('img').attributes('src')).toBe(cover('b.test'))
    await failed.get('button').trigger('click')
    await flushPromises()
    expect(failed.get('img').attributes('src')).toBe(cover('b.test'))
  } finally {
    await disposeNetworkProbeStore()
  }
})

test('图片只在可见时加载，滚出取消当前请求，滚回仍尝试原来的线路', async () => {
  mocks.reader.available = true
  mocks.reader.api.getBlob.mockImplementation((_url, { signal }) => new Promise((_resolve, reject) => {
    signal.addEventListener('abort', () => reject(signal.reason), { once: true })
  }))
  const image = mountCover('a.test')
  expect(mocks.candidates).not.toHaveBeenCalled()
  expect(mocks.reader.api.getBlob).not.toHaveBeenCalled()
  await visibility(image.element, true)
  const signal = mocks.reader.api.getBlob.mock.calls[0][1].signal
  expect(mocks.reader.api.getBlob.mock.calls[0][1].timeoutMs).toBe(10_000)
  await visibility(image.element, false)
  expect(signal.aborted).toBe(true)
  expect(image.find('button').exists()).toBe(false)
  await visibility(image.element, true)
  expect(mocks.reader.api.getBlob.mock.calls.map(([url]) => url)).toEqual([cover('a.test'), cover('a.test')])
})

test('每条线路单独计时，真实加载成功后滚回直接显示', async () => {
  vi.useFakeTimers()
  rememberImageHost('https://b.test')
  const image = mountCover('a.test')
  await visibility(image.element, true)
  await vi.advanceTimersByTimeAsync(9_999)
  expect(image.get('img').attributes('src')).toBe(cover('a.test'))
  const expired = image.get('img')
  await vi.advanceTimersByTimeAsync(1)
  expect(image.get('img').attributes('src')).toBe(cover('b.test'))
  await expired.trigger('load')
  expect(image.emitted('loaded')).toBeUndefined()
  await vi.advanceTimersByTimeAsync(9_999)
  await image.get('img').trigger('load')
  await flushPromises()
  const loaded = image.get('img').element
  await visibility(image.element, false)
  await visibility(image.element, true)
  await vi.advanceTimersByTimeAsync(10_000)
  expect(image.get('img').element).toBe(loaded)
  expect(image.emitted('loaded')).toEqual([[cover('b.test')]])
})

test('同屏封面共享候选查询，原图不等待查询，Blob 随组件释放', async () => {
  let complete!: (value: { hosts: string[] }) => void
  mocks.candidates.mockImplementation(() => new Promise(resolve => { complete = resolve }))
  mocks.reader.available = true
  mocks.reader.api.getBlob.mockResolvedValue(new Blob(['image'], { type: 'image/jpeg' }))
  const revoke = vi.fn()
  const originalUrl = URL
  let serial = 0
  vi.stubGlobal('URL', class extends originalUrl {
    static createObjectURL() { return `blob:test-${++serial}` }
    static revokeObjectURL = revoke
  })
  try {
    const a = mountCover('a.test')
    const b = mountCover('b.test')
    await visibility(a.element, true)
    await visibility(b.element, true)
    expect(mocks.candidates).toHaveBeenCalledTimes(1)
    expect(mocks.reader.api.getBlob).toHaveBeenCalledTimes(2)
    await a.get('img').trigger('load')
    await flushPromises()
    expect(a.emitted('loaded')).toEqual([['blob:test-1']])
    complete({ hosts })
    await flushPromises()
    a.unmount()
    expect(revoke).toHaveBeenCalledWith('blob:test-1')
    await visibility(b.element, false)
    expect(revoke).toHaveBeenCalledWith('blob:test-2')
  } finally {
    vi.stubGlobal('URL', originalUrl)
  }
})

test('成功记录共享，优先线路失败后移除，随机候选不重复，重试使用当前选中线路', async () => {
  const first = mountCover('c.test')
  const second = mountCover('a.test')
  await visibility(first.element, true)
  await first.get('img').trigger('load')
  await flushPromises()
  await visibility(second.element, true)
  const attempts: string[] = []
  for (let count = 0; count < hosts.length; count++) {
    attempts.push(second.get('img').attributes('src'))
    await second.get('img').trigger('error')
    await flushPromises()
  }
  expect(attempts.slice(0, 2)).toEqual([cover('a.test'), cover('c.test')])
  expect(new Set(attempts)).toEqual(new Set(hosts.map(cover)))
  SettingsStore.setImageRoute('manual', 'd.test')
  await second.get('button').trigger('click')
  await flushPromises()
  expect(second.get('img').attributes('src')).toBe(cover('d.test'))
  expect(first.get('img').attributes('src')).toBe(cover('c.test'))
})

test('下载卡片耗尽封面线路才读取章节首图，首图失败后重试从所选线路开始', async () => {
  const fetchPage = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 404 }))
  mocks.candidates.mockResolvedValue({ hosts: ['a.test', 'b.test'] })
  SettingsStore.setImageRoute('manual', 'a.test')
  const card = mount(DownloadTaskCard, { props: {
    task: { taskId: '7_8', albumId: '7', chapterId: '8', albumTitle: '作品', chapterTitle: '',
      coverUrl: cover('old.test'), status: 'completed', firstImageSortOrder: 3,
      totalPages: 3, downloadedPages: 3, createdAt: 1 },
    showProgress: false,
  }, global: { stubs: { IonIcon: true } } })
  await visibility(card.getComponent(LoadableImage).element, true)
  for (const host of ['a.test', 'b.test']) {
    expect(card.get('img').attributes('src')).toBe(cover(host))
    expect(fetchPage).not.toHaveBeenCalled()
    await card.get('img').trigger('error')
    await flushPromises()
  }
  expect(fetchPage).toHaveBeenCalledOnce()
  expect(fetchPage.mock.calls[0][0]).toBe(new URL('/image/8/3', window.location.href).href)
  await card.get('button[aria-label="重新加载图片"]').trigger('click')
  await flushPromises()
  expect(card.get('img').attributes('src')).toBe(cover('a.test'))
  expect(card.emitted('click')).toBeUndefined()
})

test('旧封面在进入视口时读取所选线路，上一张的备用线路成功也不改变下一张的首选', async () => {
  SettingsStore.setImageRoute('manual', 'c.test')
  const first = mountCover('legacy.test:8443')
  const second = mountCover('legacy.test:8443')
  SettingsStore.setImageRoute('manual', 'a.test')
  mocks.candidates.mockResolvedValue({ hosts: ['a.test', 'b.test'] })
  await visibility(first.element, true)
  expect(first.get('img').attributes('src')).toBe(cover('a.test'))
  await first.get('img').trigger('error')
  await flushPromises()
  expect(first.get('img').attributes('src')).toBe(cover('b.test'))
  await first.get('img').trigger('load')
  await flushPromises()
  expect(nextImageHost([], new Set())).toBe('https://b.test')
  await visibility(second.element, true)
  expect(second.get('img').attributes('src')).toBe(cover('a.test'))
  expect(first.get('img').attributes('src')).toBe(cover('b.test'))
})

test('候选查询失败时也记录已成功的所选线路，下一张失败后优先使用它', async () => {
  SettingsStore.setImageRoute('manual', 'b.test')
  mocks.candidates.mockRejectedValueOnce(new Error('候选查询失败'))
  const first = mountCover('legacy.test')
  await visibility(first.element, true)
  await first.get('img').trigger('load')
  await flushPromises()
  SettingsStore.setImageRoute('manual', 'a.test')
  mocks.candidates.mockResolvedValue({ hosts: ['a.test', 'c.test'] })
  const next = mountCover('legacy.test')
  await visibility(next.element, true)
  expect(next.get('img').attributes('src')).toBe(cover('a.test'))
  await next.get('img').trigger('error')
  await flushPromises()
  expect(next.get('img').attributes('src')).toBe(cover('b.test'))
})

test('优选表保留最近四条，重复成功移到首位，失败从共享表移除', () => {
  const origins = hosts.map(host => `https://${host}`)
  origins.forEach(origin => rememberImageHost(origin))
  rememberImageHost('https://c.test')
  const tried = new Set<string>()
  for (const origin of [origins[2], origins[4], origins[3], origins[1]]) {
    expect(nextImageHost(origins, tried)).toBe(origin)
    tried.add(origin)
  }
  rememberImageHost(origins[1])
  forgetImageHost(origins[1])
  vi.spyOn(Math, 'random').mockReturnValue(0)
  expect(nextImageHost(['https://new.test', ...origins], new Set(origins.slice(2)))).toBe('https://new.test')
})

test('旧 WebView 没有 throwIfAborted 仍可展示内嵌图和远程封面', async () => {
  const descriptor = Object.getOwnPropertyDescriptor(AbortSignal.prototype, 'throwIfAborted')
  Object.defineProperty(AbortSignal.prototype, 'throwIfAborted', { configurable: true, value: undefined })
  try {
    const image = mountCover('a.test')
    await visibility(image.element, true)
    await image.get('img').trigger('load')
    await flushPromises()
    expect(nextImageHost([], new Set())).toBe('https://a.test')
    await image.setProps({ src: 'data:image/png;base64,YQ==' })
    await image.get('img').trigger('load')
    await flushPromises()
    expect(image.attributes('data-state')).toBe('loaded')
  } finally {
    if (descriptor) Object.defineProperty(AbortSignal.prototype, 'throwIfAborted', descriptor)
    else Reflect.deleteProperty(AbortSignal.prototype, 'throwIfAborted')
  }
})

test('非默认端口换线只尝试一次，手动重试采用所选协议和端口', async () => {
  mocks.candidates.mockResolvedValue({ hosts: ['b.test', 'https://b.test:443'] })
  const image = mountCover('original.test:8443')
  await visibility(image.element, true)
  await image.get('img').trigger('error')
  await flushPromises()
  expect(image.get('img').attributes('src')).toBe(cover('b.test'))
  await image.get('img').trigger('error')
  await flushPromises()
  SettingsStore.setImageRoute('manual', 'http://d.test:8080')
  await image.get('button').trigger('click')
  await flushPromises()
  expect(image.get('img').attributes('src')).toBe(`http://d.test:8080${path}`)
})

test('候选查询未返回时优先尝试成功线路，迟到的确认无法恢复后来失败的域名', async () => {
  let complete!: (value: { hosts: string[] }) => void
  mocks.candidates.mockImplementation(() => new Promise(resolve => { complete = resolve }))
  rememberImageHost('https://b.test')
  const success = mountCover('a.test')
  const failure = mountCover('a.test')
  await visibility(success.element, true)
  await visibility(failure.element, true)
  await success.get('img').trigger('load')
  await failure.get('img').trigger('error')
  await flushPromises()
  expect(failure.get('img').attributes('src')).toBe(cover('b.test'))
  complete({ hosts })
  await flushPromises()
  expect(nextImageHost([], new Set(['https://b.test']))).toBeUndefined()
})

test('相同封面共享传输，仅最后一个组件离开时取消', async () => {
  mocks.reader.available = true
  mocks.reader.api.getBlob.mockImplementation((_url, { signal }) => new Promise((_resolve, reject) => {
    signal.addEventListener('abort', () => reject(signal.reason), { once: true })
  }))
  const first = mountCover('a.test')
  const second = mountCover('a.test')
  await visibility(first.element, true)
  await visibility(second.element, true)
  expect(mocks.reader.api.getBlob).toHaveBeenCalledOnce()
  const signal = mocks.reader.api.getBlob.mock.calls[0][1].signal
  await visibility(first.element, false)
  expect(signal.aborted).toBe(false)
  await visibility(second.element, false)
  expect(signal.aborted).toBe(true)
})

function resultProps(count: number, mode: 'grid' | 'list') {
  const items = Array.from({ length: count }, (_, index) => ({
    page: 2,
    indexInPage: index,
    item: {
      id: String(index),
      title: `作品${index}`,
      coverUrl: `https://a.test/media/albums/${index}.jpg`,
      authors: [],
      tags: [],
    },
  }))
  return {
    items, mode, loading: false, errorMessage: '',
    result: { currentPage: 2, totalItems: count, totalPages: 2, content: [] },
  }
}

test('网格按作品顺序从可见范围向两侧各预加载十张，每次最多两张', async () => {
  const { default: Results } = await import('@/components/search/SearchResultContainer.vue')
  const wrapper = mount(Results, { props: resultProps(24, 'grid') })
  const covers = wrapper.findAllComponents(LoadableImage)
  expect(wrapper.findAll('img')).toHaveLength(0)
  notify([11, 12].map(index => ({ target: covers[index].element, isIntersecting: true })))
  await flushPromises()
  expect(covers[11].find('img').exists()).toBe(true)
  expect(covers[12].find('img').exists()).toBe(true)
  for (let distance = 1; distance <= 10; distance++) {
    expect(wrapper.findAll('img')).toHaveLength(2 + 2 * distance)
    await covers[11 - distance].get('img').trigger('load')
    await covers[12 + distance].get('img').trigger('load')
    await flushPromises()
  }
  expect(covers[0].find('img').exists()).toBe(false)
  expect(covers[23].find('img').exists()).toBe(false)
  const loaded = covers[22].get('img').element
  await visibility(covers[22].element, true)
  expect(covers[22].get('img').element).toBe(loaded)
})

test('可见请求优先，预加载转为可见或前插页面时复用传输，跳滚和切走时取消', async () => {
  const { default: Results } = await import('@/components/search/SearchResultContainer.vue')
  mocks.reader.available = true
  mocks.reader.api.getBlob.mockImplementation((_url, { signal }) => new Promise((_resolve, reject) => {
    signal.addEventListener('abort', () => reject(signal.reason), { once: true })
  }))
  const props = resultProps(30, 'list')
  const items = ref(props.items)
  const active = ref(true)
  const wrapper = mount({
    setup: () => () => h(KeepAlive, null, () =>
      active.value ? h(Results, { ...props, items: items.value }) : null),
  })
  const covers = wrapper.findAllComponents(LoadableImage)
  await visibility(covers[0].element, true)
  const calls = mocks.reader.api.getBlob.mock.calls
  expect(calls).toHaveLength(3)
  expect(calls[0][0]).toBe(props.items[0].item.coverUrl)
  // 上一页插入了距离更近的封面，原有两张仍在窗口内，应继续传输。
  items.value = [{ ...props.items[29], page: 1 }, ...props.items]
  await flushPromises()
  expect(calls).toHaveLength(3)
  notify([
    { target: covers[0].element, isIntersecting: false },
    { target: covers[1].element, isIntersecting: true },
  ])
  await flushPromises()
  expect(calls).toHaveLength(3)
  expect(calls.every(([, { signal }]) => !signal.aborted)).toBe(true)
  notify([
    { target: covers[1].element, isIntersecting: false },
    { target: covers[26].element, isIntersecting: true },
  ])
  await flushPromises()
  expect(calls.slice(0, 3).every(([, { signal }]) => signal.aborted)).toBe(true)
  expect(calls).toHaveLength(6)
  expect(calls[3][0]).toBe(props.items[26].item.coverUrl)
  active.value = false
  await flushPromises()
  expect(calls.every(([, { signal }]) => signal.aborted)).toBe(true)
  active.value = true
  await flushPromises()
  expect(calls).toHaveLength(9)
  expect(calls[6][0]).toBe(props.items[26].item.coverUrl)
})

test('屏外封面失败让出名额，进入视口后重新尝试，仍失败才显示重试', async () => {
  const { default: Results } = await import('@/components/search/SearchResultContainer.vue')
  mocks.candidates.mockResolvedValue({ hosts: ['a.test'] })
  const wrapper = mount(Results, { props: resultProps(4, 'list') })
  const covers = wrapper.findAllComponents(LoadableImage)
  await visibility(covers[0].element, true)
  await covers[1].get('img').trigger('error')
  await flushPromises()
  expect(covers[1].find('button').exists()).toBe(false)
  expect(covers[1].find('img').exists()).toBe(false)
  expect(covers[3].find('img').exists()).toBe(true)
  await visibility(covers[1].element, true)
  await covers[1].get('img').trigger('error')
  await flushPromises()
  expect(covers[1].find('button').exists()).toBe(true)
})

test('复用组件时丢弃旧图片的加载事件，普通头像失败后只重试原地址', async () => {
  const image = mountCover('b.test')
  await visibility(image.element, true)
  const previous = image.get('img')
  const avatar = 'https://avatar.test/user/7.jpg'
  await image.setProps({ src: avatar, albumCover: false })
  await previous.trigger('load')
  expect(image.emitted('loaded')).toBeUndefined()
  await image.get('img').trigger('error')
  await flushPromises()
  await image.get('button').trigger('click')
  await flushPromises()
  expect(image.get('img').attributes('src')).toBe(avatar)
})

test('同一手动线路累计五次失败后，后续首载和重试均过滤它', async () => {
  SettingsStore.setImageRoute('manual', 'a.test')
  mocks.candidates.mockResolvedValue({ hosts: ['a.test'] })
  const pending = mountCover('old.test')
  await visibility(pending.element, true)

  for (let failures = 0; failures < 5; failures++) {
    const image = mountCover('old.test')
    await visibility(image.element, true)
    expect(image.get('img').attributes('src')).toBe(cover('a.test'))
    await image.get('img').trigger('error')
    await flushPromises()
    expect(image.attributes('data-state')).toBe('failed')
  }
  await pending.get('img').trigger('load')
  await flushPromises()
  const next = mountCover('old.test')
  await visibility(next.element, true)
  expect(next.attributes('data-state')).toBe('failed')
  mocks.candidates.mockResolvedValue({ hosts: ['a.test', 'b.test'] })
  await next.get('button').trigger('click')
  await flushPromises()
  expect(next.get('img').attributes('src')).toBe(cover('b.test'))
})

test('同一封面的五个读者共享一次传输失败，线路仍可重试', async () => {
  SettingsStore.setImageRoute('manual', 'a.test')
  mocks.candidates.mockResolvedValue({ hosts: ['a.test'] })
  mocks.reader.available = true
  let fail!: (error: Error) => void
  mocks.reader.api.getBlob.mockImplementation(() => new Promise((_resolve, reject) => { fail = reject }))
  const images = Array.from({ length: 5 }, () => mountCover('old.test'))
  for (const image of images) await visibility(image.element, true)
  expect(mocks.reader.api.getBlob).toHaveBeenCalledTimes(1)
  fail(new Error('共享传输失败'))
  await flushPromises()
  for (const image of images) expect(image.attributes('data-state')).toBe('failed')
  await images[0].get('button').trigger('click')
  await flushPromises()
  expect(mocks.reader.api.getBlob).toHaveBeenCalledTimes(2)
  expect(mocks.reader.api.getBlob.mock.lastCall?.[0]).toBe(cover('a.test'))
})
