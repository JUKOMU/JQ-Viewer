import { JmcomicService } from './JmcomicService'

async function readCover(url: string, isThumbnail: boolean, signal: AbortSignal): Promise<string> {
  signal.throwIfAborted()
  const response = await fetch(url, { signal })
  if (!response.ok) throw new Error(`读取封面失败：${response.status}`)
  const blob = await response.blob()
  signal.throwIfAborted()
  if (isThumbnail) {
    // 漫画首图和 PDF 页面在阅读器中已生成缩略图，直接保留原编码。
    return new Promise((resolve, reject) => {
      const reader = new FileReader()
      const abort = () => reader.abort()
      signal.addEventListener('abort', abort, { once: true })
      reader.onloadend = () => {
        signal.removeEventListener('abort', abort)
        if (signal.aborted || reader.error) reject(signal.reason || reader.error)
        else resolve(reader.result as string)
      }
      reader.readAsDataURL(blob)
    })
  }

  const bitmap = await createImageBitmap(blob)
  try {
    signal.throwIfAborted()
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

/** 先读原地址；远程封面失败时，只为本次请求依次尝试其他图片线路。 */
export async function loadReaderSnapshotCover(url: string, isThumbnail: boolean, signal: AbortSignal): Promise<string> {
  try {
    return await readCover(url, isThumbnail, signal)
  } catch (error) {
    signal.throwIfAborted()
    const source = new URL(url, window.location.href)
    if (isThumbnail || source.origin === window.location.origin || source.hostname === 'jqviewer.local') throw error
    const { hosts } = await JmcomicService.getImageRouteCandidates()
    const tried = new Set([source.host])
    let lastError = error
    for (const host of hosts) {
      signal.throwIfAborted()
      const candidate = new URL(host.includes('://') ? host : `https://${host}`)
      if (tried.has(candidate.host)) continue
      tried.add(candidate.host)
      candidate.pathname = source.pathname
      candidate.search = source.search
      try {
        return await readCover(candidate.href, false, signal)
      } catch (retryError) {
        lastError = retryError
      }
    }
    throw lastError
  }
}
