<!-- 区域 A：封面头部 -->
<template>
  <header ref="rootRef" class="header-area">
    <div class="header-bg">
      <img v-if="loadedCover" :src="loadedCover" class="header-bg-img" alt="" />
      <div class="header-bg-mask" />
    </div>
    <div class="header-content">
      <button type="button" class="back-btn" aria-label="返回" @click="$emit('back')">
        <ion-icon :icon="arrowBack" />
      </button>
      <div class="header-body">
        <div class="cover-col">
          <button
            class="cover-open"
            type="button"
            :disabled="!coverUrl"
            aria-label="预览封面"
            @click="openPreview"
          />
          <LoadableImage
            v-if="coverUrl"
            :src="coverUrl"
            class="cover-img"
            :alt="title"
            album-cover
            eager
            @loaded="loadedCover = $event"
          />
          <div v-else class="cover-placeholder" />
        </div>
        <div class="info-col">
          <div class="header-copy">
            <h1 class="album-title">{{ title || '加载中...' }}</h1>
            <div class="album-meta">
              <p v-if="authors" class="album-authors">{{ authors }}</p>
              <p v-if="!loading && !chapterLoading" class="album-pages">{{ pageCount }} 页</p>
              <div v-else class="pages-skeleton" />
            </div>
            <p v-if="description" class="album-description">{{ description }}</p>
          </div>
          <div class="read-actions">
            <div class="read-main-row">
              <button type="button" class="read-btn" @click="$emit('start-reading')">
                开始阅读
              </button>
              <button
                type="button"
                class="source-toggle-btn"
                :class="{ active: sourceMenuOpen }"
                aria-label="选择阅读来源"
                @click="$emit('toggle-source-menu')"
              >
                <ion-icon :icon="ellipsisVertical" />
              </button>
            </div>
            <Transition name="source-menu">
              <div v-if="sourceMenuOpen" class="source-menu">
                <button
                  type="button"
                  class="source-btn source-cbz"
                  :class="{ available: cbzAvailable }"
                  :disabled="!cbzAvailable"
                  aria-label="CBZ 阅读"
                  @click="$emit('select-source', 'cbz')"
                >
                  <ion-icon :icon="archiveOutline" />
                </button>
                <button
                  type="button"
                  class="source-btn source-network available"
                  aria-label="网络图片阅读"
                  @click="$emit('select-source', 'network')"
                >
                  <ion-icon :icon="globeOutline" />
                </button>
                <button
                  type="button"
                  class="source-btn source-image"
                  :class="{ available: imageAvailable }"
                  :disabled="!imageAvailable"
                  aria-label="本地图片阅读"
                  @click="$emit('select-source', 'download')"
                >
                  <ion-icon :icon="imageOutline" />
                </button>
                <button
                  type="button"
                  class="source-btn source-pdf"
                  :class="{ available: pdfAvailable }"
                  :disabled="!pdfAvailable"
                  aria-label="PDF 阅读"
                  @click="$emit('select-source', 'pdf')"
                >
                  <ion-icon :icon="documentOutline" />
                </button>
              </div>
            </Transition>
          </div>
        </div>
      </div>
    </div>
    <!-- 封面预览遮罩 -->
    <Teleport to="body">
      <div
        v-if="showPreview"
        ref="previewOverlayRef"
        class="cover-preview-overlay"
        role="dialog"
        aria-modal="true"
        :aria-label="`${title || '封面'}预览`"
        :style="previewOverlayStyle"
        @pointerdown="onPreviewPointerDown"
        @pointermove="onPreviewPointerMove"
        @pointerup="onPreviewPointerUp"
        @pointercancel="onPreviewPointerCancel"
      >
        <img
          v-if="loadedCover"
          :src="loadedCover"
          class="cover-preview-img"
          :alt="title"
          :style="previewImageStyle"
          draggable="false"
        />
        <LoadableImage
          v-else
          :src="coverUrl"
          :alt="title"
          class="cover-preview-img"
          album-cover
          eager
          :style="previewImageStyle"
          @dragstart.prevent
        />
      </div>
    </Teleport>
  </header>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import LoadableImage from '@/components/common/LoadableImage.vue'
