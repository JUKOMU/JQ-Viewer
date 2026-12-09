<template>
  <div
    ref="containerRef"
    class="vertical-container"
    :class="{
      noscroll: zoomScale > 1,
      'custom-width': widthPercent !== null,
      'images-hidden': widthPercent === 0,
    }"
    @scroll="onScroll"
    @wheel="onWheel"
    @click="onMouseClick"
  >
    <div class="virtual-inner" :style="{ height: Math.max(innerHeight, playbackFloor) + 'px' }">
      <div class="zoom-wrapper" :style="wrapperStyle">
        <div ref="playbackRef" class="playback-layer">
          <div v-if="totalCount > 0" class="edge-indicator">- - - - S T A R T - - - -</div>
          <div
            v-for="item in visibleItems"
            :key="item.index"
            class="image-wrapper"
            :style="item.style"
            :data-index="item.index"
          >
            <template v-if="failedSortOrders.has(item.index + 1)">
              <div class="image-error-state">
                <span>{{ failedMessages.get(item.index + 1) || '图片加载失败' }}</span>
                <button
                  v-if="allowRetry"
                  type="button"
                  class="image-retry-button"
                  :disabled="retryingSortOrders.size > 0"
                  @click.stop="emit('retry-images')"
                >
                  <IonIcon
                    :icon="refreshOutline"
                    :class="{ spinning: retryingSortOrders.has(item.index + 1) }"
                    aria-hidden="true"
                  />
                  <span>{{ retryButtonLabel(item.index + 1) }}</span>
                </button>
              </div>
            </template>
            <template v-else-if="item.dataUrl">
              <img
                :src="item.dataUrl"
                class="reader-image"
                alt=""
                draggable="false"
                @dragstart.prevent
                @load="onImageLoad(item.index, $event)"
                @error="emit('image-error', item.index + 1, item.dataUrl)"
              />
            </template>
            <template v-else>
              <div class="skeleton-image" />
            </template>
          </div>
          <div
            v-if="totalCount > 0"
            class="edge-indicator end-indicator"
            :style="{ transform: `translateY(${contentOffset + totalHeight}px)` }"
          >
            - - - - E N D - - - -
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onDeactivated, onMounted, onUnmounted, ref, watch } from 'vue'
import { IonIcon } from '@ionic/vue'
import { refreshOutline } from 'ionicons/icons'

defineOptions({ name: 'VerticalScrollView' })

const props = withDefaults(
  defineProps<{
    imageMap: Map<number, string>
    failedSortOrders?: Set<number>
    failedMessages?: Map<number, string>
    allowRetry?: boolean
    retryingSortOrders?: Set<number>
    totalCount: number
    currentIndex: number
    widthPercent?: number | null
    enableMouseControls?: boolean
  }>(),
  {
    failedSortOrders: () => new Set<number>(),
    failedMessages: () => new Map<number, string>(),
    allowRetry: true,
    retryingSortOrders: () => new Set<number>(),
    enableMouseControls: false,
    widthPercent: null,
  },
)

const emit = defineEmits<{
  'update:currentIndex': [index: number]
  requestRange: [range: { start: number; end: number; center: number }]
  'reached-bottom': []
  'interaction-start': []
  'interaction-end': []
  'geometry-change': []
  'image-error': [sortOrder: number, failedUrl: string]
  'retry-images': []
}>()

function retryButtonLabel(sortOrder: number) {
  if (props.retryingSortOrders.has(sortOrder)) return '重试中'
  if (props.retryingSortOrders.size > 0) return '请稍候'
  return props.failedSortOrders.size > 1 ? `重试全部（${props.failedSortOrders.size}）` : '重试'
}

interface VisibleItem {
  index: number
  dataUrl: string | null
  style: {
    height: string
    transform: string
  }
}

const ZOOM_MAX = 5
const ZOOM_MIN = 1
const DOUBLE_TAP_MS = 280
const DOUBLE_TAP_DIST = 30
const MAX_DOM_ITEMS = 100
const READER_CONTENT_MAX_WIDTH = 720
// 与 .edge-indicator 高度保持一致，首尾提示区不参与图片高度缩放。
const EDGE_INDICATOR_HEIGHT = 120
const SCROLL_SYNC_RETRY_MAX = 30
const BOTTOM_TOLERANCE_PX = 2

const containerRef = ref<HTMLElement | null>(null)
const playbackRef = ref<HTMLElement | null>(null)
// 播放期间原生位置保持不动，内容收缩也不能让浏览器自动钳制它。
const playbackFloor = ref(0)
const containerHeight = ref(0)
const containerWidth = ref(0)
const heights = ref<number[]>([])
const prefixSums = ref<number[]>([0])
const visibleStart = ref(0)
const visibleEnd = ref(0)
const lastEmitIndex = ref(-1)
let wheelInteractionTimer: ReturnType<typeof setTimeout> | null = null
let touchSettleTimer: ReturnType<typeof setTimeout> | null = null
let touchActive = false

function endInteractionIfIdle() {
  if (!wheelInteractionTimer && !touchActive && !touchSettleTimer && mousePointerId === null) {
    emit('interaction-end')
  }
}

