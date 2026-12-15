import { effectScope, ref, type EffectScope } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest'
import { useDailyCheckIn } from '@/composables/useDailyCheckIn'
import type { DailyCheckInReceipt, DailyCheckInStatus } from '@/services/JmcomicTypes'

const api = vi.hoisted(() => ({
  getDailyCheckInStatus: vi.fn(),
  doDailyCheckIn: vi.fn(),
}))
vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: api,
  sanitizeError: (error: Error) => error.message,
}))

function calendar(dailyId = 75, signed = [1, 7]): DailyCheckInStatus {
  return {
    dailyId,
    eventName: '12月 圣诞月',
    days: Array.from({ length: 31 }, (_, index) => ({
      date: String(index + 1).padStart(2, '0'),
      signed: signed.includes(index + 1) ? true : index < 13 ? false : null,
    })),
  }
}

describe('每日签到', () => {
  const uid = ref<string>()
  let scope: EffectScope
  let panel: ReturnType<typeof useDailyCheckIn>

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] })
    vi.setSystemTime(new Date('2026-12-14T00:00:00+08:00'))
    api.getDailyCheckInStatus.mockReset().mockImplementation(async () => calendar())
    api.doDailyCheckIn.mockReset().mockResolvedValue({ coin: 70, exp: 70 })
    uid.value = 'alice'
    scope = effectScope()
    panel = scope.run(() => useDailyCheckIn(uid))!
  })

  afterEach(() => {
    scope.stop()
    vi.useRealTimers()
  })

  test('打开时才查询，按自然月排版并按已签日期累计', async () => {
    expect(api.getDailyCheckInStatus).not.toHaveBeenCalled()
    panel.open()
    await flushPromises()
    expect(api.getDailyCheckInStatus).toHaveBeenCalledWith('alice')
    expect(panel.firstColumn.value).toBe(2)
    expect(panel.day.value).toBe(14)
    expect(panel.signedToday.value).toBe(false)
    expect(panel.count.value).toBe(2)
    expect(panel.days.value[13]).toEqual({ number: 14, signed: false })
  })

  test('连点和提交中重开不会重发，延迟的月历不能撤销成功回执', async () => {
    panel.open()
    await flushPromises()
    const first = panel.submit()
    void panel.submit()
    panel.isOpen.value = false
    panel.open()
    expect(api.getDailyCheckInStatus).toHaveBeenCalledOnce()
    await first
    expect(api.doDailyCheckIn).toHaveBeenCalledWith('alice', 75)
    expect(panel.count.value).toBe(3)
    await panel.refresh()
    expect(panel.receipt.value).toEqual({ coin: 70, exp: 70 })
    expect(panel.days.value[13].signed).toBe(true)
    expect(panel.count.value).toBe(3)
    await panel.submit()
    expect(api.doDailyCheckIn).toHaveBeenCalledOnce()

    api.getDailyCheckInStatus.mockResolvedValueOnce(calendar(76))
    await panel.refresh()
    expect(panel.signedToday.value).toBe(false)
    expect(panel.receipt.value).toBeNull()
  })

  test('成功后刷新失败不会丢掉回执或开放重复提交', async () => {
    panel.open()
    await flushPromises()
    await panel.submit()
    api.getDailyCheckInStatus.mockRejectedValueOnce(new Error('网络中断'))
    panel.isOpen.value = false
    panel.open()
    await flushPromises()
    expect(panel.error.value).toContain('网络中断')
    expect(panel.receipt.value).toEqual({ coin: 70, exp: 70 })
    expect(panel.signedToday.value).toBe(true)
    await panel.submit()
    expect(api.doDailyCheckIn).toHaveBeenCalledOnce()
  })

  test('账号切换使旧回执失效，登出后不能打开或提交', async () => {
    let finish!: (value: DailyCheckInReceipt) => void
    api.doDailyCheckIn.mockReturnValueOnce(
      new Promise<DailyCheckInReceipt>((resolve) => {
        finish = resolve
      }),
    )
    panel.open()
    await flushPromises()
    const pending = panel.submit()
    uid.value = 'bob'
    expect(panel.isOpen.value).toBe(false)
    panel.open()
    await flushPromises()
    finish({ coin: 70, exp: 70 })
    await pending
    expect(api.getDailyCheckInStatus).toHaveBeenLastCalledWith('bob')
    expect(panel.signedToday.value).toBe(false)
    expect(panel.receipt.value).toBeNull()
    uid.value = undefined
    panel.open()
    await panel.submit()
    expect(panel.isOpen.value).toBe(false)
    expect(panel.status.value).toBeNull()
    expect(api.doDailyCheckIn).toHaveBeenCalledOnce()
  })

  test('提交失败后先刷新状态，已签不重复提交，未知奖励保留为空', async () => {
    panel.open()
    await flushPromises()
    api.doDailyCheckIn.mockRejectedValueOnce(new Error('连接中断'))
    await panel.submit()
    await panel.submit()
    expect(panel.error.value).toContain('连接中断')
    expect(api.doDailyCheckIn).toHaveBeenCalledOnce()
    api.getDailyCheckInStatus.mockResolvedValueOnce(calendar(75, [14]))
    await panel.refresh()
    await panel.submit()
    expect(panel.signedToday.value).toBe(true)
    expect(panel.receipt.value).toBeNull()
    expect(api.doDailyCheckIn).toHaveBeenCalledOnce()
  })

  test('UTC+8 零点刷新，前一天不带奖励的成功记录不延续到次日', async () => {
    vi.setSystemTime(new Date('2026-12-14T23:59:59+08:00'))
    document.dispatchEvent(new Event('visibilitychange'))
    api.doDailyCheckIn.mockResolvedValueOnce({ coin: null, exp: null })
    panel.open()
    await flushPromises()
    await panel.submit()
    expect(panel.signedToday.value).toBe(true)
    expect(panel.receipt.value).toEqual({ coin: null, exp: null })
    api.getDailyCheckInStatus.mockResolvedValueOnce(calendar(75, [1, 7, 14]))
    await vi.advanceTimersByTimeAsync(1000)
    expect(panel.day.value).toBe(15)
    expect(panel.signedToday.value).toBe(false)
    expect(panel.count.value).toBe(3)
    expect(panel.receipt.value).toBeNull()
    expect(api.getDailyCheckInStatus).toHaveBeenCalledTimes(2)
  })

  test('跨月拿到不匹配的记录时只允许刷新', async () => {
    vi.setSystemTime(new Date('2027-02-01T00:00:00+08:00'))
    panel.open()
    await flushPromises()
    expect(panel.error.value).toContain('日期不匹配')
    await panel.submit()
    expect(api.doDailyCheckIn).not.toHaveBeenCalled()
  })
})
