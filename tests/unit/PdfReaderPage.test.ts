/* eslint-disable vue/one-component-per-file -- test-only reader fixtures */
import { flushPromises, mount } from '@vue/test-utils'
import {
  defineComponent,
  h,
  KeepAlive,
  nextTick,
  onMounted,
  ref,
  type Component,
  type PropType,
} from 'vue'
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest'
import { RuntimeError } from '@/runtime/errors'
import { createReaderMetadataUpdaterKey } from '@/composables/useReaderSnapshotMetadata'

type Deferred<T> = {
  promise: Promise<T>
  resolve: (value: T) => void
  reject: (reason?: unknown) => void
}

const deferred = <T>(): Deferred<T> => {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise
    reject = rejectPromise
  })
  return { promise, resolve, reject }
}

const mocks = vi.hoisted(() => ({
  runtimePlatform: 'windows' as 'android' | 'windows',
  readerWidthPercent: null as number | null,
  route: {
    path: '/pdf-reader',
    query: {
      fileRef: '/books/test.pdf',
      title: '测试 PDF',
      albumId: 'album-1',
      chapterId: 'chapter-1',
      page: '1',
    } as Record<string, string>,
  },
  setRouteQuery: undefined as undefined | ((query: Record<string, string>) => void),
  router: {
    back: vi.fn(),
    push: vi.fn(),
  },
  displayMode: 'vertical',
  preloadPages: 1,
  fetchPdfArrayBuffer: vi.fn(),
  buildPdfDocumentParams: vi.fn(),
  getDocument: vi.fn(),
  getPdfInfo: vi.fn(),
  renderPdfPage: vi.fn(),
  renderPdfPageAvailable: true,
  createObjectURL: vi.fn(),
  revokeObjectURL: vi.fn(),
  showToast: vi.fn(),
  addVolumeKeyListener: vi.fn(),
  getAlbum: vi.fn(),
  updateMetadata: vi.fn(() => true),
  getInitialPage: vi.fn(),
  recordProgress: vi.fn(),
  recordBrowse: vi.fn(),
}))

const originalCreateObjectURL = Object.getOwnPropertyDescriptor(URL, 'createObjectURL')
const originalRevokeObjectURL = Object.getOwnPropertyDescriptor(URL, 'revokeObjectURL')

vi.mock('vue-router', async () => {
  const { reactive } = await import('vue')
  const route = reactive(mocks.route)
  mocks.setRouteQuery = (query) => {
    for (const key of Object.keys(route.query)) delete route.query[key]
    Object.assign(route.query, query)
  }
  return {
    useRoute: () => route,
    useRouter: () => mocks.router,
  }
})

vi.mock('@ionic/vue', async () => {
  const { defineComponent, h } = await import('vue')
  return {
    IonPage: defineComponent({
      name: 'IonPage',
      setup(_, { slots }) {
        return () => h('div', slots.default?.())
      },
    }),
  }
})

vi.mock('pdfjs-dist', () => ({
  GlobalWorkerOptions: { workerSrc: '' },
  getDocument: mocks.getDocument,
}))

vi.mock('@/services/PdfReaderService', () => ({
  buildPdfDocumentParams: mocks.buildPdfDocumentParams,
  fetchPdfArrayBuffer: mocks.fetchPdfArrayBuffer,
  PdfLoadError: class PdfLoadError extends Error {},
}))

vi.mock('@/runtime/runtimeContext', () => ({
  getRuntime: () => ({
    platform: mocks.runtimePlatform,
    services: {
      reader: {
        orientation: { available: true, api: {} },
        brightness: { available: true, api: {} },
        keepAwake: { available: true, api: {} },
        fullscreen: { available: true, api: {} },
        volumeKeys: { available: true, api: {} },
        hostState: { available: true, api: {} },
      },
    },
    resources: {
      renderPdfPage: {
        available: mocks.renderPdfPageAvailable,
        api: { getUrl: mocks.renderPdfPage },
      },
    },
  }),
}))

vi.mock('@/services/JmcomicService', () => ({
  sanitizeError: (error: unknown, fallback: string) =>
    error instanceof Error && error.message.includes('PDF 信息读取失败')
      ? `${fallback}：${error.message}`
      : fallback,
  showToast: mocks.showToast,
  JmcomicService: {
    addVolumeKeyListener: mocks.addVolumeKeyListener,
    getAlbum: mocks.getAlbum,
    getPdfInfo: mocks.getPdfInfo,
    setReaderBrightness: vi.fn(() => Promise.resolve()),
    setReaderFullscreen: vi.fn(() => Promise.resolve()),
    setReaderKeepScreenOn: vi.fn(() => Promise.resolve()),
    setReaderScreenOrientation: vi.fn(() => Promise.resolve()),
    setReaderState: vi.fn(() => Promise.resolve()),
  },
}))

