<template>
  <div ref="containerRef" class="horizontal-container" @click="onMouseClick" @wheel="onWheel">
    <div class="strip" :style="stripStyle">
      <div
        v-for="idx in visibleIndices"
        :key="idx"
        class="page-slot"
        :data-index="idx"
        :style="slotStyle(idx)"
      >
        <div class="page-content" :style="idx === displayIndex ? contentStyle : undefined">
          <template v-if="failedSortOrders.has(idx + 1)">
            <div class="image-error-state">
              <span>{{ failedMessages.get(idx + 1) || '图片加载失败' }}</span>
              <button
                v-if="allowRetry"
                type="button"
                class="image-retry-button"
                :disabled="retryingSortOrders.size > 0"
                @touchstart.stop
                @touchend.stop
                @click.stop="emit('retry-images')"
              >
                <IonIcon
                  :icon="refreshOutline"
                  :class="{ spinning: retryingSortOrders.has(idx + 1) }"
                  aria-hidden="true"
                />
                <span>{{ retryButtonLabel(idx + 1) }}</span>
              </button>
            </div>
          </template>
          <template v-else-if="imageMap.get(idx + 1)">
            <img
              :src="imageMap.get(idx + 1)!"
              class="page-image"
              :style="imageStyle"
              alt=""
              draggable="false"
              @dragstart.prevent
              @error="emit('image-error', idx + 1, imageMap.get(idx + 1)!)"
            />
          </template>
          <template v-else>
            <div class="skeleton-page" />
          </template>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { IonIcon } from '@ionic/vue'
import { refreshOutline } from 'ionicons/icons'

defineOptions({ name: 'HorizontalPageView' })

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
    toolbarToggleProtected?: boolean
  }>(),
  {
    failedSortOrders: () => new Set<number>(),
    failedMessages: () => new Map<number, string>(),
    allowRetry: true,
    retryingSortOrders: () => new Set<number>(),
    enableMouseControls: false,
    widthPercent: null,
    toolbarToggleProtected: false,
  },
)

const emit = defineEmits<{
  'update:currentIndex': [index: number]
  'toggle-toolbar': [protectedAtTap: boolean]
  'interaction-start': []
  'interaction-end': []
  'image-error': [sortOrder: number, failedUrl: string]
  'retry-images': []
}>()

function retryButtonLabel(sortOrder: number) {
  if (props.retryingSortOrders.has(sortOrder)) return '重试中'
  if (props.retryingSortOrders.size > 0) return '请稍候'
  return props.failedSortOrders.size > 1 ? `重试全部（${props.failedSortOrders.size}）` : '重试'
}

const SWIPE_THRESHOLD = 60
const ZOOM_MAX = 5
const ZOOM_MIN = 1
const DOUBLE_TAP_MS = 280
const DOUBLE_TAP_DIST = 30

const containerRef = ref<HTMLElement | null>(null)
const displayIndex = ref(0)
const offsetX = ref(0)
const isAnimating = ref(false)
const slotWidth = ref(0)

const slotHeight = ref(0)
const imageStyle = computed(() => {
  if (props.widthPercent !== null) {
    return { width: `${props.widthPercent}%`, height: 'auto', maxHeight: 'none', flexShrink: 0 }
  }
  return props.enableMouseControls ? { width: '100%', height: '100%' } : undefined
})

function getImageSize() {
  const width = slotWidth.value || containerRef.value?.clientWidth || 0
  const height = slotHeight.value || containerRef.value?.clientHeight || 0
  const img = containerRef.value?.querySelector<HTMLImageElement>(
    `[data-index="${displayIndex.value}"] .page-image`,
  )
  if (props.widthPercent === null || !img?.naturalWidth) return { width, height }
  const imageWidth = (width * props.widthPercent) / 100
  return { width: imageWidth, height: (imageWidth * img.naturalHeight) / img.naturalWidth }
}