import { IonIcon, useBackButton } from '@ionic/vue'
import {
  archiveOutline,
  arrowBack,
  documentOutline,
  ellipsisVertical,
  globeOutline,
  imageOutline,
} from 'ionicons/icons'

defineOptions({ name: 'AlbumHeader' })

const props = defineProps<{
  coverUrl: string
  title: string
  authors: string
  description: string
  pageCount: number
  loading: boolean
  chapterLoading?: boolean
  sourceMenuOpen: boolean
  imageAvailable: boolean
  cbzAvailable: boolean
  pdfAvailable: boolean
}>()
defineEmits<{
  'start-reading': []
  'toggle-source-menu': []
  'select-source': [source: 'network' | 'download' | 'cbz' | 'pdf']
  back: []
}>()

const PREVIEW_ZOOM_MAX = 5
const PREVIEW_ZOOM_MIN = 1
const PREVIEW_DOUBLE_TAP_MS = 280
const PREVIEW_DOUBLE_TAP_DIST = 30
const PREVIEW_DISMISS_THRESHOLD = 120

const showPreview = ref(false)
// 主封面持有展示地址，背景和预览直接复用同一份图片。
const loadedCover = ref('')
watch(
  () => props.coverUrl,
  () => {
    loadedCover.value = ''
  },
)
const previewOverlayRef = ref<HTMLElement | null>(null)
const previewScale = ref(PREVIEW_ZOOM_MIN)
const previewTx = ref(0)
const previewTy = ref(0)
const previewTransition = ref(false)

const previewDragProgress = computed(() => {
  if (previewScale.value > PREVIEW_ZOOM_MIN) return 0
  return Math.min(1, Math.hypot(previewTx.value, previewTy.value) / PREVIEW_DISMISS_THRESHOLD)
})

const previewOverlayStyle = computed(() => ({
  opacity: 1 - previewDragProgress.value,
  transition: previewTransition.value ? 'opacity 220ms ease' : 'none',
}))

const previewImageStyle = computed(() => ({
  transform: `translate3d(${previewTx.value}px, ${previewTy.value}px, 0) scale(${previewScale.value})`,
  transformOrigin: 'center center',
  transition: previewTransition.value ? 'transform 220ms ease' : 'none',
}))

let previewTapTimer: ReturnType<typeof setTimeout> | null = null
let previewTransitionTimer: ReturnType<typeof setTimeout> | null = null
let startX = 0
let startY = 0
let startTx = 0
let startTy = 0
let startScale = PREVIEW_ZOOM_MIN
let pinchDistance = 0
let pinchCenterX = 0
let pinchCenterY = 0
let previewMoved = false
let previewLastTapAt = 0
let previewLastTapX = 0
let previewLastTapY = 0
let isPinching = false
const previewPointers = new Map<number, { x: number; y: number }>()

function clearPreviewTapTimer() {
  if (!previewTapTimer) return
  clearTimeout(previewTapTimer)
  previewTapTimer = null
}

function clearPreviewTransitionTimer() {
  if (!previewTransitionTimer) return
  clearTimeout(previewTransitionTimer)
  previewTransitionTimer = null
}

function resetPreviewTransform(animate = false) {
  clearPreviewTransitionTimer()
  previewTransition.value = animate
  previewScale.value = PREVIEW_ZOOM_MIN
  previewTx.value = 0
  previewTy.value = 0
  if (animate) {
    previewTransitionTimer = setTimeout(() => {
      previewTransition.value = false
      previewTransitionTimer = null
    }, 220)
  }
}

function openPreview() {
  clearPreviewTapTimer()
  previewLastTapAt = 0
  previewTransition.value = false
  resetPreviewTransform()
  showPreview.value = true
}

function closePreview() {
  clearPreviewTapTimer()
  previewLastTapAt = 0
  previewMoved = false
  previewPointers.clear()
  isPinching = false
  showPreview.value = false
  resetPreviewTransform()
}

useBackButton(10, (processNextHandler) => {
  if (showPreview.value) {
    closePreview()
  } else {
    processNextHandler()
  }
})

function clampOffset(tx: number, ty: number, scale: number) {
  const rect = previewOverlayRef.value?.getBoundingClientRect()
  const width = rect?.width || window.innerWidth
  const height = rect?.height || window.innerHeight
  const minTx = width - width * scale
  const minTy = height - height * scale
  return {
    x: Math.max(minTx, Math.min(0, tx)),
    y: Math.max(minTy, Math.min(0, ty)),
  }
}

