import { loadReaderSnapshotCover } from '@/services/ReaderSnapshotCover'

/** 每个应用实例只跟踪当前阅读对象的封面；同一来源完成或失败后都不重复请求。 */
export function useReaderSnapshotCover(
  save: (objectKey: string, coverUrl: string | undefined, dataUrl: string) => void,
) {
  let current:
    | {
        objectKey: string
        source: string
        isThumbnail: boolean
        controller: AbortController
      }
    | undefined

  function cancel() {
    current?.controller.abort()
    current = undefined
  }

  function sync(
    objectKey: string,
    coverUrl?: string,
    thumbnailUrl?: string,
    coverDataUrl?: string,
  ) {
    const source = coverUrl || thumbnailUrl
    const isThumbnail = !coverUrl
    if (
      current?.objectKey === objectKey &&
      current.source === source &&
      current.isThumbnail === isThumbnail
    )
      return
    cancel()
    if (!source || coverDataUrl) return

    const task = { objectKey, source, isThumbnail, controller: new AbortController() }
    current = task
    void loadReaderSnapshotCover(source, isThumbnail, task.controller.signal)
      .then((dataUrl) => {
        if (current === task) save(objectKey, coverUrl, dataUrl)
      })
      .catch((error) => {
        if (!task.controller.signal.aborted) console.warn('读取阅读快照封面失败', error)
      })
  }

  return { sync, cancel }
}