function clampPan(tx: number, ty: number) {
  const width = slotWidth.value || containerRef.value?.clientWidth || 0
  const height = slotHeight.value || containerRef.value?.clientHeight || 0
  const size = getImageSize()
  const scale = zoomScale.value
  const bound = (value: number, viewport: number, image: number) => {
    const center = (viewport * (1 - scale)) / 2
    const overflow = Math.max(0, (image * scale - viewport) / 2)
    return Math.max(center - overflow, Math.min(center + overflow, value))
  }
  zoomTx.value = bound(tx, width, size.width)
  zoomTy.value = bound(ty, height, size.height)
}

function hasVerticalOverflow() {
  return props.widthPercent !== null && getImageSize().height > slotHeight.value
}

function onWheel(event: WheelEvent) {
  if (!props.enableMouseControls || !hasVerticalOverflow() || event.ctrlKey) return
  event.preventDefault()
  emit('interaction-start')
  if (wheelInteractionTimer) clearTimeout(wheelInteractionTimer)
  wheelInteractionTimer = setTimeout(() => {
    wheelInteractionTimer = null
    endInteractionIfIdle()
  }, 150)
  const delta =
    event.deltaY * (event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? slotHeight.value : 1)
  clampPan(zoomTx.value, zoomTy.value - delta)
}

watch(
  () => props.widthPercent,
  () => resetZoom(),
)

// ---- 缩放状态 ----
const zoomScale = ref(1)
const zoomTx = ref(0)
const zoomTy = ref(0)

const contentStyle = computed(() => {
  if (zoomScale.value <= 1 && zoomTy.value === 0) return undefined
  return {
    transform: `translate(${zoomTx.value}px, ${zoomTy.value}px) scale(${zoomScale.value})`,
    transformOrigin: '0 0',
  }
})

function resetZoom() {
  zoomScale.value = 1
  zoomTx.value = 0
  zoomTy.value = 0
  if (tapTimer) {
    clearTimeout(tapTimer)
    tapTimer = null
  }
}

function nextDoubleTapScale() {
  if (zoomScale.value < 2) return 2
  if (zoomScale.value < 3) return 3
  if (zoomScale.value < ZOOM_MAX) return ZOOM_MAX
  return ZOOM_MIN
}

function cycleDoubleTapZoom(relX: number, relY: number) {
  const nextScale = nextDoubleTapScale()
  if (nextScale === ZOOM_MIN) {
    resetZoom()
    return
  }
  const ratio = nextScale / zoomScale.value
  zoomScale.value = nextScale
  zoomTx.value = relX * (1 - ratio) + zoomTx.value * ratio
  zoomTy.value = relY * (1 - ratio) + zoomTy.value * ratio
  if (props.widthPercent !== null) clampPan(zoomTx.value, zoomTy.value)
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
  const relX = (rect?.width ?? slotWidth.value ?? window.innerWidth) / 2
  const relY = (rect?.height ?? containerRef.value?.clientHeight ?? window.innerHeight) / 2
  const ratio = scale / zoomScale.value
  zoomScale.value = scale
  zoomTx.value = relX * (1 - ratio) + zoomTx.value * ratio
  zoomTy.value = relY * (1 - ratio) + zoomTy.value * ratio
  if (props.widthPercent !== null) clampPan(zoomTx.value, zoomTy.value)
}

function zoomIn() {
  zoomAtViewportCenter(nextZoomScale())
}

function zoomOut() {
  const next = previousZoomScale()
  if (next === ZOOM_MIN) {
    resetZoom()
    return
  }
  zoomAtViewportCenter(next)
}

// ---- 手势临时变量 ----
let startX = 0,
  startY = 0,
  startTime = 0
let startTx = 0,
  startTy = 0
let startScale = 1
let pinchDist0 = 0
let pinchRelX = 0,
  pinchRelY = 0
let fingers = 0
let moved = false
let toolbarToggleProtectedAtTouchStart = false
let lastTapT = 0,
  lastTapX = 0,
  lastTapY = 0
let tapTimer: ReturnType<typeof setTimeout> | null = null
let animationTimer: ReturnType<typeof setTimeout> | null = null
let resizeObserver: ResizeObserver | null = null
let wheelInteractionTimer: ReturnType<typeof setTimeout> | null = null
let mousePointerId: number | null = null
let lastPointerType = ''
let mouseStartX = 0
let mouseStartY = 0
let mouseStartTx = 0
let mouseStartTy = 0
let mouseDragged = false

