import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterAll, afterEach, beforeAll, beforeEach, expect, test, vi } from 'vitest'
import LoadableImage from '@/components/common/LoadableImage.vue'
import { forgetImageHost, nextImageHost, rememberImageHost } from '@/services/ImageRoutePreference'

const mocks = vi.hoisted(() => ({
  candidates: vi.fn(),
  settings: vi.fn(),
  reader: { available: false, api: { getBlob: vi.fn() } },
}))
vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: { getImageRouteCandidates: mocks.candidates, getAllSettings: mocks.settings },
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
beforeEach(() => {
  for (const host of hosts) forgetImageHost(`https://${host}`)
  mocks.candidates.mockReset().mockResolvedValue({ hosts })
  mocks.settings.mockReset().mockResolvedValue({ imageRouteHost: 'd.test' })
  mocks.reader.available = false
  mocks.reader.api.getBlob.mockReset()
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
  await second.get('button').trigger('click')
  await flushPromises()
  expect(second.get('img').attributes('src')).toBe(cover('d.test'))
  expect(first.get('img').attributes('src')).toBe(cover('c.test'))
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
  mocks.settings.mockResolvedValue({ imageRouteHost: 'http://d.test:8080' })
  const image = mountCover('original.test:8443')
  await visibility(image.element, true)
  await image.get('img').trigger('error')
  await flushPromises()
  expect(image.get('img').attributes('src')).toBe(cover('b.test'))
  await image.get('img').trigger('error')
  await flushPromises()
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
  expect(mocks.settings).not.toHaveBeenCalled()
})
