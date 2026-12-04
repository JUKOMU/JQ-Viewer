import { afterEach, expect, test, vi } from 'vitest'
import { readSnapshotCoverDataUrl } from '@/composables/useReaderSnapshotMetadata'

afterEach(() => vi.unstubAllGlobals())

test('缓存图片转换后可随快照保存，读取不再依赖原资源', async () => {
  const fetch = vi.fn().mockResolvedValue({
    ok: true,
    blob: async () => new Blob(['cover'], { type: 'image/png' }),
  })
  vi.stubGlobal('fetch', fetch)
  const coverUrl = await readSnapshotCoverDataUrl('/pdf-page/cached.png')
  const restored = JSON.parse(JSON.stringify({ coverUrl }))
  expect(restored.coverUrl).toBe('data:image/png;base64,Y292ZXI=')
  expect(atob(restored.coverUrl.split(',')[1])).toBe('cover')
  expect(fetch).toHaveBeenCalledTimes(1)
})

test('资源读取失败时不生成封面数据', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: false, status: 404 }))
  await expect(readSnapshotCoverDataUrl('/missing')).rejects.toThrow('404')
})

test('超过 256 KiB 的封面跳过内嵌', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({
    ok: true,
    blob: async () => new Blob([new Uint8Array(256 * 1024 + 1)]),
  }))
  await expect(readSnapshotCoverDataUrl('/pdf-page/long.png')).resolves.toBeNull()
})
