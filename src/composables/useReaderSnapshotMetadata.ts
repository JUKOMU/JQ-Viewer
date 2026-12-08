import { inject, onActivated, type InjectionKey } from 'vue'
import { useRoute, type RouteLocationNormalizedLoaded } from 'vue-router'

/** 阅读快照的展示信息；旧快照允许缺少这些字段。 */
export interface ReaderSnapshotMetadata {
  title?: string
  coverUrl?: string
  coverDataUrl?: string
}

/** 阅读器已生成的临时缩略图仅供取数，不随快照保存。 */
export type ReaderMetadataPatch = Pick<ReaderSnapshotMetadata, 'title' | 'coverUrl'> & {
  thumbnailUrl?: string
}

/** 每次读取前创建回写函数，将异步结果绑定到当次阅读路由。 */
export const createReaderMetadataUpdaterKey: InjectionKey<
  () => (metadata: ReaderMetadataPatch) => boolean
> = Symbol('createReaderMetadataUpdater')

export type ReaderMetadataUpdater = (metadata: ReaderMetadataPatch) => void

/** 保存阅读器已取得的展示信息，缓存页面重新激活时回填新建的快照。 */
export function useReaderSnapshotMetadata(): () => ReaderMetadataUpdater {
  const route = useRoute()
  const createUpdater = inject(createReaderMetadataUpdaterKey)!
  let metadata: ReaderMetadataPatch = {}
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
