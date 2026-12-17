import type { ListenerHandle } from '@/runtime/BackendEvents'
import { EventStreamTimeoutError } from '@/runtime/errors'
import { JmcomicService } from '@/services/JmcomicService'
import type { DownloadProgressEvent } from '@/services/JmcomicTypes'

/** 页面持有的下载监听。首次注册超时后允许页面先读快照，恢复订阅时再补读。 */
export function watchDownloadProgress(
  onProgress: (event: DownloadProgressEvent) => void,
  refresh: () => void,
) {
  let stopped = false
  const handles: ListenerHandle[] = []
  let needsRefresh = false

  function invalidate() {
    if (stopped) return
    needsRefresh = false
    refresh()
  }

  async function register(subscribe: () => Promise<ListenerHandle | null>) {
    try {
      const handle = await subscribe()
      if (!handle) return
      if (stopped) {
        void handle.remove()
        return
      }
      handles.push(handle)
    } catch (error) {
      if (stopped) return
      if (error instanceof EventStreamTimeoutError) {
        // 每次超时后原订阅已移除，只重新注册超时的这一项，等待下一次 streamReady。
        needsRefresh = true
        void register(subscribe)
        return
      }
      console.warn('下载状态监听注册失败', error)
      return
    }
    if (needsRefresh) invalidate()
  }

  const initial = Promise.all([
    register(() => JmcomicService.addDownloadProgressListener((event) => {
      if (!stopped) onProgress(event)
    })),
    register(() => JmcomicService.addStateInvalidatedListener?.(invalidate) ?? Promise.resolve(null)),
  ])

  return {
    initial,
    async remove() {
      stopped = true
      await Promise.all(handles.splice(0).map((handle) => handle.remove()))
    },
  }
}
