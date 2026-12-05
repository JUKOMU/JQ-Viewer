import { beforeEach, describe, expect, test, vi } from 'vitest'

const mocks = vi.hoisted(() => ({
  online: {
    addListener: vi.fn(),
    search: vi.fn(),
    applyApiRoute: vi.fn(),
    getUsedDomain: vi.fn(),
  },
  local: {
    addListener: vi.fn(),
    getDownloadedPhoto: vi.fn(),
    setApiRoutePreference: vi.fn(),
    setImageRoutePreference: vi.fn(),
    readReaderSnapshotCover: vi.fn(),
    cancelReaderSnapshotCover: vi.fn(),
  },
  registerPlugin: vi.fn(),
}))

vi.mock('@capacitor/core', () => ({
  registerPlugin: mocks.registerPlugin,
}))

describe('JmcomicNativeClient', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.registerPlugin.mockImplementation((name: string) =>
      name === 'Jmcomic' ? mocks.online : mocks.local,
    )
  })

  test('将在线 API 和客户端状态事件路由到 Jmcomic 插件', async () => {
    const { jmcomicNativeClient } = await import('@/services/jmcomic/JmcomicNativeClient')
    const query = { query: { keyword: 'keyword' } }
    const listener = vi.fn()

    await jmcomicNativeClient.search(query)
    await jmcomicNativeClient.addListener('clientStateChanged', listener)

    expect(mocks.online.search).toHaveBeenCalledWith(query)
    expect(mocks.online.addListener).toHaveBeenCalledWith('clientStateChanged', listener)
    expect(mocks.local.addListener).not.toHaveBeenCalled()
  })

  test('将已下载内容和本地事件路由到 JqViewer 插件', async () => {
    const { jmcomicNativeClient } = await import('@/services/jmcomic/JmcomicNativeClient')
    const options = { albumId: 'album', chapterId: 'chapter' }
    const listener = vi.fn()

    await jmcomicNativeClient.getDownloadedPhoto(options)
    await jmcomicNativeClient.addListener('downloadProgress', listener)

    expect(mocks.local.getDownloadedPhoto).toHaveBeenCalledWith(options)
    expect(mocks.local.addListener).toHaveBeenCalledWith('downloadProgress', listener)
    expect(mocks.online.addListener).not.toHaveBeenCalled()
  })

  test('将运行时线路操作路由到在线客户端、线路偏好路由到本地设置', async () => {
    const { jmcomicNativeClient } = await import('@/services/jmcomic/JmcomicNativeClient')
    const route = { mode: 'manual' as const, domain: 'api.example' }
    const imageRoute = { mode: 'manual' as const, host: 'cdn.example' }

    await jmcomicNativeClient.applyApiRoute(route)
    await jmcomicNativeClient.setApiRoutePreference(route)
    await jmcomicNativeClient.setImageRoutePreference(imageRoute)

    expect(mocks.online.applyApiRoute).toHaveBeenCalledWith(route)
    expect(mocks.local.setApiRoutePreference).toHaveBeenCalledWith(route)
    expect(mocks.local.setImageRoutePreference).toHaveBeenCalledWith(imageRoute)
  })

  test('封面读取与取消使用同一个本地插件', async () => {
    const { jmcomicNativeClient } = await import('@/services/jmcomic/JmcomicNativeClient')
    const options = { requestId: 'cover-1', url: 'https://example.com/cover.jpg', timeoutMs: 5000 }
    await jmcomicNativeClient.readReaderSnapshotCover(options)
    await jmcomicNativeClient.cancelReaderSnapshotCover({ requestId: options.requestId })
    expect(mocks.local.readReaderSnapshotCover).toHaveBeenCalledWith(options)
    expect(mocks.local.cancelReaderSnapshotCover).toHaveBeenCalledWith({ requestId: 'cover-1' })
  })
})
