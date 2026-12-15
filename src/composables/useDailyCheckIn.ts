import { computed, onScopeDispose, ref, shallowRef, watch, type InjectionKey, type Ref } from 'vue'
import { manualOffline } from '@/runtime/onlineCapability'
import { JmcomicService, sanitizeError } from '@/services/JmcomicService'
import type { DailyCheckInReceipt, DailyCheckInStatus } from '@/services/JmcomicTypes'

const dayMs = 86_400_000
// JM 仅返回日号。统一按 UTC+8 切日，不随设备所在时区变化。
const offsetMs = 8 * 3_600_000
const currentDay = () => Math.floor((Date.now() + offsetMs) / dayMs)

export const dailyCheckInKey: InjectionKey<ReturnType<typeof useDailyCheckIn>> =
  Symbol('dailyCheckIn')

/** 由应用根组件持有，侧栏和用户页共用面板、请求与当天回执。 */
export function useDailyCheckIn(uid: Readonly<Ref<string | undefined>>) {
  const isOpen = ref(false)
  const today = ref(currentDay())
  const date = computed(() => new Date(today.value * dayMs))
  const day = computed(() => date.value.getUTCDate())
  const month = computed(() => date.value.getUTCMonth() + 1)
  const year = computed(() => date.value.getUTCFullYear())
  const firstColumn = computed(() => {
    const first = new Date(Date.UTC(year.value, month.value - 1, 1))
    return ((first.getUTCDay() + 6) % 7) + 1
  })
  const status = shallowRef<DailyCheckInStatus | null>(null)
  const receipt = shallowRef<DailyCheckInReceipt | null>(null)
  const busy = ref<'loading' | 'submitting' | null>(null)
  const error = ref('')
  const signedToday = computed(
    () => receipt.value !== null || status.value?.days[day.value - 1]?.signed === true,
  )
  const days = computed(() =>
    (status.value?.days ?? []).map((item, index) => ({
      number: index + 1,
      signed: item.signed === true || (index + 1 === day.value && signedToday.value),
    })),
  )
  const count = computed(() => days.value.filter((item) => item.signed).length)
  let generation = 0
  let midnightTimer: ReturnType<typeof setTimeout> | undefined

  function reset() {
    generation++
    status.value = null
    receipt.value = null
    busy.value = null
    error.value = ''
  }

  // 后台计时器可能被暂停。恢复前台、提交和接收响应时也核对日期。
  function syncDay() {
    const next = currentDay()
    if (next === today.value) return false
    today.value = next
    reset()
    if (isOpen.value) void refresh()
    return true
  }

  function scheduleMidnight() {
    clearTimeout(midnightTimer)
    syncDay()
    if (!uid.value) return
    const nextMidnight = (today.value + 1) * dayMs - offsetMs
    midnightTimer = setTimeout(scheduleMidnight, Math.max(1, nextMidnight - Date.now()))
  }

  watch(
    uid,
    (account) => {
      isOpen.value = false
      reset()
      scheduleMidnight()
      // 账号确认后先同步两个入口，打开面板时由 refresh 复用进行中的查询。
      if (account && !manualOffline.value) void refresh()
    },
    { immediate: true, flush: 'sync' },
  )
  document.addEventListener('visibilitychange', scheduleMidnight)
  onScopeDispose(() => {
    generation++
    clearTimeout(midnightTimer)
    document.removeEventListener('visibilitychange', scheduleMidnight)
  })

  function open() {
    if (!uid.value || isOpen.value) return
    syncDay()
    isOpen.value = true
    void refresh()
  }

  async function refresh() {
    const account = uid.value
    if (!account || syncDay() || busy.value) return
    const request = generation
    busy.value = 'loading'
    error.value = ''
    try {
      const result = await JmcomicService.getDailyCheckInStatus(account)
      if (request !== generation || syncDay()) return
      // 月末换活动时可能短暂返回上月记录，不允许拿错位的日号提交。
      const length = new Date(Date.UTC(year.value, month.value, 0)).getUTCDate()
      if (
        result.dailyId <= 0 ||
        result.days.length !== length ||
        result.days.some((item, index) => Number(item.date) !== index + 1)
      ) {
        throw new Error('签到活动与本月日期不匹配，请稍后刷新')
      }
      const previous = status.value
      if (!previous || result.dailyId !== previous.dailyId) {
        receipt.value = null
      } else if (previous.days[day.value - 1].signed === true) {
        // 同一天内已确认的远端记录也不能被延迟的月历覆盖。
        result.days[day.value - 1].signed = true
      }
      status.value = result
    } catch (cause) {
      if (request === generation && !syncDay()) {
        error.value = sanitizeError(cause, '读取签到记录失败')
      }
    } finally {
      if (request === generation) busy.value = null
    }
  }

  async function submit() {
    const account = uid.value
    if (!account || !isOpen.value || syncDay() || busy.value || manualOffline.value) return
    if (!status.value || signedToday.value || error.value) return
    const request = generation
    busy.value = 'submitting'
    try {
      const result = await JmcomicService.doDailyCheckIn(account, status.value.dailyId)
      if (request === generation && !syncDay()) receipt.value = result
    } catch (cause) {
      // 网络中断时服务端可能已经受理，只提供刷新状态的入口。
      if (request === generation && !syncDay()) {
        error.value = sanitizeError(cause, '未能确认签到结果')
      }
    } finally {
      if (request === generation) busy.value = null
    }
  }

  return {
    isOpen,
    open,
    refresh,
    submit,
    busy,
    error,
    status,
    receipt,
    signedToday,
    days,
    count,
    day,
    month,
    year,
    firstColumn,
  }
}
