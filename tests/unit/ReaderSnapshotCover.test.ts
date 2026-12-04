import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { loadReaderSnapshotCover } from '@/services/ReaderSnapshotCover'

const candidates = vi.hoisted(() => vi.fn())
vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: { getImageRouteCandidates: candidates },
}))

const source = 'https://img-a.test/media/albums/12_3x4.jpg?v=2'
const imageResponse = () => ({ ok: true, blob: async () => new Blob(['cover'], { type: 'image/jpeg' }) })
const unavailable = { ok: false, status: 503 }
const fetchCover = vi.fn()

beforeEach(() => {
  vi.stubGlobal('fetch', fetchCover.mockReset())
  candidates.mockReset().mockResolvedValue({ hosts: ['img-a.test', 'img-b.test', 'https://img-b.test', 'img-c.test'] })
})

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

test('本地缩略图直接保存图片数据', async () => {
  fetchCover.mockResolvedValue(imageResponse())
  const dataUrl = await loadReaderSnapshotCover('/pdf-page/first.png', true, new AbortController().signal)
  expect(dataUrl).toBe('data:image/jpeg;base64,Y292ZXI=')
  expect(candidates).not.toHaveBeenCalled()
})

test('远程原地址失败后按线路顺序读取同一张图，保存缩略图', async () => {
  fetchCover.mockResolvedValueOnce(unavailable).mockResolvedValueOnce(unavailable).mockResolvedValue(imageResponse())
  const bitmap = { width: 900, height: 1200, close: vi.fn() }
  vi.stubGlobal('createImageBitmap', vi.fn().mockResolvedValue(bitmap))
  const drawImage = vi.fn()
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue({ fillRect: vi.fn(), drawImage } as unknown as CanvasRenderingContext2D)
  vi.spyOn(HTMLCanvasElement.prototype, 'toDataURL').mockReturnValue('data:image/jpeg;base64,Yg==')
  const signal = new AbortController().signal
  await expect(loadReaderSnapshotCover(source, false, signal)).resolves.toBe('data:image/jpeg;base64,Yg==')
  expect(fetchCover.mock.calls).toEqual(['a', 'b', 'c'].map((host) => [source.replace('img-a', 'img-' + host), { signal }]))
  expect(drawImage).toHaveBeenCalledWith(bitmap, 0, 0, 270, 360)
  expect(bitmap.close).toHaveBeenCalled()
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
    expect(signal).toBe(controller.signal)
    controller.abort()
    return Promise.reject(signal.reason)
  })
  await expect(loadReaderSnapshotCover(source, false, controller.signal)).rejects.toMatchObject({ name: 'AbortError' })
  expect(fetchCover).toHaveBeenCalledTimes(2)
})
