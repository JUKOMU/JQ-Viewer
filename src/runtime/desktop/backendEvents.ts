import type { BackendEvents, ListenerHandle } from '../BackendEvents'
import { createIdempotentListenerHandle } from '../BackendEvents'
import { EventStreamTimeoutError, RuntimeError } from '../errors'

type EventHandler = (event: unknown) => void
const SOURCE_READY_TIMEOUT_MS = 5_000

/** 通过一个共享 SSE 连接订阅具名 JSON 事件。 */
export function createBackendEvents(): BackendEvents {
  const handlers = new Map<string, Set<EventHandler>>()
  const invalidationHandlers = new Set<() => void>()
  const sourceListeners = new Map<string, EventListener>()
  let source: EventSource | null = null
  let state: 'connecting' | 'ready' | 'reconnecting' = 'connecting'
  const readyWaiters = new Set<() => void>()

  function ensureSource(): EventSource {
    if (source) return source
    if (typeof globalThis.EventSource === 'undefined') {
      throw new RuntimeError('unavailable', '事件流不可用')
    }
    source = new globalThis.EventSource('/events')
    // EventSource 的 open 可能早于服务端注册，只有 streamReady 可以放行订阅。
    source.addEventListener('streamReady', handleReady)
    source.addEventListener('error', handleDisconnect)
    return source
  }

  function handleDisconnect() {
    if (state === 'ready') state = 'reconnecting'
  }

  function handleReady() {
    if (state === 'ready') return
    const reconnected = state === 'reconnecting'
    state = 'ready'
    for (const resolve of readyWaiters) resolve()
    readyWaiters.clear()
    if (!reconnected) return
    for (const handler of invalidationHandlers) {
      try {
        handler()
      } catch {
        // 单个订阅者失败不能中断其他页面的重连恢复。
      }
    }
  }

  function dispatch(name: string, event: Event) {
    const message = event as MessageEvent<string>
    let payload: unknown
    try {
      payload = JSON.parse(message.data)
    } catch {
      return
    }
    for (const handler of handlers.get(name) ?? []) {
      try {
        handler(payload)
      } catch {
        // 单个订阅者失败不能中断同一事件的其他订阅者。
      }
    }
  }

  function closeSourceIfUnused() {
    if (handlers.size !== 0 || invalidationHandlers.size !== 0) return
    source?.removeEventListener('streamReady', handleReady)
    source?.removeEventListener('error', handleDisconnect)
    source?.close()
    source = null
    state = 'connecting'
    sourceListeners.clear()
  }

  /** 重连期间新订阅独立计时，超时只移除本次订阅，已有订阅继续等待自动重连。 */
  function whenReady(handle: ListenerHandle): Promise<ListenerHandle> {
    if (state === 'ready') return Promise.resolve(handle)
    return new Promise((resolve, reject) => {
      const finish = () => {
        clearTimeout(timer)
        resolve(handle)
      }
      const timer = setTimeout(() => {
        readyWaiters.delete(finish)
        void handle.remove()
        reject(new EventStreamTimeoutError())
      }, SOURCE_READY_TIMEOUT_MS)
      readyWaiters.add(finish)
    })
  }

  async function subscribeInvalidation(handler: () => void): Promise<ListenerHandle> {
    ensureSource()
    const callback = () => handler()
    invalidationHandlers.add(callback)
    const handle = createIdempotentListenerHandle(async () => {
      invalidationHandlers.delete(callback)
      closeSourceIfUnused()
    })
    return whenReady(handle)
  }

  async function subscribe<T>(name: string, handler: (event: T) => void): Promise<ListenerHandle> {
    const eventSource = ensureSource()
    let eventHandlers = handlers.get(name)
    if (!eventHandlers) {
      eventHandlers = new Set()
      handlers.set(name, eventHandlers)
    }
    // 同一回调可在重连期间再次订阅，移除时只释放对应的那次注册。
    const callback: EventHandler = (event) => handler(event as T)
    eventHandlers.add(callback)

    if (!sourceListeners.has(name)) {
      const listener: EventListener = (event) => dispatch(name, event)
      sourceListeners.set(name, listener)
      eventSource.addEventListener(name, listener)
    }

    const handle = createIdempotentListenerHandle(async () => {
      const currentHandlers = handlers.get(name)
      currentHandlers?.delete(callback)
      if (currentHandlers?.size === 0) {
        handlers.delete(name)
        const listener = sourceListeners.get(name)
        if (listener) eventSource.removeEventListener(name, listener)
        sourceListeners.delete(name)
      }
      closeSourceIfUnused()
    })
    return whenReady(handle)
  }

  return {
    onStateInvalidated: subscribeInvalidation,
    onImageReady: (handler) => subscribe('imageReady', handler),
    onImageFailed: (handler) => subscribe('imageFailed', handler),
    onDownloadProgress: (handler) => subscribe('downloadProgress', handler),
    onRelocationProgress: (handler) => subscribe('relocationProgress', handler),
    onNetworkProbe: (handler) => subscribe('networkProbe', handler),
    onClientStateChanged: (handler) => subscribe('clientStateChanged', handler),
    onLaunchRoute: (handler) => subscribe('launchRoute', handler),
    onUpdateProgress: (handler) => subscribe('updateProgress', handler),
    onExportProgress: (handler) => subscribe('exportProgress', handler),
    onVolumeKey: (handler) => subscribe('volumeKey', handler),
  }
}

export type { ListenerHandle }
