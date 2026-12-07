<script setup lang="ts">
const props = defineProps<{
  initialName: string
  existingNames: string[]
  reason: string
}>()

const emit = defineEmits<{ close: [result: string | null] }>()
const name = ref(props.initialName)
const error = computed(() => getProjectNameError(name.value, props.existingNames))

function submit() {
  if (!error.value) emit('close', name.value.trim())
}
</script>

<template>
  <UiResponsiveSlideover :close="{ onClick: () => emit('close', null) }">
    <template #header>
      <UiSlideoverHeader
        title="Choose a project name"
        icon="i-lucide-folder-pen"
        :description="reason"
      />
    </template>

    <template #body>
      <UFormField label="Project name" :error="error" required>
        <UInput
          v-model="name"
          autofocus
          maxlength="255"
          class="w-full"
          @keydown.enter.prevent="submit"
        />
      </UFormField>
    </template>

    <template #footer>
      <div class="flex justify-end gap-2">
        <UiDialogAction
          shortcut="cancel"
          color="neutral"
          variant="ghost"
          @click="emit('close', null)"
        >
          Cancel
        </UiDialogAction>
        <UiDialogAction
          shortcut="primary"
          icon="i-lucide-folder-up"
          :disabled="!!error"
          @click="submit"
        >
          Create and upload
        </UiDialogAction>
      </div>
    </template>
  </UiResponsiveSlideover>
</template>