vi.mock('@/services/SettingsService', () => ({
  initSettings: vi.fn().mockResolvedValue(undefined),
  SettingsStore: {
    getReaderWidthPercent: vi.fn(() => mocks.readerWidthPercent),
    getReaderDisplayMode: () => mocks.displayMode,
    getReaderPreloadPages: () => mocks.preloadPages,
    getReaderScreenOrientation: () => 'auto',
    getReaderBrightness: () => -1,
    getReaderKeepScreenOn: () => false,
    getReaderAutoPlayInterval: () => 2,
  },
}))

vi.mock('@/services/HistoryService', () => ({
  HistoryService: { recordBrowse: mocks.recordBrowse },
}))

vi.mock('@/services/ReadingProgressService', () => ({
  ReadingProgressService: {
    getInitialChapterPage: mocks.getInitialPage,
    recordChapter: mocks.recordProgress,
    getInitialFilePage: mocks.getInitialPage,
    recordFile: mocks.recordProgress,
    chapterToFilePage: (chapter: { startPage: number }, page: number) => chapter.startPage + page - 1,
  },
}))

type RenderCall = {
  pageNum: number
  canvas: HTMLCanvasElement
}

let renderCalls: RenderCall[] = []
let pendingRenders: Array<Deferred<void>> = []
let renderBehavior: 'resolved' | 'deferred' = 'resolved'
let objectUrlIndex = 0
let pdfDocument: ReturnType<typeof createPdfDocument>
const viewWidths = { vertical: 400, horizontal: 900 }
const mountedViews: { vertical: HTMLElement | null; horizontal: HTMLElement | null } = {
  vertical: null,
  horizontal: null,
}

function createPdfDocument(pageCount = 3) {
  const pages = new Map<
    number,
    { getViewport: ReturnType<typeof vi.fn>; render: ReturnType<typeof vi.fn> }
  >()
  const document = {
    numPages: pageCount,
    getPage: vi.fn((pageNum: number) => {
      let page = pages.get(pageNum)
      if (!page) {
        page = {
          getViewport: vi.fn(({ scale }: { scale: number }) => ({
            width: 600 * scale,
            height: 800 * scale,
          })),
          render: vi.fn(({ canvas }: { canvas: HTMLCanvasElement }) => {
            renderCalls.push({ pageNum, canvas })
            const renderDeferred = deferred<void>()
            pendingRenders.push(renderDeferred)
            return {
              promise: renderBehavior === 'deferred' ? renderDeferred.promise : Promise.resolve(),
              cancel: vi.fn(),
            }
          }),
        }
        pages.set(pageNum, page)
      }
      return Promise.resolve({ ...page, cleanup: vi.fn() })
    }),
    destroy: vi.fn(() => Promise.resolve()),
  }
  return document
}

class ResizeObserverMock {
  static active: ResizeObserverMock | null = null

  private readonly callback: ResizeObserverCallback
  disconnected = false

  constructor(callback: ResizeObserverCallback) {
    this.callback = callback
    ResizeObserverMock.active = this
  }

  observe() {}

  disconnect() {
    this.disconnected = true
    if (ResizeObserverMock.active === this) ResizeObserverMock.active = null
  }

  trigger() {
    this.callback([], this as unknown as ResizeObserver)
  }
}

function setClientWidth(element: HTMLElement, width: number) {
  Object.defineProperty(element, 'clientWidth', {
    configurable: true,
    value: width,
  })
}

const VerticalViewStub = defineComponent({
  name: 'VerticalScrollView',
  props: {
    imageMap: { type: Object as PropType<Map<number, string>>, required: true },
    failedSortOrders: { type: Object as PropType<Set<number>>, required: true },
    failedMessages: { type: Object as PropType<Map<number, string>>, required: true },
    allowRetry: { type: Boolean, required: true },
    retryingSortOrders: { type: Object as PropType<Set<number>>, required: true },
    totalCount: { type: Number, required: true },
    currentIndex: { type: Number, required: true },
  },
  emits: ['update:current-index', 'request-range', 'image-error'],
  setup(_, { expose }) {
    const elementRef = ref<HTMLElement | null>(null)
    const scrollToIndex = vi.fn()
    expose({ scrollToIndex })
    onMounted(() => {
      if (!elementRef.value) return
      setClientWidth(elementRef.value, viewWidths.vertical)
      mountedViews.vertical = elementRef.value
    })
    return () => h('div', { ref: elementRef, class: 'vertical-container-stub' })
  },
})