function onWheel() {
  emit('interaction-start')
  if (wheelInteractionTimer) clearTimeout(wheelInteractionTimer)
  wheelInteractionTimer = setTimeout(() => {
    wheelInteractionTimer = null
    endInteractionIfIdle()
  }, 150)
}

function finishTouchInteraction() {
  if (touchSettleTimer) clearTimeout(touchSettleTimer)
  touchSettleTimer = setTimeout(() => {
    touchSettleTimer = null
    endInteractionIfIdle()
  }, 180)
}

// ---- 缩放 ----
const zoomScale = ref(1)
const zoomTx = ref(0)
const zoomTy = ref(0)

function resolveContentWidth(viewportWidth: number) {
  // 0% 只隐藏图片，保留高度模型和阅读位置，避免虚拟列表跳到末页。
  if (props.widthPercent === 0)
    return containerWidth.value || Math.min(viewportWidth, READER_CONTENT_MAX_WIDTH)
  return props.widthPercent === null
    ? Math.min(viewportWidth, READER_CONTENT_MAX_WIDTH)
    : (viewportWidth * props.widthPercent) / 100
}

function getFallbackContentWidth() {
  const viewportWidth = typeof window !== 'undefined' ? window.innerWidth : 0
  return resolveContentWidth(viewportWidth || 360)
}

const contentWidth = computed(() => containerWidth.value || getFallbackContentWidth())

const wrapperStyle = computed(() => {
  const style: Record<string, string> = {
    width: `${props.widthPercent === 0 ? 0 : contentWidth.value}px`,
    left: '50%',
    marginLeft: `${props.widthPercent === 0 ? 0 : -contentWidth.value / 2}px`,
  }

  if (zoomScale.value > 1 || zoomTx.value !== 0 || zoomTy.value !== 0) {
    style.transform = `translate(${zoomTx.value}px, ${zoomTy.value}px) scale(${zoomScale.value})`
    style.transformOrigin = '0 0'
  }

  return style
})

const contentOffset = computed(() => (props.totalCount > 0 ? EDGE_INDICATOR_HEIGHT : 0))
const totalHeight = computed(() => prefixSums.value[props.totalCount] ?? 0)
const innerHeight = computed(
  () =>
    contentOffset.value + totalHeight.value + (props.totalCount > 0 ? EDGE_INDICATOR_HEIGHT : 0),
)

function getPageTop(index: number) {
  return contentOffset.value + (prefixSums.value[index] ?? 0)
}

function getScrollTarget(index: number) {
  return index === 0 ? 0 : getPageTop(index)
}

const visibleItems = computed<VisibleItem[]>(() => {
  const items: VisibleItem[] = []
  const end = Math.min(visibleEnd.value, props.totalCount)
  for (let index = visibleStart.value; index < end; index++) {
    items.push({
      index,
      dataUrl: props.imageMap.get(index + 1) ?? null,
      style: {
        height: `${heights.value[index] ?? getEstimatedHeight()}px`,
        transform: `translateY(${getPageTop(index)}px)`,
      },
    })
  }
  return items
})

function getEstimatedHeight() {
  return Math.max(320, (contentWidth.value * 4) / 3)
}

function clampIndex(index: number) {
  if (props.totalCount <= 0) return 0
  return Math.min(props.totalCount - 1, Math.max(0, index))
}

function rebuildPrefixSums(nextHeights = heights.value) {
  const nextPrefix = new Array(props.totalCount + 1)
  nextPrefix[0] = 0
  for (let i = 0; i < props.totalCount; i++) {
    nextPrefix[i + 1] = nextPrefix[i] + (nextHeights[i] ?? getEstimatedHeight())
  }
  prefixSums.value = nextPrefix
}

function resetHeightModel() {
  const estimate = getEstimatedHeight()
  heights.value = Array.from({ length: props.totalCount }, () => estimate)
  rebuildPrefixSums(heights.value)
  updateVisibleRange(containerRef.value?.scrollTop ?? 0)
}

function upperBound(values: number[], target: number) {
  let low = 0
  let high = values.length
  while (low < high) {
    const mid = (low + high) >> 1
    if (values[mid] <= target) low = mid + 1
    else high = mid
  }
  return low
}

function findIndexByOffset(offset: number) {
  if (props.totalCount <= 0) return 0
  const contentY = Math.max(0, offset - contentOffset.value)
  const idx = upperBound(prefixSums.value, contentY) - 1
  return clampIndex(idx)
}

function getCurrentIndex(scrollTop: number) {
  const ch = containerHeight.value || containerRef.value?.clientHeight || 0
  return findIndexByOffset(scrollTop + ch * 0.35)
}

function getRenderRange(scrollTop: number) {
  const ch = containerHeight.value || containerRef.value?.clientHeight || window.innerHeight
  const overscanPx = Math.max(ch * 3, getEstimatedHeight())
  let start = findIndexByOffset(scrollTop - overscanPx)
  let end = findIndexByOffset(scrollTop + ch + overscanPx) + 1

  if (end - start > MAX_DOM_ITEMS) {
    const center = getCurrentIndex(scrollTop)
    const before = Math.floor(MAX_DOM_ITEMS / 2)
    start = Math.max(0, center - before)
    end = Math.min(props.totalCount, start + MAX_DOM_ITEMS)
    start = Math.max(0, end - MAX_DOM_ITEMS)
  }

  return { start, end }
}

