import { inject, onActivated, type InjectionKey } from 'vue'
import { useRoute, type RouteLocationNormalizedLoaded } from 'vue-router'

/** 阅读快照的展示信息；旧快照允许缺少这些字段。 */
export interface ReaderSnapshotMetadata {
  title?: string
  coverUrl?: string
}

/** 每次读取前创建回写函数，将异步结果绑定到当次阅读路由。 */
export const createReaderMetadataUpdaterKey: InjectionKey<
  () => (metadata: ReaderSnapshotMetadata) => boolean
> = Symbol('createReaderMetadataUpdater')

export type ReaderMetadataUpdater = (metadata: ReaderSnapshotMetadata) => void

const MAX_SNAPSHOT_COVER_BYTES = 256 * 1024

/** 快照随翻页同步写入 localStorage，只内嵌大小合适的缩略图。 */
export async function readSnapshotCoverDataUrl(url: string): Promise<string | null> {
  const response = await fetch(url)
  if (!response.ok) throw new Error(`读取快照封面失败：${response.status}`)
  const blob = await response.blob()
  if (blob.size > MAX_SNAPSHOT_COVER_BYTES) return null
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(reader.result as string)
    reader.onerror = () => reject(reader.error)
    reader.readAsDataURL(blob)
  })
}

/** 保存阅读器已取得的展示信息，缓存页面重新激活时回填新建的快照。 */
export function useReaderSnapshotMetadata(): () => ReaderMetadataUpdater {
  const route = useRoute()
  const createUpdater = inject(createReaderMetadataUpdaterKey)!
  let metadata: ReaderSnapshotMetadata = {}
  let objectKey = readerMetadataObjectKey(route)

  onActivated(() => {
    if (objectKey === readerMetadataObjectKey(route)) createUpdater()(metadata)
  })

  return () => {
    metadata = {}
    objectKey = readerMetadataObjectKey(route)
    const update = createUpdater()
    return (patch) => {
      if (update(patch)) metadata = { ...metadata, ...patch }
    }
  }
}

/** 页码和展示参数不参与阅读对象标识，章节范围与文件引用参与。 */
export function readerMetadataObjectKey(
  route: Pick<RouteLocationNormalizedLoaded, 'path' | 'query'>,
): string {
  if (route.path !== '/pdf-reader' && route.path !== '/cbz-reader') return route.path
  const query = route.query
  const scope = query.readingContext || (query.albumId ? 'chapter' : 'file')
  return JSON.stringify([
    route.path,
    query.fileRef,
    scope,
    ...(scope === 'chapter'
      ? [
          query.albumId,
          query.chapterId || query.albumId,
          query.chapterStartPage || '1',
          query.chapterPageCount,
          query.retainedVolumes,
        ]
      : []),
  ])
}
