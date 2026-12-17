/* eslint-disable vue/one-component-per-file -- test-only Ionic fixtures */
import { flushPromises, mount } from '@vue/test-utils'
import { KeepAlive, defineComponent, h, nextTick, reactive, ref } from 'vue'
import { beforeEach, describe, expect, test, vi } from 'vitest'
import { EventStreamTimeoutError } from '@/runtime/errors'

const mocks = vi.hoisted(() => ({
  ionViewWillEnter: undefined as (() => void) | undefined,
  refreshPdf: vi.fn(),
  cardRender: vi.fn(),
  getDownloadTasksPage: vi.fn(),
  clearDownloadTasks: vi.fn(),
  deleteDownloaded: vi.fn(),
  deleteLocalFile: vi.fn(),
  removeRetainedDownload: vi.fn(),
  getLocalFiles: vi.fn(),
  refreshLocalFileAvailability: vi.fn(),
  inspectLocalFileForDeletion: vi.fn(),
  getLocalFileManagementState: vi.fn(),
  consumeLaunchRoute: vi.fn(),
  addLaunchRouteListener: vi.fn(),
  addDownloadProgressListener: vi.fn(),
  addStateInvalidatedListener: vi.fn(),
  checkFilesExist: vi.fn(),
  checkNotificationPermission: vi.fn(),
  exportBatch: vi.fn(),
  createAppAlert: vi.fn(),
  buildExportPlan: vi.fn(),
  showToast: vi.fn(),
  pdfMountCount: 0,
  downloadHandler: undefined as ((event: any) => void) | undefined,
  stateInvalidatedHandler: undefined as (() => void) | undefined,
  offlineSetAll: vi.fn(),
  offlineGetAll: vi.fn((): any[] => []),
  offlineGetCompletedGroups: vi.fn((): any[] => []),
  route: { query: { view: 'pdf' } } as { query: Record<string, string> },
}))

vi.mock('@ionic/vue', () => {
  const withSlot = (name: string, tag = 'div') =>
    defineComponent({
      name,
      setup(_, { slots }) {
        return () => h(tag, slots.default?.())
      },
    })
  return {
    useBackButton: vi.fn(),
    alertController: { create: vi.fn() },
    toastController: { create: vi.fn() },
    IonAlert: withSlot('IonAlert'),
    IonContent: withSlot('IonContent', 'main'),
    IonHeader: withSlot('IonHeader', 'header'),
    IonIcon: withSlot('IonIcon', 'span'),
    IonPage: withSlot('IonPage'),
    IonPopover: withSlot('IonPopover'),
    IonRefresher: withSlot('IonRefresher'),
    IonRefresherContent: withSlot('IonRefresherContent'),
    IonSearchbar: withSlot('IonSearchbar', 'input'),
    IonSpinner: withSlot('IonSpinner', 'span'),
    IonToolbar: withSlot('IonToolbar'),
    onIonViewWillEnter: (hook: () => void) => {
      mocks.ionViewWillEnter = hook
    },
  }
})

  vi.mock(import('ionicons/icons'), async (importOriginal) => ({
  ...(await importOriginal()),
  bookOutline: 'book',
  arrowDownOutline: 'arrow-down',
  arrowUpOutline: 'arrow-up',
  closeCircleOutline: 'close',
  cloudDownloadOutline: 'download',
  documentLockOutline: 'pdf',
  informationCircleOutline: 'info',
  pauseOutline: 'pause',
  playOutline: 'play',
  refreshOutline: 'refresh',
  saveOutline: 'save',
  textOutline: 'text',
  timeOutline: 'time',
  trashOutline: 'trash',
  listOutline: 'list',
  chevronDownOutline: 'chevron-down',
  chevronUpOutline: 'chevron-up',
}))

vi.mock('@/services/AppAlertService', () => ({
  createAppAlert: mocks.createAppAlert,
}))

vi.mock('vue-router', () => ({
  useRoute: () => reactive(mocks.route),
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() }),
}))

vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: {
    getDownloadTasksPage: mocks.getDownloadTasksPage,
    clearDownloadTasks: mocks.clearDownloadTasks,
    deleteDownloaded: mocks.deleteDownloaded,
    deleteLocalFile: mocks.deleteLocalFile,
    removeRetainedDownload: mocks.removeRetainedDownload,
    getLocalFiles: mocks.getLocalFiles,
    refreshLocalFileAvailability: mocks.refreshLocalFileAvailability,
    inspectLocalFileForDeletion: mocks.inspectLocalFileForDeletion,
    getLocalFileManagementState: mocks.getLocalFileManagementState,
    consumeLaunchRoute: mocks.consumeLaunchRoute,
    addLaunchRouteListener: mocks.addLaunchRouteListener,
    addDownloadProgressListener: mocks.addDownloadProgressListener,
    addStateInvalidatedListener: mocks.addStateInvalidatedListener,
    checkFilesExist: mocks.checkFilesExist,
    checkNotificationPermission: mocks.checkNotificationPermission,
    exportBatch: mocks.exportBatch,
  },
  sanitizeError: (_error: unknown, fallback: string) => fallback,
  showToast: mocks.showToast,
}))

vi.mock('@/services/ExportService', () => ({
  ExportService: {
    buildExportPlan: mocks.buildExportPlan,
    getExportPath: () => '/pdf',
    getExportFolder: () => ({ folderRef: 'folder:path:/pdf', displayPath: '/pdf' }),
  },
}))

vi.mock('@/services/OfflineDownloadService', () => ({
  OfflineDownloadService: {
    setAll: mocks.offlineSetAll,
    getAll: mocks.offlineGetAll,
    updateProgress: vi.fn(),
    updateStatus: vi.fn(),
    removeTask: vi.fn(),
    addTask: vi.fn(),
    getCompletedGroups: mocks.offlineGetCompletedGroups,
    setCompletedGroups: vi.fn(),
  },
}))

vi.mock('@/components/download/LocalFileManagementView.vue', () => ({
  default: defineComponent({
    name: 'LocalFileManagementView',
    props: { overlayTarget: { type: Object, required: true } },
    emits: ['selection-change'],
    setup(_, { expose }) {
      mocks.pdfMountCount++
      expose({ refresh: mocks.refreshPdf })
      return () => h('div', { class: 'pdf-management-stub' })
    },
  }),
}))

