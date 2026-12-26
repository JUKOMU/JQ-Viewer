import {
  inject,
  onActivated,
  onDeactivated,
  provide,
  ref,
  shallowReactive,
  watch,
  watchPostEffect,
  type InjectionKey,
  type Ref,
} from 'vue'

const PRELOAD_DISTANCE = 10
const PRELOAD_CONCURRENCY = 2

interface WindowImage {
  requested: Ref<boolean>
  pending: () => boolean
}

const imageWindowKey: InjectionKey<{
  images: Map<number, WindowImage>
  visible: Set<number>
}> = Symbol('imagePreloadWindow')

/** 每个列表按展示顺序独立调度，滚动时只访问可见项及两侧的候选项。 */
export function provideImagePreloadWindow() {
  const images = shallowReactive(new Map<number, WindowImage>())
  const visible = shallowReactive(new Set<number>())
  const active = ref(true)
  provide(imageWindowKey, { images, visible })
  onDeactivated(() => {
    active.value = false
  })
  onActivated(() => {
    active.value = true
  })

  // 一次处理同批可见性变化和翻页后的索引变动，避免中途取消仍在窗口内的请求。
  let requested = new Set<WindowImage>()
  watchPostEffect(() => {
    const next = new Set<WindowImage>()
    if (active.value && visible.size) {
      for (const index of visible) next.add(images.get(index)!)
      const first = Math.min(...visible)
      const last = Math.max(...visible)
      const limit = next.size + PRELOAD_CONCURRENCY
      // 窗口内仍在传输的图片优先占用名额，空位再按距离由近到远补齐。
      const waiting: WindowImage[] = []
      for (let distance = 1; distance <= PRELOAD_DISTANCE && next.size < limit; distance++) {
        for (const index of [last + distance, first - distance]) {
          const image = images.get(index)
          if (!image?.pending()) continue
          if (requested.has(image)) next.add(image)
          else waiting.push(image)
          if (next.size === limit) break
        }
      }
      for (const image of waiting) {
        if (next.size === limit) break
        next.add(image)
      }
    }
    for (const image of requested) {
      if (!next.has(image)) image.requested.value = false
    }
    for (const image of next) image.requested.value = true
    requested = next
  })
}

/** 只有显式传入列表序号的图片参与预加载，独立图片仍由可见性控制。 */
export function useImageLoadRequest(
  index: () => number | undefined,
  visible: Ref<boolean>,
  pending: () => boolean,
) {
  const group = inject(imageWindowKey, null)
  if (!group || index() === undefined) return visible

  const image = { requested: ref(false), pending }
  watch(
    [index, visible],
    ([position, shown], _, onCleanup) => {
      if (position === undefined) return
      group.images.set(position, image)
      if (shown) group.visible.add(position)
      else group.visible.delete(position)
      onCleanup(() => {
        // 前插或删除条目时，旧位置可能已经交给另一张封面。
        if (group.images.get(position) !== image) return
        group.images.delete(position)
        group.visible.delete(position)
      })
    },
    { immediate: true },
  )
  return image.requested
}
