/* eslint-disable vue/one-component-per-file -- test-only route fixtures */
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { defineComponent, h, inject, onMounted, ref } from 'vue'
import { createMemoryHistory, createRouter, useRoute } from 'vue-router'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'
import { createReaderMetadataUpdaterKey, type ReaderMetadataPatch } from '@/composables/useReaderSnapshotMetadata'

const mocks = vi.hoisted(() => ({ consumeLaunchRoute: vi.fn(), loadCover: vi.fn() }))
vi.mock('@/services/ReaderSnapshotCover', () => ({ loadReaderSnapshotCover: mocks.loadCover }))
vi.mock('@ionic/vue', () => ({
  IonApp: defineComponent({ setup: (_, { slots }) => () => h('main', slots.default?.()) }),
}))
vi.mock('@/components/menu/MainMenu.vue', () => ({ default: { render: () => null } }))
vi.mock('@/components/common/DesktopRouteTrail.vue', () => ({ default: { render: () => null } }))
vi.mock('@/components/common/RouteSwitchButton.vue', () => ({ default: { render: () => null } }))
vi.mock('@/composables/useDesktopBackButton', () => ({ useDesktopBackButton: () => {} }))
vi.mock('@/composables/useSideMenuState', () => ({
  useSideMenuState: () => ({ isMenuNavigation: ref(false), isWideMenu: ref(false) }),
}))
vi.mock('@/composables/useAuth', () => ({ useAuth: () => ({}) }))
vi.mock('@/composables/useApiRoute', () => ({ useApiRoute: () => ({}) }))
vi.mock('@/composables/networkProbeStore', () => ({
  initNetworkProbeStore: vi.fn(), disposeNetworkProbeStore: vi.fn(),
}))
vi.mock('@/services/SettingsService', () => ({
  // 快照初始化完成后暂停无关的客户端启动流程。
  initSettings: () => new Promise(() => {}),
}))
vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: {
    consumeLaunchRoute: mocks.consumeLaunchRoute,
    addLaunchRouteListener: async () => ({ remove: vi.fn() }),
  },
  showToast: vi.fn(),
}))
vi.mock('@/services/UpdateService', () => ({ UpdateService: {} }))
vi.mock('@/services/UpdatePromptService', () => ({ presentUpdatePrompt: vi.fn() }))

import App from '@/App.vue'

const storageKey = 'jq_reader_route_restore'
const chapterPath = '/album/album-1/read/chapter-1'
let wrapper: VueWrapper
let createUpdater: () => (metadata: ReaderMetadataPatch) => boolean
let updatePage: (page: number) => void
let mountedFiles: string[] = []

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
      { path: '/home', component: { render: () => null } },
      { path: '/album/:albumId/read/:chapterId', component: Reader },
      { path: '/pdf-reader', component: Reader },
      { path: '/cbz-reader', component: Reader },
    ],
  })
  await router.push(path)
  wrapper = mount(App, { global: { plugins: [router] } })
  await flushPromises()
  return router
}

function snapshot() {
  return JSON.parse(localStorage.getItem(storageKey)!)
}

beforeEach(() => {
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

test('旧快照可以恢复并补写新字段', async () => {
  localStorage.setItem(storageKey, JSON.stringify({
    fullPath: chapterPath, fromPath: '/home', currentPage: 6, savedAt: Date.now(),
  }))
  const router = await openApp('/home')
  expect(router.currentRoute.value.path).toBe(chapterPath)
  expect(router.currentRoute.value.query.page).toBe('6')
  createUpdater()({ title: '章节一', coverUrl: '/thumb/chapter-1/1' })
  expect(snapshot()).toMatchObject({
    title: '章节一', coverUrl: '/thumb/chapter-1/1', currentPage: 6, fromPath: '/home',
  })
})
