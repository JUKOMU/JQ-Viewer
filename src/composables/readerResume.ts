import type { InjectionKey, Ref } from 'vue'
import type { ReaderSnapshotMetadata } from './useReaderSnapshotMetadata'

/** 阅读中断快照，沿用原有持久化格式。 */
export type ReaderRouteSnapshot = ReaderSnapshotMetadata & {
  fullPath: string
  fromPath: string
  currentPage: number
  savedAt: number
}

/** App 持有本次启动的继续阅读提示，首页负责展示和触发操作。 */
export const readerResumeKey: InjectionKey<{
  snapshot: Readonly<Ref<ReaderRouteSnapshot | null>>
  resume: () => Promise<void>
  dismiss: () => void
}> = Symbol('readerResume')
