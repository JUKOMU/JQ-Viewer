<template>
  <Teleport to="body">
    <div v-if="modelValue" class="sheet-backdrop" @click.self="close">
      <div class="sheet-panel">
        <!-- 头部 -->
        <div class="sheet-header">
          <span class="sheet-title">导出</span>
          <button class="sheet-close" aria-label="关闭" @click="close">&times;</button>
        </div>

        <div class="sheet-body">
          <div class="format-tabs" role="tablist" aria-label="导出格式">
            <button
              v-for="format in exportFormats"
              :key="format"
              type="button"
              role="tab"
              :aria-selected="selectedFormat === format"
              :class="{ active: selectedFormat === format }"
              @click="selectFormat(format)"
            >
              {{ format.toUpperCase() }}
            </button>
          </div>

          <!-- 导出设置（可展开） -->
          <div class="section">
            <button class="expand-header" @click="showSettings = !showSettings">
              <span class="expand-arrow" :class="{ open: showSettings }">&#9654;</span>
              <span class="section-label">导出设置</span>
            </button>
            <div v-if="showSettings" class="settings-panel">
              <div class="setting-item">
                <span class="setting-label">导出位置</span>
                <div class="setting-row">
                  <input
                    class="text-input-sm"
                    type="text"
                    :value="exportPath"
                    @change="onExportPathChange"
                  />
                  <button class="mini-btn" @click="onBrowseFolder">浏览</button>
                </div>
              </div>
              <div class="setting-item">
                <span class="setting-label">目录模板</span>
                <input
                  class="text-input-sm full"
                  type="text"
                  :value="dirTemplate"
                  @change="onDirTemplateChange"
                />
              </div>
              <div class="setting-item">
                <span class="setting-label">名称模板</span>
                <input
                  class="text-input-sm full"
                  type="text"
                  :value="nameTemplate"
                  @change="onNameTemplateChange"
                />
              </div>
            </div>
          </div>

          <!-- 导出模式（多章节时显示） -->
          <fieldset v-if="chapters.length > 1 && allowMerge !== false" class="section mode-section">
            <legend class="section-label">导出模式</legend>
            <div class="quality-row">
              <label class="radio-label" :class="{ active: mode === 'chapter' }">
                <input
                  type="radio"
                  name="export-mode"
                  value="chapter"
                  :checked="mode === 'chapter'"
                  @change="mode = 'chapter'"
                />
                <span>每章一个 {{ formatLabel }}</span>
              </label>
              <label
                class="radio-label"
                :class="{ active: mode === 'merged', disabled: !canMerge }"
              >
                <input
                  type="radio"
                  name="export-mode"
                  value="merged"
                  :checked="mode === 'merged'"
                  :disabled="!canMerge"
                  @change="mode = 'merged'"
                />
                <span>合并为一个 {{ formatLabel }}</span>
              </label>
            </div>
            <p v-if="mode === 'merged'" class="mode-hint">
              按章节序号合并，使用模板 {chapterRange} 文件名会显示选择范围
            </p>
            <p v-else-if="!canMerge" class="mode-hint">合并导出至少需要选择两个章节</p>
          </fieldset>

          <!-- 章节选择（多章节时显示） -->
          <div v-if="chapters.length > 1" class="section">
            <div class="section-header">
              <span class="section-label"
                >选择章节（{{ selectedIds.size }}/{{ chapters.length }}）</span
              >
              <button class="toggle-all-btn" @click="toggleAll">
                {{ selectedIds.size === chapters.length ? '取消全选' : '全选' }}
              </button>
            </div>
            <div class="chapter-list">
              <label v-for="ch in orderedChapters" :key="ch.taskId" class="chapter-row">
                <input
                  type="checkbox"
                  class="chapter-check"
                  :checked="selectedIds.has(ch.taskId)"
                  @change="toggleChapter(ch.taskId)"
                />
                <span class="chapter-info">
                  <span class="chapter-name">{{ ch.chapterId }}</span>
                  <span class="chapter-meta"
                    >{{ chapterOrderLabel(ch) }} · {{ ch.totalPages }}页</span
                  >
                </span>
              </label>
            </div>
          </div>

          <!-- 保存路径（可编辑） -->
          <div class="section">
            <span class="section-label">保存路径</span>
            <textarea class="path-input" :value="editedPath" rows="4" @input="onPathInput" />
            <div class="template-tags">
              <span class="tag-hint">点击复制变量值：</span>
              <button v-for="v in templateVars" :key="v" class="tag-btn" @click="copyTag(v)">
                {{ v }}
              </button>
            </div>
            <div class="template-tags" style="margin-top: 2px">
              <span class="tag-hint">条件语法（点击复制）：</span>
              <button
                v-for="v in tagConditionVars"
                :key="v"
                class="tag-btn tag-cond"
                @click="copyTagSyntax(v)"
              >
                {{ v }}
              </button>
            </div>
          </div>

          <!-- 分卷导出 -->
          <div class="section">
            <div class="section-header">
              <span class="section-label">分卷导出</span>
              <IonToggle
                :checked="splitEnabled"
                color="jq-control"
                @ion-change="splitEnabled = $event.detail.checked"
              />
            </div>
            <div v-if="splitEnabled" class="split-row">
              <span class="split-hint">每卷最多</span>
              <input
                class="num-input-sm"
                type="number"
                :value="splitPages"
                min="10"
                max="999"
                step="10"
                @change="onSplitPagesChange"
              />
              <span class="split-hint">页</span>
            </div>
          </div>

          <div v-if="supportsSourceCleanup" class="section">
            <div class="section-header">
              <div class="setting-copy">
                <span class="section-label">导出完成后删除原下载文件</span>
                <span class="setting-hint">仅在导出全部成功后删除原下载图片</span>
              </div>
              <IonToggle
                :checked="deleteSourceAfterExport"
                color="jq-control"
                @ion-change="onDeleteSourceChange"
              />
            </div>
            <div v-if="deleteSourceAfterExport" class="section-header nested-setting">
              <div class="setting-copy">
                <span class="section-label">保留在下载列表</span>
                <span class="setting-hint">否则只能从导出中查看</span>
              </div>
              <IonToggle
                :checked="retainDownloadEntry"
                color="jq-control"
                @ion-change="retainDownloadEntry = $event.detail.checked"
              />
            </div>
          </div>

          <!-- 图片质量 -->
          <div v-if="selectedFormat === 'pdf'" class="section">
            <span class="section-label">图片质量</span>
            <div class="quality-row">
              <label class="radio-label" :class="{ active: useOriginal }">
                <input
                  type="radio"
                  name="quality"
                  :checked="useOriginal"
                  @change="useOriginal = true"
                />
                <span>原图</span>
              </label>
              <label class="radio-label" :class="{ active: !useOriginal }">
                <input
                  type="radio"
                  name="quality"
                  :checked="!useOriginal"
                  @change="useOriginal = false"
                />
                <span>压缩</span>
              </label>
            </div>
          </div>

          <!-- 压缩比（选中压缩时显示） -->
          <div v-if="selectedFormat === 'pdf' && !useOriginal" class="section">
            <span class="section-label">压缩比: {{ compressionRatio.toFixed(2) }}</span>
            <IonRange
              class="ratio-slider"
              :min="0.1"
              :max="1.0"
              :step="0.05"
              :value="compressionRatio"
              color="jq-control"
              @ion-change="onRatioChange"
            />
            <div class="ratio-hint">
              图片长宽缩放至原始的 {{ (compressionRatio * 100).toFixed(0) }}%
            </div>
          </div>
        </div>

        <!-- 底部按钮 -->
        <div class="sheet-footer">
          <button class="btn-cancel" @click="close">取消</button>
          <button class="btn-confirm" :disabled="selectedIds.size === 0" @click="onConfirm">
            {{ mode === 'merged' ? '合并导出' : '导出'
            }}{{ selectedIds.size > 0 ? ` (${selectedIds.size})` : '' }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { IonRange, IonToggle, useBackButton } from '@ionic/vue'
import type { DownloadTask, ExportFormat, ExportMode } from '@/services/JmcomicTypes'
import { ExportService } from '@/services/ExportService'
import { JmcomicService, showToast } from '@/services/JmcomicService'

defineOptions({ name: 'ExportBottomSheet' })

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    chapters: DownloadTask[]
    allowMerge?: boolean
  }>(),
  { allowMerge: true },
)

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  confirm: [
    payload: {
      selectedChapters: DownloadTask[]
      format: ExportFormat
      mode: ExportMode
      useOriginal: boolean
      compressionRatio: number
      editedPath: string
      splitPages: number
      deleteSourceAfterExport: boolean
      retainDownloadEntry: boolean
    },
  ]
}>()

