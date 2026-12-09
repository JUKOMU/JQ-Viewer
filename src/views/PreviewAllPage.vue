<!-- 全量预览页：逐批显示骨架，图片逐张刷出 -->
<template>
  <IonPage>
    <IonHeader>
      <ion-toolbar>
        <ion-buttons slot="start">
          <ion-button @click="goBack">
            <ion-icon slot="icon-only" :icon="arrowBack" />
          </ion-button>
        </ion-buttons>
        <ion-title>预览 · {{ chapterTitle }}</ion-title>
      </ion-toolbar>
    </IonHeader>
    <IonContent ref="contentRef" :scroll-events="true" @ion-scroll="onIonScroll">
      <div class="preview-page-container">
        <div class="preview-container">
          <!-- 初始加载中：骨架占位 -->
          <div v-if="loading" ref="previewGridRef" class="preview-grid">
            <div v-for="i in skeletonCount" :key="'init-skel-' + i" class="preview-item">
              <div class="skeleton-thumb" />
              <span class="preview-page-num">{{ i }}</span>
            </div>
          </div>

          <!-- 逐批显示槽位 -->
          <template v-else-if="totalCount > 0">
            <div ref="previewGridRef" class="preview-grid">
              <div v-for="i in displayCount" :key="'slot-' + i" class="preview-item">
                <template v-if="slots[i - 1]">
                  <img
                    :src="slots[i - 1]!.dataUrl"
                    :alt="'第 ' + i + ' 页'"
                    class="preview-thumb"
                    @click="openReader(i)"
                  />
                </template>
                <template v-else>
                  <div class="skeleton-thumb" />
                </template>
                <span class="preview-page-num">{{ i }}</span>
              </div>
            </div>

            <div class="preview-footer" role="status" aria-live="polite" aria-atomic="true">
              <p v-if="loadingMore" class="footer-loading">
                <ion-spinner name="dots" aria-hidden="true" />
                <span>加载中...（{{ loadedCount }} / {{ totalCount }}）</span>
              </p>
              <p v-else-if="allVisible" class="footer-text">已显示所有图片</p>
              <p v-else-if="loadedCount < displayCount" class="footer-text">
                上滑重新加载缺失图片...（{{ loadedCount }} / {{ displayCount }}）
              </p>
              <p v-else class="footer-text">上滑加载更多...</p>
            </div>
          </template>

          <p v-else class="preview-empty">暂无图片</p>
        </div>
      </div>
    </IonContent>
  </IonPage>
</template>

<script setup lang="ts">
defineOptions({ name: 'PreviewAllPage' })

