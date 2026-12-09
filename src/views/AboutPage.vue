<template>
  <IonPage>
    <IonHeader class="ion-no-border">
      <IonToolbar class="toolbar desktop-page-content">
        <IonButtons slot="start">
          <IonBackButton default-href="/setting" />
        </IonButtons>
        <IonTitle class="toolbar-title">关于</IonTitle>
      </IonToolbar>
    </IonHeader>
    <IonContent>
      <div class="about-container desktop-page-content">
        <!-- 应用信息 -->
        <div class="home-title" @click="reDisplay">
          <span class="title-text">{{ displayText }}</span>
          <span v-if="cursorVisible" class="title-cursor">|</span>
        </div>
        <div class="about-layout">
          <div class="about-group">
            <div class="info-card">
              <div class="info-row">
                <span class="info-label">版本</span>
                <span class="info-value">{{ appVersion }}</span>
              </div>
              <div class="info-row">
                <span class="info-label">作者</span>
                <span class="info-value">JUKOMU</span>
              </div>
            </div>

            <!-- 检查更新 -->
            <div class="info-card update-check-card" :style="updateCheckCardStyle">
              <button
                class="info-row info-row-action"
                type="button"
                :disabled="updateCheckDisabled"
                @click="checkUpdate"
              >
                <span class="info-label">检查更新</span>
                <span class="info-action-value">
                  <span v-if="isDownloading" class="info-value update">下载中</span>
                  <span v-else-if="updateChecking" class="info-value">检查中...</span>
                  <span v-else-if="updateError" class="info-value error">检查失败</span>
                  <span v-else-if="hasUpdate" class="info-value update"
                    >发现新版本 {{ latestVersion }}</span
                  >
                  <span v-else-if="updateChecked" class="info-value">已是最新</span>
                  <span v-else class="info-value">点击检查</span>
                  <IonSpinner
                    v-if="updateChecking || isDownloading"
                    name="circular"
                    class="entry-spinner"
                    aria-hidden="true"
                  />
                  <IonIcon
                    v-else
                    :icon="chevronForwardOutline"
                    class="entry-arrow"
                    aria-hidden="true"
                  />
                </span>
              </button>
            </div>

            <div v-if="hasUpdate && latestManifest" class="info-card update-card">
              <div class="info-row">
                <span class="info-label">更新版本</span>
                <span class="info-value">{{ latestManifest.versionName }}</span>
              </div>
              <div class="info-row">
                <span class="info-label">安装包大小</span>
                <span class="info-value">{{
                  formatMiB(latestManifest.desktopArtifact?.sizeBytes ?? latestManifest.sizeBytes)
                }}</span>
              </div>
              <div class="info-row update-progress-row">
                <span class="info-label">更新状态</span>
                <span class="info-value update-status-value">
                  <span>{{ updateStatusLabel }}</span>
                  <template v-if="downloadProgress">
                    <span aria-hidden="true"> </span>
                    <RollingNumber :value="downloadProgress.percent" :decimals="0" />
                    <span aria-hidden="true">%</span>
                  </template>
                </span>
              </div>
              <div v-if="downloadProgress" class="update-progress" aria-live="polite">
                <span class="update-progress-size">
                  <RollingNumber :value="downloadProgress.bytesMiB" />
                  <span aria-hidden="true"> / </span>
                  <RollingNumber :value="downloadProgress.totalMiB" />
                  <span> MiB</span>
                </span>
                <span class="update-progress-speed">
                  <RollingNumber :value="downloadProgress.speedMiB" />
                  <span> MiB/s</span>
                </span>
              </div>
              <div v-if="updateState.error" class="update-error">
                {{ updateState.error }}
              </div>
              <div v-if="latestManifest.releaseNotes" class="release-notes">
                <div class="note-title">发布说明</div>
                <!-- eslint-disable-next-line vue/no-v-html -- Markdown is sanitized before rendering. -->
                <div class="release-markdown" v-html="renderedReleaseNotes" />
              </div>
              <button
                class="update-action"
                type="button"
                :disabled="updateActionDisabled"
                @click="handleUpdateAction"
              >
                {{ updateActionLabel }}
              </button>
            </div>

            <div v-if="diagnosticsAvailable" class="info-card diagnostics-card">
              <div class="diagnostics-header">
                <span class="info-label">Desktop 诊断</span>
                <button
                  class="icon-action"
                  type="button"
                  aria-label="刷新诊断信息"
                  title="刷新诊断信息"
                  :disabled="diagnosticsLoading"
                  @click="loadDiagnostics"
                >
                  <IonSpinner v-if="diagnosticsLoading" name="circular" aria-hidden="true" />
                  <IonIcon v-else :icon="refreshOutline" aria-hidden="true" />
                </button>
              </div>
              <div v-if="diagnosticsError" class="diagnostics-error">
                {{ diagnosticsError }}
              </div>
              <template v-if="diagnostics">
                <div class="diagnostics-section">
                  <div class="diagnostics-title">路径</div>
                  <div v-for="path in diagnostics.paths" :key="path.kind" class="diagnostics-row">
                    <span>{{ path.label }}</span>
                    <span class="diagnostics-path" :title="path.displayPath">
                      {{ path.displayPath }}
                    </span>
                  </div>
                </div>
                <div class="diagnostics-section">
                  <div class="diagnostics-title">任务</div>
                  <div v-for="task in diagnostics.tasks" :key="task.kind" class="task-diagnostics">
                    <div class="diagnostics-row">
                      <span>{{ task.label }}</span>
                      <span>{{ formatTaskSummary(task) }}</span>
                    </div>
                    <div
                      v-for="failure in task.recentFailures"
                      :key="failure.id"
                      class="diagnostics-failure"
                    >
                      <span class="failure-title">{{ failure.title }}</span>
                      <span class="failure-reason">{{ failure.reason }}</span>
                    </div>
                  </div>
                </div>
                <div class="diagnostics-section">
                  <div class="diagnostics-title">可清理资源</div>
                  <div
                    v-for="resource in diagnostics.clearableResources"
                    :key="resource.kind"
                    class="diagnostics-row"
                  >
                    <span>{{ resource.label }}</span>
                    <span
                      >{{ resource.entryCount }} 项 · {{ formatBytes(resource.sizeBytes) }}</span
                    >
                  </div>
                </div>
                <button
                  class="diagnostics-clear"
                  type="button"
                  :disabled="diagnosticsClearing"
                  @click="clearDiagnosticCaches"
                >
                  <IonSpinner v-if="diagnosticsClearing" name="circular" aria-hidden="true" />
                  <IonIcon v-else :icon="trashOutline" aria-hidden="true" />
                  <span>清理缓存</span>
                </button>
              </template>
            </div>
          </div>
          <div class="about-group">
            <!-- 仓库地址 -->
            <div class="info-card" @click="openRepo(REPO_URL)">
              <div class="info-row">
                <span class="info-label">仓库地址</span>
                <span class="info-value repo-url"
                  ><a :href="REPO_URL" @click.prevent.stop="openRepo(REPO_URL)"
                    ><IonIcon :icon="logoGithub" class="repo-icon" aria-hidden="true" />
                    <span>JQ Viewer</span></a
                  ></span
                >
              </div>
              <div class="info-row">
                <span class="info-label"></span>
                <span class="info-value repo-url"
                  ><a
                    :href="JMCOMIC_API_REPO_URL"
                    @click.prevent.stop="openRepo(JMCOMIC_API_REPO_URL)"
                    ><IonIcon :icon="logoGithub" class="repo-icon" aria-hidden="true" />
                    <span>JMComic-Api-Java</span></a
                  ></span
                >
              </div>
            </div>

            <div class="info-card author-note">
              <div class="note-title">关于这个应用</div>
              <div class="note-content">
                <p>全称叫 JMComic Quick Viewer, 当然快不快得看JM的服务器。</p>
                <p></p>
                <p>
                  本来是因为批量解析的功能才开始的整个项目, 下次遇到发一串车牌号的可以方便点查看。
                </p>
                <p></p>
                <p>
                  还有一个原因是本项目依赖的 JMComic API 库, 这是我的另一个开源项目,
                  我想用来做点有用的东西。
                </p>
                <p></p>
                <p>
                  如果你觉得好用，欢迎分享给朋友。遇到问题或有什么建议，可以在 GitHub 提交<a
                    :href="`${REPO_URL}/issues/new`"
                    >Issue</a
                  >。
                </p>
                <div style="height: 1000px"></div>
                <p>没有了, 别看了</p>
                <div style="height: 2000px"></div>
                <p>还看?</p>
                <div style="height: 3000px"></div>
                <p><LoadableImage src="/000.jpg" alt="" class="note-image" /></p>
              </div>
            </div>
          </div>
        </div>
      </div>
    </IonContent>
  </IonPage>