function updateVisibleRange(scrollTop: number) {
  const range = getRenderRange(scrollTop)
  visibleStart.value = range.start
  visibleEnd.value = range.end
  requestRange(range.start, range.end, getCurrentIndex(scrollTop))
}

let lastRequestedStart = -1
let lastRequestedEnd = -1
let lastRequestedCenter = -1

function requestRange(start: number, end: number, center: number) {
  if (start === lastRequestedStart && end === lastRequestedEnd && center === lastRequestedCenter) {
    return
  }
  lastRequestedStart = start
  lastRequestedEnd = end
  lastRequestedCenter = center
  emit('requestRange', { start, end, center })
}

function emitCurrentIndex(index: number) {
  const next = clampIndex(index)
  if (next === lastEmitIndex.value) return
  lastEmitIndex.value = next
  emit('update:currentIndex', next)
}

function getZoomFocusContentY() {
  const el = containerRef.value
  const ch = containerHeight.value || el?.clientHeight || 0
  const focusY = ch * 0.35
  return (getScrollPosition() + focusY - zoomTy.value) / (zoomScale.value || 1)
}

function getZoomViewportContentTop() {
  const scrollTop = getScrollPosition()
  return Math.max(0, (scrollTop - zoomTy.value) / (zoomScale.value || 1))
}

function getContentOffsetX() {
  const viewportWidth = containerRef.value?.clientWidth || window.innerWidth || 360
  return Math.max(0, (viewportWidth - contentWidth.value) / 2)
}

function updateZoomCurrentIndex() {
  if (zoomScale.value <= 1) return
  updateVisibleRange(getZoomViewportContentTop())
  emitCurrentIndex(findIndexByOffset(getZoomFocusContentY()))
}

function resetZoom(preserveViewport = false) {
  const el = containerRef.value
  const hadZoom = zoomScale.value !== 1 || zoomTx.value !== 0 || zoomTy.value !== 0
  const focusContentY = preserveViewport ? getZoomFocusContentY() : 0
  const ch = containerHeight.value || el?.clientHeight || 0
  zoomScale.value = 1
  zoomTx.value = 0
  zoomTy.value = 0
  if (preserveViewport && el && hadZoom) {
    resetScrollPosition()
    const targetTop = Math.max(0, focusContentY - ch * 0.35)
    isAdjusting = true
    el.scrollTop = targetTop
    lastWrittenScrollTop = el.scrollTop
    updateVisibleRange(targetTop)
    emitCurrentIndex(getCurrentIndex(targetTop))
    window.requestAnimationFrame(() => {
      isAdjusting = false
    })
  }
}

function updateContainerSize() {
  const el = containerRef.value
  if (!el) return false
  const nextHeight = el.clientHeight
  const nextWidth =
    el.clientWidth > 0 ? resolveContentWidth(el.clientWidth) : getFallbackContentWidth()
  const changed = nextHeight !== containerHeight.value || nextWidth !== containerWidth.value
  containerHeight.value = nextHeight
  containerWidth.value = nextWidth
  return changed
}

function updateMeasuredHeight(index: number, nextHeight: number) {
  if (index < 0 || index >= props.totalCount || nextHeight <= 0) return
  const prevHeight = heights.value[index] ?? getEstimatedHeight()
  if (Math.abs(prevHeight - nextHeight) < 1) return

  queueScrollUpdate()

  const nextHeights = heights.value.slice()
  nextHeights[index] = nextHeight
  heights.value = nextHeights
  rebuildPrefixSums(nextHeights)
}

function onImageLoad(index: number, ev: Event) {
  const img = ev.target as HTMLImageElement | null
  if (!img || img.naturalWidth <= 0 || img.naturalHeight <= 0) return
  const width = contentWidth.value || img.clientWidth
  if (width <= 0) return
  updateMeasuredHeight(index, (width * img.naturalHeight) / img.naturalWidth)
}

/** 同批尺寸变化共用旧布局中的阅读锚点，不冻结动画时间。 */
interface ScrollUpdate {
  index: number
  offset: number
  position: number
  insideStart: boolean
}

let pendingScroll: ScrollUpdate | null = null
const scrollUpdateVersion = ref(0)
let scrollRemainder = 0
let lastWrittenScrollTop = 0

/** 动画时间决定逻辑位置；原生 scrollTop 只在交接时更新。 */
interface Playback {
  animation: Animation
  // 动画时间为零时的逻辑位置；尺寸变化只平移此基准，不重置当前时间。
  start: number
  target: number
  // 带方向的 CSS px/ms，视口变化时按新的每屏距离重算。
  velocity: number
  nativeTop: number
  interval: number
}

let playback: Playback | null = null
let playbackRaf: number | null = null
// 尺寸更新期间允许暂停、调速；DOM 提交后按最新意图交接或启动。
let requestedInterval: number | null = null

function getMaxScrollTop() {
  return Math.max(0, innerHeight.value - containerHeight.value)
}