// ---- 模板变量 ----
const templateVars = ExportService.TEMPLATE_VAR_KEYS
const tagConditionVars = ['{tag=标签名}', '{tag=标签A|标签B}', '{tag=标签A&标签B}']
const exportFormats: ExportFormat[] = ['pdf', 'zip', 'cbz']

// 当前选中章节的实际值（用于复制）
const orderedChapters = computed(() => ExportService.normalizeExportChapters(props.chapters))
const selectedChapters = computed(() =>
  orderedChapters.value.filter((chapter) => selectedIds.value.has(chapter.taskId)),
)
const firstSelectedChapter = computed(() => selectedChapters.value[0] ?? orderedChapters.value[0])

const currentTemplateData = computed(() => {
  const chapter = firstSelectedChapter.value
  if (!chapter) return null
  if (mode.value === 'merged' && selectedChapters.value.length >= 2) {
    return ExportService.buildMergedTemplateData(selectedChapters.value)
  }
  return ExportService.buildTemplateData(chapter)
})

function chapterOrderLabel(ch: DownloadTask): string {
  const order = ch.chapterSortOrder
  if (order && order > 0) return `第${order}话`
  return ch.chapterTitle || ''
}

const templateValueMap = computed(() => {
  const data = currentTemplateData.value
  if (!data) return {} as Record<string, string>
  const map: Record<string, string> = {}
  for (const v of ExportService.TEMPLATE_VAR_DEFS) {
    map[v.key] = v.render(data)
  }
  return map
})