</template>

<script setup lang="ts">
defineOptions({ name: 'AboutPage' })

import LoadableImage from '@/components/common/LoadableImage.vue'
import { computed, nextTick, onMounted, ref } from 'vue'
import {
  IonBackButton,
  IonButtons,
  IonContent,
  IonHeader,
  IonIcon,
  IonPage,
  IonSpinner,
  IonTitle,
  IonToolbar,
} from '@ionic/vue'
import { chevronForwardOutline, logoGithub, refreshOutline, trashOutline } from 'ionicons/icons'
import { JmcomicService, sanitizeError, showToast } from '@/services/JmcomicService'
import { getRuntime } from '@/runtime/runtimeContext'
import type {
  DiagnosticsService,
  DiagnosticSnapshot,
  DiagnosticTaskSummary,
} from '@/runtime/PlatformServices'
import { UpdateService } from '@/services/UpdateService'
import { presentUpdatePrompt } from '@/services/UpdatePromptService'
import RollingNumber from '@/components/update/RollingNumber.vue'
import type { UpdateManifest } from '@/services/JmcomicTypes'
import { renderReleaseNotesMarkdown } from '@/utils/releaseNotesMarkdown'

const appVersion = ref('1.0.0')
const updateChecking = ref(false)
const updateError = ref(false)
const latestVersion = ref('')
const updateChecked = ref(false)
const latestManifest = UpdateService.manifest
const updateState = UpdateService.state
const renderedReleaseNotes = computed(() => {
  const manifest = latestManifest.value
  return manifest ? renderReleaseNotesMarkdown(manifest.releaseNotes, manifest.versionName) : ''
})
const manualHasUpdate = ref(false)
const hasUpdate = computed(
  () =>
    manualHasUpdate.value ||
    (!!latestManifest.value &&
      updateState.value.phase !== 'idle' &&
      updateState.value.phase !== 'up_to_date'),
)