vi.mock('@/components/common/MenuToggleButton.vue', () => ({
  default: defineComponent({ render: () => null }),
}))
vi.mock('@/components/download/DownloadTaskCard.vue', () => ({
  default: defineComponent({
    name: 'DownloadTaskCard',
    props: { task: { type: Object, required: false, default: () => ({}) } },
    render() { mocks.cardRender(this.task); return null },
  }),
}))
vi.mock('@/components/download/ExportBottomSheet.vue', () => ({
  default: defineComponent({ name: 'ExportBottomSheet', render: () => null }),
}))
vi.mock('@/components/download/DeleteChaptersBottomSheet.vue', () => ({
  default: defineComponent({ render: () => null }),
}))

import DownloadPage from '@/views/DownloadPage.vue'

describe('DownloadPage PDF keepAlive 生命周期', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.ionViewWillEnter = undefined
    mocks.pdfMountCount = 0
    mocks.downloadHandler = undefined
    mocks.stateInvalidatedHandler = undefined
    mocks.route.query = { view: 'pdf' }
    mocks.getDownloadTasksPage.mockResolvedValue({ items: [], nextCursor: null, previousCursor: null, totalCount: 0, usedBytes: 0, availableBytes: 0, totalBytes: 0 })
    mocks.getLocalFileManagementState.mockResolvedValue({ recoveryState: 'ready' })
    mocks.consumeLaunchRoute.mockResolvedValue({})
    mocks.addLaunchRouteListener.mockResolvedValue({ remove: vi.fn() })
    mocks.addDownloadProgressListener.mockImplementation(async (handler: (event: any) => void) => {
      mocks.downloadHandler = handler
      return { remove: vi.fn() }
    })
    mocks.addStateInvalidatedListener.mockImplementation(async (handler: () => void) => {
      mocks.stateInvalidatedHandler = handler
      return { remove: vi.fn() }
    })
    mocks.offlineGetAll.mockReturnValue([])
    mocks.offlineGetCompletedGroups.mockReturnValue([])
    mocks.refreshPdf.mockResolvedValue(undefined)
    mocks.clearDownloadTasks.mockResolvedValue({ success: true, deletedCount: 1, failedCount: 0 })
    mocks.deleteDownloaded.mockResolvedValue({ success: true })
    mocks.deleteLocalFile.mockResolvedValue({ result: 'deleted' })
    mocks.removeRetainedDownload.mockResolvedValue({ success: true })
    mocks.getLocalFiles.mockResolvedValue({ files: [{ id: 1 }] })
    mocks.inspectLocalFileForDeletion.mockResolvedValue({ chapters: [] })
    mocks.refreshLocalFileAvailability.mockResolvedValue({ files: [{ id: 1, availability: 'available' }] })
    mocks.checkFilesExist.mockResolvedValue({ existing: [] })
    mocks.checkNotificationPermission.mockResolvedValue({ granted: true })
    mocks.buildExportPlan.mockReturnValue({ tasks: [{}], outputDisplayPaths: [] })
    mocks.createAppAlert.mockResolvedValue({
      present: vi.fn(),
      onDidDismiss: vi.fn().mockResolvedValue({}),
    })
  })

  const taskAt = (id: number) => ({
    taskId: 'task-' + id, albumId: 'album-' + id, chapterId: 'chapter-' + id,
    albumTitle: 'Album ' + id, chapterTitle: 'Chapter', coverUrl: '',
    status: 'downloading', createdAt: id, totalPages: 100, downloadedPages: 0,
  })
  const emptyPage = () => ({ items: [], nextCursor: null, previousCursor: null,
    totalCount: 0, usedBytes: 0, availableBytes: 1000, totalBytes: 2000 })
  const groupAt = (id: number) => ({ ...taskAt(id), chapters: [{ ...taskAt(id), status: 'completed' }],
    type: 'single', totalSize: 1, completedAt: id })

  const retainedAt = (id: number) => ({
    ...taskAt(id), status: 'completed', totalPages: 1, downloadedPages: 1,
    retainedExportCandidates: [{
      exportId: 'export-1', format: 'pdf', fileId: 1, fileRef: 'file:path:/export.pdf',
      startPage: 1, pageCount: 1, availability: 'available',
    }],
  })

  test('普通下载没有移除操作，删除只清理原图记录而不删除导出文件', async () => {
    mocks.route.query = { view: 'downloads' }
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    const ordinary = { ...taskAt(1), status: 'completed' }
    state.selectedTask = ordinary
    expect(state.actionMenuActions.map((action: any) => action.id)).not.toContain('remove')
    await state.onDelete(ordinary)
    expect(mocks.deleteDownloaded).toHaveBeenCalledWith(ordinary.albumId, ordinary.chapterId)
    expect(mocks.deleteLocalFile).not.toHaveBeenCalled()
    expect(mocks.removeRetainedDownload).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test('保留项删除文件并删除选中记录，移除只删除记录', async () => {
    mocks.route.query = { view: 'downloads' }
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    const retained = retainedAt(1)
    state.selectedTask = retained
    expect(state.actionMenuActions.map((action: any) => action.id)).toContain('remove')
    await state.onDelete(retained)
    expect(mocks.deleteLocalFile).toHaveBeenCalledWith(1)
    expect(mocks.removeRetainedDownload).toHaveBeenCalledWith(retained.albumId, retained.chapterId)
    expect(mocks.deleteDownloaded).not.toHaveBeenCalled()
    mocks.deleteLocalFile.mockClear()
    mocks.removeRetainedDownload.mockClear()
    await state.runDownloadBatch('remove', [retained])
    expect(mocks.deleteLocalFile).not.toHaveBeenCalled()
    expect(mocks.removeRetainedDownload).toHaveBeenCalledOnce()
    expect(mocks.removeRetainedDownload).toHaveBeenCalledWith(retained.albumId, retained.chapterId)
    expect(mocks.deleteDownloaded).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test.each(['missing', 'shared'])('文件 %s 时批量移除仍只移除选中记录', async (kind) => {
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    const retained = retainedAt(1)
    if (kind === 'missing') {
      retained.retainedExportCandidates[0].availability = 'missing'
      mocks.getLocalFiles.mockResolvedValue({ files: [] })
    } else {
      mocks.inspectLocalFileForDeletion.mockResolvedValue({ chapters: [
        { albumId: retained.albumId, chapterId: retained.chapterId },
        { albumId: retained.albumId, chapterId: 'other-chapter' },
      ] })
    }
    await state.runDownloadBatch('remove', [retained])
    expect(mocks.removeRetainedDownload).toHaveBeenCalledOnce()
    expect(mocks.removeRetainedDownload).toHaveBeenCalledWith(retained.albumId, retained.chapterId)
    expect(mocks.deleteLocalFile).not.toHaveBeenCalled()
    expect(mocks.deleteDownloaded).not.toHaveBeenCalled()
    expect(mocks.inspectLocalFileForDeletion).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test('删除共享分卷先提示其他章节影响，取消时不删除文件或记录', async () => {
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    const retained = retainedAt(1)
    mocks.inspectLocalFileForDeletion.mockResolvedValue({ chapters: [
      { albumId: retained.albumId, chapterId: retained.chapterId },
      { albumId: retained.albumId, chapterId: 'other', chapterTitle: '第二章' },
    ] })
    const deletion = state.onDelete(retained)
    await flushPromises()
    const alert = mocks.createAppAlert.mock.calls.at(-1)![0]
    expect(alert.message).toContain('第二章')
    expect(alert.message).toContain('下载记录保留')
    alert.buttons[0].handler()
    await deletion
    expect(mocks.deleteLocalFile).not.toHaveBeenCalled()
    expect(mocks.removeRetainedDownload).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test('单项移除关闭菜单状态，取消后同一按钮可以立即再次打开', async () => {
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    const anchor = document.createElement('button')
    const event = { currentTarget: anchor }
    state.openActions(retainedAt(1), event)
    state.popoverAction('remove')
    await flushPromises()
    expect(state.actionMenuAnchor).toBeNull()
    state.openActions(retainedAt(1), event)
    expect(state.isActionMenuOpen).toBe(true)
    wrapper.unmount()
  })

  test('保留文件校验异常仍加载普通记录和保留记录，状态改为待校验', async () => {
    const retained = retainedAt(1)
    mocks.getDownloadTasksPage.mockImplementation(async ({ status }: any) => status === 'completed'
      ? { ...emptyPage(), items: [{ ...groupAt(1), chapters: [retained, { ...taskAt(2), status: 'completed' }] }], totalCount: 1 }
      : emptyPage())
    mocks.refreshLocalFileAvailability.mockRejectedValue(new Error('bridge failed'))
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    const group = state.downloadGroupStates.completed
    expect(group.error).toBe(false)
    expect(group.items[0].chapters).toHaveLength(2)
    expect(group.items[0].chapters[0].retainedFileStatus).toBe('unknown')
    expect(mocks.showToast).toHaveBeenCalledWith('保留文件校验失败，请重试', 'danger')
    wrapper.unmount()
  })

  test('混合多章节移除保留章节面板状态，普通原图章节不进入移除范围', async () => {
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    const retained = retainedAt(1)
    const group = { ...groupAt(1), type: 'multi',
      chapters: [retained, { ...taskAt(2), status: 'completed' }] }
    state.openGroupActions(group, { currentTarget: document.createElement('button') })
    state.popoverAction('remove')
    expect(state.showDeleteSheet).toBe(true)
    expect(state.selectedGroup.albumId).toBe(group.albumId)
    expect(state.deleteGroupChapters.map((chapter: any) => chapter.chapterId)).toEqual([retained.chapterId])
    expect(mocks.removeRetainedDownload).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test('清空前第二页统计失败时提示并停止，不展示确认或执行清空', async () => {
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    mocks.getDownloadTasksPage.mockResolvedValueOnce({ ...emptyPage(), items: [groupAt(1)], nextCursor: 'next-page' })
      .mockRejectedValueOnce(new Error('read failed'))
    await state.requestClear('completed')
    expect(mocks.showToast).toHaveBeenCalledWith('读取已完成任务失败，未执行清空', 'danger')
    expect(mocks.createAppAlert).not.toHaveBeenCalled()
    expect(mocks.clearDownloadTasks).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test('清空对保留项不删除导出文件，确认说明两类范围', async () => {
    mocks.route.query = { view: 'downloads' }
    mocks.getDownloadTasksPage.mockImplementation(async ({ status }: any) => status === 'completed'
      ? { ...emptyPage(), items: [{ ...groupAt(1), chapters: [retainedAt(1), { ...taskAt(2), status: 'completed' }] }], totalCount: 1 }
      : emptyPage())
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    await state.requestClear('completed')
    expect(mocks.createAppAlert.mock.calls.at(-1)?.[0].message).toContain('1 个保留导出章节')
    expect(mocks.createAppAlert.mock.calls.at(-1)?.[0].message).toContain('1 个普通下载章节')
    await state.executeClear()
    expect(mocks.clearDownloadTasks).toHaveBeenCalledWith('completed')
    expect(mocks.deleteLocalFile).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  test('下载列表开启 Ionic 滚动事件以支持自动分页', async () => {
    mocks.route.query = { view: 'downloads' }
    const wrapper = mount(DownloadPage)
    await flushPromises()

    const content = wrapper.findAllComponents({ name: 'IonContent' })[0]
    expect(content.attributes('scroll-events')).toBe('true')
    wrapper.unmount()
  })

  test('已完成搜索须手动提交，定位到分组开头，空关键词恢复完整列表', async () => {
    mocks.route.query = { view: 'downloads' }
    mocks.getDownloadTasksPage.mockImplementation(async ({ status, search, cursor }) => {
      if (status !== 'completed') return emptyPage()
      if (search === '月亮') {
        return {
          ...emptyPage(),
          items: [groupAt(cursor ? 3 : 2)],
          totalCount: 2,
          nextCursor: cursor ? null : 'moon-next',
        }
      }
      return { ...emptyPage(), items: [groupAt(1), groupAt(2), groupAt(3)], totalCount: 3 }
    })
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const group = wrapper.get('#completed-download-group')
    const content = wrapper.findAllComponents({ name: 'IonContent' })[0].element as HTMLElement & {
      getScrollElement?: () => Promise<HTMLElement>
    }
    content.getScrollElement = async () => content
    vi.spyOn(content, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 40))
    vi.spyOn(group.element, 'getBoundingClientRect')
      .mockImplementation(() => new DOMRect(0, 540 - content.scrollTop))
    content.scrollTop = 250
    mocks.getDownloadTasksPage.mockClear()

    await group.get('.completed-search-toggle').trigger('click')
    const searchbar = group.getComponent({ name: 'IonSearchbar' })
    searchbar.vm.$emit('ionInput', { detail: { value: '  月亮  ' } })
    await nextTick()
    expect(mocks.getDownloadTasksPage).not.toHaveBeenCalled()
    expect(content.scrollTop).toBe(250)

    await group.get('form').trigger('submit')
    await flushPromises()
    expect(mocks.getDownloadTasksPage).toHaveBeenLastCalledWith(
      expect.objectContaining({ status: 'completed', search: '月亮' }),
    )
    expect(content.scrollTop).toBe(500)
    expect(group.findAll('.task-card')).toHaveLength(1)
    expect(group.get('.clear-btn').attributes('disabled')).toBeDefined()

    const state = (wrapper.vm as any).$.setupState
    await state.loadGroup('completed')
    expect(mocks.getDownloadTasksPage).toHaveBeenLastCalledWith(
      expect.objectContaining({ status: 'completed', search: '月亮', cursor: 'moon-next' }),
    )
    expect(group.findAll('.task-card')).toHaveLength(2)

    searchbar.vm.$emit('ionClear')
    await flushPromises()
    expect(mocks.getDownloadTasksPage.mock.calls.at(-1)?.[0].search).toBeUndefined()
    expect(group.findAll('.task-card')).toHaveLength(3)
    expect(group.get('.completed-search-toggle').attributes('aria-expanded')).toBe('true')
    wrapper.unmount()
  })

  test('已完成搜索失败后刷新仍可重试，离线快照不会混入结果', async () => {
    mocks.route.query = { view: 'downloads' }
    mocks.getDownloadTasksPage.mockImplementation(async ({ status, search }) => {
      if (status !== 'completed') return emptyPage()
      if (search) throw new Error('查询失败')
      return { ...emptyPage(), items: [groupAt(1)], totalCount: 1 }
    })
    mocks.offlineGetCompletedGroups.mockReturnValue([groupAt(99)])
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const group = wrapper.get('#completed-download-group')
    await group.get('.completed-search-toggle').trigger('click')
    group.getComponent({ name: 'IonSearchbar' }).vm.$emit('ionInput', { detail: { value: '月亮' } })
    await group.get('form').trigger('submit')
    await flushPromises()

    mocks.offlineSetAll.mockClear()
    const state = (wrapper.vm as any).$.setupState
    await state.syncDownloadState()
    expect(mocks.offlineSetAll).not.toHaveBeenCalled()
    expect(group.findAll('.task-card')).toHaveLength(0)
    expect(group.get('.browse-group-retry').text()).toContain('加载失败')
    await group.get('.browse-group-retry').trigger('click')
    await flushPromises()
    expect(mocks.getDownloadTasksPage).toHaveBeenLastCalledWith(
      expect.objectContaining({ status: 'completed', search: '月亮' }),
    )
    wrapper.unmount()
  })

  test('收起已完成分组时保留标题栏位置和已展开的搜索框', async () => {
    mocks.route.query = { view: 'downloads' }
    mocks.getDownloadTasksPage.mockImplementation(async ({ status }) => status === 'completed'
      ? { ...emptyPage(), items: [groupAt(1)], totalCount: 1 }
      : emptyPage())
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const group = wrapper.get('#completed-download-group')
    const content = wrapper.findAllComponents({ name: 'IonContent' })[0].element as HTMLElement & {
      getScrollElement?: () => Promise<HTMLElement>
    }
    content.getScrollElement = async () => content
    content.scrollTop = 250
    vi.spyOn(group.get('.section-header').element, 'getBoundingClientRect')
      .mockImplementation(() => new DOMRect(0, group.find('.section-content').exists() ? 180 : 129))

    await group.get('.completed-search-toggle').trigger('click')
    await group.get('.section-toggle').trigger('click')
    await flushPromises()

    expect(group.find('.section-content').exists()).toBe(false)
    expect(group.get('.completed-search-toggle').attributes('aria-expanded')).toBe('true')
    expect(content.scrollTop).toBe(199)
    wrapper.unmount()
  })

  test('三页窗口双向往返使用整个窗口的两端游标且不重复', async () => {
    mocks.getDownloadTasksPage.mockImplementation(async ({ status, cursor }: any) => {
      if (status !== 'active') return emptyPage()
      const [direction, value] = (cursor || 'next:0').split(':')
      const first = direction === 'previous' ? Number(value) - 50 : Number(value) + 1
      return { ...emptyPage(), items: Array.from({ length: 50 }, (_, offset) => taskAt(first + offset)),
        totalCount: 250, nextCursor: first + 49 < 250 ? 'next:' + (first + 49) : null,
        previousCursor: first > 1 ? 'previous:' + first : null }
    })
    const wrapper = mount(DownloadPage)
    await flushPromises()
    mocks.ionViewWillEnter!()
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    for (let i = 0; i < 3; i++) await state.loadGroup('active')
    const group = state.downloadGroupStates.active
    expect(group.items).toHaveLength(150)
    expect(group.previousCursor).toBe('previous:51')
    expect(group.nextCursor).toBe('next:200')
    await state.loadGroup('active', 'previous')
    expect(group.items.map((item: any) => item.taskId)).toEqual(
      Array.from({ length: 150 }, (_, i) => 'task-' + (i + 1)),
    )
    expect(group.nextCursor).toBe('next:150')
    await state.loadGroup('active')
    expect(new Set(group.items.map((item: any) => item.taskId)).size).toBe(150)
    expect(group.items[0].taskId).toBe('task-51')
    mocks.ionViewWillEnter!()
    await flushPromises()
    expect(group.items).toHaveLength(150)
    expect(group.items[0].taskId).toBe('task-51')
    wrapper.unmount()
  })

  test('折叠组保留窗口和数量，重新进入可展开，排序才重置其窗口', async () => {
    mocks.getDownloadTasksPage.mockImplementation(async ({ status }: any) => status === 'completed'
      ? { ...emptyPage(), items: [groupAt(1)], totalCount: 1 } : emptyPage())
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    const group = state.downloadGroupStates.completed
    const pages = group.pages
    state.toggleGroup('completed')
    await flushPromises()
    expect(wrapper.findAll('.section-content')).toHaveLength(2)
    mocks.ionViewWillEnter!()
    await flushPromises()
    expect(group.pages).toBe(pages)
    expect(group.totalCount).toBe(1)
    expect(wrapper.text()).not.toContain('暂无下载内容')
    state.toggleGroup('completed')
    await flushPromises()
    expect(mocks.getDownloadTasksPage.mock.calls.filter(([query]) => query.status === 'completed')).toHaveLength(1)
    state.toggleGroup('completed')
    state.toggleSortDirection()
    await flushPromises()
    expect(group.collapsed).toBe(true)
    expect(group.totalCount).toBe(1)
    expect(mocks.getDownloadTasksPage.mock.calls.filter(([query]) => query.status === 'completed')).toHaveLength(2)
    wrapper.unmount()
  })

  test('存储概览按大小显示单位并区分下载占用和可用空间', async () => {
    mocks.route.query = { view: 'downloads' }
    mocks.getDownloadTasksPage.mockImplementation(async ({ status }: any) => ({
      ...emptyPage(),
      items: status === 'active' ? [taskAt(1)] : [],
      totalCount: status === 'active' ? 1 : 0,
      usedBytes: 20 * 1024 * 1024,
      availableBytes: 50 * 1024 * 1024,
      totalBytes: 100 * 1024 * 1024,
    }))

    const wrapper = mount(DownloadPage)
    await flushPromises()

    expect(wrapper.text()).toContain('20 MB/ 100 MB')
    expect(wrapper.text()).toContain('下载占用 20 MB')
    expect(wrapper.text()).toContain('可用 50 MB')
    expect(wrapper.findAll('.storage-progress-download')).toHaveLength(1)
    expect(wrapper.findAll('.storage-progress-available')).toHaveLength(1)
    expect(wrapper.find('.storage-progress-download').attributes('style')).toContain('width: 28.57142857142857%')
    expect(wrapper.find('.storage-progress-available').attributes('style')).toContain('width: 71.42857142857143%')
    wrapper.unmount()
  })

  test('明确的状态失效会刷新折叠组，而不是保留过期计数', async () => {
    let count = 1
    mocks.getDownloadTasksPage.mockImplementation(async ({ status }: any) => status === 'completed'
      ? { ...emptyPage(), items: Array.from({ length: count }, (_, i) => groupAt(i + 1)), totalCount: count }
      : emptyPage())
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    state.toggleGroup('completed')
    count = 2
    mocks.stateInvalidatedHandler?.()
    await flushPromises()
    expect(state.downloadGroupStates.completed.collapsed).toBe(true)
    expect(state.downloadGroupStates.completed.totalCount).toBe(2)
    expect(state.downloadGroupStates.completed.items).toHaveLength(2)
    wrapper.unmount()
  })

  test('无关活动进度不重建已完成对象', async () => {
    mocks.getDownloadTasksPage.mockImplementation(async ({ status }: any) => ({ ...emptyPage(),
      items: status === 'active' ? [taskAt(1)] : status === 'completed' ? [groupAt(2), groupAt(3)] : [],
      totalCount: status === 'active' ? 1 : status === 'completed' ? 2 : 0 }))
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    const before = [...state.downloadGroupStates.completed.items]
    const completedRenders = () => mocks.cardRender.mock.calls.filter(
      ([entry]) => ['album-2', 'album-3'].includes(entry.albumId),
    ).length
    const rendersBefore = completedRenders()
    mocks.downloadHandler?.({ taskId: 'task-1', albumId: 'album-1', status: 'downloading',
      totalPages: 100, downloadedPages: 10 })
    await flushPromises()
    expect(state.downloadGroupStates.active.items[0].downloadedPages).toBe(10)
    expect(state.downloadGroupStates.completed.items[0]).toBe(before[0])
    expect(state.downloadGroupStates.completed.items[1]).toBe(before[1])
    expect(completedRenders()).toBe(rendersBefore)
    state.selectedTask = state.groupEntry(state.downloadGroupStates.completed.items[0])
    state.isActionMenuOpen = true
    await flushPromises()
    expect(completedRenders()).toBeGreaterThan(rendersBefore)
    wrapper.unmount()
  })

  test('有限缓存展示失败后仍能重试首屏，不追加旧快照', async () => {
    mocks.offlineGetAll.mockReturnValue([taskAt(9)])
    let fail = true
    mocks.getDownloadTasksPage.mockImplementation(async ({ status }: any) => {
      if (status === 'active' && fail) throw new Error('offline')
      return status === 'active' ? { ...emptyPage(), items: [taskAt(1)], totalCount: 1 } : emptyPage()
    })
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    expect(state.downloadGroupStates.active.error).toBe(true)
    expect(state.downloadGroupStates.active.items[0].taskId).toBe('task-9')
    fail = false
    await state.loadGroup('active')
    expect(state.downloadGroupStates.active.error).toBe(false)
    expect(state.downloadGroupStates.active.items.map((item: any) => item.taskId)).toEqual(['task-1'])
    wrapper.unmount()
  })

  test('部分清理失败刷新实际剩余记录并提示失败数量', async () => {
    mocks.getDownloadTasksPage.mockImplementation(async ({ status }: any) => status === 'failed'
      ? { ...emptyPage(), items: [{ ...taskAt(1), status: 'failed' }], totalCount: 1 } : emptyPage())
    mocks.clearDownloadTasks.mockResolvedValue({ deletedCount: 1, failedCount: 1 })
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const state = (wrapper.vm as any).$.setupState
    await state.clearFailed()
    expect(state.downloadGroupStates.failed.totalCount).toBe(1)
    expect(mocks.showToast).toHaveBeenCalledWith('1 个任务清理失败，已保留记录，可重试', 'medium')
    wrapper.unmount()
  })

  test('首次进入不重复刷新，keepAlive 重新进入时同步 PDF 子视图', async () => {
    const wrapper = mount(DownloadPage)
    await flushPromises()
    expect(wrapper.find('.pdf-management-stub').exists()).toBe(true)
    expect(mocks.ionViewWillEnter).toBeTypeOf('function')

    mocks.ionViewWillEnter!()
    await flushPromises()
    expect(mocks.refreshPdf).not.toHaveBeenCalled()

    mocks.ionViewWillEnter!()
    await flushPromises()
    expect(mocks.refreshPdf).toHaveBeenCalledOnce()
    wrapper.unmount()
  })

  test('keepAlive 重新激活时恢复下载页滚动位置', async () => {
    mocks.route.query = { view: 'downloads' }
    const showDownload = ref(true)
    const Host = defineComponent({
      setup() {
        return () =>
          h(KeepAlive, null, [
            showDownload.value ? h(DownloadPage, { key: 'download' }) : h('div'),
          ])
      },
    })
    const wrapper = mount(Host)
    await flushPromises()

    const content = wrapper.findAllComponents({ name: 'IonContent' })[0]
    const scrollElement = content.element as HTMLElement & {
      getScrollElement?: () => Promise<HTMLElement>
    }
    scrollElement.getScrollElement = async () => scrollElement
    scrollElement.scrollTop = 640
    content.vm.$emit('ionScroll', { detail: { scrollTop: 640 } })

    showDownload.value = false
    await nextTick()
    await flushPromises()
    scrollElement.scrollTop = 0

    showDownload.value = true
    await nextTick()
    await flushPromises()
    expect(scrollElement.scrollTop).toBe(640)
    wrapper.unmount()
  })

  test('导出覆盖层位于内容区外，多选时锁定主视图切换', async () => {
    mocks.route.query = { view: 'export' }
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const manager = wrapper.findComponent({ name: 'LocalFileManagementView' })
    const target = manager.props('overlayTarget') as HTMLElement
    const state = (wrapper.vm as any).$.setupState

    expect(target).toBe(wrapper.get('.export-overlay-host').element)
    expect(wrapper.findAllComponents({ name: 'IonContent' })).toHaveLength(2)
    expect(
      wrapper.findAllComponents({ name: 'IonContent' }).some((content) =>
        content.element.contains(target),
      ),
    ).toBe(false)

    manager.vm.$emit('selection-change', true)
    await flushPromises()
    expect(wrapper.findAll('.tab-btn').every((button) =>
      button.attributes('disabled') !== undefined,
    )).toBe(true)
    state.selectMainView('downloads')
    expect(state.activeMainView).toBe('export')

    reactive(mocks.route).query = { view: 'downloads' }
    await flushPromises()
    expect(target.style.display).toBe('none')
    reactive(mocks.route).query = { view: 'export' }
    await flushPromises()
    expect(target.style.display).not.toBe('none')

    manager.vm.$emit('selection-change', false)
    await flushPromises()
    await wrapper.findAll('.tab-btn')[0].trigger('click')
    expect(state.activeMainView).toBe('downloads')
    expect(target.style.display).toBe('none')
    wrapper.unmount()
  })

  test('下载与 PDF 视图切换时不重新挂载 PDF 管理视图', async () => {
    const wrapper = mount(DownloadPage)
    await flushPromises()
    expect(mocks.pdfMountCount).toBe(1)

    await wrapper.findAll('.tab-btn')[0].trigger('click')
    await wrapper.findAll('.tab-btn')[1].trigger('click')

    expect(mocks.pdfMountCount).toBe(1)
    wrapper.unmount()
  })

  test('复用下载页面时处理旧 view=pdf 与新 view=export 链接', async () => {
    mocks.route.query = { view: 'downloads' }
    const wrapper = mount(DownloadPage)
    await flushPromises()
    expect(wrapper.findAll('.tab-btn')[1].attributes('aria-selected')).toBe('false')

    reactive(mocks.route).query = { view: 'pdf' }
    await flushPromises()
    expect(wrapper.findAll('.tab-btn')[1].attributes('aria-selected')).toBe('true')

    reactive(mocks.route).query = { view: 'export' }
    await wrapper.findAll('.tab-btn')[0].trigger('click')
    mocks.ionViewWillEnter!()
    await flushPromises()
    expect(wrapper.findAll('.tab-btn')[1].attributes('aria-selected')).toBe('true')
    wrapper.unmount()
  })

  test('重连超时后重新订阅下载事件并补读快照，卸载时释放恢复的监听', async () => {
    let resumeProgress!: () => void
    let resumeInvalidation!: () => void
    const removeProgress = vi.fn()
    const removeInvalidation = vi.fn()
    mocks.addDownloadProgressListener
      .mockRejectedValueOnce(new EventStreamTimeoutError())
      .mockImplementationOnce(() => new Promise((resolve) => {
        resumeProgress = () => resolve({ remove: removeProgress })
      }))
    mocks.addStateInvalidatedListener
      .mockRejectedValueOnce(new EventStreamTimeoutError())
      .mockImplementationOnce(() => new Promise((resolve) => {
        resumeInvalidation = () => resolve({ remove: removeInvalidation })
      }))
    const wrapper = mount(DownloadPage)
    await flushPromises()
    expect(mocks.getDownloadTasksPage).toHaveBeenCalled()
    mocks.getDownloadTasksPage.mockClear()
    resumeProgress()
    resumeInvalidation()
    await flushPromises()
    expect(mocks.getDownloadTasksPage).toHaveBeenCalled()
    expect(mocks.addDownloadProgressListener).toHaveBeenCalledTimes(2)
    expect(mocks.addStateInvalidatedListener).toHaveBeenCalledTimes(2)
    wrapper.unmount()
    expect(removeProgress).toHaveBeenCalledOnce()
    expect(removeInvalidation).toHaveBeenCalledOnce()
  })

  test('先注册下载监听，再读取初始权威快照', async () => {
    const wrapper = mount(DownloadPage)
    await flushPromises()

    expect(mocks.addDownloadProgressListener.mock.invocationCallOrder[0]).toBeLessThan(
      mocks.getDownloadTasksPage.mock.invocationCallOrder[0],
    )
    wrapper.unmount()
  })

  test('下载快照请求期间收到事件时丢弃旧响应并串行补读', async () => {
    let finishInitial:
      | ((value: any) => void)
      | undefined
    const currentTask = {
      taskId: 'album_chapter',
      albumId: 'album',
      chapterId: 'chapter',
      albumTitle: '漫画',
      chapterTitle: '第一话',
      coverUrl: '',
      totalPages: 100,
      downloadedPages: 20,
      status: 'downloading',
      createdAt: 1,
    }
    const emptyPage = { items: [], nextCursor: null, previousCursor: null, totalCount: 0, usedBytes: 0, availableBytes: 1000, totalBytes: 2000 }
    mocks.getDownloadTasksPage.mockImplementation((options: { status: string }) =>
      options.status === 'active'
        ? { items: [currentTask], nextCursor: null, previousCursor: null, totalCount: 1, usedBytes: 20, availableBytes: 1000, totalBytes: 2000 }
        : emptyPage,
    )
    mocks.getDownloadTasksPage
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            finishInitial = resolve
          }),
      )

    const wrapper = mount(DownloadPage)
    await vi.waitFor(() => expect(mocks.getDownloadTasksPage).toHaveBeenCalled())
    mocks.downloadHandler?.({
      taskId: currentTask.taskId,
      downloadedPages: 20,
      totalPages: 100,
      status: 'downloading',
    })
    finishInitial?.({ items: [{ ...currentTask, downloadedPages: 10 }], nextCursor: null, previousCursor: null, totalCount: 1, usedBytes: 10, availableBytes: 1000, totalBytes: 2000 })
    await flushPromises()

    expect(mocks.getDownloadTasksPage.mock.calls.length).toBeGreaterThanOrEqual(2)
    expect(mocks.offlineSetAll).toHaveBeenCalledOnce()
    expect(mocks.offlineSetAll).toHaveBeenCalledWith(expect.arrayContaining([expect.objectContaining({ taskId: currentTask.taskId })]))
    wrapper.unmount()
  })

  test('窗口外的连续进度事件只触发一次活动列表刷新', async () => {
    const wrapper = mount(DownloadPage)
    await flushPromises()
    const initialCalls = mocks.getDownloadTasksPage.mock.calls.length

    mocks.downloadHandler?.({ taskId: 'outside-window', status: 'downloading' })
    mocks.downloadHandler?.({ taskId: 'outside-window', status: 'downloading' })
    await flushPromises()

    expect(mocks.getDownloadTasksPage.mock.calls.length).toBe(initialCalls + 1)
    expect(mocks.getDownloadTasksPage).toHaveBeenLastCalledWith(expect.objectContaining({ status: 'active' }))
    wrapper.unmount()
  })

  test('下载列表请求失败时显示有限缓存快照', async () => {
    const cachedTask = {
      taskId: 'cached-task',
      albumId: 'album',
      chapterId: 'chapter',
      albumTitle: '缓存本子',
      chapterTitle: '缓存章节',
      coverUrl: '',
      totalPages: 1,
      downloadedPages: 0,
      status: 'queued',
      createdAt: 1,
    }
    mocks.offlineGetAll.mockReturnValue([cachedTask])
    mocks.getDownloadTasksPage.mockRejectedValue(new Error('backend unavailable'))

    const wrapper = mount(DownloadPage)
    await flushPromises()

    expect(wrapper.text()).toContain('下载中 (1)')
    expect(wrapper.findAllComponents({ name: 'DownloadTaskCard' })[0].props('task')).toMatchObject({
      taskId: 'cached-task',
      chapterTitle: '缓存章节',
    })
    wrapper.unmount()
  })

  test.each(['accepted', 'failed', 'overwrite-cancelled'] as const)(
    '多选导出 %s 在权限和提交完成前退出，且不清理后续新选择',
    async (outcome) => {
      let finishPermission: ((permission: { granted: boolean }) => void) | undefined
      mocks.checkNotificationPermission.mockReturnValueOnce(
        new Promise((resolve) => { finishPermission = resolve }),
      )
      if (outcome === 'failed') {
        mocks.exportBatch.mockRejectedValueOnce(new Error('submit failed'))
      } else {
        mocks.exportBatch.mockResolvedValueOnce({
          tasks: outcome === 'accepted'
            ? [{ accepted: true }]
            : [{
                accepted: false,
                errorCode: 'PDF_OUTPUT_EXISTS',
                conflicts: [{ volumeIndex: 1, target: 'existing', displayPath: '/pdf/existing.pdf' }],
              }],
        })
      }
      mocks.route.query = { view: 'downloads' }
      const wrapper = mount(DownloadPage)
      await flushPromises()
      const state = (wrapper.vm as any).$.setupState
      const chapter = { ...taskAt(1), status: 'completed' }
      state.enterDownloadSelection(chapter.taskId)
      state.openBatchExportSheet([chapter])

      const submission = state.onExportConfirm({
        selectedChapters: [chapter], format: 'pdf', mode: 'chapter', useOriginal: true,
        compressionRatio: 1, editedPath: '/pdf/test.pdf', splitPages: 0,
      })
      expect(state.downloadSelectionActive).toBe(false)
      expect(state.downloadSelectedIds.size).toBe(0)
      expect(state.showExportSheet).toBe(false)
      expect(state.downloadBatchExport).toBe(false)
      expect(mocks.showToast).toHaveBeenCalledWith('批量导出已开始', 'success')
      await flushPromises()
      expect(mocks.exportBatch).not.toHaveBeenCalled()
      expect(wrapper.find('.batch-progress-overlay').exists()).toBe(false)

      const nextChapter = { ...taskAt(2), status: 'completed' }
      state.enterDownloadSelection(nextChapter.taskId)
      state.openBatchExportSheet([nextChapter])
      finishPermission?.({ granted: true })
      await submission
      await flushPromises()

      expect(state.downloadSelectionActive).toBe(true)
      expect(state.downloadSelectedIds.has(nextChapter.taskId)).toBe(true)
      expect(state.showExportSheet).toBe(true)
      expect(state.downloadBatchExport).toBe(true)
      expect(wrapper.find('.batch-progress-overlay').exists()).toBe(false)
      expect(mocks.showToast).not.toHaveBeenCalledWith('PDF 导出已开始，请查看通知', 'success')
      if (outcome === 'failed') {
        expect(mocks.showToast).toHaveBeenCalledWith(
          '导出启动失败。请检查导出目录和下载内容后重试。',
          'danger',
        )
      } else if (outcome === 'overwrite-cancelled') {
        expect(mocks.showToast).toHaveBeenCalledWith('目标文件已存在。已取消覆盖。', 'medium')
      }
      wrapper.unmount()
    },
  )

  test.each([
    {
      results: [{ accepted: true }, { accepted: true }],
      message: 'PDF 导出已开始，请查看通知',
      tone: 'success',
    },
    {
      results: [{ accepted: true }, { accepted: false, errorCode: 'TASK_CONFLICT' }],
      message: '部分导出任务未开始。导出任务已存在。请等待当前任务完成。',
      tone: 'medium',
    },
    {
      results: [
        { accepted: false, errorCode: 'DOWNLOAD_NOT_COMPLETED' },
        { accepted: false, errorCode: 'TASK_CONFLICT' },
      ],
      message: '下载内容未完成。请先完成下载后重试。',
      tone: 'danger',
    },
  ])('按原生接受结果显示导出提示: $message', async ({ results, message, tone }) => {
    mocks.exportBatch.mockResolvedValueOnce({ tasks: results })
    const wrapper = mount(DownloadPage)
    await flushPromises()

    wrapper.findComponent({ name: 'ExportBottomSheet' }).vm.$emit('confirm', {
      format: 'pdf',
      selectedChapters: [
        {
          albumId: 'album-1',
          chapterId: 'chapter-1',
          albumTitle: '测试漫画',
          chapterTitle: '第一话',
        },
      ],
      mode: 'chapter',
      useOriginal: true,
      compressionRatio: 1,
      editedPath: '/pdf/test.pdf',
      splitPages: 0,
    })
    await flushPromises()

    expect(mocks.showToast).toHaveBeenCalledWith(message, tone)
    wrapper.unmount()
  })

  test('只对冲突任务回传对话框中已确认的分卷', async () => {
    const firstTask = { displayPath: '/pdf/first.pdf' }
    const conflictTask = { displayPath: '/pdf/conflict.pdf' }
    mocks.buildExportPlan.mockReturnValueOnce({
      tasks: [firstTask, conflictTask],
      outputDisplayPaths: [firstTask.displayPath, conflictTask.displayPath],
    })
    mocks.exportBatch
      .mockResolvedValueOnce({
        tasks: [
          { accepted: true },
          {
            accepted: false,
            errorCode: 'PDF_OUTPUT_EXISTS',
            errorMessage: '目标已存在',
            displayPath: conflictTask.displayPath,
            conflicts: [
              { volumeIndex: 1, target: 'volume-1', displayPath: '/pdf/conflict_001-010.pdf' },
              { volumeIndex: 3, target: 'volume-3', displayPath: '/pdf/conflict_021-030.pdf' },
            ],
          },
        ],
      })
      .mockResolvedValueOnce({ tasks: [{ accepted: true }] })
    mocks.createAppAlert.mockImplementation(async (options: any) => {
      await options.buttons[1].handler()
      return { present: vi.fn(), onDidDismiss: vi.fn().mockResolvedValue({}) }
    })

    const wrapper = mount(DownloadPage)
    await flushPromises()
    wrapper.findComponent({ name: 'ExportBottomSheet' }).vm.$emit('confirm', {
      format: 'pdf',
      selectedChapters: [
        { albumId: 'album-1', chapterId: 'chapter-1', albumTitle: '测试漫画', chapterTitle: '第一话' },
        { albumId: 'album-1', chapterId: 'chapter-2', albumTitle: '测试漫画', chapterTitle: '第二话' },
      ],
      mode: 'chapter',
      useOriginal: true,
      compressionRatio: 1,
      editedPath: '/pdf/test.pdf',
      splitPages: 0,
    })
    await flushPromises()

    expect(mocks.createAppAlert).toHaveBeenCalledOnce()
    const message = mocks.createAppAlert.mock.calls[0][0].message
    expect(message).toContain('/pdf/conflict_001-010.pdf')
    expect(message).toContain('/pdf/conflict_021-030.pdf')
    expect(mocks.exportBatch).toHaveBeenCalledTimes(2)
    expect(mocks.exportBatch.mock.calls[0][0]).toEqual([firstTask, conflictTask])
    expect(mocks.exportBatch.mock.calls[1][0]).toEqual([
      { ...conflictTask, overwriteTargets: ['volume-1', 'volume-3'] },
    ])
    expect(mocks.showToast).toHaveBeenCalledWith('PDF 导出已开始，请查看通知', 'success')
    wrapper.unmount()
  })

  test('取消覆盖时不重提冲突任务', async () => {
    const task = { displayPath: '/pdf/conflict.pdf' }
    mocks.buildExportPlan.mockReturnValueOnce({
      tasks: [task],
      outputDisplayPaths: [task.displayPath],
    })
    mocks.exportBatch.mockResolvedValueOnce({
      tasks: [{
        accepted: false,
        errorCode: 'PDF_OUTPUT_EXISTS',
        conflicts: [{ volumeIndex: 1, target: 'volume-1', displayPath: task.displayPath }],
      }],
    })
    const wrapper = mount(DownloadPage)
    await flushPromises()
    wrapper.findComponent({ name: 'ExportBottomSheet' }).vm.$emit('confirm', {
      format: 'pdf',
      selectedChapters: [
        { albumId: 'album-1', chapterId: 'chapter-1', albumTitle: '测试漫画', chapterTitle: '第一话' },
      ],
      mode: 'chapter',
      useOriginal: true,
      compressionRatio: 1,
      editedPath: '/pdf/test.pdf',
      splitPages: 0,
    })
    await flushPromises()

    expect(mocks.createAppAlert).toHaveBeenCalledOnce()
    expect(mocks.exportBatch).toHaveBeenCalledOnce()
    expect(mocks.showToast).toHaveBeenCalledWith('目标文件已存在。已取消覆盖。', 'medium')
    wrapper.unmount()
  })

  test('混合结果取消覆盖时同时报告已开始、取消覆盖和其他失败', async () => {
    const acceptedTask = { displayPath: '/pdf/accepted.pdf' }
    const conflictTask = { displayPath: '/pdf/conflict.pdf' }
    const rejectedTask = { displayPath: '/pdf/rejected.pdf' }
    mocks.buildExportPlan.mockReturnValueOnce({
      tasks: [acceptedTask, conflictTask, rejectedTask],
      outputDisplayPaths: [
        acceptedTask.displayPath,
        conflictTask.displayPath,
        rejectedTask.displayPath,
      ],
    })
    mocks.exportBatch.mockResolvedValueOnce({
      tasks: [
        { accepted: true },
        {
          accepted: false,
          errorCode: 'PDF_OUTPUT_EXISTS',
          conflicts: [{ volumeIndex: 1, target: 'volume-1', displayPath: conflictTask.displayPath }],
        },
        {
          accepted: false,
          errorCode: 'PDF_EXPORT_FAILED',
          errorMessage: '导出失败',
          displayPath: rejectedTask.displayPath,
        },
      ],
    })

    const wrapper = mount(DownloadPage)
    await flushPromises()
    wrapper.findComponent({ name: 'ExportBottomSheet' }).vm.$emit('confirm', {
      format: 'pdf',
      selectedChapters: [
        { albumId: 'album-1', chapterId: 'chapter-1', albumTitle: '测试漫画', chapterTitle: '第一话' },
      ],
      mode: 'chapter',
      useOriginal: true,
      compressionRatio: 1,
      editedPath: '/pdf/test.pdf',
      splitPages: 0,
    })
    await flushPromises()

    expect(mocks.exportBatch).toHaveBeenCalledOnce()
    expect(mocks.showToast).toHaveBeenCalledWith(
      '已开始 1 个，1 个已取消覆盖，另有 1 个失败',
      'medium',
    )
    wrapper.unmount()
  })
})
