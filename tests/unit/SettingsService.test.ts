import { beforeEach, describe, expect, test, vi } from 'vitest'
import type { AllSettings, ImageRoutePreference } from '@/services/JmcomicTypes'

const getAllSettings = vi.hoisted(() => vi.fn())
const getImageRoutePreference = vi.hoisted(() => vi.fn())
const setPreloadConcurrency = vi.hoisted(() => vi.fn())
const setDownloadConcurrency = vi.hoisted(() => vi.fn())
const setReaderAutoPlayInterval = vi.hoisted(() => vi.fn())
const setReaderWidthPercent = vi.hoisted(() => vi.fn())

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise
    reject = rejectPromise
  })
  return { promise, resolve, reject }
}

vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: {
    getAllSettings,
    getImageRoutePreference,
    setPreloadConcurrency,
    setDownloadConcurrency,
    setReaderAutoPlayInterval,
    setReaderWidthPercent,
  },
}))

const legacySettings: AllSettings = {
  readerPreloadPages: 15,
  preloadConcurrency: 6,
  downloadConcurrency: 6,
  downloadPublic: false,
  cacheCapacityMb: 256,
  ocrEnabled: true,
  readerDisplayMode: 'vertical',
  readerScreenOrientation: 'auto',
  readerBrightness: -1,
  readerKeepScreenOn: true,
  readerVolumeNavigation: false,
}

