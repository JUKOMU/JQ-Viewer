import type { RouteLocationRaw } from 'vue-router'
import { JmcomicService } from './JmcomicService'
import { isRetainedDownload, verifyRetainedDownloads } from './RetainedDownloadService'
import type {
  DownloadTask,
  LocalFileChapter,
  LocalFileRecord,
  RetainedDownloadExport,
} from './JmcomicTypes'

export type ChapterSourceKind = 'download' | 'cbz' | 'pdf' | 'network'

export interface LocalChapterSource {
  kind: 'cbz' | 'pdf'
  file: LocalFileRecord
  chapter: LocalFileChapter
  retainedExports?: RetainedDownloadExport[]
}

export interface DownloadChapterSource {
  kind: 'download'
  task: DownloadTask
}

export interface NetworkChapterSource {
  kind: 'network'
}

export type ChapterSource = LocalChapterSource | DownloadChapterSource | NetworkChapterSource

export interface ChapterSourceSummary {
  download?: DownloadTask
  cbz?: LocalChapterSource
  pdf?: LocalChapterSource
}

export interface ReaderMetadata {
  albumId: string
  albumTitle: string
  chapterId: string
  chapterTitle: string
  authors: string
  coverUrl: string
  totalPages?: number
}

const LOCAL_PAGE_SIZE = 100

function compareLocalCandidates(left: LocalChapterSource, right: LocalChapterSource): number {
  return right.file.updatedAt - left.file.updatedAt || right.file.id - left.file.id
}

function isUsable(file: LocalFileRecord): boolean {
  return (
    file.availability === 'available' &&
    file.verificationStatus !== 'corrupt' &&
    file.verificationStatus !== 'page_mismatch'
  )
}

function chapterFor(file: LocalFileRecord, albumId: string, chapterId: string) {
  return file.chapters.find(
    (chapter) => chapter.albumId === albumId && chapter.chapterId === chapterId,
  )
}

async function listLocalCandidates(albumId: string): Promise<LocalChapterSource[]> {
  const candidates: LocalChapterSource[] = []
  let cursor: string | undefined
  do {
    const page = await JmcomicService.getLocalFiles({
      formats: ['pdf', 'cbz'],
      albumId,
      cursor,
      limit: LOCAL_PAGE_SIZE,
    })
    for (const file of page.files) {
      if (!isUsable(file)) continue
      for (const chapter of file.chapters) {
        if (chapter.albumId !== albumId) continue
        if (file.format !== 'pdf' && file.format !== 'cbz') continue
        candidates.push({ kind: file.format, file, chapter })
      }
    }
    cursor = page.nextCursor
  } while (cursor)
  return candidates.sort(compareLocalCandidates)
}

async function listChapterCandidates(
  kind: 'cbz' | 'pdf',
  albumId: string,
  chapterId: string,
): Promise<LocalChapterSource[]> {
  const candidates: LocalChapterSource[] = []
  let cursor: string | undefined
  do {
    const page = await JmcomicService.getLocalFiles({
      formats: [kind],
      albumId,
      chapterId,
      cursor,
      limit: LOCAL_PAGE_SIZE,
    })
    for (const file of page.files) {
      const chapter = chapterFor(file, albumId, chapterId)
      if (chapter) candidates.push({ kind, file, chapter })
    }
    cursor = page.nextCursor
  } while (cursor)
  return candidates.sort(compareLocalCandidates)
}

async function listCompletedDownloads(albumId: string): Promise<DownloadTask[]> {
  const result = await JmcomicService.getCompletedDownloadChapters(albumId)
  return result.tasks
    .filter((task) => task.status === 'completed')
    .sort(
      (left, right) =>
        (right.completedAt ?? right.createdAt) - (left.completedAt ?? left.createdAt),
    )
}

async function verifyLocalCandidate(
  source: LocalChapterSource,
): Promise<LocalChapterSource | null> {
  try {
    const file = await JmcomicService.verifyLocalFile(source.file.id)
    if (!isUsable(file)) return null
    const chapter = chapterFor(file, source.chapter.albumId, source.chapter.chapterId)
    if (!chapter) return null
    if (file.format === 'cbz') await JmcomicService.getCbzInfo(file.fileRef)
    else await JmcomicService.getPdfInfo(file.fileRef)
    return { kind: source.kind, file, chapter }
  } catch {
    return null
  }
}

