import { effectScope, ref, type EffectScope } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest'
import DailyCheckInEntry from '@/components/account/DailyCheckInEntry.vue'
import { dailyCheckInKey, useDailyCheckIn } from '@/composables/useDailyCheckIn'
import { manualOffline } from '@/runtime/onlineCapability'
import type { DailyCheckInReceipt, DailyCheckInStatus } from '@/services/JmcomicTypes'

const api = vi.hoisted(() => ({
  getDailyCheckInStatus: vi.fn(),
  doDailyCheckIn: vi.fn(),
}))
vi.mock('@/services/JmcomicService', () => ({
  JmcomicService: api,
  sanitizeError: (error: Error) => error.message,
}))
vi.mock('@ionic/vue', () => ({ IonIcon: 'ion-icon', IonSpinner: 'ion-spinner' }))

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

  // 在用例内启动登录查询，避免 beforeEach 返回时模拟请求已经完成。
  function createPanel() {
    return scope.run(() => useDailyCheckIn(uid))!
  }

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] })
    vi.setSystemTime(new Date('2026-12-14T00:00:00+08:00'))
    api.getDailyCheckInStatus.mockReset().mockImplementation(async () => calendar())
    api.doDailyCheckIn.mockReset().mockResolvedValue({ coin: 70, exp: 70 })
    uid.value = 'alice'
    scope = effectScope()
  })

  afterEach(() => {
    scope.stop()
    manualOffline.value = false
    vi.useRealTimers()
  })

  test('已登录时主动查询一次，面板保持关闭，按自然月排版并累计已签日期', async () => {
    const panel = createPanel()
    expect(panel.busy.value).toBe('loading')
    await flushPromises()
    expect(api.getDailyCheckInStatus).toHaveBeenCalledOnce()
    expect(api.getDailyCheckInStatus).toHaveBeenCalledWith('alice')
    expect(api.doDailyCheckIn).not.toHaveBeenCalled()
    expect(panel.isOpen.value).toBe(false)
    expect(panel.busy.value).toBeNull()
    expect(panel.firstColumn.value).toBe(2)
    expect(panel.day.value).toBe(14)
    expect(panel.signedToday.value).toBe(false)
    expect(panel.count.value).toBe(2)
    expect(panel.days.value[13]).toEqual({ number: 14, signed: false })
  })

  test('登录查询期间侧栏显示转圈，点击打开面板共用该请求，已签后恢复日历', async () => {
    uid.value = undefined
    const panel = createPanel()
    expect(api.getDailyCheckInStatus).not.toHaveBeenCalled()
    let finish!: (value: DailyCheckInStatus) => void
    api.getDailyCheckInStatus.mockReturnValueOnce(
      new Promise<DailyCheckInStatus>((resolve) => {
        finish = resolve
      }),
    )
    uid.value = 'bob'
    const entry = mount(DailyCheckInEntry, {
      props: { variant: 'icon' },
      global: { provide: { [dailyCheckInKey]: panel } },
    })
    expect(entry.get('ion-spinner').attributes('name')).toBe('crescent')
    expect(entry.find('ion-icon').exists()).toBe(false)
    await entry.trigger('click')
    await flushPromises()
    expect(panel.isOpen.value).toBe(true)
    expect(panel.busy.value).toBe('loading')
    expect(api.getDailyCheckInStatus.mock.calls).toEqual([['bob']])
    finish(calendar(75, [14]))
    await flushPromises()
    expect(entry.find('ion-spinner').exists()).toBe(false)
    expect(entry.find('ion-icon').exists()).toBe(true)
    expect(entry.classes()).toContain('signed')
    expect(api.doDailyCheckIn).not.toHaveBeenCalled()
    entry.unmount()
  })

  test('切号后主动查询，失败时停止加载，打开面板重新查询', async () => {
    const panel = createPanel()
    await flushPromises()
    api.getDailyCheckInStatus.mockRejectedValueOnce(new Error('网络中断'))
    uid.value = 'bob'
    await flushPromises()
    expect(api.getDailyCheckInStatus).toHaveBeenLastCalledWith('bob')
    expect(panel.isOpen.value).toBe(false)
    expect(panel.busy.value).toBeNull()
    expect(panel.status.value).toBeNull()
    expect(panel.error.value).toContain('网络中断')
    api.getDailyCheckInStatus.mockResolvedValueOnce(calendar(75, [14]))
    panel.open()
    await flushPromises()
    expect(api.getDailyCheckInStatus.mock.calls).toEqual([['alice'], ['bob'], ['bob']])
    expect(panel.error.value).toBe('')
    expect(panel.signedToday.value).toBe(true)
  })

  test('登出和手动离线时不发起后台查询，旧账号的响应失效', async () => {
    const panel = createPanel()
    expect(panel.busy.value).toBe('loading')
    uid.value = undefined
    manualOffline.value = true
    uid.value = 'bob'
    await flushPromises()
    expect(api.getDailyCheckInStatus.mock.calls).toEqual([['alice']])
    expect(panel.busy.value).toBeNull()
    expect(panel.status.value).toBeNull()
  })

  test('连点和提交中重开不会重发，延迟的月历不能撤销成功回执', async () => {
    const panel = createPanel()
    await flushPromises()
    panel.open()
    await flushPromises()
    // 登录预取和打开面板各查询一次，提交期间重开不再查询。
    expect(api.getDailyCheckInStatus).toHaveBeenCalledTimes(2)
    const first = panel.submit()
    void panel.submit()
    panel.isOpen.value = false
    panel.open()
    expect(api.getDailyCheckInStatus).toHaveBeenCalledTimes(2)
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
    const panel = createPanel()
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
    const panel = createPanel()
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
    const panel = createPanel()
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
    const panel = createPanel()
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
    const panel = createPanel()
    await flushPromises()
    vi.setSystemTime(new Date('2027-02-01T00:00:00+08:00'))
    panel.open()
    await flushPromises()
    expect(panel.error.value).toContain('日期不匹配')
    await panel.submit()
    expect(api.doDailyCheckIn).not.toHaveBeenCalled()
  })
})