// ---- 设置（双向绑定到 ExportService） ----
const showSettings = ref(false)
const exportFolder = ref(ExportService.getExportFolder())
const exportPath = ref(ExportService.getExportPath())
const dirTemplate = ref(ExportService.getDirTemplate())
const nameTemplate = ref(ExportService.getNameTemplate())

// ---- 导出选项 ----
const selectedIds = ref(new Set<string>())
const selectedFormat = ref<ExportFormat>(ExportService.getLastFormat())
const formatLabel = computed(() => selectedFormat.value.toUpperCase())
const mode = ref<ExportMode>('chapter')
const canMerge = computed(() => selectedIds.value.size >= 2)
const useOriginal = ref(true)
const compressionRatio = ref(0.5)
const editedPath = ref('')
const pathEdited = ref(false)
const splitEnabled = ref(false)
const splitPages = ref(100)
const deleteSourceAfterExport = ref(false)
const retainDownloadEntry = ref(false)
const supportsSourceCleanup = computed(() => selectedFormat.value !== 'zip')

// ---- 根据模板 + 当前设置生成路径 ----
const templatePath = computed(() => {
  // 显式引用设置 refs 确保响应式联动
  const base = exportPath.value
  const dirTpl = dirTemplate.value
  const nameTpl = nameTemplate.value

  const data = currentTemplateData.value
  if (!data) return ExportService.previewPath(selectedFormat.value)

  return ExportService.buildTemplatePath(base, dirTpl, nameTpl, data, selectedFormat.value)
})

