/* eslint-disable vue/one-component-per-file -- test-only route fixtures */
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { defineComponent, h, inject, onMounted, ref } from 'vue'
import { createMemoryHistory, createRouter, useRoute } from 'vue-router'
import { afterAll, afterEach, beforeAll, beforeEach, expect, test, vi } from 'vitest'
import { createReaderMetadataUpdaterKey, type ReaderMetadataPatch } from '@/composables/useReaderSnapshotMetadata'
import { SettingsStore } from '@/services/SettingsService'

const mocks = vi.hoisted(() => ({ consumeLaunchRoute: vi.fn(), loadCover: vi.fn() }))
vi.mock('@/services/ReaderSnapshotCover', () => ({ loadReaderSnapshotCover: mocks.loadCover }))
vi.mock('@/runtime/runtimeContext', () => ({ getRuntime: () => ({ resources: {} }) }))
vi.mock('@ionic/vue', () => ({
  IonApp: defineComponent({ setup: (_, { slots }) => () => h('main', slots.default?.()) }),
  IonPage: defineComponent({ setup: (_, { slots }) => () => h('section', slots.default?.()) }),
  IonContent: defineComponent({ setup: (_, { slots }) => () => h('div', slots.default?.()) }),
  IonHeader: defineComponent({ setup: (_, { slots }) => () => h('header', slots.default?.()) }),
  IonToolbar: defineComponent({ setup: (_, { slots }) => () => h('div', slots.default?.()) }),
  IonIcon: defineComponent({ props: ['icon'], setup: () => () => h('i') }),
}))
vi.mock('@/components/menu/MainMenu.vue', () => ({ default: { render: () => null } }))
vi.mock('@/components/common/DesktopRouteTrail.vue', () => ({ default: { render: () => null } }))
vi.mock('@/components/common/RouteSwitchButton.vue', () => ({ default: { render: () => null } }))
vi.mock('@/components/account/DailyCheckInPanel.vue', () => ({ default: { render: () => null } }))
vi.mock('@/components/common/MenuToggleButton.vue', () => ({ default: { render: () => null } }))
vi.mock('@/components/search/KeywordSearchBar.vue', () => ({ default: { render: () => null } }))
vi.mock('@/composables/useDesktopBackButton', () => ({ useDesktopBackButton: () => {} }))
vi.mock('@/composables/useSideMenuState', () => ({
  useSideMenuState: () => ({ isMenuNavigation: ref(false), isWideMenu: ref(false) }),
}))
vi.mock('@/composables/useAuth', () => ({ useAuth: () => ({ userInfo: ref(null) }) }))
vi.mock('@/composables/useApiRoute', () => ({ useApiRoute: () => ({}) }))
vi.mock('@/composables/networkProbeStore', () => ({
  initNetworkProbeStore: vi.fn(), disposeNetworkProbeStore: vi.fn(),
}))
vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: {
    consumeLaunchRoute: mocks.consumeLaunchRoute,
    getImageRouteCandidates: async () => ({ hosts: ['chosen.test'] }),
    addLaunchRouteListener: async () => ({ remove: vi.fn() }),
    addClientStateListener: async () => ({ remove: vi.fn() }),
  },
  showToast: vi.fn(),
}))
vi.mock('@/services/UpdateService', () => ({ UpdateService: {} }))
vi.mock('@/services/UpdatePromptService', () => ({ presentUpdatePrompt: vi.fn() }))

import App from '@/App.vue'
import HomePage from '@/views/HomePage.vue'

const storageKey = 'jq_reader_route_restore'
const chapterPath = '/album/album-1/read/chapter-1'
let wrapper: VueWrapper
let createUpdater: () => (metadata: ReaderMetadataPatch) => boolean
let updatePage: (page: number) => void
let mountedFiles: string[] = []

beforeAll(() => {
  vi.stubGlobal('IntersectionObserver', class {
    constructor(private notify: (entries: { target: Element; isIntersecting: boolean }[]) => void) {}
    observe(target: Element) { this.notify([{ target, isIntersecting: true }]) }
    unobserve() {}
  })
})
afterAll(() => vi.unstubAllGlobals())

