import { handleDialogActionShortcut, handleDialogCancelShortcut } from '@/utils/dialog-actions'

export default defineNuxtPlugin({
  name: 'dialog-actions',
  setup() {
    window.addEventListener('keydown', handleDialogActionShortcut, true)
    window.addEventListener('keydown', handleDialogCancelShortcut)
  }
})
