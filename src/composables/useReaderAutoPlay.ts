import { nextTick, onDeactivated, onUnmounted, ref, watch, type Ref } from 'vue'
import { getRuntime } from '@/runtime/runtimeContext'
import { sanitizeError, showToast } from '@/services/JmcomicService'
import { persistReaderAutoPlayInterval, SettingsStore } from '@/services/SettingsService'

/** 在漫画、PDF 和 CBZ 阅读页共享自动翻页、连续滚动及按键调速行为。 */
export function useReaderAutoPlay(options: {
  isVertical: Ref<boolean>
  currentIndex: Ref<number>
  totalCount: Ref<number>
  /** 纵向视图持有动画和布局，按带方向的每屏秒数启动连续播放。 */
  startScroll: (seconds: number) => void
  /** 将动画当前位置交回原生滚动，保留图片布局补偿。 */
  cancelScroll: () => void
  goToIndex: (index: number) => void
}) {
  const isPlaying = ref(false)
  const intervalSeconds = ref(SettingsStore.getReaderAutoPlayInterval())
  const speedAdjustmentVersion = ref(0)
  const volumeKeys = getRuntime().services.reader.volumeKeys
  let interactionActive = false
  let timer: ReturnType<typeof setTimeout> | null = null
  let timerStartedAt = 0
  let remainingMs = 0

  function clearScheduledWork() {
    options.cancelScroll()
    if (timer) clearTimeout(timer)
    timer = null
  }

  function syncNativeVolumeInterception(enabled: boolean) {
    if (!volumeKeys.available) return
    volumeKeys.api.setAutoPlayActive(enabled).catch((error) => {
      void showToast(sanitizeError(error, '切换自动播放音量键控制失败'), 'danger')
    })
  }

  function stop() {
    interactionActive = false
    if (!isPlaying.value) return
    isPlaying.value = false
    remainingMs = 0
    clearScheduledWork()
    syncNativeVolumeInterception(false)
  }

  function schedule() {
    if (!isPlaying.value || interactionActive || options.totalCount.value === 0) return
    if (options.isVertical.value) {
      options.startScroll(intervalSeconds.value)
      return
    }
    if (remainingMs <= 0) remainingMs = Math.abs(intervalSeconds.value) * 1000
    timerStartedAt = performance.now()
    timer = setTimeout(() => {
      timer = null
      const nextIndex = options.currentIndex.value + Math.sign(intervalSeconds.value)
      if (nextIndex < 0 || nextIndex >= options.totalCount.value) {
        stop()
        return
      }
      options.goToIndex(nextIndex)
      remainingMs = Math.abs(intervalSeconds.value) * 1000
      schedule()
    }, remainingMs)
  }

  function toggle() {
    if (isPlaying.value) {
      stop()
      return
    }
    if (options.totalCount.value === 0) return
    intervalSeconds.value = SettingsStore.getReaderAutoPlayInterval()
    isPlaying.value = true
    remainingMs = Math.abs(intervalSeconds.value) * 1000
    syncNativeVolumeInterception(true)
    schedule()
  }

  function pauseForInteraction() {
    if (interactionActive) return
    interactionActive = true
    if (timer) {
      remainingMs = Math.max(0, remainingMs - (performance.now() - timerStartedAt))
    }
    clearScheduledWork()
  }

  function resumeAfterInteraction() {
    if (interactionActive) interactionActive = false
    if (isPlaying.value && timer === null) schedule()
  }

  function resumeAfterGeometryChange() {
    if (
      isPlaying.value &&
      options.isVertical.value &&
      !interactionActive
    ) {
      schedule()
    }
  }

  function resetAfterHorizontalPageChange() {
    if (!isPlaying.value || options.isVertical.value) return
    clearScheduledWork()
    remainingMs = Math.abs(intervalSeconds.value) * 1000
    schedule()
  }

  function updateInterval(seconds: number) {
    intervalSeconds.value = seconds
    if (!isPlaying.value) return
    clearScheduledWork()
    remainingMs = Math.abs(seconds) * 1000
    schedule()
  }

  function handleVolumeDirection(direction: 'up' | 'down'): boolean {
    if (!isPlaying.value) return false
    const current = intervalSeconds.value
    const adjustment = Math.max(0.1, Math.abs(current) * 0.1)
    let next: number
    // 音量键始终推动间隔朝对应滚动方向变化，跨过 30 秒边界时切换方向。
    if (direction === 'up' && current < 0) {
      next = Math.min(-0.1, current + adjustment)
    } else if (direction === 'up') {
      const increased = current + adjustment
      next = increased > 30 ? -30 : increased
    } else if (current > 0) {
      next = Math.max(0.1, current - adjustment)
    } else {
      const decreased = current - adjustment
      next = decreased < -30 ? 30 : decreased
    }
    next = Math.round(next * 100) / 100
    updateInterval(next)
    speedAdjustmentVersion.value++
    void persistReaderAutoPlayInterval(next).catch((error) => {
      updateInterval(SettingsStore.getReaderAutoPlayInterval())
      void showToast(sanitizeError(error, '保存自动播放速度失败'), 'danger')
    })
    return true
  }

  function handleDirectionKey(direction: 'ArrowUp' | 'ArrowDown' | 'ArrowLeft' | 'ArrowRight') {
    if (!isPlaying.value) return false
    return handleVolumeDirection(
      direction === 'ArrowUp' || direction === 'ArrowLeft' ? 'up' : 'down',
    )
  }

  function handleSpaceKey(): boolean {
    if (!isPlaying.value) return false
    stop()
    return true
  }

  watch(
    () => options.isVertical.value,
    () => {
      if (!isPlaying.value || interactionActive) return
      clearScheduledWork()
      remainingMs = Math.abs(intervalSeconds.value) * 1000
      // 先取消旧视图的动画，再等新视图挂载后调用其播放接口。
      void nextTick(schedule)
    },
  )

  watch(
    () => options.totalCount.value,
    () => {
      if (
        isPlaying.value &&
        options.isVertical.value &&
        !interactionActive
      ) {
        schedule()
      }
    },
  )

  onDeactivated(stop)
  onUnmounted(stop)

  return {
    isPlaying,
    intervalSeconds,
    speedAdjustmentVersion,
    toggle,
    stop,
    pauseForInteraction,
    resumeAfterInteraction,
    resumeAfterGeometryChange,
    resetAfterHorizontalPageChange,
    updateInterval,
    handleVolumeDirection,
    handleDirectionKey,
    handleSpaceKey,
  }
}
