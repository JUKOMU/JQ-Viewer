import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { loadReaderSnapshotCover } from '@/services/ReaderSnapshotCover'
import { SettingsStore } from '@/services/SettingsService'
import { createAndroidResourceResolver } from '@/runtime/android/androidResourceResolver'
import { createResourceResolver } from '@/runtime/desktop/resourceResolver'
import type { ResourceResolver } from '@/runtime/ResourceResolver'
import type { JmcomicClient } from '@/services/jmcomic/JmcomicClient'

const candidates = vi.hoisted(() => vi.fn())
const readNativeCover = vi.fn()
const cancelNativeCover = vi.fn()
const nativeClient = {
  readReaderSnapshotCover: readNativeCover,
  cancelReaderSnapshotCover: cancelNativeCover,
} as unknown as JmcomicClient
vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: { getImageRouteCandidates: candidates },
}))
let resources: ResourceResolver
vi.mock('@/runtime/runtimeContext', () => ({ getRuntime: () => ({ resources }) }))

const source = 'https://img-a.test/media/albums/12_3x4.jpg?v=2'
const imageResponse = () => ({
  ok: true,
  headers: new Headers({ 'Content-Type': 'image/jpeg' }),
  blob: async () => new Blob(['cover'], { type: 'image/jpeg' }),
})
const unavailable = { ok: false, status: 503 }
const fetchCover = vi.fn()
const cancelBackendCover = vi.fn()
const bitmap = { width: 900, height: 1200, close: vi.fn() }
const drawImage = vi.fn()

beforeEach(() => {
  SettingsStore.setImageRoute('auto', '')
  resources = createResourceResolver((input, init) => String(input).startsWith('/remote-image/cancel')
    ? cancelBackendCover(input, init)
    : fetchCover(input, init))
  readNativeCover.mockReset()
  cancelNativeCover.mockReset().mockResolvedValue(undefined)
  cancelBackendCover.mockReset().mockResolvedValue({ ok: true })
  vi.stubGlobal('fetch', fetchCover.mockReset())
  vi.stubGlobal('createImageBitmap', vi.fn().mockResolvedValue(bitmap))
  drawImage.mockClear()
  bitmap.close.mockClear()
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue({ fillRect: vi.fn(), drawImage } as unknown as CanvasRenderingContext2D)
  vi.spyOn(HTMLCanvasElement.prototype, 'toDataURL').mockReturnValue('data:image/jpeg;base64,Yg==')
  candidates.mockReset().mockResolvedValue({ hosts: ['img-a.test', 'img-b.test', 'https://img-b.test', 'img-c.test'] })
})

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

test('本地缩略图直接保存图片数据', async () => {
  fetchCover.mockResolvedValue(imageResponse())
  const dataUrl = await loadReaderSnapshotCover('/pdf-page/first.png', true, new AbortController().signal)
  expect(dataUrl).toBe('data:image/jpeg;base64,Y292ZXI=')
  expect(candidates).not.toHaveBeenCalled()
})

test('桌面远程封面通过同源接口读取，失败后按线路顺序重试并保存缩略图', async () => {
  fetchCover.mockResolvedValueOnce(unavailable).mockResolvedValueOnce(unavailable).mockResolvedValue(imageResponse())
  const signal = new AbortController().signal
  await expect(loadReaderSnapshotCover(source, false, signal)).resolves.toBe('data:image/jpeg;base64,Yg==')
  expect(fetchCover.mock.calls.map(([url]) => new URL(url, 'http://localhost').searchParams.get('url')))
    .toEqual(['a', 'b', 'c'].map((host) => source.replace('img-a', 'img-' + host)))
  expect(fetchCover.mock.calls.every(([url]) => String(url).startsWith('/remote-image?'))).toBe(true)
  expect(fetchCover.mock.calls.every(([url]) => new URL(url, 'http://localhost').searchParams.get('timeoutMs') === '3000')).toBe(true)
  expect(drawImage).toHaveBeenCalledWith(bitmap, 0, 0, 270, 360)
  expect(bitmap.close).toHaveBeenCalled()
})

test('阅读快照从所选线路读取历史封面，外部图片失败时仅请求自身地址', async () => {
  SettingsStore.setImageRoute('manual', 'img-b.test')
  fetchCover.mockResolvedValueOnce(imageResponse()).mockResolvedValueOnce(unavailable)
  const signal = new AbortController().signal
  await loadReaderSnapshotCover(source, false, signal)
  const avatar = 'https://third.test/media/users/12.jpg'
  await expect(loadReaderSnapshotCover(avatar, false, signal)).rejects.toThrow('503')
  expect(fetchCover.mock.calls.map(([url]) => new URL(url, 'http://localhost').searchParams.get('url')))
    .toEqual([source.replace('img-a', 'img-b'), avatar])
  expect(candidates).not.toHaveBeenCalled()
})