// 用户手动编辑保存路径后，模板更新只在下次打开面板时回填。
watch(templatePath, (path) => {
  if (props.modelValue && !pathEdited.value) editedPath.value = path
})

// ---- 系统返回键关闭面板（优先级 10 > 默认 0，拦截路由返回） ----
useBackButton(10, (processNextHandler) => {
  if (props.modelValue) {
    emit('update:modelValue', false)
  } else {
    processNextHandler()
  }
})

// 面板打开时初始化状态
watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      selectedIds.value = new Set(props.chapters.map((c) => c.taskId))
      selectedFormat.value = ExportService.getLastFormat()
      mode.value = 'chapter'
      useOriginal.value = true
      compressionRatio.value = 0.5
      splitEnabled.value = false
      splitPages.value = 100
      deleteSourceAfterExport.value = false
      retainDownloadEntry.value = false
      showSettings.value = false
      exportFolder.value = ExportService.getExportFolder()
      exportPath.value = ExportService.getExportPath()
      dirTemplate.value = ExportService.getDirTemplate()
      nameTemplate.value = ExportService.getNameTemplate()
      pathEdited.value = false
      editedPath.value = templatePath.value
    }
  },
)

// ---- 设置变更 ----
function onExportPathChange(e: Event) {
  const val = (e.target as HTMLInputElement).value.trim()
  exportPath.value = val
  ExportService.setExportPath(val)
}

async function selectFormat(format: ExportFormat) {
  if (selectedFormat.value === format) return
  const previous = selectedFormat.value
  selectedFormat.value = format
  if (format === 'zip') {
    deleteSourceAfterExport.value = false
    retainDownloadEntry.value = false
  }
  if (format !== 'pdf') {
    useOriginal.value = true
    compressionRatio.value = 1
  }
  try {
    await ExportService.setLastFormat(format)
  } catch {
    selectedFormat.value = previous
    await showToast('保存导出格式失败', 'danger')
  }
}

async function onDirTemplateChange(e: Event) {
  const val = (e.target as HTMLInputElement).value.trim()
  const previous = dirTemplate.value
  dirTemplate.value = val
  try {
    await ExportService.setDirTemplate(val)
  } catch {
    dirTemplate.value = previous
    await showToast('保存目录模板失败', 'danger')
  }
}

async function onNameTemplateChange(e: Event) {
  const val = (e.target as HTMLInputElement).value.trim()
  const previous = nameTemplate.value
  nameTemplate.value = val
  try {
    await ExportService.setNameTemplate(val)
  } catch {
    nameTemplate.value = previous
    await showToast('保存名称模板失败', 'danger')
  }
}

async function onBrowseFolder() {
  try {
    const result = await JmcomicService.pickFolder('export')
    if (result) {
      const path = result.displayPath.replace(/[\\/]+$/, '') + '/'
      const selection = { folderRef: result.ref, displayPath: path }
      await ExportService.setExportFolder(selection)
      if (pathEdited.value) {
        const previousRoot =
          (exportFolder.value?.displayPath ?? exportPath.value)
            .replace(/\\/g, '/')
            .replace(/\/+$/, '') + '/'
        const edited = editedPath.value.replace(/\\/g, '/')
        if (edited.startsWith(previousRoot)) {
          editedPath.value = path + edited.slice(previousRoot.length)
        } else {
          // 旧目录之外的输入没有可迁移的相对路径，重新按所选目录生成。
          pathEdited.value = false
        }
      }
      exportFolder.value = selection
      exportPath.value = path
      if (!pathEdited.value) editedPath.value = templatePath.value
    }
  } catch {
    await showToast('选择导出文件夹失败', 'danger')
  }
}

// ---- 路径编辑 ----
function onPathInput(e: Event) {
  pathEdited.value = true
  editedPath.value = (e.target as HTMLTextAreaElement).value
}

function onDeleteSourceChange(e: CustomEvent) {
  deleteSourceAfterExport.value = e.detail.checked
  if (!deleteSourceAfterExport.value) retainDownloadEntry.value = false
}