function cyclePreviewZoom(clientX: number, clientY: number) {
  const nextScale =
    previewScale.value < 2 ? 2 : previewScale.value < 3 ? 3 : previewScale.value < 5 ? 5 : 1
  if (nextScale === PREVIEW_ZOOM_MIN) {
    resetPreviewTransform(true)
    return
  }
  const rect = previewOverlayRef.value?.getBoundingClientRect()
  const x = clientX - (rect?.left ?? 0) - (rect?.width ?? window.innerWidth) / 2
  const y = clientY - (rect?.top ?? 0) - (rect?.height ?? window.innerHeight) / 2
  const ratio = nextScale / previewScale.value
  const offset = clampOffset(
    x * (1 - ratio) + previewTx.value * ratio,
    y * (1 - ratio) + previewTy.value * ratio,
    nextScale,
  )
  previewScale.value = nextScale
  previewTx.value = offset.x
  previewTy.value = offset.y
}

function onPreviewPointerDown(event: PointerEvent) {
  if (!showPreview.value || (event.pointerType === 'mouse' && event.button !== 0)) return
  clearPreviewTapTimer()
  previewTransition.value = false
  previewMoved = false
  previewPointers.set(event.pointerId, { x: event.clientX, y: event.clientY })
  previewOverlayRef.value?.setPointerCapture?.(event.pointerId)

  if (previewPointers.size >= 2) {
    isPinching = true
    event.preventDefault()
    const points = [...previewPointers.values()]
    pinchDistance = Math.hypot(points[0].x - points[1].x, points[0].y - points[1].y)
    const rect = previewOverlayRef.value?.getBoundingClientRect()
    pinchCenterX =
      (points[0].x + points[1].x) / 2 - (rect?.left ?? 0) - (rect?.width ?? window.innerWidth) / 2
    pinchCenterY =
      (points[0].y + points[1].y) / 2 - (rect?.top ?? 0) - (rect?.height ?? window.innerHeight) / 2
    startScale = previewScale.value
    startTx = previewTx.value
    startTy = previewTy.value
    return
  }

  startX = event.clientX
  startY = event.clientY
  startTx = previewTx.value
  startTy = previewTy.value
  startScale = previewScale.value
}

function onPreviewPointerMove(event: PointerEvent) {
  const pointer = previewPointers.get(event.pointerId)
  if (!pointer) return
  pointer.x = event.clientX
  pointer.y = event.clientY

  if (previewPointers.size >= 2) {
    isPinching = true
    event.preventDefault()
    const points = [...previewPointers.values()]
    const distance = Math.hypot(points[0].x - points[1].x, points[0].y - points[1].y)
    if (!pinchDistance) return
    const scale = Math.max(
      PREVIEW_ZOOM_MIN,
      Math.min(PREVIEW_ZOOM_MAX, (startScale * distance) / pinchDistance),
    )
    const rect = previewOverlayRef.value?.getBoundingClientRect()
    const x =
      (points[0].x + points[1].x) / 2 - (rect?.left ?? 0) - (rect?.width ?? window.innerWidth) / 2
    const y =
      (points[0].y + points[1].y) / 2 - (rect?.top ?? 0) - (rect?.height ?? window.innerHeight) / 2
    const ratio = scale / startScale
    const offset = clampOffset(
      x - pinchCenterX * ratio + startTx * ratio,
      y - pinchCenterY * ratio + startTy * ratio,
      scale,
    )
    previewScale.value = scale
    previewTx.value = offset.x
    previewTy.value = offset.y
    previewMoved = true
    return
  }

  if (previewPointers.size !== 1) return
  const dx = event.clientX - startX
  const dy = event.clientY - startY
  if (Math.abs(dx) > 4 || Math.abs(dy) > 4) previewMoved = true

  if (previewScale.value > PREVIEW_ZOOM_MIN) {
    event.preventDefault()
    const offset = clampOffset(startTx + dx, startTy + dy, previewScale.value)
    previewTx.value = offset.x
    previewTy.value = offset.y
  } else if (previewMoved) {
    event.preventDefault()
    previewTx.value = startTx + dx
    previewTy.value = startTy + dy
  }
}

