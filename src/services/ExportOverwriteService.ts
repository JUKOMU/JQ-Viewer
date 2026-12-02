import { createAppAlert } from './AppAlertService'
import type { ExportFormat, ExportOverwriteConflict } from './JmcomicTypes'

/** 展示即将回传授权的全部目标，消息区域可滚动。 */
export async function confirmExportOverwrite(
  format: ExportFormat,
  conflicts: readonly ExportOverwriteConflict[],
): Promise<boolean> {
  let confirmed = false
  const paths = conflicts.map(({ displayPath }) => displayPath).join('\n')
  const alert = await createAppAlert({
    tone: 'danger',
    layout: 'message',
    header: '目标文件已存在',
    message: `以下 ${format.toUpperCase()} 文件已存在，是否覆盖？\n${paths}`,
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '覆盖',
        role: 'destructive',
        handler: () => {
          confirmed = true
        },
      },
    ],
  })
  await alert.present()
  await alert.onDidDismiss()
  return confirmed
}
