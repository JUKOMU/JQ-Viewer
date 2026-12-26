<template>
  <span
    ref="container"
    class="loadable-image"
    :data-state="state"
    :aria-busy="foreground && state === 'pending' && !!currentSrc"
  >
    <img
      v-if="frame"
      :key="frame.id"
      :src="frame.url"
      :alt="alt"
      :class="{ pending: state !== 'loaded' }"
      :referrerpolicy="referrerpolicy"
      v-on="{ load: frame.loaded, error: frame.failed }"
    />
    <button
      v-if="state === 'failed'"
      type="button"
      class="image-retry"
      :aria-label="alt ? `重新加载：${alt}` : '重新加载图片'"
      title="重新加载图片"
      @pointerdown.stop
      @pointerup.stop
      @click.stop="retry++"
    >
      重试
    </button>
  </span>
</template>

<script lang="ts">
// 按可见性加载的实例共同观察实际占位元素，滚动容器的裁剪也计入可见范围。
const visibilityHandlers = new WeakMap<Element, (visible: boolean) => void>()
let observer: IntersectionObserver
</script>

<script setup lang="ts">
import {
  computed,
  nextTick,
  onActivated,
  onBeforeUnmount,
  onDeactivated,
  onMounted,
  ref,
  shallowRef,
  watch,
} from 'vue'
import {useImageLoadRequest} from '@/composables/useImagePreloadWindow'
import {getRuntime} from '@/runtime/runtimeContext'
import {checkImageRequest, imageAbortReason} from '@/runtime/imageRequest'
import {readSharedImage} from '@/services/SharedImageRead'
import {
  getImageRouteHosts,
  isImageHostDisabled,
  isRemoteAlbumCover,
  nextImageHost,
  onImageRoute,
  recordImageHostFailure,
  rememberImageHost,
} from '@/services/ImageRoutePreference'
import {initialImageRouteRead, SettingsStore} from '@/services/SettingsService'

const props = defineProps<{
  src: string
  /** 主图及其可用线路均失败后才加载的另一张图片。 */
  fallbackSrc?: string
  alt: string
  albumCover?: boolean
  /** 在所属预加载列表中的连续序号，跨页按当前展示顺序计算。 */
  preloadIndex?: number
  /** 不等待可见性，组件挂载后立即开始加载。 */
  eager?: boolean
  referrerpolicy?: ReferrerPolicy
}>()
const emit = defineEmits<{ loaded: [url: string] }>()
const container = ref<HTMLElement>()
// 立即加载的图片按页面激活状态判断，其他图片按是否进入视口判断。
const foreground = ref(false)
const retry = ref(0)
const primaryFailed = ref(false)
const currentSrc = computed(() => {
  if (primaryFailed.value && props.fallbackSrc) return props.fallbackSrc
  return props.src || props.fallbackSrc
})
const state = ref<'pending' | 'loaded' | 'failed' | 'deferred'>('pending')
const requested = useImageLoadRequest(
  () => props.preloadIndex,
  foreground,
  () => !!currentSrc.value && state.value === 'pending',
)
const frame = shallowRef<{ id: number; url: string; loaded: () => void; failed: () => void }>()
const tried = new Set<string>()
let address: URL
let hosts: Promise<string[]> | undefined
let frameId = 0
let objectUrl: string | undefined
let firstRoute: string | undefined
const timeoutMs = 10_000

function clearFrame() {
  frame.value = undefined
  if (objectUrl) URL.revokeObjectURL(objectUrl)
  objectUrl = undefined
}

function failSource() {
  // 屏外失败先让出预加载名额，真正进入视口时再按当前线路完整尝试一次。
  if (!foreground.value && requested.value) {
    state.value = 'deferred'
    return
  }
  state.value = 'failed'
  primaryFailed.value = true
}

/** 用展示元素的加载结果判定成功，能返回 HTTP 200 的损坏图片仍会换线。 */
async function display(url: string, signal: AbortSignal) {
  checkImageRequest(signal)
  let cancel: () => void
  try {
    await new Promise<void>((resolve, reject) => {
      cancel = () => reject(imageAbortReason(signal))
      signal.addEventListener('abort', cancel, {once: true})
      frame.value = {
        id: ++frameId,
        url,
        loaded: resolve,
        failed: () => reject(new Error('图片加载失败')),
      }
    })
  } finally {
    signal.removeEventListener('abort', cancel!)
  }
}