const HorizontalViewStub = defineComponent({
  name: 'HorizontalPageView',
  props: {
    imageMap: { type: Object as PropType<Map<number, string>>, required: true },
    failedSortOrders: { type: Object as PropType<Set<number>>, required: true },
    failedMessages: { type: Object as PropType<Map<number, string>>, required: true },
    allowRetry: { type: Boolean, required: true },
    retryingSortOrders: { type: Object as PropType<Set<number>>, required: true },
    totalCount: { type: Number, required: true },
    currentIndex: { type: Number, required: true },
  },
  emits: ['update:current-index', 'toggle-toolbar', 'image-error'],
  setup(_, { expose }) {
    const elementRef = ref<HTMLElement | null>(null)
    const scrollToIndex = vi.fn()
    expose({ scrollToIndex })
    onMounted(() => {
      if (!elementRef.value) return
      setClientWidth(elementRef.value, viewWidths.horizontal)
      mountedViews.horizontal = elementRef.value
    })
    return () => h('div', { ref: elementRef, class: 'horizontal-container-stub' })
  },
})

const ReaderBottomToolbarStub = defineComponent({
  name: 'ReaderBottomToolbar',
  props: {
    current: { type: Number, required: true },
    total: { type: Number, required: true },
  },
  emits: [
    'open-settings',
    'update:current',
    'update:current-input',
    'progress-drag-start',
    'progress-drag-end',
  ],
  setup() {
    return () => h('div', { class: 'reader-bottom-toolbar-stub' })
  },
})

const ReaderSettingsPanelStub = defineComponent({
  name: 'ReaderSettingsPanel',
  props: { isVertical: { type: Boolean, required: true } },
  emits: ['close', 'update:display-mode', 'update:width-percent'],
  setup() {
    return () => h('div', { class: 'reader-settings-panel-stub' })
  },
})

const EmptyStub = defineComponent({
  setup() {
    return () => h('div')
  },
})

import PdfReaderPage from '@/views/PdfReaderPage.vue'

const mountPage = (component: Component = PdfReaderPage) =>
  mount(component, {
    global: {
      provide: { [createReaderMetadataUpdaterKey as symbol]: () => mocks.updateMetadata },
      stubs: {
        ReaderTopToolbar: EmptyStub,
        ReaderBottomToolbar: ReaderBottomToolbarStub,
        ReaderSettingsPanel: ReaderSettingsPanelStub,
        VerticalScrollView: VerticalViewStub,
        HorizontalPageView: HorizontalViewStub,
      },
    },
  })

async function settle() {
  for (let i = 0; i < 8; i++) {
    await flushPromises()
    await nextTick()
  }
}

function currentView(wrapper: ReturnType<typeof mountPage>) {
  if (wrapper.findComponent(VerticalViewStub).exists()) {
    return wrapper.findComponent(VerticalViewStub)
  }
  return wrapper.findComponent(HorizontalViewStub)
}

function triggerResize() {
  ResizeObserverMock.active?.trigger()
}

test('缺封面时缓存章节起始页缩略图，后续翻页复用地址', async () => {
  mocks.setRouteQuery?.({
    fileRef: '/books/test.pdf', title: '第二章', albumId: 'album-1', chapterId: 'chapter-2',
    readingContext: 'chapter', chapterStartPage: '2', chapterPageCount: '2', page: '2',
  })
  const wrapper = mountPage()
  await settle()
  expect(mocks.renderPdfPage).toHaveBeenCalledWith({ file: '/books/test.pdf', page: 2, targetWidth: 360 })
  expect(mocks.updateMetadata).toHaveBeenCalledWith({ thumbnailUrl: 'native:2:360' })
  mocks.renderPdfPage.mockClear()
  wrapper.findComponent(ReaderBottomToolbarStub).vm.$emit('update:current', 1)
  await settle()
  expect(mocks.renderPdfPage).not.toHaveBeenCalled()
  wrapper.unmount()
})