import { computed, nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { ScrollCustomEvent } from '@ionic/vue'
import {
  IonButton,
  IonButtons,
  IonContent,
  IonHeader,
  IonIcon,
  IonPage,
  IonSpinner,
  IonTitle,
  IonToolbar,
} from '@ionic/vue'
import type { ListenerHandle } from '@/runtime/BackendEvents'
import { asFileRef } from '@/runtime/FileReferences'
import { getRuntime } from '@/runtime/runtimeContext'
import { arrowBack } from 'ionicons/icons'
import { getImageUrl, JmcomicService } from '@/services/JmcomicService'
import type { PhotoDetail, PreloadResult } from '@/services/JmcomicTypes'
import {
  PREVIEW_BATCH,
  type PreviewImageSlotSetter,
  usePreviewBatches,
} from '@/composables/usePreviewBatches'
import { getPreviewGridItemWidth } from '@/utils/previewGrid'
import { buildPdfDocumentParams, fetchPdfArrayBuffer } from '@/services/PdfReaderService'
import * as pdfjsLib from 'pdfjs-dist'

pdfjsLib.GlobalWorkerOptions.workerSrc = new URL(
  'pdfjs-dist/build/pdf.worker.min.mjs',
  import.meta.url,
).href

const NEAR_BOTTOM_THRESHOLD = 200

const route = useRoute()
const router = useRouter()

const albumId = computed(() => route.params.albumId as string)
const chapterId = computed(() => route.params.chapterId as string)
const chapterTitle = computed(
  () => (route.query.title as string) || photoDetail.value?.title || chapterId.value,
)
const initialTotal = Number(route.query.total as string) || 0
const source = computed(() => (route.query.source as string) || 'network')
const isPdfSource = computed(() => source.value === 'pdf')
const isCbzSource = computed(() => source.value === 'cbz')
const isDownloadSource = computed(() => source.value === 'download')
const localFileRef = computed(() => asFileRef((route.query.fileRef as string) || ''))
const chapterStartPage = computed(() => Math.max(1, Number(route.query.chapterStartPage) || 1))
const chapterPageCount = computed(() => Math.max(0, Number(route.query.chapterPageCount) || 0))
const runtime = getRuntime()

const totalCount = ref(initialTotal)
const loading = ref(true)
const skeletonCount = computed(() =>
  Math.min(totalCount.value || initialTotal || PREVIEW_BATCH, PREVIEW_BATCH),
)

const photoDetail = shallowRef<PhotoDetail | null>(null)
let pdfDoc: pdfjsLib.PDFDocumentProxy | null = null
let imageReadyListenerHandle: ListenerHandle | null = null
let disposed = false
const pdfObjectUrls = new Set<string>()

// ---- 滚动容器 ----
const contentRef = ref<InstanceType<typeof IonContent> | null>(null)
const scrollEl = ref<HTMLElement | null>(null)
const previewGridRef = ref<HTMLElement | null>(null)

const resolveScrollElement = async (): Promise<HTMLElement | null> => {
  if (scrollEl.value) return scrollEl.value
  const ce = contentRef.value?.$el
  if (ce && typeof (ce as any).getScrollElement === 'function') {
    scrollEl.value = await (ce as any).getScrollElement()
    return scrollEl.value
  }
  return null
}

const renderPdfPage = async (pageNum: number): Promise<string | null> => {
  if (!pdfDoc || disposed) return null
  let page: pdfjsLib.PDFPageProxy | null = null
  try {
    page = await pdfDoc.getPage(chapterStartPage.value + pageNum - 1)
    if (disposed) return null
    const rawViewport = page.getViewport({ scale: 1 })
    const targetWidth = getPreviewGridItemWidth(previewGridRef.value)
    const scale = Math.max(
      0.4,
      (targetWidth * Math.min(window.devicePixelRatio || 1, 2)) / rawViewport.width,
    )
    const viewport = page.getViewport({ scale })

    const canvas = document.createElement('canvas')
    canvas.width = viewport.width
    canvas.height = viewport.height
    const task = page.render({ canvas, viewport })
    await task.promise
    if (disposed) return null

    const blob = await new Promise<Blob | null>((resolve) =>
      canvas.toBlob((b) => resolve(b), 'image/jpeg', 0.82),
    )
    if (!blob || disposed) return null
    const url = URL.createObjectURL(blob)
    if (disposed) {
      URL.revokeObjectURL(url)
      return null
    }
    pdfObjectUrls.add(url)
    return url
  } catch {
    return null
  } finally {
    page?.cleanup()
  }
}

const renderPdfBatch = async (start: number, end: number, setImageSlot: PreviewImageSlotSetter) => {
  const missingPages = Array.from({ length: end - start }, (_, i) => start + i + 1).filter(
    (pageNum) => !slots.value[pageNum - 1],
  )
  const rendered = await Promise.all(
    missingPages.map((pageNum) => {
      return renderPdfPage(pageNum).then((url) => ({ pageNum, url }))
    }),
  )
  for (const item of rendered) {
    if (item.url) setImageSlot(item.pageNum, item.url)
  }
}

const preloadImageBatch = async (
  start: number,
  end: number,
  setImageSlot: PreviewImageSlotSetter,
) => {
  if (disposed) return
  if (isPdfSource.value) {
    await renderPdfBatch(start, end, setImageSlot)
    return
  }
  if (isCbzSource.value && localFileRef.value) {
    for (let index = start; index < end; index++) {
      setImageSlot(
        index + 1,
        runtime.resources.cbzPageUrl({
          file: localFileRef.value,
          page: chapterStartPage.value + index,
        }),
      )
    }
    return
  }
  if (!photoDetail.value) return
  if (isDownloadSource.value) {
    for (const image of photoDetail.value.images.slice(start, end)) {
      setImageSlot(image.sortOrder, getImageUrl(photoDetail.value.id, image.sortOrder, 'thumb'))
    }
    return
  }

  const batch = photoDetail.value.images.slice(start, end)
  const result: PreloadResult = await JmcomicService.preloadImages(chapterId.value, batch, 'thumb')
  if (disposed) return
  for (const so of result.cached) {
    setImageSlot(so, getImageUrl(chapterId.value, so, 'thumb'))
  }
}

const previewBatches = usePreviewBatches(totalCount, preloadImageBatch)
const { slots, displayCount, loadingMore, loadedCount, allVisible } = previewBatches

// ---- 生命周期 ----
onMounted(async () => {
  try {
    if (isPdfSource.value) {
      if (!localFileRef.value) throw new Error('缺少 PDF 文件引用')
      const arrayBuffer = await fetchPdfArrayBuffer(localFileRef.value)
      const loadedPdfDoc = await pdfjsLib.getDocument(buildPdfDocumentParams(arrayBuffer)).promise
      if (disposed) {
        void loadedPdfDoc.destroy()
        return
      }
      pdfDoc = loadedPdfDoc
      totalCount.value = chapterPageCount.value || loadedPdfDoc.numPages
    } else if (isCbzSource.value) {
      if (!localFileRef.value) throw new Error('缺少 CBZ 文件引用')
      const info = await JmcomicService.getCbzInfo(localFileRef.value)
      totalCount.value = chapterPageCount.value || info.pageCount
    } else if (isDownloadSource.value) {
      photoDetail.value = await JmcomicService.getDownloadedPhoto(albumId.value, chapterId.value)
      totalCount.value = photoDetail.value.images.length
    } else {
      photoDetail.value = await JmcomicService.getPhoto(chapterId.value)
      totalCount.value = photoDetail.value.images.length
    }
  } catch {
    if (disposed) return
    totalCount.value = 0
    loading.value = false
    return
  }

  if (disposed) return

  if (!isPdfSource.value && !isCbzSource.value && !isDownloadSource.value) {
    const setImageSlot = previewBatches.createImageSlotSetter()
    const listenerHandle = await JmcomicService.addImageReadyListener(
      chapterId.value,
      (sortOrder) => {
        setImageSlot(sortOrder, getImageUrl(chapterId.value, sortOrder, 'thumb'))
      },
    )
    if (disposed) {
      void listenerHandle.remove()
      return
    }
    imageReadyListenerHandle = listenerHandle
  }

  await resolveScrollElement()
  if (disposed) return

  await previewBatches.initialize()
  if (disposed) return
  loading.value = false
  await maybeLoadMoreAfterRender()
})

onUnmounted(() => {
  disposed = true
  previewBatches.reset()
  imageReadyListenerHandle?.remove()
  pdfDoc?.destroy()
  pdfDoc = null
  for (const url of pdfObjectUrls) {
    URL.revokeObjectURL(url)
  }
  pdfObjectUrls.clear()
})

// ---- 滚动 ----
const onIonScroll = async (ev: ScrollCustomEvent) => {
  if (disposed || loadingMore.value || allVisible.value) return
  const se = scrollEl.value ?? (await resolveScrollElement())
  if (!se) return
  const remain = se.scrollHeight - se.clientHeight - ev.detail.scrollTop
  if (remain <= NEAR_BOTTOM_THRESHOLD) {
    await previewBatches.expandBatch()
  }
}

const maybeLoadMoreAfterRender = async () => {
  if (disposed || allVisible.value || loadingMore.value) return
  await nextTick()
  const se = scrollEl.value ?? (await resolveScrollElement())
  if (!se) return
  const remain = se.scrollHeight - se.clientHeight - se.scrollTop
  if (remain <= NEAR_BOTTOM_THRESHOLD) {
    const batchFilled = await previewBatches.expandBatch()
    if (batchFilled) {
      await maybeLoadMoreAfterRender()
    }
  }
}

watch(loadedCount, (count) => {
  if (disposed || loading.value || loadingMore.value || allVisible.value) return
  if (count === displayCount.value) void maybeLoadMoreAfterRender()
})

const openReader = (page: number) => {
  if ((isPdfSource.value || isCbzSource.value) && localFileRef.value) {
    void router.push({
      path: isCbzSource.value ? '/cbz-reader' : '/pdf-reader',
      query: {
        fileRef: String(localFileRef.value),
        fileId: String(route.query.fileId || ''),
        readingContext: 'chapter',
        title: (route.query.pdfTitle as string) || chapterTitle.value,
        albumId: albumId.value,
        albumTitle: (route.query.albumTitle as string) || chapterTitle.value,
        authors: (route.query.authors as string) || '',
        coverUrl: (route.query.coverUrl as string) || '',
        chapterId: chapterId.value,
        chapterTitle: chapterTitle.value,
        chapterStartPage: String(chapterStartPage.value),
        chapterPageCount: String(totalCount.value),
        page: String(page),
      },
    })
    return
  }

  void router.push({
    path: `/album/${albumId.value}/read/${chapterId.value}`,
    query: {
      page: String(page),
      title: chapterTitle.value,
      total: String(totalCount.value),
      coverUrl: (route.query.coverUrl as string) || '',
      ...(isDownloadSource.value ? { source: 'download' } : {}),
    },
  })
}

const goBack = () => router.back()
</script>

<style scoped>
.preview-page-container {
  width: 100%;
  container-type: inline-size;
}

.preview-container {
  padding: 10px 12px;
  box-sizing: border-box;
  width: 100%;
  max-width: 1280px;
  margin-inline: auto;
}

.preview-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
}