function onPreviewPointerUp(event: PointerEvent) {
  const wasPinching = isPinching
  previewPointers.delete(event.pointerId)
  if (previewOverlayRef.value?.hasPointerCapture?.(event.pointerId)) {
    previewOverlayRef.value.releasePointerCapture(event.pointerId)
  }

  if (previewPointers.size > 0) {
    if (wasPinching && previewPointers.size === 1) {
      const remaining = [...previewPointers.values()][0]
      startX = remaining.x
      startY = remaining.y
      startTx = previewTx.value
      startTy = previewTy.value
    }
    return
  }

  if (wasPinching) {
    isPinching = false
    previewLastTapAt = 0
    if (previewScale.value < 1.05) resetPreviewTransform(true)
    return
  }

  const endX = event.clientX
  const endY = event.clientY

  if (previewMoved) {
    previewLastTapAt = 0
    if (previewScale.value <= PREVIEW_ZOOM_MIN) {
      if (Math.hypot(previewTx.value, previewTy.value) >= PREVIEW_DISMISS_THRESHOLD) {
        closePreview()
      } else {
        resetPreviewTransform(true)
      }
    }
    previewMoved = false
    return
  }

  const now = Date.now()
  const tapDistance = Math.abs(endX - previewLastTapX) + Math.abs(endY - previewLastTapY)
  if (
    previewLastTapAt > 0 &&
    now - previewLastTapAt < PREVIEW_DOUBLE_TAP_MS &&
    tapDistance < PREVIEW_DOUBLE_TAP_DIST
  ) {
    clearPreviewTapTimer()
    cyclePreviewZoom(endX, endY)
    previewLastTapAt = 0
    return
  }

  previewLastTapAt = now
  previewLastTapX = endX
  previewLastTapY = endY
  previewTapTimer = setTimeout(() => {
    previewTapTimer = null
    closePreview()
  }, PREVIEW_DOUBLE_TAP_MS)
}

function onPreviewPointerCancel(event: PointerEvent) {
  previewPointers.delete(event.pointerId)
  if (previewOverlayRef.value?.hasPointerCapture?.(event.pointerId)) {
    previewOverlayRef.value.releasePointerCapture(event.pointerId)
  }
  clearPreviewTapTimer()
  previewLastTapAt = 0
  previewMoved = false
  previewPointers.clear()
  isPinching = false
  resetPreviewTransform(true)
}

onBeforeUnmount(() => {
  clearPreviewTapTimer()
  clearPreviewTransitionTimer()
})
</script>

<style scoped>
.header-area {
  position: relative;
}

.header-bg {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  left: 0;
  overflow: hidden;
}

.header-bg-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  filter: blur(20px) brightness(0.35);
  transform: scale(1.1);
}

.header-bg-mask {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  left: 0;
  background: linear-gradient(180deg, var(--jq-cover-overlay-start) 0%, var(--jq-cover-overlay-end) 100%);
}

.header-content {
  position: relative;
  z-index: 15;
  padding: calc(var(--ion-safe-area-top) + 8px) 16px 18px;
}

.back-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  margin-bottom: 10px;
  border: 0;
  border-radius: 50%;
  background: var(--jq-cover-action-bg);
  color: var(--jq-text-on-image);
  font-size: 20px;
  backdrop-filter: blur(6px);
}

.header-body {
  display: flex;
  gap: 14px;
  align-items: flex-start;
}

.cover-col {
  position: relative;
  flex-shrink: 0;
  width: 120px;
  padding: 0;
  border: 0;
  border-radius: 10px;
  overflow: hidden;
  background: transparent;
  box-shadow: 0 8px 30px var(--jq-cover-shadow);
}

.cover-open {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  padding: 0;
  border: 0;
  background: transparent;
  cursor: pointer;
}
.cover-col:focus-within {
  outline: 2px solid currentColor;
}

.cover-img {
  pointer-events: none;
  display: block;
  width: 100%;
  aspect-ratio: 3 / 4;
  object-fit: cover;
  cursor: pointer;
}

.cover-placeholder {
  pointer-events: none;
  width: 100%;
  aspect-ratio: 3 / 4;
  background: var(--jq-cover-placeholder-overlay);
  border-radius: 10px;
}