const Reader = defineComponent({
  name: 'SnapshotReader',
  setup() {
    const factory = inject(createReaderMetadataUpdaterKey)!
    const injectPage = inject<(page: number) => void>('updateReaderCurrentPage')!
    const fileRef = useRoute().query.fileRef as string
    onMounted(() => {
      createUpdater = factory
      updatePage = injectPage
      if (fileRef) mountedFiles.push(fileRef)
    })
    return () => h('div')
  },
})

async function openApp(path: string) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', redirect: '/home' },
      { path: '/home', component: HomePage },
      { path: '/search', component: { render: () => null } },
      { path: '/album/:albumId/read/:chapterId', component: Reader },
      { path: '/pdf-reader', component: Reader },
      { path: '/cbz-reader', component: Reader },
    ],
  })
  await router.push(path)
  wrapper = mount(App, { global: { plugins: [router] } })
  await flushPromises()
  await vi.advanceTimersByTimeAsync(3000)
  return router
}

function snapshot() {
  return JSON.parse(localStorage.getItem(storageKey)!)
}

beforeEach(() => {
  SettingsStore.setImageRoute('auto', '')
  vi.useFakeTimers()
  localStorage.clear()
  mountedFiles = []
  mocks.consumeLaunchRoute.mockReset().mockResolvedValue({})
  mocks.loadCover.mockReset().mockResolvedValue('data:image/png;base64,Yg==')
})

test.each(['/pdf-reader', '/cbz-reader'])('%s 同格式通知切换文件会重新初始化阅读器', async (path) => {
  const router = await openApp(`${path}?fileRef=A&readingContext=file`)
  const oldUpdate = createUpdater()
  await router.push(`${path}?fileRef=B&readingContext=file&albumId=album-2`)
  await flushPromises()
  expect(mountedFiles).toEqual(['A', 'B'])
  expect(oldUpdate({ title: '文件 A' })).toBe(false)
  createUpdater()({ title: '文件 B', thumbnailUrl: '/thumb/B' })
  await flushPromises()
  expect(snapshot()).toMatchObject({ title: '文件 B', coverDataUrl: 'data:image/png;base64,Yg==' })
  expect(snapshot().coverUrl).toBeUndefined()
  expect(snapshot().thumbnailUrl).toBeUndefined()
  await router.replace(`${path}?fileRef=B&readingContext=file&albumId=album-2&page=3`)
  await flushPromises()
  expect(mountedFiles).toEqual(['A', 'B'])
})

afterEach(() => {
  wrapper?.unmount()
  vi.clearAllTimers()
  vi.useRealTimers()
})

test('入口信息写入快照，翻页写入保留标题和封面', async () => {
  await openApp(`${chapterPath}?title=章节一&coverUrl=https://example.com/cover.jpg`)
  updatePage(8)
  expect(snapshot()).toMatchObject({
    title: '章节一', coverUrl: 'https://example.com/cover.jpg', coverDataUrl: 'data:image/png;base64,Yg==', currentPage: 8,
  })
  expect(mocks.loadCover).toHaveBeenCalledTimes(1)
})

test('切换作品和更换封面立即取消旧任务，晚到的结果不能覆盖当前快照', async () => {
  const complete: Array<(value: string) => void> = []
  mocks.loadCover.mockImplementation(() => new Promise<string>((resolve) => complete.push(resolve)))
  const router = await openApp(chapterPath + '?coverUrl=/a.jpg')
  await router.push('/album/album-2/read/chapter-2?coverUrl=/b.jpg')
  expect(mocks.loadCover.mock.calls[0][2].aborted).toBe(true)
  const update = createUpdater()
  update({ coverUrl: '/new-b.jpg' })
  update({ coverUrl: '/new-b.jpg' })
  expect(mocks.loadCover.mock.calls[1][2].aborted).toBe(true)
  expect(mocks.loadCover).toHaveBeenCalledTimes(3)
  updatePage(9)
  complete[2]('data:image/png;base64,Yg==')
  complete[1]('stale')
  complete[0]('stale')
  await flushPromises()
  expect(snapshot()).toMatchObject({ coverUrl: '/new-b.jpg', coverDataUrl: 'data:image/png;base64,Yg==', currentPage: 9 })
  update({ coverUrl: '/next.jpg' })
  expect(snapshot().coverDataUrl).toBeUndefined()
  await router.push('/home')
  expect(mocks.loadCover.mock.calls[3][2].aborted).toBe(true)
  complete[3]('stale')
  await flushPromises()
  expect(snapshot()).toBeNull()
})