const isDownloading = computed(() => ['racing', 'selected'].includes(updateState.value.phase))
const updateCheckDisabled = computed(
  () =>
    updateChecking.value ||
    ['racing', 'selected', 'verifying', 'installing'].includes(updateState.value.phase),
)

const REPO_URL = 'https://github.com/jukomu/jq-viewer'
const JMCOMIC_API_REPO_URL = 'https://github.com/JUKOMU/JMComic-Api-Java'

const formatMiB = UpdateService.formatMiB
const updateStatusLabel = computed(() => {
  switch (updateState.value.phase) {
    case 'racing':
    case 'selected':
      return '下载中'
    case 'verifying':
      return '校验中'
    case 'ready_to_install':
      return '准备安装'
    case 'install_permission_required':
      return '等待安装权限'
    case 'installing':
      return '正在打开安装器'
    case 'failed':
      return '更新失败'
    case 'cancelled':
      return '已取消'
    default:
      return hasUpdate.value ? '等待下载' : '未检查'
  }
})
const downloadProgress = computed(() => {
  const phase = updateState.value.phase
  const progressPhases = [
    'racing',
    'selected',
    'verifying',
    'ready_to_install',
    'install_permission_required',
    'installing',
  ]
  if (!progressPhases.includes(phase)) return null

  const source = updateState.value.source
  const rawBytes =
    phase === 'selected' && (source === 'GitHub' || source === 'Gitee')
      ? source === 'GitHub'
        ? updateState.value.githubBytes
        : updateState.value.giteeBytes
      : Math.max(updateState.value.githubBytes, updateState.value.giteeBytes)
  const total = Math.max(
    0,
    updateState.value.totalBytes ||
      latestManifest.value?.desktopArtifact?.sizeBytes ||
      latestManifest.value?.sizeBytes ||
      0,
  )
  const bytes = total > 0 ? Math.min(total, Math.max(0, rawBytes)) : Math.max(0, rawBytes)
  const percent = total > 0 ? Math.min(100, Math.max(0, (bytes / total) * 100)) : 0

  return {
    bytesMiB: bytes / (1024 * 1024),
    totalMiB: total / (1024 * 1024),
    speedMiB: Math.max(0, updateState.value.speedBytesPerSecond) / (1024 * 1024),
    percent,
  }
})
const updateCheckCardStyle = computed(() => ({
  '--update-progress': `${downloadProgress.value?.percent ?? 0}%`,
}))
const updateActionLabel = computed(() => {
  switch (updateState.value.phase) {
    case 'racing':
    case 'selected':
      return '取消下载'
    case 'verifying':
    case 'installing':
      return '处理中...'
    case 'ready_to_install':
    case 'install_permission_required':
      return '安装更新'
    default:
      return '下载更新'
  }
})
const updateActionDisabled = computed(() =>
  ['verifying', 'installing'].includes(updateState.value.phase),
)