export const ChapterSourceService = {
  async getAlbumSources(albumId: string): Promise<Map<string, ChapterSourceSummary>> {
    const [downloads, localCandidates] = await Promise.all([
      listCompletedDownloads(albumId).catch(() => []),
      listLocalCandidates(albumId).catch(() => []),
    ])
    const result = new Map<string, ChapterSourceSummary>()
    for (const task of downloads) {
      const summary = result.get(task.chapterId) ?? {}
      summary.download ??= task
      result.set(task.chapterId, summary)
    }
    for (const source of localCandidates) {
      const summary = result.get(source.chapter.chapterId) ?? {}
      if (source.kind === 'cbz') summary.cbz ??= source
      else summary.pdf ??= source
      result.set(source.chapter.chapterId, summary)
    }
    return result
  },

  async resolve(
    albumId: string,
    chapterId: string,
    requested: ChapterSourceKind | 'preferred' = 'preferred',
  ): Promise<ChapterSource | null> {
    if (requested === 'network') return { kind: 'network' }

    const summaries = await this.getAlbumSources(albumId)
    const summary = summaries.get(chapterId)
    if (!summary) return requested === 'preferred' ? { kind: 'network' } : null

    if ((requested === 'preferred' || requested === 'download') && summary.download) {
      try {
        const photo = await JmcomicService.getDownloadedPhoto(albumId, chapterId)
        if (photo.images.length > 0) return { kind: 'download', task: summary.download }
      } catch {
        if (requested === 'download' && !isRetainedDownload(summary.download)) return null
      }
    }

    if (summary.download && isRetainedDownload(summary.download)) {
      if (requested === 'pdf' || requested === 'cbz') {
        // 指定格式时也必须按整套导出选择，不能落回任意单个分卷。
        summary.download = {
          ...summary.download,
          retainedExports: summary.download.retainedExports?.filter(
            (volume) => volume.format === requested,
          ),
          retainedExportCandidates: summary.download.retainedExportCandidates?.filter(
            (volume) => volume.format === requested,
          ),
        }
      }
      summary.download = (await verifyRetainedDownloads([summary.download]))[0]
      if (!summary.download.retainedExports?.length) {
        return requested === 'preferred' ? { kind: 'network' } : null
      }
    }
    // 保留下载入口引用的是整章分卷，不能把任意一个分卷当成完整章节。
    const retained = summary.download?.retainedExports
    if (
      retained?.length &&
      (requested === 'preferred' || requested === 'download' || requested === retained[0].format)
    ) {
      const candidates = await listChapterCandidates(retained[0].format, albumId, chapterId)
      let first: LocalChapterSource | undefined
      for (const volume of retained) {
        const candidate = candidates.find((source) => source.file.id === volume.fileId)
        const verified = candidate ? await verifyLocalCandidate(candidate) : null
        if (!verified) return requested === 'preferred' ? { kind: 'network' } : null
        first ??= verified
      }
      return { ...first!, retainedExports: retained }
    }

    for (const kind of ['cbz', 'pdf'] as const) {
      if (requested !== 'preferred' && requested !== kind) continue
      const preferred = summary[kind]
      if (!preferred) {
        if (requested === kind) return null
        continue
      }
      const candidates = await listChapterCandidates(kind, albumId, chapterId)
      for (const candidate of candidates) {
        const verified = await verifyLocalCandidate(candidate)
        if (verified) return verified
      }
      if (requested === kind) return null
    }

    return requested === 'preferred' ? { kind: 'network' } : null
  },

  async resolveFile(fileId: number): Promise<LocalFileRecord | null> {
    try {
      const page = await JmcomicService.getLocalFiles({ fileId, limit: 1 })
      const file = page.files[0]
      if (!file || file.format === 'zip') return null
      const verified = await JmcomicService.verifyLocalFile(file.id)
      if (!isUsable(verified)) return null
      if (verified.format === 'cbz') await JmcomicService.getCbzInfo(verified.fileRef)
      else await JmcomicService.getPdfInfo(verified.fileRef)
      return verified
    } catch {
      return null
    }
  },

  readerLocation(source: ChapterSource, metadata: ReaderMetadata, page?: number): RouteLocationRaw {
    if (source.kind === 'network' || source.kind === 'download') {
      const totalPages =
        metadata.totalPages ?? (source.kind === 'download' ? source.task.totalPages : 0)
      return {
        path: `/album/${metadata.albumId}/read/${metadata.chapterId}`,
        query: {
          title: metadata.chapterTitle || metadata.albumTitle,
          coverUrl: metadata.coverUrl || (source.kind === 'download' ? source.task.coverUrl : ''),
          total: String(totalPages),
          ...(page ? { page: String(page) } : {}),
          ...(source.kind === 'download' ? { source: 'download' } : {}),
        },
      }
    }
    return {
      path: source.kind === 'cbz' ? '/cbz-reader' : '/pdf-reader',
      query: {
        fileRef: String(source.file.fileRef),
        fileId: String(source.file.id),
        readingContext: 'chapter',
        title: metadata.chapterTitle || source.chapter.chapterTitle || source.file.fileName,
        albumId: metadata.albumId,
        albumTitle: metadata.albumTitle || source.file.albumTitle,
        authors: metadata.authors || source.file.authors,
        coverUrl: metadata.coverUrl || source.file.coverUrl,
        chapterId: metadata.chapterId,
        chapterTitle: metadata.chapterTitle || source.chapter.chapterTitle,
        chapterStartPage: String(source.chapter.startPage),
        chapterPageCount: String(
          source.retainedExports?.reduce((total, volume) => total + volume.pageCount, 0) ??
            source.chapter.pageCount,
        ),
        ...(source.retainedExports
          ? { retainedVolumes: JSON.stringify(source.retainedExports) }
          : {}),
        ...(page ? { page: String(page) } : {}),
      },
    }
  },

  fileReaderLocation(file: LocalFileRecord, page?: number): RouteLocationRaw {
    const chapter = file.chapters.length === 1 ? file.chapters[0] : undefined
    return {
      path: file.format === 'cbz' ? '/cbz-reader' : '/pdf-reader',
      query: {
        fileRef: String(file.fileRef),
        fileId: String(file.id),
        readingContext: 'file',
        title: file.fileName,
        albumId: file.albumId,
        albumTitle: file.albumTitle,
        authors: file.authors,
        coverUrl: file.coverUrl,
        chapterId: chapter?.chapterId ?? '',
        chapterTitle: chapter?.chapterTitle ?? '',
        chapterStartPage: chapter ? String(chapter.startPage) : '',
        chapterPageCount: chapter ? String(chapter.pageCount) : '',
        ...(page ? { page: String(page) } : {}),
      },
    }
  },
}
