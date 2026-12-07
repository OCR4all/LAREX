<script setup lang="ts">
import type { LinkedImageDownloadStatus } from '@/composables/use-linked-image-downloads'

const props = defineProps<{
  projectId: string
  projectName?: string | null
  workspaceId?: string | null
  onFinished?: (status: LinkedImageDownloadStatus) => void | Promise<void>
}>()

const emit = defineEmits<{ close: [started: boolean] }>()

const toast = useToast()
const linkedImageDownloads = useLinkedImageDownloads()
const status = ref<LinkedImageDownloadStatus | null>(null)
const isLoading = ref(true)
const loadError = ref<string | null>(null)

const remaining = computed(() => status.value?.remaining ?? 0)
const isRunning = computed(() => linkedImageDownloads.isDownloading(props.projectId) || (status.value?.running ?? false))

async function loadStatus() {
  try {
    status.value = await $fetch<LinkedImageDownloadStatus>(`/api/projects/${props.projectId}/linked-images/materialize`)
    loadError.value = null
  } catch (error) {
    const data = (error as { data?: { message?: string } })?.data
    loadError.value = data?.message || 'Could not load the linked images of this project.'
  } finally {
    isLoading.value = false
  }
}

function start() {
  void linkedImageDownloads.start({
    projectId: props.projectId,
    projectName: props.projectName,
    workspaceId: props.workspaceId,
    onFinished: props.onFinished
  })
  toast.add({
    title: 'Downloading linked images',
    description: 'Follow the progress in Jobs. You can keep working in the meantime.',
    icon: 'i-lucide-hard-drive-download',
    color: 'info'
  })
  emit('close', true)
}

onMounted(() => {
  void loadStatus()
})
</script>

<template>
  <UiResponsiveSlideover
    header-accent
    side="right"
    :ui="{ content: 'w-full max-w-[96vw] sm:max-w-lg flex flex-col' }"
    :close="{ onClick: () => emit('close', false) }"
  >
    <template #header>
      <UiSlideoverHeader
        title="Download linked images"
        icon="i-lucide-hard-drive-download"
        description="Store copies of this project's linked IIIF images in LAREX."
      />
    </template>

    <template #body>
      <div class="space-y-5">
        <UAlert
          v-if="loadError"
          icon="i-lucide-circle-alert"
          color="error"
          variant="subtle"
          title="Status unavailable"
          :description="loadError"
        />

        <div v-else-if="isLoading" class="flex items-center gap-2 text-sm text-muted">
          <UIcon name="i-lucide-loader-2" class="size-4 animate-spin" />
          Checking linked images…
        </div>

        <template v-else-if="status">
          <UAlert
            v-if="isRunning"
            icon="i-lucide-loader-circle"
            color="info"
            variant="subtle"
            title="A download is already running"
            :description="linkedImageDownloads.isDownloading(projectId)
              ? 'Follow its progress in Jobs.'
              : 'Show it in Jobs to follow its progress.'"
          />

          <div class="rounded-md border border-default p-4">
            <p class="text-2xl font-semibold tabular-nums text-highlighted">
              {{ remaining }}
            </p>
            <p class="text-sm text-muted">
              linked {{ remaining === 1 ? 'image' : 'images' }} in this project
            </p>
          </div>

          <ul v-if="remaining > 0" class="space-y-2 text-sm text-muted">
            <li class="flex gap-2">
              <UIcon name="i-lucide-hard-drive" class="mt-0.5 size-4 shrink-0" />
              Each image is downloaded at full size and counts against workspace storage.
            </li>
            <li class="flex gap-2">
              <UIcon name="i-lucide-file-check" class="mt-0.5 size-4 shrink-0" />
              Pages, annotations and versions stay as they are.
            </li>
            <li class="flex gap-2">
              <UIcon name="i-lucide-lock" class="mt-0.5 size-4 shrink-0" />
              Images on locked pages are skipped and stay linked.
            </li>
            <li class="flex gap-2">
              <UIcon name="i-lucide-activity" class="mt-0.5 size-4 shrink-0" />
              The download runs as a job, so you can keep working and follow it in Jobs.
            </li>
          </ul>
          <p v-else class="text-sm text-muted">
            Every image in this project is already stored in LAREX.
          </p>
        </template>
      </div>
    </template>

    <template #footer>
      <div class="flex justify-end gap-2">
        <UiDialogAction
          shortcut="cancel"
          color="neutral"
          variant="ghost"
          @click="emit('close', false)"
        >
          Cancel
        </UiDialogAction>
        <UiDialogAction
          v-if="status && status.running && !linkedImageDownloads.isDownloading(projectId)"
          shortcut="primary"
          color="primary"
          icon="i-lucide-activity"
          @click="start"
        >
          Show in Jobs
        </UiDialogAction>
        <UiDialogAction
          v-else-if="status && !isRunning && remaining > 0"
          shortcut="primary"
          color="primary"
          icon="i-lucide-hard-drive-download"
          @click="start"
        >
          Download {{ remaining }} {{ remaining === 1 ? 'image' : 'images' }}
        </UiDialogAction>
      </div>
    </template>
  </UiResponsiveSlideover>
</template>