test('所有线路失败时结束请求，本地 CBZ 读取失败只试原地址', async () => {
  fetchCover.mockResolvedValue(unavailable)
  const signal = new AbortController().signal
  await expect(loadReaderSnapshotCover(source, false, signal)).rejects.toThrow('503')
  expect(fetchCover).toHaveBeenCalledTimes(3)
  await expect(loadReaderSnapshotCover('/cbz-page/book/3', false, signal)).rejects.toThrow('503')
  expect(fetchCover).toHaveBeenCalledTimes(4)
  expect(candidates).toHaveBeenCalledTimes(1)
})

test('取消备用线路的请求后停止换线', async () => {
  const controller = new AbortController()
  fetchCover.mockResolvedValueOnce(unavailable).mockImplementationOnce((_url, { signal }) => {
    controller.abort()
    expect(signal.aborted).toBe(true)
    return Promise.reject(signal.reason)
  })
  await expect(loadReaderSnapshotCover(source, false, controller.signal)).rejects.toMatchObject({ name: 'AbortError' })
  expect(fetchCover).toHaveBeenCalledTimes(2)
  const requestId = new URL(fetchCover.mock.calls[1][0], 'http://localhost').searchParams.get('requestId')
  expect(cancelBackendCover).toHaveBeenCalledWith(`/remote-image/cancel?requestId=${requestId}`, { method: 'POST' })
})

test('每条线路独立计时三秒，响应体挂起也会中止并换线', async () => {
  vi.useFakeTimers()
  candidates.mockResolvedValue({ hosts: ['img-b.test'] })
  fetchCover.mockImplementation(async (_url, { signal }) => ({
    ok: true,
    headers: new Headers({ 'Content-Type': 'image/jpeg' }),
    blob: () => new Promise((_resolve, reject) => {
      signal.addEventListener('abort', () => reject(signal.reason), { once: true })
    }),
  }))
  const task = new AbortController()
  const result = expect(loadReaderSnapshotCover(source, false, task.signal))
    .rejects.toMatchObject({ name: 'TimeoutError' })
  await vi.advanceTimersByTimeAsync(2_999)
  expect(fetchCover).toHaveBeenCalledTimes(1)
  await vi.advanceTimersByTimeAsync(1)
  expect(fetchCover).toHaveBeenCalledTimes(2)
  expect(fetchCover.mock.calls[0][1].signal.aborted).toBe(true)
  await vi.advanceTimersByTimeAsync(2_999)
  expect(fetchCover.mock.calls[1][1].signal.aborted).toBe(false)
  await vi.advanceTimersByTimeAsync(1)
  await result
  expect(task.signal.aborted).toBe(false)
  expect(cancelBackendCover).toHaveBeenCalledTimes(2)
})

test('桌面取图接口返回非图片时继续换线', async () => {
  fetchCover.mockResolvedValueOnce({
    ok: true, headers: new Headers({ 'Content-Type': 'application/json' }),
  }).mockResolvedValueOnce(imageResponse())
  await expect(loadReaderSnapshotCover(source, false, new AbortController().signal))
    .resolves.toBe('data:image/jpeg;base64,Yg==')
  expect(fetchCover).toHaveBeenCalledTimes(2)
  expect(createImageBitmap).toHaveBeenCalledOnce()
})

test('Android 后端拒绝非图片后换线，保存独立封面服务返回的图片数据', async () => {
  resources = createAndroidResourceResolver(nativeClient)
  readNativeCover.mockRejectedValueOnce(new Error('封面地址未返回图片')).mockResolvedValueOnce({
    mimeType: 'image/jpeg', data: 'Y292ZXI=',
  })
  const result = await loadReaderSnapshotCover(source, false, new AbortController().signal)
  expect(result).toBe('data:image/jpeg;base64,Yg==')
  expect(readNativeCover.mock.calls.map(([options]) => options)).toEqual(['a', 'b'].map((host) => ({
    requestId: expect.any(String),
    url: source.replace('img-a', 'img-' + host),
    timeoutMs: 3_000,
  })))
  expect(readNativeCover.mock.calls[0][0].requestId).not.toBe(readNativeCover.mock.calls[1][0].requestId)
  expect(fetchCover).not.toHaveBeenCalled()
  const blob = vi.mocked(createImageBitmap).mock.calls[0][0] as Blob
  expect(blob.type).toBe('image/jpeg')
  expect(blob.size).toBe(5)
  expect(drawImage).toHaveBeenCalledWith(bitmap, 0, 0, 270, 360)
})

