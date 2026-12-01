import { computed, onActivated, onMounted, ref } from 'vue'
import { sanitizeError, showToast } from '@/services/JmcomicService'
import { getPendingReaderSettingSave } from '@/services/ReaderSettingPersistence'
import { initSettings, persistReaderWidthPercent, SettingsStore } from '@/services/SettingsService'

/** 页面内预览显示宽度，确认后保存到阅读器设置。 */
export function useReaderWidth() {
  const committedWidth = ref(SettingsStore.getReaderWidthPercent())
  const widthPreview = ref<number | null>(null)
  const readerWidthPercent = computed(() => widthPreview.value ?? committedWidth.value)

  async function syncReaderWidth() {
    await initSettings()
    await getPendingReaderSettingSave('widthPercent')
    committedWidth.value = SettingsStore.getReaderWidthPercent()
  }

  onMounted(syncReaderWidth)
  onActivated(() => {
    widthPreview.value = null
    committedWidth.value = SettingsStore.getReaderWidthPercent()
    return syncReaderWidth()
  })

  async function saveReaderWidth(value: number | null) {
    committedWidth.value = value
    widthPreview.value = null
    try {
      await persistReaderWidthPercent(value)
    } catch (error) {
      committedWidth.value = SettingsStore.getReaderWidthPercent()
      await showToast(sanitizeError(error, '保存显示宽度失败'), 'danger')
    }
  }

  return { readerWidthPercent, widthPreview, saveReaderWidth }
}