const TITLE = 'JQ Viewer'
const displayText = ref('')
const cursorVisible = ref(true)
const diagnosticsAvailable = ref(false)
const diagnosticsLoading = ref(false)
const diagnosticsClearing = ref(false)
const diagnosticsError = ref('')
const diagnostics = ref<DiagnosticSnapshot | null>(null)
let diagnosticsService: DiagnosticsService | null = null

onMounted(async () => {
  try {
    const capability = getRuntime().services.diagnostics
    if (capability.available) {
      diagnosticsService = capability.api
      diagnosticsAvailable.value = true
      void loadDiagnostics()
    }
  } catch {
    // 运行时不提供诊断能力时隐藏入口。
  }
  await UpdateService.init()
  if (latestManifest.value) {
    latestVersion.value = latestManifest.value.versionName
    updateChecked.value = true
  }
  try {
    const info = await getRuntime().services.app.getInfo()
    appVersion.value = info.version
  } catch {
    /* keep default */
  }
  displayText.value = ''
  cursorVisible.value = true
  await nextTick()

  for (let i = 0; i <= TITLE.length; i++) {
    displayText.value = TITLE.slice(0, i)
    if (i < TITLE.length) {
      await new Promise((r) => setTimeout(r, 100 + Math.random() * 150))
    }
  }

  for (let i = 0; i < 1; i++) {
    cursorVisible.value = false
    await new Promise((r) => setTimeout(r, 300))
    cursorVisible.value = true
    await new Promise((r) => setTimeout(r, 300))
  }
  cursorVisible.value = false
})

async function loadDiagnostics() {
  if (!diagnosticsService || diagnosticsLoading.value) return
  diagnosticsLoading.value = true
  diagnosticsError.value = ''
  try {
    diagnostics.value = await diagnosticsService.getSnapshot()
  } catch (error) {
    diagnosticsError.value = error instanceof Error ? error.message : '诊断信息读取失败'
  } finally {
    diagnosticsLoading.value = false
  }
}

async function clearDiagnosticCaches() {
  if (diagnosticsClearing.value) return
  diagnosticsClearing.value = true
  try {
    await JmcomicService.clearImageCache()
    await loadDiagnostics()
    await showToast('缓存已清理', 'success')
  } catch (error) {
    await showToast(sanitizeError(error, '缓存清理失败'), 'danger', 2500)
  } finally {
    diagnosticsClearing.value = false
  }
}

function formatTaskSummary(task: DiagnosticTaskSummary): string {
  const parts = [`共 ${task.total}`]
  if (task.active > 0) parts.push(`进行中 ${task.active}`)
  if (task.failed > 0) parts.push(`异常 ${task.failed}`)
  return parts.join(' · ')
}

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B'
  if (bytes < 1024) return `${Math.round(bytes)} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MiB`
}

async function checkUpdate() {
  updateChecking.value = true
  updateError.value = false
  manualHasUpdate.value = false
  latestVersion.value = ''
  updateChecked.value = false

  try {
    const result = await UpdateService.check()
    if (result.updateAvailable) {
      manualHasUpdate.value = true
      latestVersion.value = result.manifest.versionName
      await UpdateService.runPrompt(() => showUpdateAlert(result.manifest))
    }
  } catch {
    updateError.value = true
  } finally {
    await new Promise((resolve) => setTimeout(resolve, 1000))
    updateChecking.value = false
    updateChecked.value = true
  }
}

async function showUpdateAlert(update: UpdateManifest) {
  const confirmed = await presentUpdatePrompt(update)
  if (confirmed) {
    await startUpdate()
  }
}