async function copyTag(tag: string) {
  const value = templateValueMap.value[tag] ?? tag
  try {
    await navigator.clipboard.writeText(value)
    await showToast(`已复制 ${tag} → ${value}`, 'success', 1500)
  } catch {
    /* fallback */
  }
}

async function copyTagSyntax(syntax: string) {
  try {
    await navigator.clipboard.writeText(syntax)
    await showToast(`已复制语法: ${syntax}`, 'success', 1500)
  } catch {
    /* fallback */
  }
}

// ---- 章节选择 ----
function toggleChapter(taskId: string) {
  const next = new Set(selectedIds.value)
  if (next.has(taskId)) {
    next.delete(taskId)
  } else {
    next.add(taskId)
  }
  selectedIds.value = next
  if (next.size < 2) mode.value = 'chapter'
}

function toggleAll() {
  if (selectedIds.value.size === props.chapters.length) {
    selectedIds.value = new Set()
    mode.value = 'chapter'
  } else {
    selectedIds.value = new Set(props.chapters.map((c) => c.taskId))
  }
}

// ---- 分卷 ----
function onSplitPagesChange(e: Event) {
  const val = parseInt((e.target as HTMLInputElement).value, 10)
  if (Number.isFinite(val)) {
    splitPages.value = Math.max(10, Math.min(999, val))
  }
}

// ---- 压缩比 ----
function onRatioChange(e: CustomEvent) {
  compressionRatio.value = Number(e.detail.value)
}

// ---- 操作 ----
function close() {
  emit('update:modelValue', false)
}

async function onConfirm() {
  const selected = selectedChapters.value
  if (selected.length === 0) return
  if (mode.value === 'merged' && selected.length < 2) return
  if (!exportFolder.value) {
    showSettings.value = true
    await showToast('尚未选择导出目录，请点击「浏览」选择文件夹。')
    return
  }

  emit('confirm', {
    selectedChapters: selected,
    format: selectedFormat.value,
    mode: mode.value,
    useOriginal: useOriginal.value,
    compressionRatio: compressionRatio.value,
    editedPath: editedPath.value,
    splitPages: splitEnabled.value ? splitPages.value : 0,
    deleteSourceAfterExport: supportsSourceCleanup.value && deleteSourceAfterExport.value,
    retainDownloadEntry:
      supportsSourceCleanup.value && deleteSourceAfterExport.value && retainDownloadEntry.value,
  })
}
</script>

<style scoped>
.sheet-backdrop {
  position: fixed;
  inset: 0;
  z-index: 100;
  background: var(--jq-backdrop-sheet);
  backdrop-filter: blur(2px);
  display: flex;
  align-items: flex-end;
  justify-content: center;
}

.sheet-panel {
  width: 100%;
  max-width: 480px;
  max-height: min(85vh, 720px);
  display: flex;
  flex-direction: column;
  background: linear-gradient(180deg, var(--jq-surface-sheet) 0%, var(--jq-surface-sheet-gradient-end) 100%);
  border-radius: 20px 20px 0 0;
  box-shadow: 0 -8px 36px var(--jq-shadow-sheet);
  padding-bottom: var(--ion-safe-area-bottom);
  animation: slideUp 0.25s ease-out;
}

@media (min-width: 1264px) {
  .sheet-panel {
    max-width: min(960px, calc(100% - clamp(150px, 15cqw, 300px) - 24px));
  }
}

@keyframes slideUp {
  from {
    transform: translateY(100%);
  }
  to {
    transform: translateY(0);
  }
}

/* 头部 */
.sheet-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 18px 10px;
  flex-shrink: 0;
}

.sheet-title {
  font-size: 17px;
  font-weight: 600;
  color: var(--jq-text-heading);
}

.format-tabs {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 6px;
  margin-bottom: 16px;
  padding: 3px;
  border-radius: 8px;
  background: var(--jq-surface-segment-track);
}

.format-tabs button {
  min-height: 34px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--jq-action-label);
  font-size: 12px;
  font-weight: 600;
}