test('取图失败仍保留原始 URL，相同快照重复同步不会重试', async () => {
  mocks.loadCover.mockRejectedValue(new Error('没有可用图片线路'))
  await openApp(chapterPath + '?coverUrl=/cover.jpg')
  createUpdater()({ coverUrl: '/cover.jpg' })
  expect(snapshot().coverUrl).toBe('/cover.jpg')
  expect(snapshot().coverDataUrl).toBeUndefined()
  expect(mocks.loadCover).toHaveBeenCalledTimes(1)
})

test('冷启动先取得的元数据随快照创建写入', async () => {
  let finishLaunch!: (value: object) => void
  mocks.consumeLaunchRoute.mockImplementationOnce(() => new Promise((resolve) => {
    finishLaunch = resolve
  }))
  await openApp(chapterPath)
  const update = createUpdater()
  update({ title: '章节一', coverUrl: '/thumb/chapter-1/1' })
  expect(localStorage.getItem(storageKey)).toBeNull()
  finishLaunch({})
  await flushPromises()
  expect(snapshot()).toMatchObject({ title: '章节一', coverUrl: '/thumb/chapter-1/1' })
})

test('重复同步同一对象保留补齐字段，切章后拒绝旧结果', async () => {
  const router = await openApp(chapterPath)
  const update = createUpdater()
  update({ title: '章节一', coverUrl: '/thumb/chapter-1/1' })
  await router.replace(`${chapterPath}?page=5`)
  await flushPromises()
  expect(snapshot()).toMatchObject({ title: '章节一', coverUrl: '/thumb/chapter-1/1' })
  const previousUpdate = createUpdater()
  await router.replace('/album/album-1/read/chapter-2?title=章节二')
  await flushPromises()
  expect(previousUpdate({ title: '过期标题', coverUrl: '/thumb/chapter-1/1' })).toBe(false)
  expect(snapshot().title).toBe('章节二')
  expect(snapshot().coverUrl).toBeUndefined()
})

test.each([['?page=3', 3], ['', 0]])('切章后立即中断按目标章节恢复 %s', async (query, page) => {
  const router = await openApp(chapterPath)
  updatePage(40)
  const target = '/album/album-1/read/chapter-2' + query
  await router.replace(target)
  expect(snapshot()).toMatchObject({ fullPath: target, currentPage: page })
  wrapper.unmount()
  const restarted = await openApp('/home')
  await wrapper.get('button[aria-label="继续阅读 未命名作品"]').trigger('click')
  await flushPromises()
  expect(restarted.currentRoute.value.fullPath).toBe(target)
})

test('退出后再进相同路径也丢弃上次读取的结果', async () => {
  const router = await openApp(chapterPath)
  const update = createUpdater()
  await router.push('/home')
  await flushPromises()
  await router.push(chapterPath)
  await flushPromises()
  expect(update({ title: '过期标题' })).toBe(false)
  expect(snapshot().title).toBeUndefined()
})

test('同一合订本的不同章节各自保存展示信息', async () => {
  const router = await openApp('/pdf-reader?fileRef=book&readingContext=chapter&chapterId=1&chapterStartPage=1')
  createUpdater()({ title: '第一章', coverUrl: '/pdf-page/first.png' })
  await router.replace('/pdf-reader?fileRef=book&readingContext=chapter&chapterId=2&chapterStartPage=10')
  await flushPromises()
  expect(snapshot().title).toBeUndefined()
  expect(snapshot().coverUrl).toBeUndefined()
})

