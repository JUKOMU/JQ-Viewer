import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'

const mocks = vi.hoisted(() => ({
  source: 'network',
  push: vi.fn(),
  getPhoto: vi.fn(),
}))

vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { albumId: 'a', chapterId: '123' }, query: { source: mocks.source } }),
  useRouter: () => ({ push: mocks.push, back: vi.fn() }),
}))
vi.mock('@ionic/vue', () => {
  const container = defineComponent({ setup: (_, { slots }) => () => h('div', slots.default?.()) })
  return Object.fromEntries([
    'IonButton', 'IonButtons', 'IonContent', 'IonHeader', 'IonIcon', 'IonPage', 'IonSpinner', 'IonTitle', 'IonToolbar',
  ].map((name) => [name, container]))
})
vi.mock('pdfjs-dist', () => ({ GlobalWorkerOptions: { workerSrc: '' } }))
vi.mock('@/runtime/runtimeContext', () => ({ getRuntime: () => ({}) }))
vi.mock('@/services/JmcomicService', () => ({
  getImageUrl: () => '/thumb/123/1',
  JmcomicService: {
    getPhoto: mocks.getPhoto,
    getDownloadedPhoto: mocks.getPhoto,
    preloadImages: async () => ({ cached: [1], pending: [] }),
    addImageReadyListener: async () => ({ remove: vi.fn() }),
  },
}))

import PreviewAllPage from '@/views/PreviewAllPage.vue'

beforeEach(() => {
  vi.useFakeTimers()
  vi.clearAllMocks()
  mocks.getPhoto.mockResolvedValue({ id: '123', title: '真实章节标题', images: [{ sortOrder: 1 }] })
})
afterEach(() => vi.useRealTimers())

test.each(['network', 'download'])('%s 预览缺少入口标题时，把取得的章节标题传入阅读器', async (source) => {
  mocks.source = source
  const wrapper = mount(PreviewAllPage)
  await flushPromises()
  await vi.advanceTimersByTimeAsync(300)
  await flushPromises()
  expect(wrapper.text()).toContain('真实章节标题')
  await wrapper.get('img').trigger('click')
  expect(mocks.push).toHaveBeenCalledWith(expect.objectContaining({
    path: '/album/a/read/123', query: expect.objectContaining({ title: '真实章节标题' }),
  }))
  wrapper.unmount()
})
