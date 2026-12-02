import { flushPromises, mount } from '@vue/test-utils'
import { toastController } from '@ionic/vue'
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest'
import ExportBottomSheet from '@/components/download/ExportBottomSheet.vue'
import { asFolderRef } from '@/runtime/FileReferences'
import { ExportService } from '@/services/ExportService'
import { JmcomicService } from '@/services/JmcomicService'
import type { DownloadTask, ExportFormat, ExportMode } from '@/services/JmcomicTypes'

type ConfirmPayload = {
  selectedChapters: DownloadTask[]
  format: ExportFormat
  mode: ExportMode
  useOriginal: boolean
  compressionRatio: number
  editedPath: string
  splitPages: number
}

vi.mock('@ionic/vue', async () => {
  const actual = await vi.importActual<Record<string, unknown>>('@ionic/vue')
  return {
    ...actual,
    useBackButton: vi.fn(),
    toastController: { create: vi.fn().mockResolvedValue({ present: vi.fn() }) },
  }
})

function downloadTask(sortOrder: number, chapterId: string): DownloadTask {
  return {
    taskId: `album-1_${chapterId}`,
    albumId: 'album-1',
    chapterId,
    albumTitle: '测试漫画',
    chapterTitle: `章节 ${chapterId}`,
    coverUrl: '',
    chapterSortOrder: sortOrder,
    totalPages: 20,
    downloadedPages: 20,
    status: 'completed',
    createdAt: 1,
  }
}

const chapters = [
  downloadTask(3, 'chapter-3'),
  downloadTask(2, 'chapter-2'),
  downloadTask(5, 'chapter-5'),
]

async function mountSheet() {
  vi.spyOn(JmcomicService, 'getAlbum').mockRejectedValue(new Error('offline'))
  const wrapper = mount(ExportBottomSheet, {
    props: { modelValue: false, chapters },
    global: {
      stubs: {
        Teleport: true,
        IonRange: true,
        IonToggle: true,
      },
    },
  })
  await wrapper.setProps({ modelValue: true })
  return wrapper
}

afterEach(() => {
  vi.restoreAllMocks()
  localStorage.clear()
  document.body.innerHTML = ''
})