function endInteractionIfIdle() {
  if (!wheelInteractionTimer && mousePointerId === null && fingers === 0 && !isAnimating.value) {
    emit('interaction-end')
  }
}

watch(
  () => props.toolbarToggleProtected,
  (protectedState) => {
    if (!protectedState || !tapTimer) return
    clearTimeout(tapTimer)
    tapTimer = null
  },
)

// ---- 可见槽位 ----
const visibleIndices = computed(() => {
  const di = displayIndex.value
  const r: number[] = []
  if (di > 0) r.push(di - 1)
  r.push(di)
  if (di < props.totalCount - 1) r.push(di + 1)
  return r
})

const stripStyle = computed(() => {
  const baseX = -displayIndex.value * slotWidth.value + offsetX.value
  return {
    transform: `translate3d(${baseX}px, 0, 0)`,
    transition: isAnimating.value ? 'transform 0.3s ease' : 'none',
    width: props.totalCount * slotWidth.value + 'px',
  }
})

watch(
  () => props.currentIndex,
  (val) => {
    if (!isAnimating.value) {
      if (displayIndex.value !== val) resetZoom()
      displayIndex.value = val
      offsetX.value = 0
    }
  },
)

onMounted(() => {
  displayIndex.value = props.currentIndex
  const el = containerRef.value
  if (!el) return
  refreshAfterResize()
  el.addEventListener('touchstart', onTouchStart, { passive: false })
  el.addEventListener('touchmove', onTouchMove, { passive: false })
  el.addEventListener('touchend', onTouchEndEvent)
  el.addEventListener('touchcancel', onTouchEndEvent)
  if (props.enableMouseControls) {
    el.addEventListener('pointerdown', onMousePointerDown)
    el.addEventListener('pointermove', onMousePointerMove)
    el.addEventListener('pointerup', onMousePointerUp)
    el.addEventListener('pointercancel', onMousePointerUp)
  }

  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(refreshAfterResize)
    resizeObserver.observe(el)
  }
})

onUnmounted(() => {
  if (tapTimer) {
    clearTimeout(tapTimer)
    tapTimer = null
  }
  clearAnimationTimer()
  if (wheelInteractionTimer) clearTimeout(wheelInteractionTimer)
  wheelInteractionTimer = null
  resizeObserver?.disconnect()
  resizeObserver = null
  const el = containerRef.value
  if (!el) return
  el.removeEventListener('touchstart', onTouchStart)
  el.removeEventListener('touchmove', onTouchMove)
  el.removeEventListener('touchend', onTouchEndEvent)
  el.removeEventListener('touchcancel', onTouchEndEvent)
  el.removeEventListener('pointerdown', onMousePointerDown)
  el.removeEventListener('pointermove', onMousePointerMove)
  el.removeEventListener('pointerup', onMousePointerUp)
  el.removeEventListener('pointercancel', onMousePointerUp)
})

function updateSlotWidth() {
  const nextWidth = containerRef.value?.clientWidth ?? 0
  const nextHeight = containerRef.value?.clientHeight ?? 0
  const changed = nextWidth !== slotWidth.value || nextHeight !== slotHeight.value
  slotWidth.value = nextWidth
  slotHeight.value = nextHeight
  return changed
}

function clearAnimationTimer() {
  if (!animationTimer) return
  clearTimeout(animationTimer)
  animationTimer = null
}

function refreshAfterResize() {
  if (!updateSlotWidth()) return
  clearAnimationTimer()
  isAnimating.value = false
  offsetX.value = 0
  clampPan(zoomTx.value, zoomTy.value)
}

function slotStyle(idx: number) {
  const zoomed = idx === displayIndex.value && zoomScale.value > 1
  return {
    left: idx * slotWidth.value + 'px',
    width: slotWidth.value + 'px',
    zIndex: zoomed ? 1 : 0,
    overflow: zoomed ? 'visible' : 'hidden',
  }
}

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

// ==================== 手势 ====================

