import { checkImageRequest, imageAbortReason } from '@/runtime/imageRequest'

interface ImageTransfer {
  controller: AbortController
  response: Promise<Blob>
  readers: number
}

const transfers = new Map<string, ImageTransfer>()

/** 同一原图的并发读取共用传输。最后一位读者离开才取消；传输完成后的复用交给 HTTP 缓存。 */
export async function readSharedImage(
  url: string,
  signal: AbortSignal,
  read: (signal: AbortSignal) => Promise<Blob>,
  onTransfer: (signal: AbortSignal) => void,
): Promise<Blob> {
  checkImageRequest(signal)
  let transfer = transfers.get(url)
  if (!transfer) {
    const controller = new AbortController()
    const response = read(controller.signal)
    transfer = { controller, response, readers: 0 }
    transfers.set(url, transfer)
  }
  transfer.readers++
  onTransfer(transfer.controller.signal)
  const response = transfer.response
  let cancel!: () => void
  try {
    return await new Promise<Blob>((resolve, reject) => {
      cancel = () => reject(imageAbortReason(signal))
      signal.addEventListener('abort', cancel, { once: true })
      response.then(resolve, reject)
    })
  } finally {
    signal.removeEventListener('abort', cancel)
    if (--transfer.readers === 0) {
      transfers.delete(url)
      if (signal.aborted) transfer.controller.abort()
    }
  }
}