async function startUpdate() {
  updateError.value = false
  try {
    const result = await UpdateService.start()
    if (result.blocked === 'notification_permission') {
      updateError.value = true
      await showToast('未授予通知权限，更新未开始', 'medium', 2500)
    }
  } catch {
    updateError.value = true
  }
}

async function handleUpdateAction() {
  if (updateState.value.phase === 'racing' || updateState.value.phase === 'selected') {
    await UpdateService.cancel()
    await showToast('更新已取消', 'medium')
    return
  }
  if (
    updateState.value.phase === 'ready_to_install' ||
    updateState.value.phase === 'install_permission_required'
  ) {
    await UpdateService.install()
    return
  }
  await startUpdate()
}

async function openRepo(url: string) {
  try {
    await navigator.clipboard.writeText(url)
    await showToast('仓库地址已复制', 'success')
  } catch {
    window.open(url, '_blank')
  }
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
.toolbar {
  --desktop-page-max-width: 920px;
  width: 100%;
  max-width: 920px;
  margin-inline: auto;
  box-sizing: border-box;
}

.about-container {
  --desktop-page-max-width: 960px;
  padding: 24px 20px 0;
  display: flex;
  flex-direction: column;
  align-items: center;
}

.about-layout {
  width: 100%;
  max-width: 824px;
  display: flex;
  flex-wrap: wrap;
  column-gap: 24px;
  justify-content: center;
  align-items: flex-start;
}

.about-group {
  flex: 1 1 392px;
  max-width: 400px;
  min-width: 0;
}

.toolbar-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--jq-text-heading);
}

.info-card {
  width: 100%;
  max-width: 400px;
  background: var(--jq-surface-card);
  border-radius: 14px;
  box-shadow: 0 2px 12px var(--jq-shadow-card);
  margin-bottom: 14px;
  overflow: hidden;
}

.app-name {
  text-align: center;
  font-size: 20px;
  font-weight: 700;
  color: var(--jq-text-heading);
  padding: 20px 18px 6px;
}

.app-name + .info-row {
  border-top: none;
}

.info-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 18px;
  min-height: 48px;
}