async function load(src: string, signal: AbortSignal) {
  // 先让同批可见图片发出请求，后台预加载不抢占首屏的传输顺序。
  if (!foreground.value) {
    await nextTick()
    if (signal.aborted) return
  }
  const remote =
    ['http:', 'https:'].includes(address.protocol) &&
    address.origin !== window.location.origin &&
    address.hostname !== 'jqviewer.local'
  const routed = props.albumCover && isRemoteAlbumCover(address)
  if (routed) {
    if (initialImageRouteRead.value) await initialImageRouteRead.value
    if (signal.aborted) return
    const host = SettingsStore.getAlbumCoverHost()
    // 切换线路后才进入视口或恢复加载的封面，从当前选择重新开始。
    if (firstRoute !== host) {
      firstRoute = host
      tried.clear()
      if (host) address = onImageRoute(address, host)
      else address = new URL(src, window.location.href)
    }
  }
  if (routed && !hosts) {
    // 首张图片立即开始传输。同屏封面共享候选查询，读取原图不必等待候选返回。
    hosts = getImageRouteHosts().catch((error) => {
      console.warn('获取图片线路失败', error)
      return []
    })
  }

  while (!signal.aborted) {
    if (routed && (tried.has(address.origin) || isImageHostDisabled(address.origin))) {
      const next = nextImageHost([], tried) ?? nextImageHost(await hosts!, tried)
      if (signal.aborted) return
      if (!next) {
        failSource()
        return
      }
      address = onImageRoute(address, next)
    }
    const request = new AbortController()
    let attempt = request.signal
    const cancel = () => request.abort()
    signal.addEventListener('abort', cancel, {once: true})
    const timer = setTimeout(
      () => request.abort(new DOMException('图片加载超时', 'TimeoutError')),
      timeoutMs,
    )
    try {
      let url = address.href
      const reader = remote && getRuntime().resources.readRemoteImage
      let blob: Blob | undefined
      if (reader && reader.available) {
        blob = await readSharedImage(
          url,
          request.signal,
          (sharedSignal) => reader.api.getBlob(url, {signal: sharedSignal, timeoutMs}),
          (sharedSignal) => {
            attempt = sharedSignal
          },
        )
      } else if (!remote && ['http:', 'https:'].includes(address.protocol)) {
        const response = await fetch(url, {signal: request.signal})
        if (!response.ok) throw new Error(`读取图片失败：HTTP ${response.status}`)
        blob = await response.blob()
      }
      if (blob) {
        checkImageRequest(request.signal)
        objectUrl = URL.createObjectURL(blob)
        url = objectUrl
      }
      await display(url, request.signal)
      if (signal.aborted) return
      checkImageRequest(request.signal)
      state.value = 'loaded'
      if (routed) {
        // 所选线路和备用线路身份已知，仅原始封面域名需要候选表确认。
        rememberImageHost(address.origin, firstRoute || tried.size ? undefined : hosts)
      }
      emit('loaded', url)
      return
    } catch (error) {
      if (signal.aborted) return
      clearFrame()
      console.warn('图片加载失败', address.host, error)
      if (routed) {
        tried.add(address.origin)
        recordImageHostFailure(address.origin, attempt)
        continue
      }
      failSource()
      return
    } finally {
      clearTimeout(timer)
      signal.removeEventListener('abort', cancel)
    }
  }
}

// 新主图和手动重试都从主图开始；滚出再滚回则继续当前来源。
watch(
  [() => props.src, retry],
  () => {
    primaryFailed.value = false
  },
  {flush: 'sync'},
)
watch(
  [currentSrc, requested, retry],
  ([src, shouldLoad, round], previous, onCleanup) => {
    if (src !== previous[0] || round !== previous[2]) {
      clearFrame()
      state.value = 'pending'
      tried.clear()
      hosts = undefined
      firstRoute = undefined
      if (src) {
        try {
          address = new URL(src, window.location.href)
        } catch (error) {
          console.warn('图片地址无效', error)
          failSource()
          return
        }
      }
    }
    if (!src || !shouldLoad || state.value !== 'pending') return
    const controller = new AbortController()
    onCleanup(() => {
      controller.abort()
      if (state.value === 'pending') clearFrame()
    })
    void load(src, controller.signal)
  },
  {immediate: true},
)

if (props.eager) {
  const activate = () => {
    foreground.value = true
  }
  onMounted(activate)
  onActivated(activate)
  onDeactivated(() => {
    foreground.value = false
  })
} else {
  onMounted(() => {
    observer ??= new IntersectionObserver((entries) => {
      for (const entry of entries) visibilityHandlers.get(entry.target)?.(entry.isIntersecting)
    })
    visibilityHandlers.set(container.value!, (shown) => {
      foreground.value = shown
      if (shown && state.value === 'deferred') retry.value++
    })
    observer.observe(container.value!)
  })
  onBeforeUnmount(() => {
    observer.unobserve(container.value!)
    visibilityHandlers.delete(container.value!)
  })
}
onBeforeUnmount(clearFrame)
</script>

<style scoped>
.loadable-image {
  position: relative;
  display: inline-block;
  overflow: hidden;
  vertical-align: middle;
}

.loadable-image img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: inherit;
  object-position: inherit;
}

.pending {
  visibility: hidden;
}

.loadable-image[aria-busy='true']::before {
  content: '';
  position: absolute;
  top: 0;
  bottom: 0;
  left: 0;
  right: 0;
  background: var(--jq-loading-image-wash);
  pointer-events: none;
}

.image-retry {
  position: absolute;
  top: 0;
  bottom: 0;
  left: 0;
  right: 0;
  z-index: 1;
  padding: 0;
  border: 0;
  background: var(--jq-loading-retry-bg);
  color: var(--jq-loading-retry-text);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  pointer-events: auto;
}
</style>