.format-tabs button.active {
  background: var(--jq-surface-content);
  color: var(--jq-control-segment-selected-text);
  box-shadow: 0 1px 4px var(--jq-shadow-toolbar);
}

.format-tabs button:focus-visible {
  outline: 2px solid var(--jq-focus-ring-emphasis);
  outline-offset: 1px;
}

.sheet-close {
  width: 28px;
  height: 28px;
  border: 0;
  background: transparent;
  font-size: 22px;
  color: var(--jq-text-muted);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
}

.sheet-close:active {
  background: var(--jq-action-close-pressed);
}

/* 正文 */
.sheet-body {
  flex: 1;
  overflow-y: auto;
  padding: 0 18px;
}

.section {
  margin-bottom: 16px;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}

.section-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--jq-text-muted);
  text-transform: uppercase;
  letter-spacing: 0.5px;
}

.mode-section {
  min-width: 0;
  padding: 0;
  border: 0;
}

.mode-section .section-label {
  padding: 0;
}

.mode-hint {
  margin: 6px 2px 0;
  color: var(--jq-text-label);
  font-size: 11px;
  line-height: 1.4;
}

/* 可展开设置 */
.expand-header {
  display: flex;
  align-items: center;
  gap: 6px;
  border: 0;
  background: transparent;
  cursor: pointer;
  padding: 4px 0;
  width: 100%;
}

.expand-arrow {
  font-size: 10px;
  color: var(--jq-text-muted);
  transition: transform 0.2s;
}

.expand-arrow.open {
  transform: rotate(90deg);
}

.settings-panel {
  margin-top: 8px;
  padding: 10px 12px;
  background: var(--jq-surface-inset-light);
  border: 1px solid var(--jq-border-inset);
  border-radius: 10px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.setting-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.setting-label {
  font-size: 11px;
  font-weight: 600;
  color: var(--jq-text-label);
}

.setting-row {
  display: flex;
  gap: 6px;
}

.text-input-sm {
  flex: 1;
  min-width: 0;
  height: 30px;
  border: 1px solid var(--jq-border-control);
  border-radius: 6px;
  padding: 0 8px;
  font-size: 12px;
  font-family: monospace;
  color: var(--jq-text-field);
  background: var(--jq-surface-control);
  outline: none;
}

.text-input-sm:focus {
  border-color: var(--jq-focus-ring-control);
}

.text-input-sm.full {
  width: 100%;
  flex: none;
}

.mini-btn {
  height: 30px;
  padding: 0 10px;
  border: 1px solid var(--jq-border-control);
  border-radius: 6px;
  background: var(--jq-surface-control);
  color: var(--jq-action-label);
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
  flex-shrink: 0;
}

.mini-btn:active {
  background: var(--jq-action-neutral-bg);
}

/* 路径输入 */
.path-input {
  width: 100%;
  min-height: 52px;
  padding: 8px 10px;
  border: 1px solid var(--jq-border-inset);
  border-radius: 10px;
  font-size: 12px;
  font-family: monospace;
  color: var(--jq-text-field);
  background: var(--jq-surface-inset);
  outline: none;
  resize: vertical;
  line-height: 1.5;
  word-break: break-all;
}

.path-input:focus {
  border-color: var(--jq-focus-ring-control);
}

/* 模板标签 */
.template-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  margin-top: 6px;
}

.tag-hint {
  font-size: 11px;
  color: var(--jq-text-muted);
  margin-right: 2px;
}

.tag-btn {
  padding: 2px 8px;
  border: 1px solid var(--jq-border-inset);
  border-radius: 999px;
  background: var(--jq-surface-tag);
  color: var(--jq-text-tag);
  font-size: 11px;
  font-family: monospace;
  cursor: pointer;
  transition: background 0.15s;
}

.tag-btn:active {
  background: var(--jq-action-tinted-pressed);
}

.tag-btn.tag-cond {
  background: var(--jq-template-condition-bg);
  color: var(--jq-template-condition-text);
  font-style: italic;
}