test.each([false, true])('仅有 fileRef 的旧通知用文件名补标题（原生回退：%s）', async (nativeFallback) => {
  mocks.setRouteQuery?.({ fileRef: '/books/旧文件.pdf' })
  mocks.getPdfInfo.mockResolvedValue({ pageCount: 3, fileName: '旧文件.pdf' })
  if (nativeFallback) mocks.getDocument.mockReturnValue({ promise: Promise.reject(new Error('pdf.js failed')) })
  const wrapper = mountPage()
  await settle()
  expect(mocks.getPdfInfo).toHaveBeenCalledTimes(1)
  expect(mocks.updateMetadata).toHaveBeenCalledWith({ title: '旧文件.pdf' })
  expect(mocks.updateMetadata).not.toHaveBeenCalledWith({ title: 'PDF' })
  wrapper.unmount()
})

test('文件切换后不再把旧文件加载结果写入目标文件', async () => {
  const pending = deferred<ReturnType<typeof createPdfDocument>>()
  mocks.getDocument.mockReturnValueOnce({ promise: pending.promise })
  const wrapper = mountPage()
  await flushPromises()
  mocks.setRouteQuery?.({ fileRef: '/books/other.pdf', title: '另一份文件' })
  pending.resolve(pdfDocument)
  await settle()
  expect(pdfDocument.destroy).toHaveBeenCalled()
  expect(mocks.recordProgress).not.toHaveBeenCalled()
  expect(mocks.router.back).not.toHaveBeenCalled()
  wrapper.unmount()
})

test('缓存页首次加载分卷中断后释放文档，返回时重新加载', async () => {
  const visible = ref(true)
  const query = {
    fileRef: '/books/1.pdf', readingContext: 'file', title: '合订本',
    retainedVolumes: JSON.stringify([
      { fileRef: '/books/1.pdf', pageCount: 3 }, { fileRef: '/books/2.pdf', pageCount: 3 },
    ]),
  }
  mocks.setRouteQuery?.(query)
  const firstVolume = createPdfDocument()
  const secondVolume = createPdfDocument()
  const pending = deferred<typeof secondVolume>()
  mocks.getDocument
    .mockReturnValueOnce({ promise: Promise.resolve(firstVolume) })
    .mockReturnValueOnce({ promise: pending.promise })
  const wrapper = mountPage(defineComponent({
    setup: () => () => h(KeepAlive, null, () => visible.value ? h(PdfReaderPage) : null),
  }))
  await settle()
  visible.value = false
  mocks.setRouteQuery?.({})
  await nextTick()
  pending.resolve(secondVolume)
  await settle()
  expect(firstVolume.destroy).toHaveBeenCalledOnce()
  expect(secondVolume.destroy).toHaveBeenCalledOnce()
  expect(mocks.recordProgress).not.toHaveBeenCalled()
  mocks.setRouteQuery?.(query)
  visible.value = true
  await settle()
  expect(currentView(wrapper).props('totalCount')).toBe(6)
  expect(mocks.getDocument).toHaveBeenCalledTimes(4)
  wrapper.unmount()
})

beforeEach(() => {
  vi.clearAllMocks()
  mocks.runtimePlatform = 'windows'
  mocks.readerWidthPercent = null
  mocks.displayMode = 'vertical'
  mocks.preloadPages = 1
  mocks.setRouteQuery?.({
    fileRef: '/books/test.pdf',
    title: '测试 PDF',
    coverUrl: 'https://example.com/cover.jpg',
    albumId: 'album-1',
    chapterId: 'chapter-1',
    page: '1',
  })
  mocks.fetchPdfArrayBuffer.mockResolvedValue(new ArrayBuffer(8))
  mocks.buildPdfDocumentParams.mockImplementation((data: ArrayBuffer) => ({ data }))
  mocks.getPdfInfo.mockResolvedValue({ pageCount: 3 })
  mocks.renderPdfPageAvailable = true
  mocks.renderPdfPage.mockImplementation(
    ({ page, targetWidth }: { file: string; page: number; targetWidth: number }) =>
      Promise.resolve(`native:${page}:${targetWidth}`),
  )
  mocks.getAlbum.mockResolvedValue({ title: '测试本子', image: '', authors: [] })
  mocks.getInitialPage.mockImplementation((page: string | undefined) => Number(page) || 1)
  mocks.addVolumeKeyListener.mockResolvedValue({ remove: vi.fn(() => Promise.resolve()) })
  mocks.showToast.mockResolvedValue(undefined)

  renderCalls = []
  pendingRenders = []
  renderBehavior = 'resolved'
  objectUrlIndex = 0
  pdfDocument = createPdfDocument()
  mocks.getDocument.mockReturnValue({ promise: Promise.resolve(pdfDocument) })
  mocks.createObjectURL.mockImplementation(() => `blob:${++objectUrlIndex}`)
  mocks.revokeObjectURL.mockImplementation(() => {})

  viewWidths.vertical = 400
  viewWidths.horizontal = 900
  mountedViews.vertical = null
  mountedViews.horizontal = null

  vi.stubGlobal('ResizeObserver', ResizeObserverMock)
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
    queueMicrotask(() => callback(performance.now()))
    return 1
  })
  vi.stubGlobal('cancelAnimationFrame', () => {})
  Object.defineProperty(URL, 'createObjectURL', {
    configurable: true,
    value: mocks.createObjectURL,
  })
  Object.defineProperty(URL, 'revokeObjectURL', {
    configurable: true,
    value: mocks.revokeObjectURL,
  })
  vi.spyOn(HTMLCanvasElement.prototype, 'toBlob').mockImplementation((callback) => {
    callback(new Blob(['rendered'], { type: 'image/png' }))
  })
})

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  if (originalCreateObjectURL) {
    Object.defineProperty(URL, 'createObjectURL', originalCreateObjectURL)
  } else {
    delete (URL as unknown as Record<string, unknown>).createObjectURL
  }
  if (originalRevokeObjectURL) {
    Object.defineProperty(URL, 'revokeObjectURL', originalRevokeObjectURL)
  } else {
    delete (URL as unknown as Record<string, unknown>).revokeObjectURL
  }
  ResizeObserverMock.active = null
})

