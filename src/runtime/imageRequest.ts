/** Chrome 79 的 AbortSignal 有 aborted 和 abort 事件，但没有 reason 和 throwIfAborted。 */
export function imageAbortReason(signal: AbortSignal): unknown {
  return signal.reason ?? new DOMException('图片请求已取消', 'AbortError')
}

export function checkImageRequest(signal: AbortSignal) {
  if (signal.aborted) throw imageAbortReason(signal)
}

/** 原生取消接口只要求唯一标识；getRandomValues 在项目支持的旧 WebView 上也可用。 */
export function createImageRequestId(): string {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte) =>
    byte.toString(16).padStart(2, '0'),
  ).join('')
}