.preview-item {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.preview-thumb,
.skeleton-thumb {
  width: 100%;
  aspect-ratio: 3 / 4;
  border-radius: 6px;
  overflow: hidden;
}

.preview-thumb {
  object-fit: cover;
  display: block;
  background: linear-gradient(145deg, var(--jq-cover-placeholder-start), var(--jq-cover-placeholder-end));
}

.skeleton-thumb {
  background: linear-gradient(145deg, var(--jq-skeleton-thumb-base), var(--jq-skeleton-thumb-highlight));
  animation: skeleton-pulse 1.5s ease-in-out infinite;
}

@keyframes skeleton-pulse {
  0%,
  100% {
    opacity: 0.4;
  }
  50% {
    opacity: 0.8;
  }
}

.preview-page-num {
  text-align: center;
  color: var(--jq-text-label);
  font-size: 10px;
  line-height: 1.4;
}

.preview-footer {
  padding: 12px 0 40px;
  text-align: center;
}

.footer-loading {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  margin: 0;
  color: var(--jq-text-label);
  font-size: 12px;
}

.footer-text {
  margin: 0;
  color: var(--jq-text-label);
  font-size: 12px;
}

.preview-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 180px;
  color: var(--jq-text-label);
  font-size: 13px;
}

@media (min-width: 680px) {
  .preview-grid {
    grid-template-columns: repeat(4, 1fr);
  }
}

@container (min-width: 960px) {
  .preview-grid {
    grid-template-columns: repeat(auto-fill, minmax(116px, 1fr));
    gap: 8px;
  }
}
</style>