describe('PdfReaderPage PDF 专属渲染尺寸', () => {
  test('pdf.js 纵向渲染使用实际 720px 阅读轨道并保持 2 倍密度', async () => {
    viewWidths.vertical = 1440
    const wrapper = mountPage()
    await settle()

    expect(renderCalls.length).toBeGreaterThan(0)
    expect(renderCalls.map(({ canvas }) => canvas.width)).toEqual(expect.arrayContaining([1440]))
    expect(renderCalls.every(({ canvas }) => canvas.width === 1440)).toBe(true)
    expect(mocks.renderPdfPage).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test('pdf.js 横向渲染使用实际 reader 容器宽度', async () => {
    mocks.displayMode = 'horizontal'
    viewWidths.horizontal = 900
    const wrapper = mountPage()
    await settle()

    expect(renderCalls.length).toBeGreaterThan(0)
    expect(renderCalls.every(({ canvas }) => canvas.width === 1800)).toBe(true)
    expect(wrapper.findComponent(HorizontalViewStub).props('currentIndex')).toBe(0)
    wrapper.unmount()
  })

  test('pdf.js 失败后 native renderer 使用实际宽度并保留最大像素限制', async () => {
    mocks.displayMode = 'horizontal'
    viewWidths.horizontal = 1000
    const loadFailure = deferred<never>()
    mocks.getDocument.mockReturnValue({ promise: loadFailure.promise })
    const wrapper = mountPage()
    loadFailure.reject(new Error('unsupported'))
    await settle()

    expect(mocks.getPdfInfo).toHaveBeenCalledWith('/books/test.pdf')
    expect(mocks.renderPdfPage).toHaveBeenCalled()
    expect(mocks.renderPdfPage).toHaveBeenCalledWith(
      expect.objectContaining({ file: '/books/test.pdf', targetWidth: 2400 }),
    )
    expect(
      mocks.renderPdfPage.mock.calls.every(
        ([call]) => (call as { targetWidth: number }).targetWidth === 2400,
      ),
    ).toBe(true)
    expect(renderCalls).toHaveLength(0)
    wrapper.unmount()
  })

  test('native renderer 不可用时不调用 ResourceResolver API', async () => {
    mocks.displayMode = 'horizontal'
    mocks.renderPdfPageAvailable = false
    const loadFailure = deferred<never>()
    mocks.getDocument.mockReturnValue({ promise: loadFailure.promise })
    const wrapper = mountPage()
    loadFailure.reject(new Error('unsupported'))
    await settle()

    expect(mocks.getPdfInfo).not.toHaveBeenCalled()
    expect(mocks.renderPdfPage).not.toHaveBeenCalled()
    expect(mocks.showToast).toHaveBeenCalledWith('当前平台不支持原生 PDF 页面渲染', 'danger')
    expect(mocks.router.back).toHaveBeenCalled()
    wrapper.unmount()
  })

  test('native renderer rejection enters failure state and preserves missing message', async () => {
    mocks.displayMode = 'horizontal'
    mocks.getPdfInfo.mockResolvedValue({ pageCount: 1 })
    const loadFailure = deferred<never>()
    mocks.getDocument.mockReturnValue({ promise: loadFailure.promise })
    mocks.renderPdfPage.mockRejectedValueOnce(
      new RuntimeError('not-found', 'PDF 页面文件不存在或已移动'),
    )

    const wrapper = mountPage()
    loadFailure.reject(new Error('unsupported'))
    await settle()

    const view = currentView(wrapper)
    expect((view.props('imageMap') as Map<number, string>).has(1)).toBe(false)
    expect((view.props('failedSortOrders') as Set<number>).has(1)).toBe(true)
    expect((view.props('failedMessages') as Map<number, string>).get(1)).toBe(
      'PDF 页面文件不存在或已移动',
    )
    expect(mocks.showToast).toHaveBeenCalledWith('PDF 页面文件不存在或已移动', 'danger')
    wrapper.unmount()
  })

  test('容器变宽后旧原生渲染失败，当前页仍按新宽度显示', async () => {
    const loadFailure = deferred<never>()
    mocks.getDocument.mockReturnValue({ promise: loadFailure.promise })
    mocks.getPdfInfo.mockResolvedValue({ pageCount: 1 })
    const previousRender = deferred<string>()
    const newUrl = `https://jqviewer.local/pdf-page/${'b'.repeat(64)}.png`
    mocks.renderPdfPage.mockReturnValueOnce(previousRender.promise).mockResolvedValueOnce(newUrl)
    const wrapper = mountPage()
    loadFailure.reject(new Error('unsupported'))
    await settle()

    setClientWidth(mountedViews.vertical!, 720)
    triggerResize()
    await settle()
    expect(mocks.renderPdfPage).toHaveBeenCalledTimes(1)
    previousRender.reject(new Error('旧尺寸渲染失败'))
    await settle()

    expect(mocks.renderPdfPage).toHaveBeenNthCalledWith(2, expect.objectContaining({ page: 1, targetWidth: 2160 }))
    expect(currentView(wrapper).props('imageMap').get(1)).toBe(newUrl)
    expect(currentView(wrapper).props('failedSortOrders').has(1)).toBe(false)
    expect(mocks.showToast).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test('native renderer rejection preserves permission message', async () => {
    mocks.displayMode = 'horizontal'
    mocks.getPdfInfo.mockResolvedValue({ pageCount: 1 })
    const loadFailure = deferred<never>()
    mocks.getDocument.mockReturnValue({ promise: loadFailure.promise })
    mocks.renderPdfPage.mockRejectedValueOnce(
      new RuntimeError('permission-denied', 'PDF 页面读取权限已失效'),
    )

    const wrapper = mountPage()
    loadFailure.reject(new Error('unsupported'))
    await settle()

    const view = currentView(wrapper)
    expect((view.props('failedMessages') as Map<number, string>).get(1)).toBe(
      'PDF 页面读取权限已失效',
    )
    expect(mocks.showToast).toHaveBeenCalledWith('PDF 页面读取权限已失效', 'danger')
    wrapper.unmount()
  })

  test('同一 native render generation 的多个 rejection 只提示一次', async () => {
    mocks.displayMode = 'horizontal'
    mocks.preloadPages = 2
    mocks.getPdfInfo.mockResolvedValue({ pageCount: 3 })
    const loadFailure = deferred<never>()
    mocks.getDocument.mockReturnValue({ promise: loadFailure.promise })
    mocks.renderPdfPage.mockRejectedValue(new Error('cache write failed'))

    const wrapper = mountPage()
    loadFailure.reject(new Error('unsupported'))
    await settle()

    const view = currentView(wrapper)
    expect((view.props('failedSortOrders') as Set<number>).size).toBeGreaterThan(0)
    expect(mocks.showToast).toHaveBeenCalledTimes(1)
    expect(mocks.showToast).toHaveBeenCalledWith('PDF 页面渲染失败', 'danger')
    wrapper.unmount()
  })

  test('native reader 文件权限失效时展示稳定错误 message', async () => {
    mocks.displayMode = 'horizontal'
    const loadFailure = deferred<never>()
    mocks.getDocument.mockReturnValue({ promise: loadFailure.promise })
    mocks.getPdfInfo.mockRejectedValueOnce(
      new RuntimeError('permission-denied', 'PDF 信息读取失败: 没有权限读取 PDF'),
    )
    const wrapper = mountPage()
    loadFailure.reject(new Error('unsupported'))
    await settle()

    expect(mocks.showToast).toHaveBeenCalledWith('PDF 文件读取权限已失效，请重新导入', 'danger')
    expect(mocks.showToast).not.toHaveBeenCalledWith(
      expect.stringContaining('PDF 信息读取失败'),
      'danger',
    )
    expect(mocks.router.back).toHaveBeenCalled()
    wrapper.unmount()
  })

  test('native PDF 页面资源失败时同一 generation 只自动重试一次', async () => {
    mocks.displayMode = 'horizontal'
    const loadFailure = deferred<never>()
    mocks.getDocument.mockReturnValue({ promise: loadFailure.promise })
    const pageUrls = new Map<number, string>()
    mocks.renderPdfPage.mockImplementation(({ page }: { page: number }) => {
      if (!pageUrls.has(page)) {
        pageUrls.set(page, `https://jqviewer.local/pdf-page/${'a'.repeat(63)}${page}.png`)
      }
      return Promise.resolve(pageUrls.get(page))
    })

    const wrapper = mountPage()
    loadFailure.reject(new Error('unsupported'))
    await settle()

    const view = currentView(wrapper)
    const firstUrl = view.props('imageMap').get(1)
    expect(firstUrl).toBe(pageUrls.get(1))
    view.vm.$emit('image-error', 1, firstUrl)
    await settle()

    expect(
      mocks.renderPdfPage.mock.calls.filter(([call]) => (call as { page: number }).page === 1),
    ).toHaveLength(2)
    expect((view.props('failedSortOrders') as Set<number>).has(1)).toBe(false)

    const retryUrl = view.props('imageMap').get(1)
    view.vm.$emit('image-error', 1, retryUrl)
    await settle()

    expect(
      mocks.renderPdfPage.mock.calls.filter(([call]) => (call as { page: number }).page === 1),
    ).toHaveLength(2)
    expect((view.props('failedSortOrders') as Set<number>).has(1)).toBe(true)
    expect((view.props('failedMessages') as Map<number, string>).get(1)).toBe('PDF 页面渲染失败')
    expect(mocks.showToast).toHaveBeenCalledWith('PDF 页面渲染失败', 'danger')
    wrapper.unmount()
  })

  test('native PDF 渲染队列最多保持两个活跃调用', async () => {
    mocks.displayMode = 'horizontal'
    mocks.preloadPages = 2
    mocks.getPdfInfo.mockResolvedValue({ pageCount: 4 })
    const loadFailure = deferred<never>()
    mocks.getDocument.mockReturnValue({ promise: loadFailure.promise })
    const nativeRenders: Array<Deferred<string>> = []
    mocks.renderPdfPage.mockImplementation(() => {
      const pending = deferred<string>()
      nativeRenders.push(pending)
      return pending.promise
    })

    const wrapper = mountPage()
    loadFailure.reject(new Error('unsupported'))
    await settle()
    expect(nativeRenders).toHaveLength(2)

    nativeRenders[0].resolve(`https://jqviewer.local/pdf-page/${'b'.repeat(64)}.png`)
    await settle()
    expect(nativeRenders).toHaveLength(3)

    nativeRenders[1].resolve(`https://jqviewer.local/pdf-page/${'c'.repeat(64)}.png`)
    nativeRenders[2].resolve(`https://jqviewer.local/pdf-page/${'d'.repeat(64)}.png`)
    await settle()
    wrapper.unmount()
  })

  test('容器变窄不重渲染，变宽只失效并重渲染活动窗口', async () => {
    pdfDocument = createPdfDocument(4)
    mocks.getDocument.mockReturnValue({ promise: Promise.resolve(pdfDocument) })
    viewWidths.vertical = 400
    const wrapper = mountPage()
    await settle()
    const initialCount = renderCalls.length

    setClientWidth(mountedViews.vertical!, 300)
    triggerResize()
    await settle()
    expect(renderCalls).toHaveLength(initialCount)

    wrapper.findComponent(ReaderBottomToolbarStub).vm.$emit('update:current', 4)
    await settle()
    wrapper.findComponent(ReaderBottomToolbarStub).vm.$emit('update:current', 2)
    await settle()
    const beforeWidening = renderCalls.length
    const page4BeforeWidening = currentView(wrapper).props('imageMap').get(4)

    setClientWidth(mountedViews.vertical!, 600)
    triggerResize()
    await settle()

    expect(renderCalls.length - beforeWidening).toBe(3)
    expect(renderCalls.slice(-3).map(({ pageNum }) => pageNum)).toEqual(
      expect.arrayContaining([1, 2, 3]),
    )
    expect(currentView(wrapper).props('imageMap').get(4)).toBe(page4BeforeWidening)
    expect(currentView(wrapper).props('currentIndex')).toBe(1)
    wrapper.unmount()
  })

  test('尺寸批次变更后忽略过期 renderer 结果', async () => {
    renderBehavior = 'deferred'
    pdfDocument = createPdfDocument(1)
    mocks.getDocument.mockReturnValue({ promise: Promise.resolve(pdfDocument) })
    const wrapper = mountPage()
    await settle()
    expect(renderCalls).toHaveLength(1)
    expect(pendingRenders).toHaveLength(1)

    setClientWidth(mountedViews.vertical!, 600)
    triggerResize()
    await settle()
    expect(currentView(wrapper).props('imageMap').has(1)).toBe(false)

    pendingRenders[0].resolve()
    await settle()
    expect(renderCalls).toHaveLength(2)
    expect(mocks.revokeObjectURL).toHaveBeenCalledWith('blob:1')

    pendingRenders[1].resolve()
    await settle()
    expect(currentView(wrapper).props('imageMap').get(1)).toBe('blob:2')
    wrapper.unmount()
  })

  test('模式切换保持当前页和进度，并在所需像素宽度上升时只重渲染活动窗口', async () => {
    mocks.setRouteQuery?.({
      fileRef: '/books/test.pdf',
      albumId: 'album-1',
      chapterId: 'chapter-1',
      page: '2',
    })
    viewWidths.vertical = 400
    viewWidths.horizontal = 900
    const wrapper = mountPage()
    await settle()
    const initialCount = renderCalls.length
    expect(currentView(wrapper).props('currentIndex')).toBe(1)

    wrapper.findComponent(ReaderBottomToolbarStub).vm.$emit('open-settings')
    await nextTick()
    wrapper.findComponent(ReaderSettingsPanelStub).vm.$emit('update:display-mode', false)
    await settle()

    expect(wrapper.findComponent(VerticalViewStub).exists()).toBe(false)
    expect(wrapper.findComponent(HorizontalViewStub).props('currentIndex')).toBe(1)
    expect(renderCalls.length - initialCount).toBe(3)
    expect(renderCalls.slice(-3).every(({ canvas }) => canvas.width === 1800)).toBe(true)
    expect(mocks.recordProgress).toHaveBeenLastCalledWith('album-1', 'chapter-1', 2, 3)
    wrapper.unmount()
  })
})

test('PDF 调宽后按新宽度重新渲染，切换模式和重置保留独立宽度状态', async () => {
  viewWidths.vertical = 1440
  const wrapper = mountPage()
  await settle()
  wrapper.findComponent(ReaderBottomToolbarStub).vm.$emit('open-settings')
  await settle()
  const panel = wrapper.findComponent(ReaderSettingsPanelStub)
  panel.vm.$emit('update:width-percent', 100)
  await settle()
  expect(currentView(wrapper).attributes('width-percent')).toBe('100')
  expect(renderCalls.some(({ canvas }) => canvas.width === 2880)).toBe(true)
  panel.vm.$emit('update:display-mode', false)
  await settle()
  expect(currentView(wrapper).attributes('width-percent')).toBe('100')
  panel.vm.$emit('update:width-percent', 0)
  await settle()
  expect(currentView(wrapper).attributes('width-percent')).toBe('0')
  panel.vm.$emit('update:width-percent', null)
  await settle()
  expect(currentView(wrapper).attributes('width-percent')).toBeUndefined()
  wrapper.unmount()
})

test('Android PDF 阅读页读取显示宽度', async () => {
  mocks.runtimePlatform = 'android'
  mocks.readerWidthPercent = 45

  const wrapper = mountPage()
  await settle()

  expect(currentView(wrapper).attributes('width-percent')).toBe('45')
  wrapper.unmount()
})

test('PDF 在缓存停用期间不因宽度变化重新渲染，返回时应用新宽度', async () => {
  viewWidths.vertical = 1440
  const pageVisible = ref(true)
  const wrapper = mountPage(
    defineComponent({
      setup() {
        return () => h(KeepAlive, null, () => (pageVisible.value ? h(PdfReaderPage) : null))
      },
    }),
  )
  await settle()
  expect(renderCalls.some(({ canvas }) => canvas.width === 1440)).toBe(true)

  pageVisible.value = false
  await settle()
  const renderCount = renderCalls.length
  mocks.readerWidthPercent = 100
  triggerResize()
  await settle()
  expect(renderCalls).toHaveLength(renderCount)

  pageVisible.value = true
  await settle()
  expect(currentView(wrapper).attributes('width-percent')).toBe('100')
  expect(renderCalls.slice(renderCount).some(({ canvas }) => canvas.width === 2880)).toBe(true)
  wrapper.unmount()
})