test.each([
  ['https://jqviewer.local/thumb/chapter/1', true],
  ['https://jqviewer.local/pdf-page/first.png', true],
  ['https://jqviewer.local/cbz-page/book/1', false],
  ['/thumb/chapter/1', true],
])('Android 本地资源 %s 仍通过 WebView 读取', async (url, isThumbnail) => {
  resources = createAndroidResourceResolver(nativeClient)
  fetchCover.mockResolvedValue(imageResponse())
  await expect(loadReaderSnapshotCover(url, isThumbnail, new AbortController().signal))
    .resolves.toMatch(/^data:image\/jpeg;base64,/)
  expect(fetchCover).toHaveBeenCalledOnce()
  expect(readNativeCover).not.toHaveBeenCalled()
})

test('Android 原生请求取消后立即结束，晚到的响应不再处理或换线', async () => {
  resources = createAndroidResourceResolver(nativeClient)
  let finish!: (response: unknown) => void
  readNativeCover.mockImplementation(() => new Promise((resolve) => { finish = resolve }))
  const task = new AbortController()
  const result = expect(loadReaderSnapshotCover(source, false, task.signal))
    .rejects.toMatchObject({ name: 'AbortError' })
  task.abort()
  await result
  expect(cancelNativeCover).toHaveBeenCalledWith({ requestId: readNativeCover.mock.calls[0][0].requestId })
  finish({ mimeType: 'image/jpeg', data: 'Y292ZXI=' })
  await Promise.resolve()
  expect(createImageBitmap).not.toHaveBeenCalled()
  expect(candidates).not.toHaveBeenCalled()
  expect(readNativeCover).toHaveBeenCalledOnce()
})

test('Android 原生请求超过单线路三秒时结束等待并换线', async () => {
  vi.useFakeTimers()
  resources = createAndroidResourceResolver(nativeClient)
  candidates.mockResolvedValue({ hosts: ['img-b.test'] })
  readNativeCover.mockImplementation(() => new Promise(() => {}))
  const result = expect(loadReaderSnapshotCover(source, false, new AbortController().signal))
    .rejects.toMatchObject({ name: 'TimeoutError' })
  await vi.advanceTimersByTimeAsync(3_000)
  expect(readNativeCover).toHaveBeenCalledTimes(2)
  await vi.advanceTimersByTimeAsync(3_000)
  await result
  expect(createImageBitmap).not.toHaveBeenCalled()
  expect(cancelNativeCover.mock.calls).toEqual(readNativeCover.mock.calls.map(([options]) => [{ requestId: options.requestId }]))
})

test('Android 已取消的任务不会启动原生读取，完成后移除取消监听', async () => {
  resources = createAndroidResourceResolver(nativeClient)
  const cancelled = new AbortController()
  cancelled.abort()
  await expect(loadReaderSnapshotCover(source, false, cancelled.signal)).rejects.toMatchObject({ name: 'AbortError' })
  expect(readNativeCover).not.toHaveBeenCalled()
  readNativeCover.mockResolvedValue({ mimeType: 'image/jpeg', data: 'Y292ZXI=' })
  const finished = new AbortController()
  await loadReaderSnapshotCover(source, false, finished.signal)
  finished.abort()
  expect(cancelNativeCover).not.toHaveBeenCalled()
})

test('旧 WebView 缺少取消检查和 UUID 方法时仍可通过 Android 原生入口读取和取消', async () => {
  resources = createAndroidResourceResolver(nativeClient)
  const nativeSignal = new AbortController().signal
  Object.defineProperty(nativeSignal, 'throwIfAborted', { value: undefined })
  const original = Object.getOwnPropertyDescriptor(crypto, 'randomUUID')
  Object.defineProperty(crypto, 'randomUUID', { configurable: true, value: undefined })
  try {
    readNativeCover.mockResolvedValue({ mimeType: 'image/jpeg', data: 'YQ==' })
    if (!resources.readRemoteImage.available) throw new Error('缺少 Android 图片读取入口')
    const reader = resources.readRemoteImage.api
    expect((await reader.getBlob(source, { signal: nativeSignal, timeoutMs: 10000 })).size).toBe(1)
    const stopped = new AbortController()
    stopped.abort()
    Object.defineProperties(stopped.signal, {
      throwIfAborted: { value: undefined }, reason: { value: undefined },
    })
    await expect(reader.getBlob(source, { signal: stopped.signal, timeoutMs: 3000 }))
      .rejects.toMatchObject({ name: 'AbortError' })
    expect(readNativeCover).toHaveBeenCalledOnce()
  } finally {
    if (original) Object.defineProperty(crypto, 'randomUUID', original)
    else Reflect.deleteProperty(crypto, 'randomUUID')
  }
})