.info-row-action {
  width: 100%;
  appearance: none;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.info-row-action:active {
  background: var(--jq-action-row-pressed);
}

.info-row-action:disabled {
  cursor: default;
}

.info-row-action:focus-visible {
  outline: 2px solid var(--jq-focus-ring);
  outline-offset: -2px;
}

.info-row + .info-row {
  border-top: 1px solid var(--jq-border-divider);
}

.info-label {
  font-size: 15px;
  color: var(--jq-text-label-strong);
  font-weight: 500;
}

.info-value {
  font-size: 14px;
  color: var(--jq-text-secondary);
}

.info-value.update {
  color: var(--jq-action-primary);
  font-weight: 500;
}

.info-value.error {
  color: var(--jq-status-error-text);
}

.update-card {
  border: 1px solid var(--jq-border-update);
}

.update-check-card {
  --update-progress: 0%;
  background: linear-gradient(
    to right,
    var(--jq-surface-update-highlight) var(--update-progress),
    var(--jq-surface-card) var(--update-progress)
  );
  transition: background 180ms ease;
}

.update-progress-row {
  align-items: center;
}

.update-status-value {
  display: inline-flex;
  align-items: baseline;
  gap: 0.25em;
  white-space: nowrap;
}

.update-progress {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  padding: 0 18px 12px;
  color: var(--jq-text-secondary);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.update-progress-size,
.update-progress-speed {
  display: inline-flex;
  align-items: baseline;
  min-width: 0;
}

.update-progress-speed {
  flex: 0 0 auto;
}

.update-error {
  padding: 0 18px 12px;
  color: var(--jq-status-error-text);
  font-size: 13px;
  line-height: 1.5;
}

.release-notes {
  border-top: 1px solid var(--jq-border-divider);
  padding: 12px 18px;
}

.release-notes .note-title {
  padding: 0 0 6px;
}

.update-action {
  width: 100%;
  border: 0;
  border-top: 1px solid var(--jq-border-divider);
  background: transparent;
  color: var(--jq-action-primary);
  font: inherit;
  padding: 13px 18px;
  cursor: pointer;
}

.update-action:disabled {
  color: var(--jq-action-disabled-text);
  cursor: default;
}

.info-action-value {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  min-width: 0;
  margin-left: 12px;
  text-align: right;
}

.diagnostics-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 48px;
  padding: 10px 12px 10px 18px;
}

.icon-action {
  width: 36px;
  height: 36px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 0;
  background: transparent;
  color: var(--jq-text-secondary);
  cursor: pointer;
}

.icon-action ion-icon,
.icon-action ion-spinner {
  width: 20px;
  height: 20px;
}

.icon-action:disabled {
  color: var(--jq-action-disabled-icon);
  cursor: default;
}

.diagnostics-section {
  border-top: 1px solid var(--jq-border-divider);
  padding: 12px 18px;
}

.diagnostics-title {
  margin-bottom: 8px;
  color: var(--jq-text-heading);
  font-size: 13px;
  font-weight: 600;
}

.diagnostics-row {
  display: grid;
  grid-template-columns: minmax(72px, auto) minmax(0, 1fr);
  gap: 12px;
  align-items: baseline;
  padding: 4px 0;
  color: var(--jq-text-secondary);
  font-size: 12px;
}

.diagnostics-row > :last-child {
  min-width: 0;
  text-align: right;
}

.diagnostics-path {
  overflow: hidden;
  font-family: monospace;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.task-diagnostics + .task-diagnostics {
  margin-top: 6px;
}

.diagnostics-failure {
  display: grid;
  grid-template-columns: minmax(72px, 0.45fr) minmax(0, 1fr);
  gap: 12px;
  padding: 4px 0;
  color: var(--jq-status-diagnostic-error);
  font-size: 12px;
}

.failure-title,
.failure-reason {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.failure-reason {
  text-align: right;
}

.diagnostics-clear {
  width: 100%;
  min-height: 44px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  border: 0;
  border-top: 1px solid var(--jq-border-divider);
  background: transparent;
  color: var(--jq-action-primary);
  font: inherit;
  cursor: pointer;
}

.diagnostics-clear ion-icon,
.diagnostics-clear ion-spinner {
  width: 18px;
  height: 18px;
}

.diagnostics-clear:disabled {
  color: var(--jq-action-disabled-text);
  cursor: default;
}

.diagnostics-error {
  border-top: 1px solid var(--jq-border-divider);
  padding: 12px 18px;
  color: var(--jq-status-error-text);
  font-size: 13px;
}

.repo-url {
  font-family: monospace;
  font-size: 13px;
  word-break: break-all;
  text-align: right;
  max-width: 60%;
}

.repo-url a {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--jq-action-repository-link);
  text-decoration: none;
  border-bottom: 1px solid transparent;
  transition:
    color 0.2s ease,
    border-color 0.2s ease;
}

.repo-url a:hover,
.repo-url a:focus-visible,
.repo-url a:active {
  color: var(--jq-action-primary);
  border-bottom-color: var(--jq-action-link-pressed-underline);
}

.repo-icon {
  flex: 0 0 auto;
  font-size: 16px;
}

.card-action {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 18px;
  border-top: 1px solid var(--jq-border-divider);
  font-size: 14px;
  color: var(--jq-action-secondary);
  cursor: pointer;
  user-select: none;
}

.card-action:active {
  background: var(--jq-action-row-pressed);
}

.entry-arrow {
  flex: 0 0 20px;
  width: 20px;
  height: 20px;
  margin-left: 8px;
  font-size: 20px;
  color: var(--jq-text-placeholder);
}

.entry-spinner {
  flex: 0 0 20px;
  width: 20px;
  height: 20px;
  margin-left: 8px;
  color: var(--jq-loading-spinner);
}

.author-note {
  padding: 0;
}

.note-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--jq-text-heading);
  padding: 16px 18px 0;
}

.note-content {
  padding: 10px 18px 18px;
  font-size: 12px;
  color: var(--jq-text-prose);
  line-height: 1.8;
}

.note-content p {
  margin: 0 0 6px;
}

.note-content p:last-child {
  margin-bottom: 0;
}

.note-image {
  width: 470px;
  max-width: 100%;
  aspect-ratio: 1;
}

.home-title {
  text-align: center;
  margin-bottom: 40px;
  transition: transform 0.3s ease-out;
}

.title-text {
  font-size: 34px;
  font-weight: 700;
  color: var(--jq-text-title);
  letter-spacing: 2px;
  transition: transform 0.3s ease-out;
  margin-bottom: 20px;
}

.title-cursor {
  font-size: 32px;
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
</style>