test('旧快照点击继续后恢复并补写新字段', async () => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 6, savedAt: Date.now(),
  }))
  const router = await openApp('/home')
  expect(router.currentRoute.value.path).toBe('/home')
  expect(wrapper.text()).toContain('第 6 页')
  expect(wrapper.find('img').exists()).toBe(false)
  await wrapper.get('button[aria-label="继续阅读 未命名作品"]').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.path).toBe(chapterPath)
  expect(router.currentRoute.value.query.page).toBe('6')
  createUpdater()({ title: '章节一', coverUrl: '/thumb/chapter-1/1' })
  expect(snapshot()).toMatchObject({
    title: '章节一', coverUrl: '/thumb/chapter-1/1', currentPage: 6, fromPath: '/home',
  })
})

test('有效中断留在首页展示快照，等待期间不续期也不撤下提示', async () => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 18, savedAt: Date.now(),
    title: '章节一', coverUrl: 'https://example.com/cover.jpg', coverDataUrl: 'data:image/png;base64,YQ==',
  }))
  const router = await openApp('/')
  expect(router.currentRoute.value.path).toBe('/home')
  expect(wrapper.text()).toContain('章节一')
  expect(wrapper.text()).toContain('第 18 页')
  expect(wrapper.get('img').attributes('src')).toBe('data:image/png;base64,YQ==')
  await wrapper.get('img').trigger('load')
  expect(snapshot()).toBeNull()
  expect(mocks.loadCover).not.toHaveBeenCalled()
  await vi.advanceTimersByTimeAsync(180_000)
  expect(snapshot()).toBeNull()
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(true)
})

test.each([false, true])('没有有效中断时不展示卡片，快照过期：%s', async (expired) => {
  if (expired) localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 18, savedAt: Date.now() - 120_001,
  }))
  await openApp('/home')
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(false)
  expect(snapshot()).toBeNull()
})

test.each(['/home', '/pdf-reader?fileRef=notification'])('外部启动 %s 优先，不展示上次中断', async (target) => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 18, savedAt: Date.now(),
  }))
  mocks.consumeLaunchRoute.mockResolvedValueOnce({ route: target })
  const router = await openApp('/home')
  expect(router.currentRoute.value.fullPath).toBe(target)
  await router.push('/home')
  await flushPromises()
  await vi.advanceTimersByTimeAsync(3000)
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(false)
})

test('从其他页面启动或正常退出阅读器后回到首页不提示', async () => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 18, savedAt: Date.now(),
  }))
  const router = await openApp('/search')
  await router.push('/home')
  await flushPromises()
  await vi.advanceTimersByTimeAsync(3000)
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(false)
  await router.push(chapterPath)
  await flushPromises()
  updatePage(5)
  await router.push('/home')
  await flushPromises()
  await vi.advanceTimersByTimeAsync(3000)
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(false)
  expect(snapshot()).toBeNull()
})

test.each([
  [chapterPath, '/search'],
  ['/pdf-reader?fileRef=book&readingContext=file', '/home'],
  ['/cbz-reader?fileRef=book&readingContext=file', ''],
])('继续 %s 保留原路由、页码和返回来源，回首页不再显示卡片', async (fullPath, fromPath) => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath, fromPath, currentPage: 18, savedAt: Date.now(),
    title: '阅读内容', coverDataUrl: 'data:image/png;base64,YQ==',
  }))
  const router = await openApp('/home')
  await wrapper.get('button[aria-label="继续阅读 阅读内容"]').trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.path).toBe(fullPath.split('?')[0])
  expect(router.currentRoute.value.query.page).toBe('18')
  expect(snapshot()).toMatchObject({ title: '阅读内容', currentPage: 18, coverDataUrl: 'data:image/png;base64,YQ==' })
  if (fromPath) {
    router.back()
    await flushPromises()
    expect(router.currentRoute.value.path).toBe(fromPath)
  }
  await router.push('/home')
  await flushPromises()
  await vi.advanceTimersByTimeAsync(3000)
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(false)
})

