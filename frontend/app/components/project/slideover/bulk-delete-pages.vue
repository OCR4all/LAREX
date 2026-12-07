<script setup lang="ts">
const props = defineProps<{
  projectId: string
  projectName?: string
  pages: Array<{ id: string, name: string, xmlFileCount?: number }>
}>()

const emit = defineEmits<{
  close: [result: { deletedCount: number, requestedCount: number } | null]
}>()

const toast = useToast()
const isDeleting = ref(false)

const pageLabelCollator = new Intl.Collator(undefined, { sensitivity: 'base' })

function pageLabel(page: { id: string, name: string }) {
  return page.name || page.id
}

const orderedPages = computed(() => {
  return [...props.pages].sort((a, b) => pageLabelCollator.compare(pageLabel(a), pageLabel(b)))
})

const requestedCount = computed(() => orderedPages.value.length)

function hasXml(page: { xmlFileCount?: number }) {
  return (page.xmlFileCount ?? 0) > 0
}

async function confirmBulkDelete() {
  const progressToast = toast.add({
    title: `Deleting Pages in ${props.projectName ?? 'Project'}`,
    description: `Deleting ${requestedCount.value} page${requestedCount.value === 1 ? '' : 's'}...`,
    color: 'neutral',
    icon: 'i-lucide-loader-circle',
    ui: { icon: 'animate-spin' },
    close: false,
    progress: false,
    duration: 0
  })

  try {
    isDeleting.value = true
    const pageIds = orderedPages.value.map(p => p.id)

    const response = await $fetch<{ deletedCount: number, requestedCount: number }>(`/api/projects/${props.projectId}/pages/batch`, {
      method: 'DELETE',
      body: pageIds
    })

    toast.add({
      title: 'Pages deleted',
      description: `Successfully deleted ${response.deletedCount} of ${response.requestedCount} pages`,
      color: 'success',
      icon: 'i-lucide-trash-2'
    })

    emit('close', response)
  } catch (error: unknown) {
    const message = error instanceof Error ? error.message : ''
    toast.add({
      title: 'Delete failed',
      description: message || 'Failed to delete pages',
      color: 'error',
      icon: 'i-lucide-alert-circle'
    })
  } finally {
    toast.remove(progressToast.id)
    isDeleting.value = false
  }
}
</script>

<template>
  <UiResponsiveSlideover
    side="right"
    :close="{ onClick: () => emit('close', null) }"
  >
    <template #header>
      <UiSlideoverHeader
        title="Delete Pages"
        icon="i-lucide-trash-2"
        tone="error"
        description="This action cannot be undone."
      />
    </template>

    <template #body>
      <div class="space-y-4">
        <div class="flex items-start gap-3 p-4 bg-error/10 border border-error/30 rounded-sm">
          <UIcon name="i-lucide-alert-triangle" class="text-error mt-0.5 shrink-0" />
          <div>
            <p class="font-medium text-error">
              Are you sure you want to delete {{ requestedCount }} page{{ requestedCount > 1 ? 's' : '' }}?
            </p>
            <p class="text-sm text-error/90 mt-1">
              All associated images and XML files will be permanently removed.
            </p>
          </div>
        </div>

        <div class="grid grid-cols-[repeat(auto-fill,minmax(6.75rem,1fr))] gap-2">
          <div
            v-for="p in orderedPages"
            :key="p.id"
            class="flex min-w-0 items-center gap-1.5 rounded-sm border border-neutral-200 bg-default px-2.5 py-1.5 text-xs dark:border-neutral-700"
          >
            <UTooltip
              v-if="hasXml(p)"
              text="XML available"
            >
              <UIcon
                name="i-lucide-code-xml"
                class="size-3.5 shrink-0 text-primary"
              />
            </UTooltip>
            <span class="min-w-0 truncate">{{ pageLabel(p) }}</span>
          </div>
        </div>
      </div>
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
          variant="solid"
          icon="i-lucide-trash"
          color="error"
          :loading="isDeleting"
          @click="confirmBulkDelete"
        >
          Delete {{ requestedCount }} Page{{ requestedCount > 1 ? 's' : '' }}
        </UiDialogAction>
      </div>
    </template>
  </UiResponsiveSlideover>
</template>