.info-col {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: flex-end;
  gap: 6px;
  padding-bottom: 4px;
}

.album-title {
  margin: 0;
  color: var(--jq-text-on-image);
  font-size: 17px;
  font-weight: 700;
  line-height: 1.35;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.album-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 12px;
}

.album-authors {
  margin: 0;
  color: var(--jq-text-on-image-secondary);
  font-size: 12px;
  line-height: 1.3;
}

.album-pages {
  margin: 0;
  color: var(--jq-text-on-image-muted);
  font-size: 11px;
}

.album-description {
  display: none;
  margin: 0;
}

.pages-skeleton {
  width: 40%;
  height: 14px;
  border-radius: 6px;
  background: linear-gradient(
    90deg,
    var(--jq-cover-skeleton-base) 25%,
    var(--jq-cover-skeleton-highlight) 50%,
    var(--jq-cover-skeleton-base) 75%
  );
  background-size: 200% 100%;
  animation: shimmer 1.4s ease infinite;
}

@keyframes shimmer {
  0% {
    background-position: 200% 0;
  }
  100% {
    background-position: -200% 0;
  }
}

.read-actions {
  position: relative;
  align-self: flex-start;
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 4px;
}

.read-main-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.read-btn {
  height: 36px;
  padding: 0 22px;
  border: 0;
  border-radius: 999px;
  background: linear-gradient(145deg, var(--jq-action-accent), var(--jq-action-gradient-end));
  color: var(--jq-action-primary-text);
  font-size: 13px;
  font-weight: 700;
  box-shadow: 0 4px 14px var(--jq-shadow-read-action);
  transition:
    transform 0.16s ease,
    box-shadow 0.16s ease;
}

.read-btn:active {
  transform: scale(0.96);
  box-shadow: 0 2px 8px var(--jq-shadow-read-action-pressed);
}

.source-toggle-btn,
.source-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 50%;
  border: 1px solid var(--jq-cover-action-border);
  background: var(--jq-cover-source-bg);
  color: var(--jq-cover-source-text);
  font-size: 18px;
  backdrop-filter: blur(6px);
  transition:
    background-color 0.18s ease,
    border-color 0.18s ease,
    color 0.18s ease,
    transform 0.12s ease,
    opacity 0.18s ease;
}

.source-toggle-btn.active {
  background: var(--jq-cover-source-selected-bg);
  color: var(--jq-text-on-image);
}

.source-toggle-btn:active,
.source-btn:active {
  transform: scale(0.92);
}

.source-menu {
  position: absolute;
  top: 100%;
  left: 0;
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
  z-index: 20;
  background: var(--jq-cover-source-menu-bg);
  padding: 8px;
  border-radius: 24px;
  backdrop-filter: blur(8px);
}

.source-btn {
  color: var(--jq-cover-source-disabled-text);
  opacity: 0.72;
}

.source-btn.available {
  opacity: 1;
}

.source-network.available {
  border-color: var(--jq-source-network-border);
  background: var(--jq-source-network-bg);
  color: var(--jq-source-network-text);
}

.source-image.available {
  border-color: var(--jq-source-image-border);
  background: var(--jq-source-image-bg);
  color: var(--jq-source-image-text);
}

.source-pdf.available {
  border-color: var(--jq-source-pdf-border);
  background: var(--jq-source-pdf-bg);
  color: var(--jq-source-pdf-text);
}

.source-btn:disabled {
  pointer-events: none;
}

.source-menu-enter-active,
.source-menu-leave-active {
  transition:
    opacity 0.18s ease,
    transform 0.18s ease;
}

.source-menu-enter-from,
.source-menu-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}

@media (min-width: 680px) {
  .header-content {
    max-width: 720px;
    margin: 0 auto;
    padding-left: 0;
    padding-right: 0;
  }

  .cover-col {
    width: 150px;
  }

  .album-title {
    font-size: 20px;
  }
}