function getScrollPosition() {
  if (!playback) return containerRef.value!.scrollTop + scrollRemainder
  const position = playback.start + Number(playback.animation.currentTime) * playback.velocity
  // 使用动画所属的边界；尺寸事务提交前，高度模型可能已变而动画仍在旧坐标中。
  return Math.max(
    0,
    playback.velocity > 0
      ? Math.min(playback.target, position)
      : Math.max(playback.target, position),
  )
}

function syncReadingPosition(position: number) {
  updateVisibleRange(position)
  emitCurrentIndex(getCurrentIndex(position))
  updateBottomState()
}

/** 统一提交实际位置和量化余量，并同步阅读状态；目标必须使用当前已生效的布局。 */
function commitScrollPosition(position: number) {
  const el = containerRef.value!
  const maxTop = getMaxScrollTop()
  const target = Math.max(0, Math.min(maxTop, position))
  el.scrollTop = target
  lastWrittenScrollTop = el.scrollTop
  // 只保留浏览器取整造成的余量，真实边界外的距离不再累计。
  scrollRemainder = target - lastWrittenScrollTop
  syncReadingPosition(target)
}

/** 在旧高度模型中捕获逻辑位置，后续图片测高不会重复选择锚点。 */
function queueScrollUpdate(): ScrollUpdate {
  if (pendingScroll) return pendingScroll
  const position = getScrollPosition()
  const insideStart = position < contentOffset.value
  const index = insideStart ? 0 : getCurrentIndex(position)
  const update: ScrollUpdate = {
    index,
    offset: position - getPageTop(index),
    position,
    insideStart,
  }
  pendingScroll = update
  scrollUpdateVersion.value++
  return update
}

watch(scrollUpdateVersion, () => {
  const update = pendingScroll
  if (!update) return
  // 在 DOM patch 前按新布局准备范围，避免补偿写入后才开始增删虚拟页。
  const maxTop = Math.max(0, innerHeight.value - containerHeight.value)
  const position = playback ? getScrollPosition() : update.position
  const target = position + getPageTop(update.index) + update.offset - update.position
  updateVisibleRange(Math.max(0, Math.min(maxTop, target)))
})

watch(
  scrollUpdateVersion,
  () => {
    const update = pendingScroll
    if (!update) return
    pendingScroll = null
    const correction = getPageTop(update.index) + update.offset - update.position
    if (playback) {
      // 页位置与动画基准在同一次渲染提交中反向平移，不再修改原生滚动偏移。
      const time = Number(playback.animation.currentTime)
      const position = playback.start + time * playback.velocity + correction
      playback.velocity = containerHeight.value / (playback.interval * 1000)
      playback.start = position - time * playback.velocity
      playback.target = playback.velocity > 0 ? getMaxScrollTop() : 0
      const effect = playback.animation.effect as KeyframeEffect
      effect.setKeyframes([
        { transform: `translateY(${playback.nativeTop - playback.start}px)` },
        { transform: `translateY(${playback.nativeTop - playback.target}px)` },
      ])
      effect.updateTiming({
        duration: Math.max(0, (playback.target - playback.start) / playback.velocity),
      })
      if (requestedInterval !== playback.interval) releasePlayback()
      else {
        if (playback.animation.playState === 'paused') playback.animation.play()
        syncReadingPosition(getScrollPosition())
      }
    } else {
      commitScrollPosition(update.position + correction)
    }
    if (requestedInterval !== null) startAutoScroll(requestedInterval)
    emit('geometry-change')
  },
  { flush: 'post' },
)

/** rAF 只同步虚拟页和阅读状态，连续移动由浏览器动画时钟驱动。 */
function syncPlaybackFrame() {
  playbackRaf = null
  if (!playback) return
  if (!pendingScroll) {
    const position = getScrollPosition()
    syncReadingPosition(position)
    if (position === playback.target) {
      releasePlayback()
      return
    }
  }
  playbackRaf = requestAnimationFrame(syncPlaybackFrame)
}

/** 按每屏秒数创建线性动画；同速布局通知不会重置动画时钟。 */
function startAutoScroll(seconds: number) {
  requestedInterval = seconds
  if (pendingScroll || playback?.interval === seconds) return
  if (playback) releasePlayback()
  const start = getScrollPosition()
  const target = seconds > 0 ? getMaxScrollTop() : 0
  if (start === target) return
  const nativeTop = containerRef.value!.scrollTop
  const velocity = containerHeight.value / (seconds * 1000)
  playbackFloor.value = nativeTop + containerHeight.value
  const animation = playbackRef.value!.animate(
    [
      { transform: `translateY(${nativeTop - start}px)` },
      { transform: `translateY(${nativeTop - target}px)` },
    ],
    { duration: (target - start) / velocity, easing: 'linear', fill: 'both' },
  )
  playback = { animation, start, target, velocity, nativeTop, interval: seconds }
  playbackRaf = requestAnimationFrame(syncPlaybackFrame)
}

/** 把动画的完整小数位置交回原生容器，交接期间不重新选择阅读锚点。 */
function releasePlayback() {
  const position = getScrollPosition()
  playback!.animation.cancel()
  playback = null
  if (playbackRaf !== null) cancelAnimationFrame(playbackRaf)
  playbackRaf = null
  commitScrollPosition(position)
  playbackFloor.value = 0
}

