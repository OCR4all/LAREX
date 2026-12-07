<script setup lang="ts">
import { useBlockEditorCanvasInteractions } from '@/composables/editor/use-canvas-interaction-blocker'

withDefaults(defineProps<{
  title?: string
  message?: string
  confirmLabel?: string
  cancelLabel?: string
  confirmColor?: 'primary' | 'error' | 'warning' | 'success' | 'neutral'
  confirmIcon?: string
  loading?: boolean
  showCancel?: boolean
}>(), {
  title: 'Confirm Action',
  message: 'Are you sure you want to proceed?',
  confirmLabel: 'Confirm',
  cancelLabel: 'Cancel',
  confirmColor: 'primary',
  loading: false,
  showCancel: true
})

const emit = defineEmits<{
  close: [result: boolean]
}>()

useBlockEditorCanvasInteractions()
</script>

<template>
  <UiResponsiveSlideover
    side="right"
    :close="{ onClick: () => emit('close', false) }"
  >
    <template #header>
      <UiSlideoverHeader
        :title="title"
        :icon="confirmIcon || 'i-lucide-circle-help'"
        :tone="confirmColor === 'error' ? 'error' : confirmColor === 'warning' ? 'warning' : 'default'"
      />
    </template>

    <template #body>
      <div class="flex flex-col gap-4 max-w-lg mx-auto">
        <p class="text-muted">
          {{ message }}
        </p>
        <slot />
      </div>
    </template>

    <template #footer>
      <div class="flex justify-center gap-2">
        <UiDialogAction
          v-if="showCancel"
          shortcut="cancel"
          color="neutral"
          variant="ghost"
          :disabled="loading"
          @click="emit('close', false)"
        >
          {{ cancelLabel }}
        </UiDialogAction>
        <UiDialogAction
          shortcut="primary"
          variant="subtle"
          :color="confirmColor"
          :icon="confirmIcon"
          :loading="loading"
          @click="emit('close', true)"
        >
          {{ confirmLabel }}
        </UiDialogAction>
      </div>
    </template>
  </UiResponsiveSlideover>
</template>