@container (min-width: 960px) {
  .header-area {
    position: relative;
    isolation: isolate;
    overflow: visible;
  }

  .header-bg {
    top: 0;
    right: auto;
    bottom: 0;
    left: calc(-1 * var(--detail-page-inset));
    z-index: 0;
    width: 100cqw;
    transform: none;
    background: var(--jq-cover-panel-bg);
    border-top: 1px solid var(--jq-cover-panel-divider);
  }

  .header-bg-img {
    filter: blur(8px) saturate(0.78) brightness(1.08);
    opacity: 0.6;
    transform: scale(1.16);
  }

  .header-bg-mask {
    background: linear-gradient(90deg, var(--jq-cover-panel-overlay-start), var(--jq-cover-panel-overlay-end));
  }

  .header-content {
    max-width: 1180px;
    margin-inline: auto;
    padding: 28px 32px 30px 80px;
  }

  .back-btn {
    position: absolute;
    top: 28px;
    left: 28px;
    width: 40px;
    height: 40px;
    margin: 0;
    border: 1px solid var(--jq-cover-panel-action-border);
    background: var(--jq-cover-panel-back-bg);
    color: var(--jq-cover-panel-action-text);
    box-shadow: 0 4px 14px var(--jq-shadow-toolbar-subtle);
  }

  .header-body {
    display: grid;
    grid-template-columns: 180px minmax(0, 1fr);
    align-items: center;
    gap: 36px;
  }

  .cover-col {
    width: 180px;
    border-radius: 8px;
    box-shadow: 0 14px 32px var(--jq-cover-panel-shadow);
  }

  .info-col {
    width: 100%;
    min-height: 240px;
    justify-content: center;
    padding-bottom: 0;
    gap: 20px;
  }

  .header-copy {
    display: flex;
    flex-direction: column;
    gap: 10px;
    max-width: 76ch;
  }

  .album-title {
    color: var(--jq-cover-panel-title);
    font-size: 28px;
    line-height: 1.3;
    -webkit-line-clamp: 3;
  }

  .album-authors {
    color: var(--jq-cover-panel-author);
    font-size: 13px;
  }

  .album-pages {
    color: var(--jq-cover-panel-pages);
    font-size: 12px;
  }

  .album-description {
    display: -webkit-box;
    color: var(--jq-cover-panel-description);
    font-size: 13px;
    line-height: 1.65;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 3;
    overflow: hidden;
  }

  .pages-skeleton {
    width: 88px;
    background: linear-gradient(90deg, var(--jq-cover-panel-skeleton-base) 25%, var(--jq-cover-panel-skeleton-highlight) 50%, var(--jq-cover-panel-skeleton-base) 75%);
    background-size: 200% 100%;
  }

  .read-actions {
    align-self: flex-start;
    width: min(100%, 360px);
    margin-top: 0;
  }

  .read-main-row {
    width: 100%;
  }

  .read-btn {
    flex: 1;
    height: 42px;
    box-shadow: 0 6px 16px var(--jq-cover-panel-read-shadow);
  }

  .source-toggle-btn {
    width: 42px;
    height: 42px;
    border-color: var(--jq-cover-panel-source-border);
    background: var(--jq-cover-panel-source-bg);
    color: var(--jq-cover-panel-source-text);
    backdrop-filter: none;
  }

  .source-toggle-btn.active {
    background: var(--jq-control-selected-tinted-bg);
    color: var(--jq-cover-panel-source-selected-text);
  }

  .source-menu {
    z-index: 30;
    border: 1px solid var(--jq-cover-panel-menu-border);
    background: var(--jq-cover-panel-menu-bg);
    box-shadow: 0 10px 24px var(--jq-shadow-toolbar);
  }
}

@media (min-width: 1264px) {
  .header-content {
    margin-inline: 0 auto;
  }
}

/* 封面预览遮罩 */
.cover-preview-overlay {
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  left: 0;
  z-index: 9999;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  background: var(--jq-backdrop-cover-preview);
  backdrop-filter: blur(12px);
  touch-action: none;
  user-select: none;
}

.cover-preview-img {
  display: block;
  width: 100vw;
  height: 100vh;
  max-width: 100vw;
  max-height: 100vh;
  border-radius: 0px;
  object-fit: contain;
  touch-action: none;
  user-select: none;
  -webkit-user-drag: none;
}

/* 重试按钮只占中央区域，其余遮罩仍响应轻点关闭和拖动。 */
.cover-preview-img :deep(.image-retry) {
  inset: 50% auto auto 50%;
  transform: translate(-50%, -50%);
  padding: 12px 20px;
  border-radius: 8px;
}
</style>