describe('ExportBottomSheet', () => {
  beforeEach(() => {
    vi.spyOn(ExportService, 'getExportFolder').mockReturnValue({
      folderRef: asFolderRef('folder:path:/exports'), displayPath: '/exports/',
    })
  })

  test('未选导出目录时展开设置，选好目录后按原选项提交', async () => {
    vi.mocked(ExportService.getExportFolder).mockReturnValue(null)
    vi.spyOn(ExportService, 'setExportFolder').mockResolvedValue()
    vi.spyOn(JmcomicService, 'pickFolder').mockResolvedValue({
      ref: asFolderRef('folder:path:/exports'), displayPath: '/exports',
    })
    const wrapper = await mountSheet()
    await wrapper.get('input[value="merged"]').trigger('change')
    await wrapper.get('.btn-confirm').trigger('click')

    expect(wrapper.emitted('confirm')).toBeUndefined()
    expect(toastController.create).toHaveBeenCalledWith(expect.objectContaining({
      message: '尚未选择导出目录，请点击「浏览」选择文件夹。',
    }))
    await wrapper.get('.mini-btn').trigger('click')
    await flushPromises()
    await wrapper.get('.btn-confirm').trigger('click')
    expect(wrapper.emitted('confirm')?.[0]?.[0]).toMatchObject({ mode: 'merged' })
    wrapper.unmount()
  })

  test('默认使用单章模式并按章节序号显示选择列表', async () => {
    const wrapper = await mountSheet()

    expect(wrapper.get<HTMLInputElement>('input[value="chapter"]').element.checked).toBe(true)
    expect(wrapper.findAll('.chapter-name').map((item) => item.text())).toEqual([
      'chapter-2',
      'chapter-3',
      'chapter-5',
    ])
    expect(JmcomicService.getAlbum).not.toHaveBeenCalled()
  })

  test('合并模式预览章节范围并按规范顺序发出确认事件', async () => {
    const wrapper = await mountSheet()

    await wrapper.get('input[value="merged"]').trigger('change')

    expect(wrapper.get<HTMLInputElement>('.path-input').element.value).toContain(
      '第2-3话+第5话.pdf',
    )
    await wrapper.get('.btn-confirm').trigger('click')

    const payload = wrapper.emitted('confirm')?.[0]?.[0] as ConfirmPayload | undefined
    expect(payload).toEqual(
      expect.objectContaining({
        mode: 'merged',
        selectedChapters: expect.any(Array),
      }),
    )
    expect(payload?.selectedChapters.map((item) => item.chapterId)).toEqual([
      'chapter-2',
      'chapter-3',
      'chapter-5',
    ])
  })

  test('合并模式少于两个章节时自动回退到单章模式', async () => {
    const wrapper = await mountSheet()

    await wrapper.get('input[value="merged"]').trigger('change')
    const checkboxes = wrapper.findAll('.chapter-check')
    await checkboxes[0].trigger('change')
    await checkboxes[1].trigger('change')

    expect(wrapper.get<HTMLInputElement>('input[value="chapter"]').element.checked).toBe(true)
    expect(wrapper.get<HTMLInputElement>('input[value="merged"]').element.disabled).toBe(true)
    await wrapper.get('.btn-confirm').trigger('click')
    expect(wrapper.emitted('confirm')?.[0]?.[0]).toEqual(
      expect.objectContaining({ mode: 'chapter' }),
    )
  })

  test('开启分卷后按手动保存路径和每卷页数提交', async () => {
    const wrapper = await mountSheet()
    await wrapper.get('input[value="merged"]').trigger('change')
    const input = wrapper.get<HTMLTextAreaElement>('.path-input')
    await input.setValue('/exports/自定义.pdf')

    wrapper.findAllComponents({ name: 'IonToggle' })[0].vm.$emit('ion-change', { detail: { checked: true } })
    await wrapper.vm.$nextTick()
    await wrapper.get('.num-input-sm').setValue('30')
    expect(input.element.value).toBe('/exports/自定义.pdf')
    await wrapper.get('.btn-confirm').trigger('click')
    expect(wrapper.emitted('confirm')?.[0]?.[0]).toMatchObject({
      editedPath: '/exports/自定义.pdf',
      splitPages: 30,
    })
    wrapper.unmount()
  })

  test.each(['/archive', '/library'])('手改路径后选择 %s 只替换原目录', async (root) => {
    vi.spyOn(ExportService, 'getExportPath').mockReturnValue('/library/exports')
    vi.spyOn(ExportService, 'getExportFolder').mockReturnValue({
      folderRef: asFolderRef('folder:path:/library/exports'), displayPath: '/library/exports/',
    })
    vi.spyOn(ExportService, 'setExportFolder').mockResolvedValue()
    vi.spyOn(JmcomicService, 'pickFolder').mockResolvedValue({
      ref: asFolderRef('folder:path:' + root), displayPath: root,
    })
    const wrapper = await mountSheet()
    await wrapper.get('input[value="merged"]').trigger('change')
    await wrapper.get('.path-input').setValue('/library/exports/子目录/手改名.pdf')
    await wrapper.get('.expand-header').trigger('click')
    await wrapper.get('.mini-btn').trigger('click')
    await flushPromises()
    const expected = root + '/子目录/手改名.pdf'
    expect(wrapper.get<HTMLTextAreaElement>('.path-input').element.value).toBe(expected)
    await wrapper.get('.btn-confirm').trigger('click')
    expect(wrapper.emitted('confirm')?.[0]?.[0]).toMatchObject({ editedPath: expected })
    wrapper.unmount()
  })

  test('记忆格式并按格式切换扩展名和 PDF 专属质量控件', async () => {
    const setLastFormat = vi.spyOn(ExportService, 'setLastFormat').mockResolvedValue()
    const wrapper = await mountSheet()

    const formatButtons = wrapper.findAll('.format-tabs button')
    await formatButtons[1].trigger('click')

    expect(setLastFormat).toHaveBeenCalledWith('zip')
    expect(wrapper.get<HTMLTextAreaElement>('.path-input').element.value).toMatch(/\.zip$/)
    expect(wrapper.text()).not.toContain('图片质量')

    await wrapper.get('.btn-confirm').trigger('click')
    expect(wrapper.emitted('confirm')?.[0]?.[0]).toEqual(
      expect.objectContaining({ format: 'zip', useOriginal: true, compressionRatio: 1 }),
    )
  })
})
