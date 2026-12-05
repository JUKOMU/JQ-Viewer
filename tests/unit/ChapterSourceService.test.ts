import { beforeEach, describe, expect, test, vi } from 'vitest'
import type { LocalFileRecord } from '@/services/JmcomicTypes'

const mocks = vi.hoisted(() => ({
  getCompletedDownloadChapters: vi.fn(),
  getLocalFiles: vi.fn(),
  getDownloadedPhoto: vi.fn(),
  verifyLocalFile: vi.fn(),
  getCbzInfo: vi.fn(),
  getPdfInfo: vi.fn(),
  refreshLocalFileAvailability: vi.fn(),
}))

vi.mock('@/services/JmcomicService', () => ({ JmcomicService: mocks }))

import { ChapterSourceService } from '@/services/ChapterSourceService'

function file(id: number, format: 'pdf' | 'cbz', updatedAt: number): LocalFileRecord {
  return {
    id,
    format,
    fileRef: `file:path:/book-${id}.${format}` as LocalFileRecord['fileRef'],
    displayPath: `/book-${id}.${format}`,
    fileName: `book-${id}.${format}`,
    sourceType: 'exported',
    ownership: 'app_created',
    chapterLinkStatus: 'multi_chapter',
    albumId: 'album-1',
    albumTitle: 'Album',
    coverUrl: '',
    authors: 'Author',
    chapterTitle: 'Chapter',
    chapterSortOrder: 1,
    chapters: [
      {
        sequence: 0,
        albumId: 'album-1',
        chapterId: 'chapter-1',
        chapterTitle: 'Chapter',
        sortOrder: 1,
        startPage: 6,
        endPage: 10,
        pageCount: 5,
      },
    ],
    createdAt: updatedAt,
    fileSize: 100,
    pageCount: 20,
    availability: 'available',
    verificationStatus: 'valid',
    updatedAt,
  }
}