function onTouchStart(ev: TouchEvent) {
  emit('interaction-start')
  refreshAfterResize()
  if (animationTimer) {
    const target = Math.max(
      0,
      Math.min(
        props.totalCount - 1,
        displayIndex.value - Math.round(offsetX.value / slotWidth.value),
      ),
    )
    clearAnimationTimer()
    isAnimating.value = false
    displayIndex.value = target
    offsetX.value = 0
    if (target !== props.currentIndex) emit('update:currentIndex', target)
  }
  isAnimating.value = false
  fingers = ev.touches.length
  toolbarToggleProtectedAtTouchStart = props.toolbarToggleProtected

  if (ev.touches.length >= 2) {
    ev.preventDefault()
    // 取消滑动偏移
    if (offsetX.value !== 0) {
      offsetX.value = 0
    }

    pinchDist0 = dist(ev.touches)
    startScale = zoomScale.value
    startTx = zoomTx.value
    startTy = zoomTy.value
    const m = mid(ev.touches)
    pinchRelX = m.x - offsetX.value
    pinchRelY = m.y
    return
  }

  startX = ev.touches[0].clientX
  startY = ev.touches[0].clientY
  startTime = Date.now()
  moved = false

  if (zoomScale.value > 1 || hasVerticalOverflow()) {
    startTx = zoomTx.value
    startTy = zoomTy.value
  }
}

function onTouchMove(ev: TouchEvent) {
  if (ev.touches.length >= 2) {
    ev.preventDefault()
    const d = dist(ev.touches)
    if (pinchDist0 <= 0) return
    const ns = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, startScale * (d / pinchDist0)))
    // tx = relX * (1 - s2/s1) + startTx * (s2/s1)
    const ratio = ns / startScale
    zoomScale.value = ns
    zoomTx.value = pinchRelX * (1 - ratio) + startTx * ratio
    zoomTy.value = pinchRelY * (1 - ratio) + startTy * ratio
    if (props.widthPercent !== null) clampPan(zoomTx.value, zoomTy.value)
    moved = true
    return
  }

  if (zoomScale.value > 1) {
    ev.preventDefault()
    const dx = ev.touches[0].clientX - startX
    const dy = ev.touches[0].clientY - startY
    if (Math.abs(dx) > 2 || Math.abs(dy) > 2) moved = true
    clampPan(startTx + dx, startTy + dy)
    return
  }

  const dx = ev.touches[0].clientX - startX
  const dy = ev.touches[0].clientY - startY
  if (hasVerticalOverflow() && Math.abs(dy) > Math.abs(dx)) {
    ev.preventDefault()
    if (Math.abs(dy) > 6) moved = true
    offsetX.value = 0
    clampPan(zoomTx.value, startTy + dy)
    return
  }
  if (Math.abs(dx) > 6) moved = true
  offsetX.value = dx
}