function cancelAutoScroll() {
  requestedInterval = null
  if (!playback) return
  // DOM 尚未反映新高度时先冻结动画，补偿提交后再交回原生位置。
  if (pendingScroll) playback.animation.pause()
  else releasePlayback()
}

/** 显式跳页或外部滚动接管位置，旧锚点不能再写回。 */
function resetScrollPosition() {
  pendingScroll = null
  playback?.animation.cancel()
  playback = null
  if (playbackRaf !== null) cancelAnimationFrame(playbackRaf)
  playbackRaf = null
  playbackFloor.value = 0
  scrollRemainder = 0
}

let scrollRafId: number | null = null
let scrollSyncRafId: number | null = null
let scrollSyncToken = 0
let isAdjusting = false
let wasAtBottom = false

function isAtBottom() {
  const el = containerRef.value
  if (!el) return false
  // 动画及交接阶段的占位高度不是内容边界，手动滚动仍使用原生范围。
  return playback || playbackFloor.value > 0
    ? getMaxScrollTop() - getScrollPosition() <= BOTTOM_TOLERANCE_PX
    : el.scrollHeight - el.scrollTop - el.clientHeight <= BOTTOM_TOLERANCE_PX
}

function updateBottomState() {
  const reachedBottom = isAtBottom()
  if (reachedBottom && !wasAtBottom) {
    emit('reached-bottom')
  }
  wasAtBottom = reachedBottom
}

function onScroll() {
  if (touchSettleTimer) finishTouchInteraction()
  const el = containerRef.value
  // 组件自身写入已同步范围和页码，回读只确认落点，避免再排一条刷新帧。
  if (!el || el.scrollTop === lastWrittenScrollTop) return
  resetScrollPosition()
  lastWrittenScrollTop = el.scrollTop
  if (isAdjusting || zoomScale.value > 1) return
  if (scrollRafId !== null) return
  scrollRafId = requestAnimationFrame(() => {
    scrollRafId = null
    const el = containerRef.value
    if (!el) return
    updateContainerSize()
    const st = el.scrollTop
    updateVisibleRange(st)
    emitCurrentIndex(getCurrentIndex(st))
    updateBottomState()
    if (requestedInterval !== null) startAutoScroll(requestedInterval)
  })
}

function applyScrollToIndex(index: number) {
  if (!containerRef.value || props.totalCount <= 0) return true
  resetScrollPosition()
  resetZoom(false)
  updateContainerSize()
  const next = clampIndex(index)
  const targetTop = getScrollTarget(next)
  isAdjusting = true
  containerRef.value.scrollTop = targetTop
  const actualTop = containerRef.value.scrollTop
  lastWrittenScrollTop = actualTop
  updateVisibleRange(actualTop)
  emitCurrentIndex(next)
  if (requestedInterval !== null) startAutoScroll(requestedInterval)
  window.requestAnimationFrame(() => {
    isAdjusting = false
  })
  return next === 0 || Math.abs(actualTop - targetTop) < 2 || getCurrentIndex(actualTop) === next
}

function scheduleScrollToIndex(index: number, retries = SCROLL_SYNC_RETRY_MAX) {
  resetScrollPosition()
  const token = ++scrollSyncToken
  nextTick(() => {
    scrollSyncRafId = window.requestAnimationFrame(() => {
      scrollSyncRafId = null
      if (token !== scrollSyncToken) return
      const done = applyScrollToIndex(index)
      if (!done && retries > 0) {
        scheduleScrollToIndex(index, retries - 1)
      }
    })
  })
}

function scrollToIndex(index: number) {
  scheduleScrollToIndex(index)
}

function refreshAfterResize() {
  const oldWidth = containerWidth.value
  if (!updateContainerSize()) return
  if (oldWidth <= 0) {
    updateVisibleRange(containerRef.value?.scrollTop ?? 0)
    scheduleScrollToIndex(props.currentIndex)
    emit('geometry-change')
    return
  }
  const update = queueScrollUpdate()
  if (oldWidth === containerWidth.value) {
    updateVisibleRange(containerRef.value?.scrollTop ?? 0)
    return
  }

  const ratio = containerWidth.value / oldWidth
  const nextHeights = heights.value.map((h) => h * ratio)
  heights.value = nextHeights
  rebuildPrefixSums(nextHeights)
  if (!update.insideStart) update.offset *= ratio
}

watch(
  () => props.widthPercent,
  () => {
    resetZoom(true)
    refreshAfterResize()
  },
)

let resizeObserver: ResizeObserver | null = null

// ---- 手势临时变量 ----
let fingers0 = 0
let startX = 0
let startY = 0
let startTx = 0
let startTy = 0
let startScale = 1
let pinchD0 = 0
let pinchRX = 0
let pinchRY = 0
let pinchContentX = 0
let pinchContentY = 0
let moved = false
let lastTapT = 0
let lastTapX = 0
let lastTapY = 0
let mousePointerId: number | null = null
let mouseStartX = 0
let mouseStartY = 0
let mouseStartTx = 0
let mouseStartTy = 0
let mouseStartScrollTop = 0
let mouseDragged = false

