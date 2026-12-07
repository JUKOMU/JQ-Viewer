import { JmcomicService } from './JmcomicService'

// 图片线路的成功顺序在当前应用实例内共享；单张图片的失败记录由组件持有。
const recentHosts: { origin: string; order: number }[] = []
const awaitingConfirmation = new Map<string, number>()
let resultOrder = 0
let pending: Promise<string[]> | undefined

export function imageRouteOrigin(route: string): string {
  return new URL(route.includes('://') ? route : `https://${route}`).origin
}

/** 从新线路的 origin 构造地址，旧端口和协议不会带到新线路。 */
export function onImageRoute(source: URL, route: string): URL {
  return new URL(imageRouteOrigin(route) + source.pathname + source.search + source.hash)
}

/** 同一批图片共用正在进行的候选查询，下一批可读到后端更新后的线路。 */
export async function getImageRouteHosts(): Promise<string[]> {
  pending ??= JmcomicService.getImageRouteCandidates()
    .then(({ hosts }) => {
      const normalized = hosts.map(imageRouteOrigin)
      return [...new Set(normalized)]
    })
    .finally(() => { pending = undefined })
  return pending
}

export function forgetImageHost(host: string) {
  awaitingConfirmation.delete(host)
  const index = recentHosts.findIndex(entry => entry.origin === host)
  if (index >= 0) recentHosts.splice(index, 1)
}

export function rememberImageHost(host: string, candidates?: Promise<string[]>) {
  const order = ++resultOrder
  const confirm = () => {
    forgetImageHost(host)
    recentHosts.push({ origin: host, order })
    recentHosts.sort((a, b) => b.order - a.order)
    if (recentHosts.length > 4) recentHosts.pop()
  }
  if (!candidates || recentHosts.some(entry => entry.origin === host)) {
    confirm()
    return
  }
  // 原图可能使用 API 域名。异步确认身份时保留成功的发生顺序，后来的失败可撤销它。
  awaitingConfirmation.set(host, order)
  void candidates.then(origins => {
    if (awaitingConfirmation.get(host) !== order) return
    awaitingConfirmation.delete(host)
    if (origins.includes(host)) confirm()
  })
}

/** 先复用最近成功的有效线路，其他候选在本轮内随机、不重复尝试。 */
export function nextImageHost(hosts: string[], tried: Set<string>): string | undefined {
  const recent = recentHosts.find(entry => !tried.has(entry.origin))
  if (recent) return recent.origin
  const remaining = hosts.filter(host => !tried.has(host))
  if (remaining.length) return remaining[Math.floor(Math.random() * remaining.length)]
}