function onTouchEnd(ev: TouchEvent) {
  if (ev.touches.length > 0) {
    if (fingers >= 2 && zoomScale.value > 1) {
      startX = ev.touches[0].clientX
      startY = ev.touches[0].clientY
      startTx = zoomTx.value
      startTy = zoomTy.value
    }
    return
  }
  if (fingers >= 2) {
    if (zoomScale.value < 1.05) resetZoom()
    return
  }

  // ---- 缩放后的操作 ----
  if (zoomScale.value > 1) {
    const ex = ev.changedTouches[0].clientX
    const ey = ev.changedTouches[0].clientY

    const elapsed = Date.now() - lastTapT
    const tapDist = Math.abs(ex - lastTapX) + Math.abs(ey - lastTapY)
    lastTapT = Date.now()
    lastTapX = ex
    lastTapY = ey

    // 双击 → 切换倍率
    if (!moved && elapsed < DOUBLE_TAP_MS && tapDist < DOUBLE_TAP_DIST) {
      if (tapTimer) {
        clearTimeout(tapTimer)
        tapTimer = null
      }
      cycleDoubleTapZoom(ex - offsetX.value, ey)
      lastTapT = 0
      return
    }

    // 单击 → 翻页（左/右 20%）或工具栏（中 60%）
    if (!moved && elapsed > DOUBLE_TAP_MS) {
      const sw = slotWidth.value || window.innerWidth
      if (ex < sw * 0.2) {
        if (displayIndex.value > 0) {
          resetZoom()
          emit('update:currentIndex', displayIndex.value - 1)
          displayIndex.value--
          offsetX.value = 0
        }
      } else if (ex > sw * 0.8) {
        if (displayIndex.value < props.totalCount - 1) {
          resetZoom()
          emit('update:currentIndex', displayIndex.value + 1)
          displayIndex.value++
          offsetX.value = 0
        }
      } else {
        if (tapTimer) clearTimeout(tapTimer)
        const protectedAtTap = toolbarToggleProtectedAtTouchStart || props.toolbarToggleProtected
        tapTimer = setTimeout(() => {
          emit('toggle-toolbar', protectedAtTap)
          tapTimer = null
        }, DOUBLE_TAP_MS)
      }
    }
    return
  }

  // ---- 1x 下的操作 ----
  const ex = ev.changedTouches[0].clientX
  const ey = ev.changedTouches[0].clientY
  const dx = ex - startX
  const elapsed = Date.now() - startTime

  if (
    moved &&
    Math.abs(dx) > SWIPE_THRESHOLD &&
    (!hasVerticalOverflow() || Math.abs(dx) > Math.abs(ey - startY))
  ) {
    if (dx > 0 && displayIndex.value > 0) snapTo(displayIndex.value - 1)
    else if (dx < 0 && displayIndex.value < props.totalCount - 1) snapTo(displayIndex.value + 1)
    else snapBack()
    return
  }
  if (moved) {
    snapBack()
    return
  }

  if (elapsed < 300) {
    const sw = slotWidth.value || window.innerWidth
    if (ex < sw * 0.2) {
      if (displayIndex.value > 0) {
        resetZoom()
        emit('update:currentIndex', displayIndex.value - 1)
        displayIndex.value--
        offsetX.value = 0
      }
    } else if (ex > sw * 0.8) {
      if (displayIndex.value < props.totalCount - 1) {
        resetZoom()
        emit('update:currentIndex', displayIndex.value + 1)
        displayIndex.value++
        offsetX.value = 0
      }
    } else {
      const tapDist = Math.abs(ex - lastTapX) + Math.abs(ey - lastTapY)
      const le = Date.now() - lastTapT
      if (le < DOUBLE_TAP_MS && tapDist < DOUBLE_TAP_DIST) {
        if (tapTimer) {
          clearTimeout(tapTimer)
          tapTimer = null
        }
        cycleDoubleTapZoom(ex - offsetX.value, ey)
        lastTapT = 0
      } else {
        if (tapTimer) clearTimeout(tapTimer)
        const protectedAtTap = toolbarToggleProtectedAtTouchStart || props.toolbarToggleProtected
        tapTimer = setTimeout(() => {
          emit('toggle-toolbar', protectedAtTap)
          tapTimer = null
        }, DOUBLE_TAP_MS)
        lastTapT = Date.now()
        lastTapX = ex
        lastTapY = ey
      }
    }
  }
}

function onTouchEndEvent(ev: TouchEvent) {
  onTouchEnd(ev)
  fingers = ev.touches.length
  if (ev.touches.length === 0) endInteractionIfIdle()
}

function onMousePointerDown(ev: PointerEvent) {
  lastPointerType = ev.pointerType
  if (!props.enableMouseControls || ev.pointerType !== 'mouse' || ev.button !== 0) {
    return
  }
  emit('interaction-start')
  ev.preventDefault()
  mousePointerId = ev.pointerId
  mouseStartX = ev.clientX
  mouseStartY = ev.clientY
  mouseStartTx = zoomTx.value
  mouseStartTy = zoomTy.value
  mouseDragged = false
  containerRef.value?.setPointerCapture(ev.pointerId)
}

function onMousePointerMove(ev: PointerEvent) {
  if (mousePointerId !== ev.pointerId) return
  const dx = ev.clientX - mouseStartX
  const dy = ev.clientY - mouseStartY
  if (Math.abs(dx) > 3 || Math.abs(dy) > 3) mouseDragged = true
  if (!mouseDragged) return
  ev.preventDefault()
  if (zoomScale.value <= 1) {
    if (hasVerticalOverflow() && Math.abs(dy) > Math.abs(dx)) {
      offsetX.value = 0
      clampPan(zoomTx.value, mouseStartTy + dy)
    } else {
      offsetX.value = dx
    }
    return
  }
  clampPan(mouseStartTx + dx, mouseStartTy + dy)
}