function dist(t: TouchList) {
  if (t.length < 2) return 0
  const dx = t[0].clientX - t[1].clientX
  const dy = t[0].clientY - t[1].clientY
  return Math.sqrt(dx * dx + dy * dy)
}

function mid(t: TouchList) {
  return {
    x: (t[0].clientX + t[1].clientX) / 2,
    y: (t[0].clientY + t[1].clientY) / 2,
  }
}

function getViewportContentPoint(relX: number, relY: number, scale = zoomScale.value) {
  const scrollTop = getScrollPosition()
  const safeScale = scale || 1
  return {
    x: (relX - getContentOffsetX() - zoomTx.value) / safeScale,
    y: (scrollTop + relY - zoomTy.value) / safeScale,
  }
}

function applyZoomAtContentPoint(
  scale: number,
  relX: number,
  relY: number,
  contentX: number,
  contentY: number,
) {
  const scrollTop = getScrollPosition()
  zoomScale.value = scale
  zoomTx.value = relX - getContentOffsetX() - contentX * scale
  zoomTy.value = scrollTop + relY - contentY * scale
}

function zoomAtViewportPoint(relX: number, relY: number, scale: number) {
  const contentPoint = getViewportContentPoint(relX, relY)
  applyZoomAtContentPoint(scale, relX, relY, contentPoint.x, contentPoint.y)
}

function nextDoubleTapScale() {
  if (zoomScale.value < 2) return 2
  if (zoomScale.value < 3) return 3
  if (zoomScale.value < ZOOM_MAX) return ZOOM_MAX
  return ZOOM_MIN
}

function nextZoomScale() {
  if (zoomScale.value < 2) return 2
  if (zoomScale.value < 3) return 3
  return ZOOM_MAX
}

function previousZoomScale() {
  if (zoomScale.value <= 1) return ZOOM_MIN
  if (zoomScale.value <= 2) return ZOOM_MIN
  if (zoomScale.value <= 3) return 2
  return 3
}

function zoomAtViewportCenter(scale: number) {
  const rect = containerRef.value?.getBoundingClientRect()
  const relX = (rect?.width ?? containerWidth.value ?? window.innerWidth) / 2
  const relY = (rect?.height ?? containerHeight.value ?? window.innerHeight) / 2
  zoomAtViewportPoint(relX, relY, scale)
}

function zoomIn() {
  // 工具栏缩放也走交互交接，先提交动画位置，再计算焦点并恢复原播放意图。
  emit('interaction-start')
  zoomAtViewportCenter(nextZoomScale())
  emit('interaction-end')
}

function zoomOut() {
  emit('interaction-start')
  const next = previousZoomScale()
  if (next === ZOOM_MIN) {
    resetZoom(true)
  } else zoomAtViewportCenter(next)
  emit('interaction-end')
}

function resetZoomWithInteraction(preserveViewport = false) {
  emit('interaction-start')
  resetZoom(preserveViewport)
  emit('interaction-end')
}

function cycleDoubleTapZoom(clientX: number, clientY: number) {
  const nextScale = nextDoubleTapScale()
  if (nextScale === ZOOM_MIN) {
    resetZoom(true)
    return
  }
  const rect = containerRef.value?.getBoundingClientRect()
  const relX = clientX - (rect?.left ?? 0)
  const relY = clientY - (rect?.top ?? 0)
  zoomAtViewportPoint(relX, relY, nextScale)
}

function onTouch(ev: TouchEvent) {
  if (ev.type === 'touchstart') {
    if (touchSettleTimer) clearTimeout(touchSettleTimer)
    touchSettleTimer = null
    touchActive = true
    emit('interaction-start')
    onTS(ev)
  } else if (ev.type === 'touchmove') onTM(ev)
  else if (ev.type === 'touchend' || ev.type === 'touchcancel') {
    onTE(ev)
    if (ev.touches.length === 0) {
      touchActive = false
      finishTouchInteraction()
    }
  }
}

function onTS(ev: TouchEvent) {
  fingers0 = ev.touches.length

  if (ev.touches.length >= 2) {
    ev.preventDefault()
    pinchD0 = dist(ev.touches)
    startScale = zoomScale.value
    startTx = zoomTx.value
    startTy = zoomTy.value
    const m = mid(ev.touches)
    const rect = containerRef.value?.getBoundingClientRect()
    pinchRX = m.x - (rect?.left ?? 0)
    pinchRY = m.y - (rect?.top ?? 0)
    const contentPoint = getViewportContentPoint(pinchRX, pinchRY, startScale)
    pinchContentX = contentPoint.x
    pinchContentY = contentPoint.y
    moved = false
    return
  }

  startX = ev.touches[0].clientX
  startY = ev.touches[0].clientY
  moved = false

  if (zoomScale.value > 1) {
    startTx = zoomTx.value
    startTy = zoomTy.value
  }
}

