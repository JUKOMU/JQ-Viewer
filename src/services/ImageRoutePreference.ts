import { JmcomicService } from './JmcomicService'
import { initialImageRouteRead, SettingsStore } from './SettingsService'

// 封面组件共享当前前端实例的线路状态，重新加载前端后清空。
const recentHosts: { origin: string; order: number }[] = []
const awaitingConfirmation = new Map<string, number>()
const failureCounts = new Map<string, number>()
const disabledHosts = new Set<string>()
const countedAttempts = new WeakSet<AbortSignal>()
const failureLimit = 5
let resultOrder = 0
let pending: Promise<string[]> | undefined

export function imageRouteOrigin(route: string): string {
  return new URL(route.includes('://') ? route : `https://${route}`).origin
}

/** 从新线路的 origin 构造地址，旧端口和协议不会带到新线路。 */
export function onImageRoute(source: URL, route: string): URL {
  return new URL(imageRouteOrigin(route) + source.pathname + source.search + source.hash)
}

export function isRemoteAlbumCover(source: URL): boolean {
  return (
    (source.protocol === 'https:' || source.protocol === 'http:') &&
    source.origin !== window.location.origin &&
    source.hostname !== 'jqviewer.local' &&
    source.pathname.startsWith('/media/albums/')
  )
}

/** 在实际请求旧封面时取当前线路；本地资源和非 JM 封面沿用原地址。 */
export function selectedAlbumCoverUrl(src: string): string {
  if (!/^(?:https?:)?\/\//i.test(src)) return src
  let source: URL
  try {
    source = new URL(src, window.location.href)
  } catch {
    // 无效的外部 URL 交由调用方原有的图片失败逻辑处理。
    return src
  }
  if (!isRemoteAlbumCover(source)) return src
  if (initialImageRouteRead.value) return ''
  const host = SettingsStore.getAlbumCoverHost()
  return host ? onImageRoute(source, host).href : src
}

/** 同一批图片共用正在进行的候选查询，下一批可读到后端更新后的线路。 */
export async function getImageRouteHosts(): Promise<string[]> {
  pending ??= JmcomicService.getImageRouteCandidates()
    .then(({ hosts }) => {
      const normalized = hosts.map(imageRouteOrigin)
      return [...new Set(normalized)]
    })
    .finally(() => {
      pending = undefined
    })
  return pending
}

export function forgetImageHost(host: string) {
  awaitingConfirmation.delete(host)
  const index = recentHosts.findIndex((entry) => entry.origin === host)
  if (index >= 0) recentHosts.splice(index, 1)
}

export function isImageHostDisabled(host: string): boolean {
  return disabledHosts.has(host)
}

/** 共享传输的读者使用同一信号标识请求，失败只累计一次。 */
export function recordImageHostFailure(host: string, attempt: AbortSignal) {
  if (disabledHosts.has(host) || countedAttempts.has(attempt)) return
  countedAttempts.add(attempt)
  forgetImageHost(host)
  const count = (failureCounts.get(host) ?? 0) + 1
  failureCounts.set(host, count)
  if (count === failureLimit) disabledHosts.add(host)
}

export function rememberImageHost(host: string, candidates?: Promise<string[]>) {
  if (disabledHosts.has(host)) return
  const order = ++resultOrder
  const confirm = () => {
    forgetImageHost(host)
    recentHosts.push({ origin: host, order })
    recentHosts.sort((a, b) => b.order - a.order)
    if (recentHosts.length > 4) recentHosts.pop()
  }
  if (!candidates || recentHosts.some((entry) => entry.origin === host)) {
    confirm()
    return
  }
  // 原图可能使用 API 域名。异步确认身份时保留成功的发生顺序，后来的失败可撤销它。
  awaitingConfirmation.set(host, order)
  void candidates.then((origins) => {
    if (awaitingConfirmation.get(host) !== order) return
    awaitingConfirmation.delete(host)
    if (origins.includes(host)) confirm()
  })
}

/** 先复用最近成功的有效线路，其他候选在本轮内随机、不重复尝试。 */
export function nextImageHost(hosts: string[], tried: Set<string>): string | undefined {
  const recent = recentHosts.find((entry) => !tried.has(entry.origin))
  if (recent) return recent.origin
  const remaining = hosts.filter((host) => !tried.has(host) && !disabledHosts.has(host))
  if (remaining.length) return remaining[Math.floor(Math.random() * remaining.length)]
}
