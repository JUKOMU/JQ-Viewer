import { JmcomicService } from './JmcomicService'
import { getRuntime } from '@/runtime/runtimeContext'
import { checkImageRequest, imageAbortReason } from '@/runtime/imageRequest'
import { isRemoteAlbumCover, onImageRoute, selectedAlbumCoverUrl } from './ImageRoutePreference'
import { initialImageRouteRead } from './SettingsService'

const COVER_REQUEST_TIMEOUT_MS = 3_000

async function readCover(url: string, isThumbnail: boolean, signal: AbortSignal): Promise<string> {
  checkImageRequest(signal)
  // 单条线路的时限覆盖响应体下载；任务取消则中止当前线路和后续重试。
  const request = new AbortController()
  const cancel = () => request.abort(signal.reason)
  signal.addEventListener('abort', cancel, { once: true })
  const timeout = setTimeout(() => {
    request.abort(new DOMException('读取封面超时', 'TimeoutError'))
  }, COVER_REQUEST_TIMEOUT_MS)
  let blob: Blob
  try {
    const source = new URL(url, window.location.href)
    const remoteImage = getRuntime().resources.readRemoteImage
    const isRemote =
      /^https?:$/.test(source.protocol) &&
      source.origin !== window.location.origin &&
      source.hostname !== 'jqviewer.local'
    if (isRemote && remoteImage.available) {
      // 远程图片可能允许 img 展示却禁止跨域 fetch，交给原生 HTTP 取得字节。
      blob = await remoteImage.api.getBlob(url, {
        signal: request.signal,
        timeoutMs: COVER_REQUEST_TIMEOUT_MS,
      })
    } else {
      const response = await fetch(url, { signal: request.signal })
      if (!response.ok) throw new Error(`读取封面失败：${response.status}`)
      blob = await response.blob()
    }
  } finally {
    clearTimeout(timeout)
    signal.removeEventListener('abort', cancel)
  }
  checkImageRequest(signal)
  if (isThumbnail) {
    // 漫画首图和 PDF 页面在阅读器中已生成缩略图，直接保留原编码。
    return new Promise((resolve, reject) => {
      const reader = new FileReader()
      const abort = () => reader.abort()
      signal.addEventListener('abort', abort, { once: true })
      reader.onloadend = () => {
        signal.removeEventListener('abort', abort)
        if (signal.aborted || reader.error)
          reject(signal.aborted ? imageAbortReason(signal) : reader.error)
        else resolve(reader.result as string)
      }
      reader.readAsDataURL(blob)
    })
  }

  const bitmap = await createImageBitmap(blob)
  try {
    checkImageRequest(signal)
    const scale = Math.min(1, 360 / Math.max(bitmap.width, bitmap.height))
    const canvas = document.createElement('canvas')
    canvas.width = Math.max(1, Math.round(bitmap.width * scale))
    canvas.height = Math.max(1, Math.round(bitmap.height * scale))
    const context = canvas.getContext('2d')!
    context.fillStyle = '#fff'
    context.fillRect(0, 0, canvas.width, canvas.height)
    context.drawImage(bitmap, 0, 0, canvas.width, canvas.height)
    return canvas.toDataURL('image/jpeg', 0.82)
  } finally {
    bitmap.close()
  }
}

/** JM 封面先读当前线路，失败后仅在本次快照请求内尝试其他线路。 */
export async function loadReaderSnapshotCover(
  url: string,
  isThumbnail: boolean,
  signal: AbortSignal,
): Promise<string> {
  if (
    !isThumbnail &&
    initialImageRouteRead.value &&
    isRemoteAlbumCover(new URL(url, window.location.href))
  ) {
    await initialImageRouteRead.value
  }
  const firstUrl = isThumbnail ? url : selectedAlbumCoverUrl(url)
  try {
    return await readCover(firstUrl, isThumbnail, signal)
  } catch (error) {
    checkImageRequest(signal)
    const source = new URL(firstUrl, window.location.href)
    if (isThumbnail || !isRemoteAlbumCover(source)) throw error
    const { hosts } = await JmcomicService.getImageRouteCandidates()
    const tried = new Set([source.origin])
    let lastError = error
    for (const host of hosts) {
      checkImageRequest(signal)
      const candidate = onImageRoute(source, host)
      if (tried.has(candidate.origin)) continue
      tried.add(candidate.origin)
      try {
        return await readCover(candidate.href, false, signal)
      } catch (retryError) {
        lastError = retryError
      }
    }
    throw lastError
  }
}
