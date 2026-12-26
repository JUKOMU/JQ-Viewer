<!-- 本子信息 Tab -->
<template>
  <section class="info-section">
    <template v-if="album">
      <!-- 交互栏 -->
      <div class="action-bar">
        <button
          type="button"
          class="action-btn"
          :class="{ active: album.isLiked }"
          :disabled="actionBusy.like"
          @click="$emit('toggle-like')"
        >
          <ion-icon :icon="heart" />
          <span class="action-label">点赞 {{ album.likes }}</span>
        </button>
        <button
          type="button"
          class="action-btn"
          :class="{ active: album.isFavorite }"
          :disabled="actionBusy.favorite"
          @click="$emit('toggle-favorite')"
        >
          <ion-icon :icon="bookmark" />
          <span class="action-label">收藏</span>
        </button>
        <div class="download-col">
          <button
            type="button"
            class="action-btn"
            :class="downloadClass"
            @click="$emit('download')"
          >
            <ion-icon :icon="downloadIcon" />
            <span class="action-label">{{ downloadLabel }}</span>
          </button>
          <span class="source-state-row">
            <span class="source-state-chip source-chip-image" :class="{ active: imageAvailable }">
              <ion-icon :icon="imageOutline" />
            </span>
            <span class="source-state-chip source-chip-cbz" :class="{ active: cbzAvailable }">
              <ion-icon :icon="archiveOutline" />
            </span>
            <span class="source-state-chip source-chip-pdf" :class="{ active: pdfAvailable }">
              <ion-icon :icon="documentOutline" />
            </span>
          </span>
        </div>
      </div>

      <!-- 信息列表 -->
      <div class="info-list">
        <div class="info-row">
          <span class="info-label">ID</span>
          <button type="button" class="info-value clickable" @click="copyText(String(album.id))">
            {{ album.id }}
            <ion-icon class="copy-icon" :icon="copyOutline" />
          </button>
        </div>
        <div class="info-row">
          <span class="info-label">标题</span>
          <button type="button" class="info-value clickable" @click="copyText(album.title)">
            {{ album.title }}
            <ion-icon class="copy-icon" :icon="copyOutline" />
          </button>
        </div>
        <div v-if="album.description" class="info-row">
          <span class="info-label">描述</span>
          <div class="info-value">
            <div
              class="copy-control clickable"
              role="button"
              tabindex="0"
              @click="copyText(album.description)"
              @keydown.enter.prevent="copyText(album.description)"
              @keydown.space.prevent="copyText(album.description)"
            >
              <p ref="descTextRef" class="desc-text" :class="{ expanded: descExpanded }">
                {{ album.description }}
              </p>
              <ion-icon class="copy-icon" :icon="copyOutline" />
            </div>
            <button
              v-if="descOverflows"
              type="button"
              class="desc-toggle"
              @click.stop="descExpanded = !descExpanded"
            >
              {{ descExpanded ? '收起' : '展开' }}
            </button>
          </div>
        </div>
        <div v-if="album.authors.length" class="info-row">
          <span class="info-label">作者</span>
          <div class="info-tags">
            <span
              v-for="author in album.authors"
              :key="author"
              class="tag tag-clickable"
              @click="searchByTag(author)"
              >{{ author }}</span
            >
          </div>
        </div>
        <div v-if="album.tags.length" class="info-row">
          <span class="info-label">标签</span>
          <div class="info-tags">
            <span
              v-for="tag in album.tags"
              :key="tag"
              class="tag tag-clickable"
              @click="searchByTag(tag)"
              >{{ tag }}</span
            >
          </div>
        </div>
        <div v-if="album.actors.length" class="info-row">
          <span class="info-label">登场人物</span>
          <div class="info-tags">
            <span
              v-for="actor in album.actors"
              :key="actor"
              class="tag tag-clickable"
              @click="searchByTag(actor)"
              >{{ actor }}</span
            >
          </div>
        </div>
        <div v-if="album.works.length" class="info-row">
          <span class="info-label">作品</span>
          <div class="info-tags">
            <span
              v-for="work in album.works"
              :key="work"
              class="tag tag-clickable"
              @click="searchByTag(work)"
              >{{ work }}</span
            >
          </div>
        </div>
        <div v-if="album.category" class="info-row">
          <span class="info-label">分类</span>
          <span class="info-value">
            {{ album.category.title }}
            <template v-if="album.subCategory"> / {{ album.subCategory.title }}</template>
          </span>
        </div>
        <div v-if="album.addTime" class="info-row">
          <span class="info-label">发布日期</span>
          <button
            type="button"
            class="info-value clickable"
            @click="copyText(formatDate(album.addTime))"
          >
            {{ formatDate(album.addTime) }}
            <ion-icon class="copy-icon" :icon="copyOutline" />
          </button>
        </div>
        <div v-if="album.views" class="info-row">
          <span class="info-label">浏览</span>
          <button type="button" class="info-value clickable" @click="copyText(String(album.views))">
            {{ album.views }}
            <ion-icon class="copy-icon" :icon="copyOutline" />
          </button>
        </div>
      </div>

      <!-- 相关作品 -->
      <div v-if="album.relatedAlbums.length" class="related-section">
        <h3 class="section-title">相关作品</h3>
        <div class="related-scroll">
          <div
            v-for="related in album.relatedAlbums"
            :key="related.id"
            class="related-card"
            @click="$emit('navigate-album', related)"
          >
            <div class="related-cover-wrap">
              <LoadableImage
                :src="related.coverUrl"
                :alt="related.title"
                class="related-cover"
                album-cover
                eager
              />
            </div>
            <p class="related-title">{{ related.title }}</p>
          </div>
        </div>
      </div>
    </template>

    <!-- 骨架屏 -->
    <div v-else class="skeleton">
      <div v-for="n in 5" :key="n" class="sk-row">
        <div class="sk-line sk-line--short" />
        <div class="sk-line" />
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import LoadableImage from '@/components/common/LoadableImage.vue'
import { computed, nextTick, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { IonIcon } from '@ionic/vue'
import {
  archiveOutline,
  bookmark,
  checkmarkCircleOutline,
  cloudDownloadOutline,
  copyOutline,
  documentOutline,
  downloadOutline,
  heart,
  imageOutline,
  refreshOutline,
  timeOutline,
} from 'ionicons/icons'
import type { AlbumDetail, AlbumMeta } from '@/services/JmcomicTypes'
import { showToast } from '@/services/JmcomicService'

defineOptions({ name: 'AlbumInfoTab' })

const props = defineProps<{
  album: AlbumDetail | null
  actionBusy: { like: boolean; favorite: boolean }
  downloadStatus?: string
  imageAvailable: boolean
  cbzAvailable: boolean
  pdfAvailable: boolean
}>()

defineEmits<{
  'toggle-like': []
  'toggle-favorite': []
  download: []
  'navigate-album': [related: AlbumMeta]
}>()

const router = useRouter()

function formatDate(raw: string): string {
  const ts = parseInt(raw, 10)
  if (!ts) return raw
  const d = new Date(ts * 1000)
  if (isNaN(d.getTime())) return raw
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

const descExpanded = ref(false)
const descTextRef = ref<HTMLElement | null>(null)
const descOverflows = ref(false)

function checkDescOverflow() {
  const el = descTextRef.value
  if (!el) return
  if (descExpanded.value) {
    descOverflows.value = true
    return
  }
  descOverflows.value = el.scrollHeight > el.clientHeight
}

watch(
  () => props.album?.description,
  () => {
    descExpanded.value = false
    nextTick(() => checkDescOverflow())
  },
  { immediate: true },
)

const copyText = async (text: string) => {
  try {
    await navigator.clipboard.writeText(text)
    await showToast('已复制', 'success')
  } catch {
    // clipboard 不可用，静默失败
  }
}

const searchByTag = (keyword: string) => {
  void router.push({ path: '/search', query: { keyword } })
}

const downloadClass = computed(() => {
  if (!props.downloadStatus) return {}
  return { [`status-${props.downloadStatus}`]: true }
})

const downloadLabel = computed(() => {
  switch (props.downloadStatus) {
    case 'queued':
      return '队列中'
    case 'downloading':
      return '下载中'
    case 'paused':
      return '已暂停'
    case 'completed':
      return '已下载'
    case 'failed':
      return '重试'
    default:
      return '下载'
  }
})

const downloadIcon = computed(() => {
  switch (props.downloadStatus) {
    case 'queued':
      return timeOutline
    case 'downloading':
      return cloudDownloadOutline
    case 'paused':
      return timeOutline
    case 'completed':
      return checkmarkCircleOutline
    case 'failed':
      return refreshOutline
    default:
      return downloadOutline
  }
})
</script>

<style scoped>
/* 交互栏 */
.action-bar {
  display: grid;
  grid-template-columns: 1fr 1fr 1fr;
  gap: 12px;
  margin-bottom: 16px;
  padding-bottom: 28px;
}

.action-btn {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  padding: 10px 8px;
  border: 1px solid var(--jq-border-album-action);
  border-radius: 12px;
  background: var(--jq-surface-content);
  color: var(--jq-text-progress-detail);
  font-size: 11px;
  transition:
    background-color 0.18s ease,
    color 0.18s ease,
    border-color 0.18s ease;
}

.download-col {
  position: relative;
}

.download-col .action-btn {
  width: 100%;
}

.source-state-row {
  position: absolute;
  top: calc(100% + 4px);
  left: 0;
  right: 0;
  display: flex;
  justify-content: center;
  gap: 5px;
}

.action-btn:disabled {
  opacity: 0.6;
}

.action-btn.active {
  background: var(--jq-control-selected-tinted-bg);
  border-color: var(--jq-border-accent-selected);
  color: var(--jq-action-accent-text);
}

/* 下载状态 */
.action-btn.status-queued {
  background: var(--jq-download-queued-action-bg);
  border-color: var(--jq-download-queued-action-border);
  color: var(--jq-download-queued-action-text);
}

.action-btn.status-downloading {
  background: var(--jq-download-active-action-bg);
  border-color: var(--jq-download-active-action-border);
  color: var(--jq-download-active-action-text);
}

.action-btn.status-paused {
  background: var(--jq-download-paused-action-bg);
  border-color: var(--jq-download-paused-action-border);
  color: var(--jq-download-paused-action-text);
}

.action-btn.status-completed {
  background: var(--jq-download-completed-action-bg);
  border-color: var(--jq-download-completed-action-border);
  color: var(--jq-download-completed-action-text);
}

.action-btn.status-failed {
  background: var(--jq-download-failed-action-bg);
  border-color: var(--jq-download-failed-action-border);
  color: var(--jq-download-failed-action-text);
}

.action-btn ion-icon {
  font-size: 20px;
}

.action-label {
  font-size: 11px;
}

.source-state-row {
  position: absolute;
  bottom: 4px;
  left: 0;
  right: 0;
  display: flex;
  justify-content: center;
  gap: 5px;
}

.source-state-chip {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border: 1px solid var(--jq-source-unavailable-border);
  border-radius: 6px;
  background: var(--jq-source-unavailable-bg);
  color: var(--jq-source-unavailable-text);
  font-size: 12px;
}

.source-state-chip.active {
  opacity: 1;
}

.source-chip-image.active {
  border-color: var(--jq-source-image-border);
  background: var(--jq-source-image-bg);
  color: var(--jq-source-image-text);
}

.source-chip-pdf.active {
  border-color: var(--jq-source-pdf-border);
  background: var(--jq-source-pdf-bg);
  color: var(--jq-source-pdf-text);
}

.source-chip-cbz.active {
  border-color: var(--jq-source-cbz-active-border);
  background: var(--jq-source-cbz-bg);
  color: var(--jq-source-cbz-active-text);
}

/* 信息列表 */
.info-list {
  display: flex;
  flex-direction: column;
  gap: 0;
  border-radius: 14px;
  overflow: hidden;
  background: var(--jq-surface-content-card);
  box-shadow: 0 6px 18px var(--jq-shadow-content-subtle);
}

.info-row {
  display: flex;
  gap: 10px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--jq-border-item-subtle);
}

.info-row:last-child {
  border-bottom: 0;
}

.info-label {
  flex-shrink: 0;
  width: 64px;
  color: var(--jq-text-item-caption);
  font-size: 11px;
  font-weight: 700;
}

.info-value {
  flex: 1;
  min-width: 0;
  color: var(--jq-text-body);
  font-size: 12px;
  line-height: 1.45;
}

.info-value.clickable {
  cursor: pointer;
  position: relative;
  padding-right: 18px;
  border: 0;
  background: transparent;
  text-align: left;
  transition: color 0.15s ease;
}

.copy-control {
  position: relative;
  padding-right: 18px;
}

.info-value.clickable:hover {
  color: var(--jq-action-accent);
}

.copy-icon {
  position: absolute;
  top: 0;
  right: 0;
  font-size: 12px;
  color: var(--jq-action-copy-icon);
}

.desc-text {
  margin: 0;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
  overflow: hidden;
}

.desc-text.expanded {
  display: block;
}

.desc-toggle {
  margin-top: 4px;
  padding: 0;
  border: 0;
  background: none;
  color: var(--jq-action-accent);
  font-size: 11px;
}

.info-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.tag {
  display: inline-block;
  padding: 3px 8px;
  border-radius: 999px;
  background: var(--jq-surface-tag);
  color: var(--jq-text-tag);
  font-size: 10px;
}

.tag-clickable {
  cursor: pointer;
  transition: background-color 0.15s ease;
  box-shadow: 0 1px 2px var(--jq-shadow-tag);
}

.tag-clickable:hover {
  background: var(--jq-action-tag-hover);
}

/* 相关作品 */
.related-section {
  margin-top: 16px;
}

.section-title {
  margin: 0 0 10px;
  color: var(--jq-text-title);
  font-size: 14px;
  font-weight: 700;
}

.related-scroll {
  display: flex;
  gap: 8px;
  overflow-x: auto;
  padding-bottom: 6px;
  scroll-snap-type: x mandatory;
  -webkit-overflow-scrolling: touch;
  touch-action: pan-x pan-y;
}

.related-card {
  flex-shrink: 0;
  width: 100px;
  scroll-snap-align: start;
  cursor: pointer;
}

.related-cover-wrap {
  width: 100%;
  aspect-ratio: 3 / 4;
  border-radius: 8px;
  overflow: hidden;
  background: linear-gradient(145deg, var(--jq-cover-placeholder-start), var(--jq-cover-placeholder-end));
  box-shadow: 0 4px 12px var(--jq-shadow-toolbar);
}

.related-cover {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.related-title {
  margin: 6px 0 0;
  color: var(--jq-text-list-item);
  font-size: 10px;
  line-height: 1.3;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
  overflow: hidden;
}

/* 骨架屏 */
.skeleton {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 4px 0;
}

.sk-row {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sk-line {
  height: 14px;
  border-radius: 6px;
  background: linear-gradient(90deg, var(--jq-skeleton-base) 25%, var(--jq-skeleton-highlight) 50%, var(--jq-skeleton-base) 75%);
  background-size: 200% 100%;
  animation: shimmer 1.4s ease infinite;
}

.sk-line--short {
  width: 40%;
}

@keyframes shimmer {
  0% {
    background-position: 200% 0;
  }
  100% {
    background-position: -200% 0;
  }
}

@container (min-width: 960px) {
  .info-section {
    width: min(100%, 960px);
    margin-inline: auto;
  }

  .action-bar {
    gap: 10px;
    margin-bottom: 18px;
  }

  .info-row {
    align-items: flex-start;
    gap: 14px;
    padding: 11px 16px;
  }

  .info-label {
    width: 72px;
  }

  .related-scroll {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(128px, 1fr));
    align-items: start;
    gap: 12px;
    overflow: visible;
  }

  .related-card {
    width: auto;
    min-width: 0;
  }

  .related-title {
    font-size: 11px;
  }
}
</style>