describe('ChapterSourceService', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.getCompletedDownloadChapters.mockResolvedValue({ tasks: [] })
    mocks.getDownloadedPhoto.mockRejectedValue(new Error('missing'))
    mocks.getCbzInfo.mockResolvedValue({ pageCount: 20, coverPage: 1 })
    mocks.getPdfInfo.mockResolvedValue({ pageCount: 20 })
  })

  test('uses completed downloads before archive files', async () => {
    mocks.getCompletedDownloadChapters.mockResolvedValue({
      tasks: [
        {
          taskId: 'download-1',
          albumId: 'album-1',
          chapterId: 'chapter-1',
          albumTitle: 'Album',
          chapterTitle: 'Chapter',
          coverUrl: '',
          totalPages: 5,
          downloadedPages: 5,
          status: 'completed',
          createdAt: 1,
        },
      ],
    })
    mocks.getLocalFiles.mockResolvedValue({ files: [file(1, 'pdf', 1), file(2, 'cbz', 2)] })
    mocks.getDownloadedPhoto.mockResolvedValue({ images: [{ sortOrder: 1 }] })

    await expect(ChapterSourceService.resolve('album-1', 'chapter-1')).resolves.toMatchObject({
      kind: 'download',
    })
  })

  test('tries same-format files newest first before falling through to PDF', async () => {
    const newest = file(3, 'cbz', 30)
    const older = file(2, 'cbz', 20)
    const pdf = file(1, 'pdf', 10)
    mocks.getLocalFiles.mockImplementation(async (options: { formats?: string[] }) => ({
      files:
        options.formats?.length === 1
          ? options.formats[0] === 'cbz'
            ? [older, newest]
            : [pdf]
          : [pdf, older, newest],
    }))
    mocks.verifyLocalFile.mockImplementation(async (id: number) => {
      if (id === newest.id) throw new Error('corrupt')
      return id === older.id ? older : pdf
    })

    const resolved = await ChapterSourceService.resolve('album-1', 'chapter-1')

    expect(resolved).toMatchObject({ kind: 'cbz', file: { id: older.id } })
    expect(mocks.verifyLocalFile.mock.calls.map(([id]) => id)).toEqual([newest.id, older.id])
    expect(mocks.getPdfInfo).not.toHaveBeenCalled()
  })

  test('falls through to PDF after every CBZ candidate is invalid', async () => {
    const newest = file(3, 'cbz', 30)
    const older = file(2, 'cbz', 20)
    const pdf = file(1, 'pdf', 10)
    mocks.getLocalFiles.mockImplementation(async (options: { formats?: string[] }) => ({
      files:
        options.formats?.length === 1
          ? options.formats[0] === 'cbz'
            ? [newest, older]
            : [pdf]
          : [pdf, older, newest],
    }))
    mocks.verifyLocalFile.mockImplementation(async (id: number) => {
      if (id === pdf.id) return pdf
      throw new Error('invalid archive')
    })

    const resolved = await ChapterSourceService.resolve('album-1', 'chapter-1')

    expect(resolved).toMatchObject({ kind: 'pdf', file: { id: pdf.id } })
    expect(mocks.verifyLocalFile.mock.calls.map(([id]) => id)).toEqual([
      newest.id,
      older.id,
      pdf.id,
    ])
    expect(mocks.getPdfInfo).toHaveBeenCalledWith(pdf.fileRef)
  })

  test('falls back from a missing download to CBZ', async () => {
    const cbz = file(2, 'cbz', 20)
    mocks.getCompletedDownloadChapters.mockResolvedValue({
      tasks: [
        {
          taskId: 'download-1',
          albumId: 'album-1',
          chapterId: 'chapter-1',
          albumTitle: 'Album',
          chapterTitle: 'Chapter',
          coverUrl: '',
          totalPages: 5,
          downloadedPages: 5,
          status: 'completed',
          createdAt: 1,
        },
      ],
    })
    mocks.getLocalFiles.mockResolvedValue({ files: [cbz] })
    mocks.verifyLocalFile.mockResolvedValue(cbz)

    await expect(ChapterSourceService.resolve('album-1', 'chapter-1')).resolves.toMatchObject({
      kind: 'cbz',
      file: { id: cbz.id },
    })
  })

  test('maps merged local chapter pages into reader parameters', () => {
    const cbz = file(7, 'cbz', 1)
    const location = ChapterSourceService.readerLocation(
      { kind: 'cbz', file: cbz, chapter: cbz.chapters[0] },
      {
        albumId: 'album-1',
        albumTitle: 'Album',
        chapterId: 'chapter-1',
        chapterTitle: 'Chapter',
        authors: 'Author',
        coverUrl: '',
      },
      3,
    )

    expect(location).toMatchObject({
      path: '/cbz-reader',
      query: {
        fileId: '7',
        readingContext: 'chapter',
        chapterStartPage: '6',
        chapterPageCount: '5',
        page: '3',
      },
    })
  })

  test('在线入口携带作品封面，下载入口可从任务补封面', () => {
    const metadata = {
      albumId: 'album-1', albumTitle: '作品', chapterId: 'chapter-1',
      chapterTitle: '章节一', authors: '', coverUrl: 'https://example.com/cover.jpg',
    }
    expect(ChapterSourceService.readerLocation({ kind: 'network' }, metadata)).toMatchObject({
      query: { title: '章节一', coverUrl: metadata.coverUrl },
    })
    expect(ChapterSourceService.readerLocation({ kind: 'download', task: {
      taskId: 'task', albumId: 'album-1', chapterId: 'chapter-1', albumTitle: '作品',
      chapterTitle: '章节一', coverUrl: metadata.coverUrl, totalPages: 5, downloadedPages: 5,
      status: 'completed', createdAt: 1,
    } }, { ...metadata, coverUrl: '' })).toMatchObject({
      query: { title: '章节一', coverUrl: metadata.coverUrl, source: 'download' },
    })
  })

  test.each([false, true])('指定 PDF 时不混用 CBZ 或残缺分卷，PDF 缺卷：%s', async (missing) => {
    const pdfA = file(20, 'pdf', 20)
    const pdfB = file(21, 'pdf', 21)
    const cbz = file(22, 'cbz', 30)
    mocks.getCompletedDownloadChapters.mockResolvedValue({ tasks: [{
      taskId: 'download-1', albumId: 'album-1', chapterId: 'chapter-1',
      status: 'completed', createdAt: 1, totalPages: 10,
      retainedExportCandidates: [
        { exportId: 'new-cbz', format: 'cbz', fileId: 22, fileRef: cbz.fileRef,
          startPage: 1, pageCount: 10, availability: 'available' },
        ...[pdfA, pdfB].map((pdf) => ({
          exportId: 'old-pdf', format: 'pdf', fileId: pdf.id, fileRef: pdf.fileRef,
          startPage: 6, pageCount: 5, availability: 'available',
        })),
      ],
    }] })
    mocks.getDownloadedPhoto.mockRejectedValue(new Error('originals removed'))
    mocks.getLocalFiles.mockResolvedValue({ files: [cbz, pdfB, pdfA] })
    mocks.refreshLocalFileAvailability.mockResolvedValue({ files: [
      pdfA, { ...pdfB, availability: missing ? 'missing' : 'available' }, cbz,
    ] })
    mocks.verifyLocalFile.mockImplementation(async (id: number) =>
      [pdfA, pdfB, cbz].find((candidate) => candidate.id === id))
    const source = await ChapterSourceService.resolve('album-1', 'chapter-1', 'pdf')
    if (missing) expect(source).toBeNull()
    else expect(source).toMatchObject({ kind: 'pdf', retainedExports: [
      expect.objectContaining({ fileId: 20 }), expect.objectContaining({ fileId: 21 }),
    ] })
  })

  test('保留入口从章节来源解析携带整章分卷，并拒绝缺失分卷', async () => {
    const first = file(20, 'pdf', 20)
    const second = file(21, 'pdf', 21)
    const retainedExports = [first, second].map((volume) => ({
      exportId: 'retained-1',
      format: 'pdf' as const,
      fileId: volume.id,
      fileRef: volume.fileRef,
      startPage: 6,
      pageCount: 5,
    }))
    mocks.getCompletedDownloadChapters.mockResolvedValue({
      tasks: [{ taskId: 'download-1', albumId: 'album-1', chapterId: 'chapter-1',
        status: 'completed', createdAt: 1, retainedExports }],
    })
    mocks.getLocalFiles.mockResolvedValue({ files: [second, first] })
    mocks.verifyLocalFile.mockImplementation(async (id: number) => id === first.id ? first : second)

    for (const requested of ['preferred', 'download', 'pdf'] as const) {
      const source = await ChapterSourceService.resolve('album-1', 'chapter-1', requested)
      expect(source).toMatchObject({ kind: 'pdf', file: { id: 20 }, retainedExports })
      const location = ChapterSourceService.readerLocation(source!, {
        albumId: 'album-1', albumTitle: 'Album', chapterId: 'chapter-1',
        chapterTitle: 'Chapter', authors: '', coverUrl: '',
      })
      expect(location).toMatchObject({ query: {
        chapterPageCount: '10', retainedVolumes: JSON.stringify(retainedExports),
      } })
    }

    mocks.verifyLocalFile.mockImplementation(async (id: number) => {
      if (id === second.id) throw new Error('missing volume')
      return first
    })
    await expect(ChapterSourceService.resolve('album-1', 'chapter-1', 'download')).resolves.toBeNull()
  })

  test('direct file resolution never falls back to another file', async () => {
    const target = file(9, 'pdf', 1)
    mocks.getLocalFiles.mockResolvedValue({ files: [target] })
    mocks.verifyLocalFile.mockRejectedValue(new Error('missing'))

    await expect(ChapterSourceService.resolveFile(9)).resolves.toBeNull()
    expect(mocks.getLocalFiles).toHaveBeenCalledWith({ fileId: 9, limit: 1 })
  })
})