.tag-btn.tag-cond:active {
  background: var(--jq-template-condition-pressed);
}

/* 章节列表 */
.chapter-list {
  max-height: 180px;
  overflow-y: auto;
  border: 1px solid var(--jq-border-inset);
  border-radius: 10px;
  background: var(--jq-surface-inset-light);
}

.chapter-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  cursor: pointer;
  user-select: none;
}

.chapter-row:not(:last-child) {
  border-bottom: 1px solid var(--jq-border-divider);
}

.chapter-row:active {
  background: var(--jq-surface-inset);
}

.chapter-check {
  accent-color: var(--jq-control-checkbox-accent);
  width: 18px;
  height: 18px;
  flex-shrink: 0;
}

.chapter-info {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}

.chapter-name {
  font-size: 14px;
  color: var(--jq-text-heading);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chapter-meta {
  font-size: 11px;
  color: var(--jq-text-muted);
  font-family: monospace;
}

.toggle-all-btn {
  font-size: 12px;
  border: 0;
  background: transparent;
  color: var(--jq-action-secondary);
  cursor: pointer;
  padding: 2px 6px;
  border-radius: 4px;
}

.toggle-all-btn:active {
  background: var(--jq-action-item-pressed-bg);
}

/* 分卷 */
.split-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.split-hint {
  font-size: 13px;
  color: var(--jq-text-label);
}

.setting-copy {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.setting-hint {
  color: var(--jq-text-export-setting-hint);
  font-size: 11px;
}

.nested-setting {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--jq-border-setting-nested);
}

.num-input-sm {
  width: 56px;
  height: 28px;
  border: 1px solid var(--jq-border-control);
  border-radius: 6px;
  text-align: center;
  font-size: 13px;
  color: var(--jq-text-field);
  background: var(--jq-surface-control);
  outline: none;
}

.num-input-sm:focus {
  border-color: var(--jq-focus-ring-control);
}

/* 质量选择 */
.quality-row {
  margin-top: 5px;
  display: flex;
  gap: 10px;
}

.radio-label {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  padding: 10px 14px;
  border: 1px solid var(--jq-border-control);
  border-radius: 10px;
  font-size: 14px;
  color: var(--jq-text-label-strong);
  cursor: pointer;
  background: var(--jq-surface-inset-light);
  transition:
    border-color 0.15s,
    background 0.15s;
}

.radio-label.active {
  border-color: var(--jq-border-accent);
  background: var(--jq-control-selected-tinted-bg);
}

.radio-label.disabled {
  cursor: default;
  opacity: 0.5;
}

.radio-label input {
  accent-color: var(--jq-control-checkbox-accent);
}

/* 压缩比滑块 */
.ratio-slider {
  --bar-background: var(--jq-control-range-track);
  --bar-background-active: var(--jq-control-range-fill);
  --knob-background: var(--jq-control-range-fill);
  --knob-size: 18px;
  --height: 4px;
  padding: 0;
}

.ratio-hint {
  font-size: 11px;
  color: var(--jq-text-muted);
  margin-top: 2px;
}

/* 底部按钮 */
.sheet-footer {
  display: flex;
  gap: 10px;
  padding: 12px 18px 0;
  flex-shrink: 0;
}

.btn-cancel,
.btn-confirm {
  flex: 1;
  height: 42px;
  border: 0;
  border-radius: 10px;
  font-size: 15px;
  font-weight: 500;
  cursor: pointer;
  transition: opacity 0.15s;
}

.btn-cancel {
  background: var(--jq-action-neutral-bg);
  color: var(--jq-action-label);
}

.btn-cancel:active {
  opacity: 0.7;
}

.btn-confirm {
  background: linear-gradient(135deg, var(--jq-action-secondary), var(--jq-action-primary));
  color: var(--jq-action-primary-text);
}

.btn-confirm:active {
  opacity: 0.85;
}

.btn-confirm:disabled {
  opacity: 0.4;
  pointer-events: none;
}
</style>
