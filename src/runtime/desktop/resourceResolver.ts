import type { FileRef } from '../FileReferences'
import type { ResourceResolver } from '../ResourceResolver'
import { requestBackend, type BackendFetch } from './backendClient'
import { checkImageRequest, createImageRequestId } from '../imageRequest'

function encodeFileRef(file: FileRef): string {
  return btoa(unescape(encodeURIComponent(String(file))))
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/, '')
}

/** 构建同源资源 URL；native virtual host 仅由 Android runtime 提供。 */
export function createResourceResolver(fetcher: BackendFetch): ResourceResolver {
  return {
    imageUrl: ({ photoId, sortOrder, type }) =>
      `/${type}/${encodeURIComponent(photoId)}/${sortOrder}`,
    pdfDocumentUrl: (file: FileRef) => `/pdf/${encodeFileRef(file)}`,
    cbzPageUrl: ({ file, page }) => `/cbz-page/${encodeFileRef(file)}/${page}`,
    readRemoteImage: {
      available: true,
      api: {
        async getBlob(url, { signal, timeoutMs }) {
          checkImageRequest(signal)
          const requestId = createImageRequestId()
          const abort = () => {
            void fetcher(`/remote-image/cancel?requestId=${requestId}`, { method: 'POST' })
              .then((response) => {
                if (!response.ok) throw new Error(`取消封面请求失败：${response.status}`)
              })
              .catch((error) => console.warn('取消阅读快照封面请求失败', error))
          }
          signal.addEventListener('abort', abort, { once: true })
          try {
            const response = await fetcher(
              `/remote-image?url=${encodeURIComponent(url)}&requestId=${requestId}&timeoutMs=${timeoutMs}`,
              { signal },
            )
            if (!response.ok) throw new Error(`读取封面失败：${response.status}`)
            if (!response.headers.get('content-type')?.toLowerCase().startsWith('image/')) {
              throw new Error('封面地址未返回图片')
            }
            return await response.blob()
          } finally {
            signal.removeEventListener('abort', abort)
          }
        },
      },
    },
    renderPdfPage: {
      available: true,
      api: {
        getUrl: ({ file, page, targetWidth }) =>
          requestBackend<{ resourceUrl: string }>(fetcher, 'renderPdfPage', {
            fileRef: String(file),
            page,
            targetWidth,
          }).then((result) => result.resourceUrl),
      },
    },
  }
}
