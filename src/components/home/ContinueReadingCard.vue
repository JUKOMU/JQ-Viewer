<template>
  <div class="resume-card" :class="{ 'has-cover': coverSrc }">
    <button
      type="button"
      class="resume-main"
      :disabled="disabled"
      :aria-label="`继续阅读 ${title}`"
      @click="emit('resume')"
    >
      <img
        v-if="coverSrc"
        :src="coverSrc"
        alt=""
        class="resume-cover"
        @error="onCoverError"
      />
      <span class="resume-details">
        <span class="resume-title" :title="title">{{ title }}</span>
        <span class="resume-status">
          <span class="resume-mobile-label"><IonIcon :icon="bookOutline" aria-hidden="true" />继续阅读</span>
          <span v-if="currentPage > 0" class="resume-page">
            <span class="resume-page-separator" aria-hidden="true">·</span>
            第 {{ currentPage }} 页
          </span>
        </span>
      </span>
      <span class="resume-desktop-label"><IonIcon :icon="bookOutline" aria-hidden="true" />继续阅读</span>
    </button>
    <button
      type="button"
      class="resume-close"
      aria-label="关闭继续阅读"
      :disabled="disabled"
      @click="emit('dismiss')"
    >
      <IonIcon :icon="closeOutline" aria-hidden="true" />
    </button>
  </div>
</template>

<script setup lang="ts">
import { IonIcon } from '@ionic/vue'
import { bookOutline, closeOutline } from 'ionicons/icons'
import { computed, ref, watch } from 'vue'
import { selectedAlbumCoverUrl } from '@/services/ImageRoutePreference'

/** 展示中断阅读的信息，导航和提示消费由首页处理。 */
const props = defineProps<{
  title: string
  currentPage: number
  coverDataUrl?: string
  coverUrl?: string
  disabled?: boolean
}>()
const emit = defineEmits<{
  resume: []
  dismiss: []
}>()

const failedSource = ref<'embedded' | 'remote'>()
watch([() => props.coverDataUrl, () => props.coverUrl], () => { failedSource.value = undefined })
const coverSrc = computed(() => {
  if (failedSource.value === 'remote') return undefined
  if (props.coverDataUrl && !failedSource.value) return props.coverDataUrl
  return props.coverUrl && selectedAlbumCoverUrl(props.coverUrl)
})

// 内嵌图失败后尝试原始地址；原始地址也失败时收起封面。
const onCoverError = () => {
  failedSource.value = props.coverDataUrl && !failedSource.value ? 'embedded' : 'remote'
}
</script>

<style scoped>
.resume-card {
  display: flex;
  align-items: center;
  gap: 4px;
  width: 100%;
  height: 88px;
  max-width: 480px;
  box-sizing: border-box;
  padding: 10px;
  border-radius: 18px;
  background: #fffaf6;
  box-shadow: 5px 12px 28px rgb(76 42 24 / 0.2);
}

/* 有封面时贴齐卡片的左、上、下边缘，右侧保留关闭按钮的留白。 */
.resume-card.has-cover {
  padding-block: 0;
  padding-left: 0;
}

.resume-main,
.resume-close {
  display: flex;
  align-items: center;
  padding: 0;
  border: 0;
  background: transparent;
  cursor: pointer;
  font: inherit;
}

.resume-main {
  flex: 1;
  min-width: 0;
  height: 100%;
  gap: 12px;
  border-radius: inherit;
  text-align: left;
}

.resume-cover {
  height: 100%;
  width: auto;
  aspect-ratio: 3 / 4;
  flex-shrink: 0;
  object-fit: cover;
  border-radius: inherit;
}

.resume-details {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-width: 0;
  gap: 6px;
}

.resume-title {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  overflow-wrap: anywhere;
  white-space: normal;
  color: var(--ion-text-color, #3a261d);
  font-size: 14px;
  font-weight: 700;
  line-height: 1.3;
}

.resume-status,
.resume-mobile-label,
.resume-desktop-label {
  display: flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.resume-status {
  flex-wrap: wrap;
  font-size: 13px;
  line-height: 1.3;
  color: #7b6a5e;
}

.resume-mobile-label,
.resume-desktop-label {
  color: #b94716;
  font-weight: 600;
}

.resume-mobile-label ion-icon,
.resume-desktop-label ion-icon {
  font-size: 18px;
}

.resume-page-separator {
  margin-right: 6px;
  color: #baa08b;
}

.resume-desktop-label {
  display: none;
}

.resume-close {
  justify-content: center;
  flex: 0 0 44px;
  height: 44px;
  color: #7b6a5e;
  font-size: 24px;
  border-radius: 12px;
}

.resume-main:focus-visible,
.resume-close:focus-visible {
  outline: 2px solid #b94716;
  outline-offset: 3px;
}

@media (min-width: 768px) {
  .resume-card {
    max-width: 560px;
    height: 116px;
    padding: 12px;
    border-radius: 20px;
  }

  .resume-main {
    gap: 16px;
  }

  .resume-title {
    font-size: 17px;
  }

  .resume-status {
    font-size: 14px;
  }

  .resume-mobile-label,
  .resume-page-separator {
    display: none;
  }

  .resume-desktop-label {
    display: flex;
    padding: 10px 12px;
    border-radius: 12px;
    background: #fff0e3;
    font-size: 14px;
  }

  .resume-close {
    align-self: flex-start;
    transform: translate(8px, -8px);
  }

  .has-cover .resume-close {
    margin-top: 12px;
  }
}
</style>
