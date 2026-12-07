<script setup lang="ts">
import { useBlockEditorCanvasInteractions } from '@/composables/editor/use-canvas-interaction-blocker'

withDefaults(defineProps<{
  title?: string
  description?: string
  confirmLabel?: string
  cancelLabel?: string
  confirmColor?: 'primary' | 'error' | 'warning' | 'success' | 'neutral'
}>(), {
  title: 'Confirm Action',
  description: 'Are you sure you want to proceed?',
  confirmLabel: 'Confirm',
  cancelLabel: 'Cancel',
  confirmColor: 'primary'
})

const emit = defineEmits<{
  close: [result: boolean]
}>()

const isOpen = ref(true)

useBlockEditorCanvasInteractions(isOpen)

function confirm() {
  emit('close', true)
  isOpen.value = false
}

function cancel() {
  emit('close', false)
  isOpen.value = false
}
</script>

<template>
  <UModal
    v-model:open="isOpen"
    :title="title"
    class=""
    @close="cancel"
  >
    <template #body>
      <p class="text-muted">
        {{ description }}
      </p>
    </template>

    <template #footer>
      <div class="flex justify-end gap-2">
        <UiDialogAction
          shortcut="cancel"
          color="neutral"
          variant="outline"
          @click="cancel"
        >
          {{ cancelLabel }}
        </UiDialogAction>
        <UiDialogAction
          shortcut="primary"
          :color="confirmColor"
          @click="confirm"
        >
          {{ confirmLabel }}
        </UiDialogAction>
      </div>
    </template>
  </UModal>
</template>