function onTM(ev: TouchEvent) {
  if (ev.touches.length >= 2) {
    ev.preventDefault()
    const d = dist(ev.touches)
    if (pinchD0 <= 0) return
    const ns = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, startScale * (d / pinchD0)))
    applyZoomAtContentPoint(ns, pinchRX, pinchRY, pinchContentX, pinchContentY)
    updateZoomCurrentIndex()
    moved = true
    return
  }

  if (zoomScale.value > 1) {
    ev.preventDefault()
    const dx = ev.touches[0].clientX - startX
    const dy = ev.touches[0].clientY - startY
    if (Math.abs(dx) > 2 || Math.abs(dy) > 2) moved = true
    const cw = contentWidth.value
    const ch = containerRef.value?.clientHeight ?? 0
    const st = containerRef.value?.scrollTop ?? 0
    const contentHeight = Math.max(innerHeight.value, ch)
    const minTx = cw - cw * zoomScale.value
    const minTy = st + ch - contentHeight * zoomScale.value
    const maxTy = st
    zoomTx.value = Math.max(minTx, Math.min(0, startTx + dx))
    zoomTy.value = Math.max(minTy, Math.min(maxTy, startTy + dy))
    updateZoomCurrentIndex()
    return
  }

  const dx = ev.touches[0].clientX - startX
  const dy = ev.touches[0].clientY - startY
  if (Math.abs(dx) > 6 || Math.abs(dy) > 6) moved = true
}

function onTE(ev: TouchEvent) {
  if (ev.touches.length > 0) {
    if (fingers0 >= 2 && zoomScale.value > 1) {
      startX = ev.touches[0].clientX
      startY = ev.touches[0].clientY
      startTx = zoomTx.value
      startTy = zoomTy.value
    }
    return
  }

  if (fingers0 >= 2) {
    if (zoomScale.value < 1.05) resetZoom(true)
    return
  }

  const ex = ev.changedTouches[0].clientX
  const ey = ev.changedTouches[0].clientY
  const elapsed = Date.now() - lastTapT
  const tapDist = Math.abs(ex - lastTapX) + Math.abs(ey - lastTapY)

  if (zoomScale.value > 1) {
    if (!moved && elapsed < DOUBLE_TAP_MS && tapDist < DOUBLE_TAP_DIST) {
      cycleDoubleTapZoom(ex, ey)
      lastTapT = 0
    } else {
      lastTapT = Date.now()
      lastTapX = ex
      lastTapY = ey
    }
    return
  }

  if (!moved && elapsed < DOUBLE_TAP_MS && tapDist < DOUBLE_TAP_DIST) {
    cycleDoubleTapZoom(ex, ey)
    lastTapT = 0
  } else {
    lastTapT = Date.now()
    lastTapX = ex
    lastTapY = ey
  }
}

function onMousePointerDown(ev: PointerEvent) {
  if (!props.enableMouseControls || ev.pointerType !== 'mouse' || ev.button !== 0) {
    return
  }
  emit('interaction-start')
  const el = containerRef.value
  if (!el) return
  ev.preventDefault()
  mousePointerId = ev.pointerId
  mouseStartX = ev.clientX
  mouseStartY = ev.clientY
  mouseStartTx = zoomTx.value
  mouseStartTy = zoomTy.value
  mouseStartScrollTop = el.scrollTop
  mouseDragged = false
  el.setPointerCapture(ev.pointerId)
}

function onMousePointerMove(ev: PointerEvent) {
  if (mousePointerId !== ev.pointerId) return
  const dx = ev.clientX - mouseStartX
  const dy = ev.clientY - mouseStartY
  if (Math.abs(dx) > 3 || Math.abs(dy) > 3) mouseDragged = true
  if (!mouseDragged) return
  ev.preventDefault()
  const el = containerRef.value
  if (!el) return
  if (zoomScale.value <= 1) {
    resetScrollPosition()
    // 拖拽产生的新位置交由 onScroll 接管基准并刷新阅读状态。
    el.scrollTop = mouseStartScrollTop - dy
    onScroll()
    return
  }
  const width = containerWidth.value || el.clientWidth || window.innerWidth
  const height = containerHeight.value || el.clientHeight || window.innerHeight
  const contentHeight = Math.max(innerHeight.value, height)
  const minTx = width - width * zoomScale.value
  const minTy = mouseStartScrollTop + height - contentHeight * zoomScale.value
  const maxTy = mouseStartScrollTop
  zoomTx.value = Math.max(minTx, Math.min(0, mouseStartTx + dx))
  zoomTy.value = Math.max(minTy, Math.min(maxTy, mouseStartTy + dy))
  updateZoomCurrentIndex()
}

function onMousePointerUp(ev: PointerEvent) {
  if (mousePointerId !== ev.pointerId) return
  containerRef.value?.releasePointerCapture(ev.pointerId)
  mousePointerId = null
  endInteractionIfIdle()
}

function onMouseClick(ev: MouseEvent) {
  if (!props.enableMouseControls || ev.button !== 0 || !mouseDragged) return
  mouseDragged = false
  ev.preventDefault()
  ev.stopPropagation()
}

watch(
  () => props.totalCount,
  () => {
    nextTick(() => {
      updateContainerSize()
      resetHeightModel()
      scheduleScrollToIndex(props.currentIndex)
    })
  },
  { immediate: true },
)

watch(
  () => props.currentIndex,
  (index) => {
    if (index < 0 || index >= props.totalCount) return
    if (index === lastEmitIndex.value) return
    scheduleScrollToIndex(index)
  },
)