test('恢复及返回首页导航均抛错后，继续阅读卡片可再次点击', async () => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 8, savedAt: Date.now(),
  }))
  const router = await openApp('/home')
  const error = new Error('导航失败')
  const onError = vi.fn()
  wrapper.vm.$.appContext.config.errorHandler = onError
  vi.spyOn(router, 'replace').mockRejectedValueOnce(error).mockRejectedValueOnce(error)
  const button = 'button[aria-label="继续阅读 未命名作品"]'
  await wrapper.get(button).trigger('click')
  await flushPromises()
  expect(onError.mock.calls[0][0]).toBe(error)
  await wrapper.get(button).trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.path).toBe(chapterPath)
  expect(router.currentRoute.value.query.page).toBe('8')
})

test('关闭消费提示并在动画结束后撤下卡片，不导航', async () => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 18, savedAt: Date.now(), title: '章节一',
  }))
  const router = await openApp('/home')
  await wrapper.get('button[aria-label="关闭继续阅读"]').trigger('click')
  expect(router.currentRoute.value.path).toBe('/home')
  expect(wrapper.text()).toContain('章节一')
  expect(wrapper.get('button[aria-label="继续阅读 章节一"]').attributes('disabled')).toBeDefined()
  await wrapper.get('.home-title-track').trigger('animationend')
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(false)
  await router.push('/search')
  await router.push('/home')
  await flushPromises()
  await vi.advanceTimersByTimeAsync(3000)
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(false)
})

test('关闭动画尚未结束就离开首页，返回后也不再提示', async () => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 18, savedAt: Date.now(),
  }))
  const router = await openApp('/home')
  await wrapper.get('button[aria-label="关闭继续阅读"]').trigger('click')
  await router.push('/search')
  await router.push('/home')
  await flushPromises()
  await vi.advanceTimersByTimeAsync(3000)
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(false)
})

test('进入其他作品后消费旧提示', async () => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 18, savedAt: Date.now(), title: '旧章节',
  }))
  const router = await openApp('/home')
  await router.push('/album/album-2/read/chapter-2')
  await flushPromises()
  expect(snapshot().title).toBeUndefined()
  await router.push('/home')
  await flushPromises()
  await vi.advanceTimersByTimeAsync(3000)
  expect(wrapper.find('button[aria-label="关闭继续阅读"]').exists()).toBe(false)
})

test('快照失败后使用当前远程线路，重试从快照开始且保持在首页', async () => {
  const coverUrl = 'https://example.com/media/albums/12.jpg?v=2'
  const coverDataUrl = 'data:image/png;base64,YQ=='
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 3, savedAt: Date.now(),
    title: '章节一', coverDataUrl, coverUrl,
  }))
  const router = await openApp('/home')
  expect(wrapper.get('img').attributes('src')).toBe(coverDataUrl)
  SettingsStore.setImageRoute('manual', 'chosen.test')
  await wrapper.get('img').trigger('error')
  await flushPromises()
  expect(wrapper.get('img').attributes('src')).toBe('https://chosen.test/media/albums/12.jpg?v=2')
  await wrapper.get('img').trigger('error')
  await flushPromises()
  expect(wrapper.find('img').exists()).toBe(false)
  const retry = wrapper.get('button[aria-label="重新加载图片"]')
  expect(retry.element.parentElement?.closest('button')).toBeNull()
  await retry.trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.path).toBe('/home')
  expect(wrapper.get('img').attributes('src')).toBe(coverDataUrl)
  expect(wrapper.get('button[aria-label="继续阅读 章节一"]').exists()).toBe(true)
})

test('旧快照使用路由标题和封面，加载失败可重试，未上报页码不显示第零页', async () => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: `${chapterPath}?title=旧章节&coverUrl=https://example.com/cover.jpg`,
    fromPath: '/home', currentPage: 0, savedAt: Date.now(),
  }))
  await openApp('/home')
  expect(wrapper.get('button[aria-label="继续阅读 旧章节"]').exists()).toBe(true)
  expect(wrapper.text()).not.toContain('第 0 页')
  await wrapper.get('img').trigger('error')
  await flushPromises()
  expect(wrapper.get('button[aria-label="重新加载图片"]').exists()).toBe(true)
  expect(wrapper.get('button[aria-label="继续阅读 旧章节"]').exists()).toBe(true)
})