function onMousePointerUp(ev: PointerEvent) {
  if (mousePointerId !== ev.pointerId) return
  if (zoomScale.value <= 1 && mouseDragged) {
    const dx = ev.clientX - mouseStartX
    if (
      Math.abs(dx) > SWIPE_THRESHOLD &&
      (!hasVerticalOverflow() || Math.abs(dx) > Math.abs(ev.clientY - mouseStartY))
    ) {
      if (dx > 0 && displayIndex.value > 0) snapTo(displayIndex.value - 1)
      else if (dx < 0 && displayIndex.value < props.totalCount - 1) snapTo(displayIndex.value + 1)
      else snapBack()
    } else {
      snapBack()
    }
  }
  containerRef.value?.releasePointerCapture(ev.pointerId)
  mousePointerId = null
  endInteractionIfIdle()
}

function onMouseClick(ev: MouseEvent) {
  if (!props.enableMouseControls || lastPointerType !== 'mouse' || ev.button !== 0) {
    mouseDragged = false
    return
  }
  if (mouseDragged) {
    mouseDragged = false
    ev.preventDefault()
    ev.stopPropagation()
    return
  }
  const rect = containerRef.value?.getBoundingClientRect()
  const x = ev.clientX - (rect?.left ?? 0)
  const width = rect?.width || slotWidth.value || window.innerWidth
  const leftEdge = zoomScale.value > 1 ? 0.2 : 0.3
  const rightEdge = zoomScale.value > 1 ? 0.8 : 0.6
  const direction = x < width * leftEdge ? -1 : x > width * rightEdge ? 1 : 0
  if (direction === 0) {
    emit('toggle-toolbar', false)
    return
  }
  const target = displayIndex.value + direction
  if (target < 0 || target >= props.totalCount) return
  clearAnimationTimer()
  scrollToIndex(target)
  emit('update:currentIndex', target)
}

function snapTo(target: number) {
  if (target === displayIndex.value) {
    snapBack()
    return
  }
  resetZoom()
  clearAnimationTimer()
  isAnimating.value = true
  offsetX.value = -(target - displayIndex.value) * slotWidth.value
  animationTimer = setTimeout(() => {
    animationTimer = null
    isAnimating.value = false
    displayIndex.value = target
    offsetX.value = 0
    emit('update:currentIndex', target)
    endInteractionIfIdle()
  }, 320)
}

function snapBack() {
  clearAnimationTimer()
  isAnimating.value = true
  offsetX.value = 0
  animationTimer = setTimeout(() => {
    animationTimer = null
    isAnimating.value = false
    endInteractionIfIdle()
  }, 320)
}

function scrollToIndex(index: number) {
  if (index < 0 || index >= props.totalCount) return
  resetZoom()
  isAnimating.value = false
  displayIndex.value = index
  offsetX.value = 0
}

defineExpose({ scrollToIndex, zoomIn, zoomOut, resetZoom })
</script>

<style scoped>
.horizontal-container {
  width: 100%;
  height: 100%;
  background: var(--jq-reader-canvas);
  overflow: hidden;
  display: flex;
  align-items: center;
}

.strip {
  position: relative;
  height: 100%;
  will-change: transform;
}

.page-slot {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  overflow: hidden;
}

.page-content {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  will-change: transform;
}

.page-image {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
  display: block;
  pointer-events: none;
  user-select: none;
  -webkit-user-drag: none;
}

.skeleton-page {
  width: 80%;
  height: 60%;
  border-radius: 4px;
  background: linear-gradient(90deg, var(--jq-reader-skeleton-base) 25%, var(--jq-reader-skeleton-highlight) 50%, var(--jq-reader-skeleton-base) 75%);
  background-size: 200% 100%;
  animation: shimmer 1.5s ease-in-out infinite;
}

.image-error-state {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  color: var(--jq-reader-error-text);
  font-size: 14px;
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
</style>