onMounted(() => {
  nextTick(() => {
    updateContainerSize()
    resetHeightModel()
    scheduleScrollToIndex(props.currentIndex)
  })

  const el = containerRef.value
  if (!el) return
  el.addEventListener('touchstart', onTouch, { passive: false })
  el.addEventListener('touchmove', onTouch, { passive: false })
  el.addEventListener('touchend', onTouch)
  el.addEventListener('touchcancel', onTouch)
  if (props.enableMouseControls) {
    el.addEventListener('pointerdown', onMousePointerDown)
    el.addEventListener('pointermove', onMousePointerMove)
    el.addEventListener('pointerup', onMousePointerUp)
    el.addEventListener('pointercancel', onMousePointerUp)
  }

  resizeObserver = new ResizeObserver(() => refreshAfterResize())
  resizeObserver.observe(el)
})

onDeactivated(cancelAutoScroll)

onUnmounted(() => {
  requestedInterval = null
  resetScrollPosition()
  if (wheelInteractionTimer) clearTimeout(wheelInteractionTimer)
  if (touchSettleTimer) clearTimeout(touchSettleTimer)
  wheelInteractionTimer = null
  touchSettleTimer = null
  if (scrollRafId !== null) cancelAnimationFrame(scrollRafId)
  if (scrollSyncRafId !== null) cancelAnimationFrame(scrollSyncRafId)
  resizeObserver?.disconnect()
  resizeObserver = null
  const el = containerRef.value
  if (!el) return
  el.removeEventListener('touchstart', onTouch)
  el.removeEventListener('touchmove', onTouch)
  el.removeEventListener('touchend', onTouch)
  el.removeEventListener('touchcancel', onTouch)
  el.removeEventListener('pointerdown', onMousePointerDown)
  el.removeEventListener('pointermove', onMousePointerMove)
  el.removeEventListener('pointerup', onMousePointerUp)
  el.removeEventListener('pointercancel', onMousePointerUp)
})

defineExpose({
  scrollToIndex,
  containerRef,
  isAtBottom,
  zoomIn,
  zoomOut,
  resetZoom: resetZoomWithInteraction,
  startAutoScroll,
  cancelAutoScroll,
})
</script>

<style scoped>
.vertical-container {
  height: 100%;
  overflow-y: auto;
  /* 阅读位置由组件按图片尺寸补偿，避免原生锚定叠加位移。 */
  overflow-anchor: none;
  overscroll-behavior: none;
  overflow-x: hidden;
  background: var(--jq-reader-canvas);
  -webkit-overflow-scrolling: touch;
  touch-action: pan-y;
}

.virtual-inner {
  position: relative;
  width: 100%;
  /* 动画层的平移不参与原生滚动范围，范围只由图片高度模型决定。 */
  overflow: hidden;
}

.playback-layer {
  position: absolute;
  inset: 0;
  will-change: transform;
}

.zoom-wrapper {
  position: absolute;
  top: 0;
  right: auto;
  bottom: 0;
  left: max(0px, calc((100% - 720px) / 2));
  width: min(100%, 720px);
  height: 100%;
  box-sizing: border-box;
  will-change: transform;
}

.image-wrapper {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  font-size: 0;
  line-height: 0;
  background: var(--jq-reader-page-bg);
  will-change: transform;
  overflow: hidden;
}

.reader-image {
  display: block;
  width: 100%;
  height: auto;
  min-height: 120px;
  pointer-events: none;
  user-select: none;
  -webkit-user-drag: none;
}

.custom-width .reader-image {
  min-height: 0;
}

.images-hidden .image-wrapper {
  visibility: hidden;
}

.skeleton-image {
  width: 100%;
  height: 100%;
  min-height: 320px;
  background: linear-gradient(90deg, var(--jq-reader-skeleton-base) 25%, var(--jq-reader-skeleton-highlight) 50%, var(--jq-reader-skeleton-base) 75%);
  background-size: 200% 100%;
  animation: shimmer 1.5s ease-in-out infinite;
}

.image-error-state {
  width: 100%;
  height: 100%;
  min-height: 320px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  color: var(--jq-reader-error-text);
  font-size: 14px;
  line-height: normal;
  background: var(--jq-reader-page-bg);
}

.image-retry-button {
  min-width: 96px;
  min-height: 44px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 0 16px;
  border: 1px solid var(--jq-reader-retry-border);
  border-radius: 4px;
  color: var(--jq-reader-retry-text);
  background: var(--jq-reader-retry-bg);
  font: inherit;
}

.image-retry-button:disabled {
  color: var(--jq-reader-retry-disabled-text);
  border-color: var(--jq-reader-retry-disabled-border);
}

.image-retry-button ion-icon {
  font-size: 18px;
}

.spinning {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@keyframes shimmer {
  0% {
    background-position: 200% 0;
  }
  100% {
    background-position: -200% 0;
  }
}

.edge-indicator {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 120px;
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  text-align: center;
  color: var(--jq-reader-edge-text);
  font-size: 14px;
  letter-spacing: 2px;
  user-select: none;
}

.vertical-container.noscroll {
  overflow-y: hidden;
  touch-action: none;
}
</style>
