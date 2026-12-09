<template>
  <IonPage>
    <IonHeader class="ion-no-border">
      <IonToolbar>
        <div class="toolbar-start">
          <MenuToggleButton />
        </div>
      </IonToolbar>
    </IonHeader>
    <IonContent>
      <div class="home-content desktop-page-content">
        <div class="home-title-stage">
          <div
            class="home-title-track"
            :class="{ 'resume-visible': resumeCard && titleReady, 'resume-closing': closingResume }"
            @animationend.self="finishDismissResume"
          >
            <div
              class="home-title"
              :aria-hidden="resumeCard && titleReady ? true : undefined"
              @click="reDisplay"
            >
              <span class="title-text">{{ displayText }}</span>
              <span v-if="cursorVisible" class="title-cursor">|</span>
            </div>
            <div v-if="resumeCard && titleReady" class="resume-card-slot">
              <ContinueReadingCard
                :title="resumeTitle"
                :current-page="resumeCard.currentPage"
                :cover-data-url="resumeCard.coverDataUrl"
                :cover-url="resumeCoverUrl"
                :disabled="closingResume"
                @resume="continueReading"
                @dismiss="dismissResume"
              />
            </div>
          </div>
        </div>
        <KeywordSearchBar class="search-bar" @search="handleSearch" />
      </div>
    </IonContent>
  </IonPage>
</template>

<script setup lang="ts">
defineOptions({ name: 'HomePage' })

import { IonContent, IonHeader, IonPage, IonToolbar } from '@ionic/vue'
import { computed, inject, nextTick, onMounted, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import MenuToggleButton from '@/components/common/MenuToggleButton.vue'
import ContinueReadingCard from '@/components/home/ContinueReadingCard.vue'
import KeywordSearchBar from '@/components/search/KeywordSearchBar.vue'
import type { SearchQuery } from '@/services/JmcomicTypes'
import { readerResumeKey } from '@/composables/readerResume'

const router = useRouter()
const readerResume = inject(readerResumeKey)!
const resumeCard = shallowRef(readerResume.snapshot.value)
const closingResume = ref(false)
const resumeRoute = computed(() => resumeCard.value && router.resolve(resumeCard.value.fullPath))
const resumeTitle = computed(
  () => resumeCard.value?.title || (resumeRoute.value?.query.title as string) || '未命名作品',
)
const resumeCoverUrl = computed(
  () => resumeCard.value?.coverUrl || (resumeRoute.value?.query.coverUrl as string),
)

watch(readerResume.snapshot, (snapshot) => {
  if (!closingResume.value) {
    resumeCard.value = snapshot
  }
})

const dismissResume = () => {
  // 提示立即消费，卡片内容只保留到反向动画结束。
  closingResume.value = true
  readerResume.dismiss()
}

const finishDismissResume = () => {
  if (!closingResume.value) return
  resumeCard.value = null
  closingResume.value = false
}

const continueReading = async () => {
  // 进入阅读器时直接归位，只有主动关闭才播放反向动画。
  resumeCard.value = null
  try {
    await readerResume.resume()
  } finally {
    resumeCard.value = readerResume.snapshot.value
  }
}

const TITLE = 'JQ Viewer'
const displayText = ref('')
const cursorVisible = ref(true)
const titleReady = ref(false)

onMounted(async () => {
  displayText.value = ''
  cursorVisible.value = true
  await nextTick()

  for (let i = 0; i <= TITLE.length; i++) {
    displayText.value = TITLE.slice(0, i)
    if (i < TITLE.length) {
      await new Promise((r) => setTimeout(r, 100 + Math.random() * 150))
    }
  }
  // 保留原有打字过程，完整标题出现后再与卡片一起移动。
  titleReady.value = true

  for (let i = 0; i < 1; i++) {
    cursorVisible.value = false
    await new Promise((r) => setTimeout(r, 300))
    cursorVisible.value = true
    await new Promise((r) => setTimeout(r, 300))
  }
  cursorVisible.value = false
})

const handleSearch = (query: SearchQuery) => {
  void router.push({
    path: '/search',
    query: {
      keyword: query.keyword ?? '',
      orderBy: query.orderBy,
      time: query.time,
      searchMainTag: String(query.searchMainTag),
      page: '1',
    },
  })
}

const reDisplay = async () => {
  displayText.value = ''
  cursorVisible.value = true
  await nextTick()

  for (let i = 0; i <= TITLE.length; i++) {
    displayText.value = TITLE.slice(0, i)
    if (i < TITLE.length) {
      await new Promise((r) => setTimeout(r, 100 + Math.random() * 150))
    }
  }

  cursorVisible.value = true
  await new Promise((r) => setTimeout(r, 200))
  cursorVisible.value = false
}
</script>

<style scoped>
.toolbar-start {
  padding: 0 0 8px 14px;
}

.home-content {
  --desktop-page-max-width: 960px;
  width: 100%;
  max-width: 960px;
  margin: 0 auto;
  padding-top: 16vh;
}

.home-title-stage {
  /* 给封面和阴影留出纵向空间，同时抵消 padding，保持搜索框原来的位置。 */
  padding: 64px 0;
  margin: -64px auto -24px;
  max-width: 560px;
  overflow: hidden;
}

.home-title-track {
  position: relative;
}

.home-title-track.resume-visible {
  transform: translateX(-100%);
  animation: resume-push 0.42s cubic-bezier(0.22, 0.61, 0.36, 1);
}

.home-title-track.resume-closing {
  transform: translateX(0);
  animation: resume-return 0.42s cubic-bezier(0.22, 0.61, 0.36, 1);
}

.home-title {
  text-align: center;
  transition: transform 0.3s ease-out;
}

.resume-card-slot {
  position: absolute;
  top: 0;
  left: 100%;
  width: 100%;
  height: 100%;
  padding: 0 24px;
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: center;
}

@keyframes resume-push {
  from {
    transform: translateX(0);
  }
  to {
    transform: translateX(-100%);
  }
}

@keyframes resume-return {
  from {
    transform: translateX(-100%);
  }
  to {
    transform: translateX(0);
  }
}

@media (min-width: 768px) {
  .home-title-stage {
    /* 为宽屏卡片的滑入和阴影留出空间。 */
    max-width: 640px;
    padding: 80px 0;
    margin: -80px auto -40px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .home-title-track.resume-visible,
  .home-title-track.resume-closing {
    animation-duration: 0.001s;
  }
}

.title-text {
  font-size: 44px;
  font-weight: 700;
  color: var(--jq-text-title);
  letter-spacing: 2px;
  transition: transform 0.3s ease-out;
  margin-bottom: 20px;
}

.title-cursor {
  font-size: 42px;
  color: var(--jq-text-title-cursor);
  font-weight: 400;
  animation: cursor-blink 0.7s step-end infinite;
}

@keyframes cursor-blink {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0;
  }
}

:deep(ion-header),
:deep(ion-toolbar),
:deep(button) {
  overflow: visible;
}

:deep(ion-toolbar) {
  --min-height: auto;
}
</style>