describe('SettingsService', () => {
  beforeEach(() => {
    vi.resetModules()
    getAllSettings.mockReset()
    setPreloadConcurrency.mockReset()
    setDownloadConcurrency.mockReset()
    setReaderAutoPlayInterval.mockReset()
    setReaderWidthPercent.mockReset()
  })

  test('旧版设置缺少阅读结束工具栏字段时默认开启', async () => {
    getAllSettings.mockResolvedValue(legacySettings)

    const { initSettings, SettingsStore } = await import('@/services/SettingsService')
    await initSettings()

    expect(SettingsStore.getReaderAutoShowToolbarAtEnd()).toBe(true)
    expect(SettingsStore.getCacheCapacityMb()).toBe(256)
    SettingsStore.setReaderAutoShowToolbarAtEnd(false)
    expect(SettingsStore.getReaderAutoShowToolbarAtEnd()).toBe(false)
  })

  test('首次优选前使用内置封面线路，迟到的测速设置快照不能覆盖手动切线', async () => {
    const initial = { imageRouteMode: 'auto' as const, imageRouteHost: '', albumCoverHost: 'default.test' }
    getImageRoutePreference.mockResolvedValue(initial)
    const { refreshImageRouteSettings, SettingsStore } = await import('@/services/SettingsService')
    await refreshImageRouteSettings()
    expect(getAllSettings).not.toHaveBeenCalled()
    expect(SettingsStore.getImageRouteHost()).toBe('')
    expect(SettingsStore.getAlbumCoverHost()).toBe('default.test')
    const snapshot = deferred<ImageRoutePreference>()
    getImageRoutePreference.mockReturnValue(snapshot.promise)
    const refresh = refreshImageRouteSettings()
    SettingsStore.setImageRoute('manual', 'chosen.test')
    snapshot.resolve({ ...initial, albumCoverHost: 'old.test' })
    await refresh
    expect(SettingsStore.getAlbumCoverHost()).toBe('chosen.test')
  })

  test('设置加载期间写入的自动播放间隔不会被旧值覆盖', async () => {
    const settingsLoad = deferred<AllSettings>()
    getAllSettings.mockReturnValue(settingsLoad.promise)

    const { initSettings, SettingsStore } = await import('@/services/SettingsService')
    const initialization = initSettings()
    SettingsStore.setReaderAutoPlayInterval(3.5)
    settingsLoad.resolve({ ...legacySettings, readerAutoPlayInterval: 9 })
    await initialization

    expect(SettingsStore.getReaderAutoPlayInterval()).toBe(3.5)
  })

  test('并发初始化共享加载任务，自动播放保存等待加载后的回滚基线', async () => {
    const settingsLoad = deferred<AllSettings>()
    getAllSettings.mockReturnValue(settingsLoad.promise)
    setReaderAutoPlayInterval.mockRejectedValue(new Error('save failed'))

    const { initSettings, persistReaderAutoPlayInterval, SettingsStore } =
      await import('@/services/SettingsService')
    const firstInitialization = initSettings()
    const secondInitialization = initSettings()
    const saving = persistReaderAutoPlayInterval(3.5)
    const saveFailure = expect(saving).rejects.toThrow('save failed')
    expect(getAllSettings).toHaveBeenCalledTimes(1)
    expect(setReaderAutoPlayInterval).not.toHaveBeenCalled()

    settingsLoad.resolve({ ...legacySettings, readerAutoPlayInterval: 9 })
    await Promise.all([firstInitialization, secondInitialization])
    await saveFailure

    expect(setReaderAutoPlayInterval).toHaveBeenCalledWith(3.5)
    expect(SettingsStore.getReaderAutoPlayInterval()).toBe(9)
  })

  test('新原生返回 requested 和 effective 时缓存用户设置值', async () => {
    getAllSettings.mockResolvedValue({
      ...legacySettings,
      cacheCapacityMb: 332,
      cacheRequestedMb: 1024,
      cacheEffectiveMb: 332,
    })

    const { initSettings, SettingsStore } = await import('@/services/SettingsService')
    await initSettings()

    expect(SettingsStore.getCacheCapacityMb()).toBe(1024)
  })

  test('预加载并发持久化失败时回滚内存缓存', async () => {
    getAllSettings.mockResolvedValue(legacySettings)
    setPreloadConcurrency.mockRejectedValue(new Error('native failure'))

    const { initSettings, SettingsStore, persistPreloadConcurrency } =
      await import('@/services/SettingsService')
    await initSettings()

    await expect(persistPreloadConcurrency(9)).rejects.toThrow('native failure')
    expect(SettingsStore.getPreloadConcurrency()).toBe(6)
  })

  test('下载并发持久化失败时回滚内存缓存', async () => {
    getAllSettings.mockResolvedValue(legacySettings)
    setDownloadConcurrency.mockResolvedValue({ success: false })

    const { initSettings, SettingsStore, persistDownloadConcurrency } =
      await import('@/services/SettingsService')
    await initSettings()

    await expect(persistDownloadConcurrency(10)).rejects.toThrow('保存失败')
    expect(SettingsStore.getDownloadConcurrency()).toBe(6)
  })

  test('预加载并发连续保存均失败时回滚到最后确认值', async () => {
    getAllSettings.mockResolvedValue(legacySettings)
    const first = deferred<{ success: boolean }>()
    const second = deferred<{ success: boolean }>()
    setPreloadConcurrency.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)

    const { initSettings, SettingsStore, persistPreloadConcurrency } =
      await import('@/services/SettingsService')
    await initSettings()

    const firstSave = persistPreloadConcurrency(8)
    const secondSave = persistPreloadConcurrency(10)
    const firstFailure = expect(firstSave).rejects.toThrow('first failure')
    const secondFailure = expect(secondSave).rejects.toThrow('second failure')

    await vi.waitFor(() => expect(setPreloadConcurrency).toHaveBeenCalledTimes(1))
    first.reject(new Error('first failure'))
    await firstFailure
    await vi.waitFor(() => expect(setPreloadConcurrency).toHaveBeenCalledTimes(2))
    second.reject(new Error('second failure'))
    await secondFailure

    expect(setPreloadConcurrency.mock.calls).toEqual([[8], [10]])
    expect(SettingsStore.getPreloadConcurrency()).toBe(6)
  })

  test('预加载并发前一笔成功后一笔失败时回滚到前一笔', async () => {
    getAllSettings.mockResolvedValue(legacySettings)
    const first = deferred<{ success: boolean }>()
    const second = deferred<{ success: boolean }>()
    setPreloadConcurrency.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)

    const { initSettings, SettingsStore, persistPreloadConcurrency } =
      await import('@/services/SettingsService')
    await initSettings()

    const firstSave = persistPreloadConcurrency(8)
    const secondSave = persistPreloadConcurrency(10)
    const secondFailure = expect(secondSave).rejects.toThrow('保存失败')

    await vi.waitFor(() => expect(setPreloadConcurrency).toHaveBeenCalledTimes(1))
    first.resolve({ success: true })
    await firstSave
    await vi.waitFor(() => expect(setPreloadConcurrency).toHaveBeenCalledTimes(2))
    second.resolve({ success: false })
    await secondFailure

    expect(SettingsStore.getPreloadConcurrency()).toBe(8)
  })

  test('下载并发前一笔失败后一笔成功时保留后一笔', async () => {
    getAllSettings.mockResolvedValue(legacySettings)
    const first = deferred<{ success: boolean }>()
    const second = deferred<{ success: boolean }>()
    setDownloadConcurrency.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)

    const { initSettings, SettingsStore, persistDownloadConcurrency } =
      await import('@/services/SettingsService')
    await initSettings()

    const firstSave = persistDownloadConcurrency(8)
    const secondSave = persistDownloadConcurrency(10)
    const firstFailure = expect(firstSave).rejects.toThrow('first failure')

    await vi.waitFor(() => expect(setDownloadConcurrency).toHaveBeenCalledTimes(1))
    first.reject(new Error('first failure'))
    await firstFailure
    await vi.waitFor(() => expect(setDownloadConcurrency).toHaveBeenCalledTimes(2))
    second.resolve({ success: true })
    await secondSave

    expect(SettingsStore.getDownloadConcurrency()).toBe(10)
  })
  test.each([
    [legacySettings, null],
    [{ ...legacySettings, readerWidthPercent: 0 }, 0],
    [{ ...legacySettings, readerWidthPercent: 42 }, 42],
  ])('宽度设置初始化为快照值或自动适配 %#', async (settings, expected) => {
    getAllSettings.mockResolvedValue(settings)
    const { initSettings, SettingsStore } = await import('@/services/SettingsService')
    await initSettings()

    expect(SettingsStore.getReaderWidthPercent()).toBe(expected)
  })

  test('读取全部设置失败时仍可单独保存宽度', async () => {
    getAllSettings.mockRejectedValue(new Error('read failed'))
    setReaderWidthPercent.mockResolvedValue({ success: true })
    const { initSettings, persistReaderWidthPercent, SettingsStore } = await import('@/services/SettingsService')
    await initSettings()
    await persistReaderWidthPercent(60)

    expect(setReaderWidthPercent).toHaveBeenCalledWith(60)
    expect(SettingsStore.getReaderWidthPercent()).toBe(60)
    getAllSettings.mockResolvedValueOnce({ ...legacySettings, readerWidthPercent: 45 })
    await initSettings()
    setReaderWidthPercent.mockResolvedValueOnce({ success: false })
    await expect(persistReaderWidthPercent(80)).rejects.toThrow('保存显示宽度失败')
    expect(SettingsStore.getReaderWidthPercent()).toBe(45)
  })

  test('宽度立刻更新，连续写入时只在最新一笔失败后恢复已保存值', async () => {
    getAllSettings.mockResolvedValue({ ...legacySettings, readerWidthPercent: 42 })
    const first = deferred<{ success: boolean }>()
    setReaderWidthPercent
      .mockReturnValueOnce(first.promise)
      .mockResolvedValueOnce({ success: false })
      .mockResolvedValueOnce({ success: true })
    const { initSettings, SettingsStore, persistReaderWidthPercent } =
      await import('@/services/SettingsService')
    await initSettings()

    const firstSave = persistReaderWidthPercent(60)
    expect(SettingsStore.getReaderWidthPercent()).toBe(60)
    const secondSave = persistReaderWidthPercent(80)
    const secondFailure = expect(secondSave).rejects.toThrow('保存显示宽度失败')
    expect(SettingsStore.getReaderWidthPercent()).toBe(80)
    await Promise.resolve()
    expect(setReaderWidthPercent.mock.calls).toEqual([[60]])

    first.resolve({ success: true })
    await firstSave
    await secondFailure
    expect(SettingsStore.getReaderWidthPercent()).toBe(60)

    await persistReaderWidthPercent(null)
    expect(setReaderWidthPercent.mock.calls).toEqual([[60], [80], [null]])
    expect(SettingsStore.getReaderWidthPercent()).toBeNull()
  })
})
