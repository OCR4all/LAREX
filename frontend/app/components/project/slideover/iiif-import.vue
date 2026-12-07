<script setup lang="ts">
import { useVirtualizer, type VirtualItem } from '@tanstack/vue-virtual'
import type { TabsItem } from '@nuxt/ui'
import type { IiifImportJob } from '@/types/iiif-import'

type PreviewConflict = {
  canvasId: string
  conflictType: string
  derivedPageName: string
  existingPageId: string
  existingPageName: string
  existingIiifImage: boolean
  message: string
}

type PreviewCanvas = {
  canvasId: string
  canvasLabel: string
  index: number
  pageName: string
  importable: boolean
  imageUrl: string | null
  thumbnailUrl: string | null
  estimatedBytes: number | null
  warnings: string[]
  sourceManifestLabel: string | null
  conflict: PreviewConflict | null
  annotationKinds?: string[]
}

type AnnotationAvailability = {
  kind: string
  label: string
  canvasCount: number
}

type AnnotationSample = {
  canvasLabel: string | null
  source: string | null
  format: string | null
  regionCount: number
  lineCount: number
  imported: boolean
  message: string | null
}

type ManifestSummary = {
  id: string | null
  sourceUrl: string | null
  sourceType: string | null
  sourceName: string | null
  resourceType: string | null
  label: string | null
  provider: string | null
  thumbnailUrl: string | null
  presentationVersion: string | null
  manifestCount: number
}

type PreviewJobResponse = {
  id: string
  status: string
  phase: string | null
  previewToken: string | null
  manifest: ManifestSummary | null
  totalCanvases: number
  importableCanvasCount: number
  processedCanvases: number
  progressPercent: number
  estimatedStorageBytes: number
  unknownSizeCanvasCount: number
  warnings: string[]
  canvases: PreviewCanvas[]
  annotationAvailability?: AnnotationAvailability[]
  annotationSample?: AnnotationSample | null
  errorMessage: string | null
  created: string
  updated: string
  completedAt: string | null
}

type ResolutionState = {
  action: 'KEEP_EXISTING' | 'RENAME' | 'REPLACE'
  pageName: string
}

const props = defineProps<{
  projectId: string
  workspaceId: string
  onFinished?: (job: IiifImportJob) => void | Promise<void>
}>()

const emit = defineEmits<{ close: [imported: boolean] }>()

const formId = useId()
const { uploadFormDataWithProgress } = useTrackedUpload()
const toast = useToast()
const iiifImportJobsStore = useIiifImportJobsStore()
const realtime = useRealtimeSocket()

const { capabilities: workspaceCapabilities } = useWorkspaceCapabilities(toRef(props, 'workspaceId'))
const canLinkImages = computed(() => workspaceCapabilities.value.canLinkRemoteImages)
const imageMode = ref<'DOWNLOAD' | 'LINK'>('DOWNLOAD')
const annotationSource = ref('NONE')
const imageModeItems = computed(() => [
  {
    label: 'Download into LAREX',
    value: 'DOWNLOAD',
    description: preview.value
      ? `Copies every image. Uses about ${formatBytes(preview.value.estimatedStorageBytes)} of workspace storage.`
      : 'Copies every image into workspace storage.'
  },
  {
    label: 'Link to source',
    value: 'LINK',
    description: 'Uses no storage. Images load from the source when someone opens them, so they are only available while the source is online.'
  }
])
const explicitAnnotationKinds = ['PAGE_XML', 'ALTO', 'FINE_READER', 'HOCR', 'ANNOTATIONS']
const annotationAvailability = computed(() => preview.value?.annotationAvailability ?? [])
const annotationSourceItems = computed(() => [
  { label: 'Don’t import annotations', value: 'NONE' },
  ...(annotationAvailability.value.length > 0
    ? [{ label: 'Best available per canvas', value: 'AUTO' }]
    : []),
  ...annotationAvailability.value
    .filter(entry => explicitAnnotationKinds.includes(entry.kind))
    .map(entry => ({ label: `Only ${entry.label}`, value: entry.kind }))
])
const annotationSample = computed(() => preview.value?.annotationSample ?? null)
const annotationKindLabels: Record<string, string> = {
  PAGE_XML: 'PAGE XML',
  ALTO: 'ALTO',
  FINE_READER: 'FineReader',
  HOCR: 'hOCR',
  ANNOTATIONS: 'IIIF annotations',
  XML: 'XML'
}

function annotationKindLabel(kind: string): string {
  return annotationAvailability.value.find(entry => entry.kind === kind)?.label ?? annotationKindLabels[kind] ?? kind
}

const sourceMode = ref<'url' | 'file'>('url')
const sourceTabs = [
  {
    label: 'Manifest URL',
    value: 'url',
    icon: 'i-lucide-link'
  },
  {
    label: 'Manifest File',
    value: 'file',
    icon: 'i-lucide-file-json'
  }
] satisfies TabsItem[]
const manifestUrl = ref('')
const manifestFile = ref<File | null>(null)
const preview = ref<PreviewJobResponse | null>(null)
const job = ref<IiifImportJob | null>(null)
const resolutions = ref<Record<string, ResolutionState>>({})

function ensureResolutionState(canvasId: string): ResolutionState {
  const existing = resolutions.value[canvasId]
  if (existing) return existing

  const nextState: ResolutionState = {
    action: 'KEEP_EXISTING',
    pageName: ''
  }
  resolutions.value[canvasId] = nextState
  return nextState
}
const selectedCanvasIds = ref<string[]>([])
const rangeStart = ref<number | null>(null)
const rangeEnd = ref<number | null>(null)
const isLoadingPreview = ref(false)
const isStartingImport = ref(false)
const isCancelling = ref(false)
const isRetryingFailedImport = ref(false)
const isRefreshingProjectData = ref(false)
const pollTimer = ref<ReturnType<typeof setTimeout> | null>(null)
const previewPollTimer = ref<ReturnType<typeof setTimeout> | null>(null)
const hasReportedJobFinished = ref(false)
let realtimeUnsubscribe: (() => void) | null = null
let realtimeRefreshTimer: ReturnType<typeof setTimeout> | null = null
const previewScrollerRef = ref<HTMLElement | null>(null)

const TERMINAL_JOB_STATUSES = ['COMPLETED', 'FAILED', 'CANCELLED'] as const
const IMPORT_AUDIT_POLL_MS = 60_000

const currentStep = computed<'source' | 'preview' | 'running' | 'done'>(() => {
  if (job.value && isTerminalJobStatus(job.value.status)) return 'done'
  if (job.value) return 'running'
  if (preview.value) return 'preview'
  return 'source'
})
const isPreviewReady = computed(() => preview.value?.status === 'COMPLETED')
const isPreviewRunning = computed(() => preview.value?.status === 'PENDING' || preview.value?.status === 'RUNNING')
const previewProgressValue = computed<number | null>(() => {
  if (!preview.value) return 0
  if (!isPreviewReady.value && preview.value.progressPercent <= 0) {
    return null
  }
  return preview.value.progressPercent
})

const hasSuccessfulImports = computed(() => (job.value?.processedCanvases ?? 0) > 0)
const hasFailedImports = computed(() => (job.value?.failedCanvases ?? 0) > 0)
const jobProgressValue = computed<number | null>(() => {
  if (!job.value) return 0
  if (job.value.status === 'PENDING' && job.value.progressPercent <= 0) {
    return null
  }
  return job.value.progressPercent
})
const jobOutcomeTone = computed<'success' | 'warning' | 'error'>(() => {
  if (!job.value) return 'success'
  if (job.value.status === 'FAILED') return 'error'
  if (job.value.status === 'CANCELLED') return 'warning'
  if (hasSuccessfulImports.value && hasFailedImports.value) return 'warning'
  if (hasSuccessfulImports.value) return 'success'
  if (hasFailedImports.value) return 'error'
  return 'warning'
})
const jobOutcomeTitle = computed(() => {
  if (!job.value) return 'IIIF import completed'
  if (job.value.status === 'FAILED') return 'IIIF import failed'
  if (job.value.status === 'CANCELLED') return 'IIIF import cancelled'
  if (hasSuccessfulImports.value && hasFailedImports.value) return 'IIIF import completed with failures'
  if (hasSuccessfulImports.value) return 'IIIF import completed'
  if (hasFailedImports.value) return 'IIIF import failed'
  return 'IIIF import completed'
})
const jobOutcomeDescription = computed(() => {
  if (!job.value) return undefined
  const errorMessage = job.value.errorMessage?.trim()
  if (errorMessage && job.value.status === 'FAILED') return errorMessage

  const failedResults = job.value.results.filter(result => result.status === 'FAILED' && result.message.trim())
  if (failedResults.length > 0) {
    const firstMessage = failedResults[0]?.message.trim()
    const failure = failedResults.length === 1
      ? firstMessage
      : `${failedResults.length} canvases failed. First error: ${firstMessage}`
    return [failure, errorMessage].filter(Boolean).join(' ')
  }

  if (errorMessage) return errorMessage

  if (job.value.status === 'CANCELLED' && hasSuccessfulImports.value) {
    return `Imported ${job.value.processedCanvases} ${job.value.processedCanvases === 1 ? 'page' : 'pages'} before cancellation.`
  }

  if (hasSuccessfulImports.value && job.value.skippedCanvases > 0) {
    return `Imported ${job.value.processedCanvases} ${job.value.processedCanvases === 1 ? 'page' : 'pages'} and skipped ${job.value.skippedCanvases}.`
  }

  return undefined
})

const conflictCanvases = computed(() => (preview.value?.canvases ?? []).filter(canvas => canvas.conflict))
const importableCanvases = computed(() => (preview.value?.canvases ?? []).filter(canvas => canvas.importable))
const hasImportableCanvases = computed(() => importableCanvases.value.length > 0)
const selectedConflictCanvases = computed(() => conflictCanvases.value.filter(canvas => selectedCanvasIds.value.includes(canvas.canvasId)))
const selectedImportableCanvasCount = computed(() => selectedCanvasIds.value.length)
const isCollectionPreview = computed(() => preview.value?.manifest?.resourceType === 'COLLECTION')
const manifestMeta = computed(() => {
  const manifest = preview.value?.manifest
  return [
    manifest?.provider,
    isCollectionPreview.value ? `Collection of ${manifest?.manifestCount ?? 0} manifests` : 'Manifest',
    manifest?.presentationVersion ? `IIIF Presentation ${manifest.presentationVersion}` : null
  ].filter(Boolean).join(' · ')
})
const previewStats = computed(() => {
  const current = preview.value
  if (!current) return []
  const linked = imageMode.value === 'LINK'
  return [
    { label: 'Canvases', value: String(current.totalCanvases), hint: null },
    {
      label: 'Importable',
      value: String(current.importableCanvasCount),
      hint: current.totalCanvases > current.importableCanvasCount
        ? `${current.totalCanvases - current.importableCanvasCount} without image`
        : null
    },
    { label: 'Selected', value: String(selectedImportableCanvasCount.value), hint: null },
    {
      label: 'Storage',
      value: linked ? 'None' : `≈ ${formatBytes(current.estimatedStorageBytes)}`,
      hint: linked
        ? 'Images stay at the source'
        : current.unknownSizeCanvasCount > 0
          ? `${current.unknownSizeCanvasCount} estimated at 10 MB`
          : 'Estimate from the manifest'
    }
  ]
})

function measurePreviewRow(element: unknown) {
  if (element instanceof HTMLElement) {
    previewRowVirtualizer.value.measureElement(element)
  }
}
const previewRowVirtualizer = useVirtualizer<HTMLElement, HTMLElement>(computed(() => ({
  count: preview.value?.canvases.length ?? 0,
  getScrollElement: () => previewScrollerRef.value,
  estimateSize: () => 60,
  overscan: 3,
  getItemKey: index => preview.value?.canvases[index]?.canvasId ?? index
})))
const virtualPreviewRows = computed<Array<{ item: VirtualItem, canvas: PreviewCanvas }>>(() => {
  const canvases = preview.value?.canvases ?? []
  return previewRowVirtualizer.value.getVirtualItems().flatMap((item) => {
    const canvas = canvases[item.index]
    return canvas ? [{ item, canvas }] : []
  })
})
const totalPreviewSize = computed(() => previewRowVirtualizer.value.getTotalSize())

watch(() => preview.value?.previewToken, (previewToken) => {
  annotationSource.value = annotationAvailability.value.length > 0 ? 'AUTO' : 'NONE'
  if (!canLinkImages.value) {
    imageMode.value = 'DOWNLOAD'
  }
  if (!previewToken) {
    selectedCanvasIds.value = []
    rangeStart.value = null
    rangeEnd.value = null
    return
  }

  const importable = (preview.value?.canvases ?? []).filter(canvas => canvas.importable)
  selectedCanvasIds.value = importable.map(canvas => canvas.canvasId)
  rangeStart.value = importable[0]?.index ?? null
  rangeEnd.value = importable[importable.length - 1]?.index ?? null
}, { immediate: true })

watch(conflictCanvases, (items) => {
  const next: Record<string, ResolutionState> = {}
  for (const canvas of items) {
    next[canvas.canvasId] = {
      action: 'KEEP_EXISTING',
      pageName: `${canvas.pageName}-copy`
    }
  }
  resolutions.value = next
}, { immediate: true })

onBeforeUnmount(() => {
  stopPolling()
  stopPreviewPolling()
})

function stopPolling() {
  if (pollTimer.value) {
    clearTimeout(pollTimer.value)
    pollTimer.value = null
  }
}

function stopPreviewPolling() {
  if (previewPollTimer.value) {
    clearTimeout(previewPollTimer.value)
    previewPollTimer.value = null
  }
}

function isTerminalJobStatus(status: string | null | undefined): status is typeof TERMINAL_JOB_STATUSES[number] {
  return TERMINAL_JOB_STATUSES.includes((status ?? '') as typeof TERMINAL_JOB_STATUSES[number])
}

function formatBytes(bytes: number | null | undefined): string {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let value = bytes
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit++
  }
  return `${value.toFixed(1)} ${units[unit]}`
}

function formatCanvasEstimatedSize(bytes: number | null): string {
  return bytes == null ? '≈ 10.0 MB fallback' : `≈ ${formatBytes(bytes)}`
}

async function requestPreview() {
  isLoadingPreview.value = true
  stopPreviewPolling()
  try {
    let data: PreviewJobResponse
    if (sourceMode.value === 'url') {
      data = await $fetch<PreviewJobResponse>(`/api/workspaces/${props.workspaceId}/projects/${props.projectId}/iiif-import/preview-jobs`, {
        method: 'POST',
        body: { manifestUrl: manifestUrl.value.trim() }
      })
    } else {
      if (!manifestFile.value) {
        throw new Error('Choose a manifest file first.')
      }
      const form = new FormData()
      form.append('file', manifestFile.value)
      data = await uploadFormDataWithProgress<PreviewJobResponse>({
        title: 'Uploading IIIF manifest',
        workspaceId: props.workspaceId,
        projectId: props.projectId,
        files: [{ file: manifestFile.value }],
        url: `/api/upload-proxy/workspaces/${props.workspaceId}/projects/${props.projectId}/iiif-import/preview-jobs`,
        formData: form
      })
    }

    preview.value = data
    job.value = null
    if (isPreviewRunning.value) {
      schedulePreviewPoll()
    }
  } catch (error: unknown) {
    toast.add({
      title: 'Preview failed',
      description: extractApiErrorMessage(error, 'Failed to preview IIIF manifest'),
      color: 'error'
    })
  } finally {
    isLoadingPreview.value = false
  }
}

async function startImport() {
  if (!preview.value || !preview.value.previewToken) return
  isStartingImport.value = true
  hasReportedJobFinished.value = false
  try {
    const response = await $fetch<IiifImportJob>(`/api/workspaces/${props.workspaceId}/projects/${props.projectId}/iiif-import/jobs`, {
      method: 'POST',
      body: {
        previewToken: preview.value.previewToken,
        selectedCanvasIds: selectedCanvasIds.value,
        imageMode: canLinkImages.value ? imageMode.value : 'DOWNLOAD',
        annotationSource: annotationSource.value,
        resolutions: selectedConflictCanvases.value.map(canvas => ({
          canvasId: canvas.canvasId,
          action: resolutions.value[canvas.canvasId]?.action ?? 'KEEP_EXISTING',
          pageName: resolutions.value[canvas.canvasId]?.pageName ?? canvas.pageName
        }))
      }
    })
    job.value = response
    iiifImportJobsStore.upsertJob(response)
    if (isTerminalJobStatus(response.status)) {
      stopPolling()
      await handleFinishedJob(response)
    } else {
      schedulePoll()
    }
  } catch (error: unknown) {
    toast.add({
      title: isStorageQuotaError(error) ? 'Not enough workspace storage' : 'Import failed to start',
      description: extractApiErrorMessage(error, 'Failed to start IIIF import'),
      color: 'error'
    })
  } finally {
    isStartingImport.value = false
  }
}

async function retryFailedImport() {
  if (!job.value) return
  isRetryingFailedImport.value = true
  hasReportedJobFinished.value = false
  try {
    const response = await $fetch<IiifImportJob>(`/api/workspaces/${props.workspaceId}/projects/${props.projectId}/iiif-import/jobs/${job.value.id}/retry-failed`, {
      method: 'POST'
    })
    job.value = response
    iiifImportJobsStore.upsertJob(response)
    if (isTerminalJobStatus(response.status)) {
      stopPolling()
      await handleFinishedJob(response)
    } else {
      schedulePoll()
    }
  } catch (error: unknown) {
    toast.add({
      title: 'Retry failed',
      description: extractApiErrorMessage(error, 'Failed to retry failed IIIF canvases'),
      color: 'error'
    })
  } finally {
    isRetryingFailedImport.value = false
  }
}

function schedulePoll() {
  stopPolling()
  if (!job.value || isTerminalJobStatus(job.value.status) || !realtime.isPageVisible.value) {
    return
  }
  const delay = realtime.connectionStatus.value === 'connected' ? IMPORT_AUDIT_POLL_MS : 750
  pollTimer.value = setTimeout(() => {
    void refreshJob()
  }, delay)
}

function schedulePreviewPoll() {
  stopPreviewPolling()
  if (!preview.value || isPreviewReady.value || preview.value.status === 'FAILED' || !realtime.isPageVisible.value) {
    return
  }
  previewPollTimer.value = setTimeout(() => {
    void refreshPreviewJob()
  }, 500)
}

async function handleFinishedJob(latest: IiifImportJob) {
  if (hasReportedJobFinished.value) return
  hasReportedJobFinished.value = true

  if (!props.onFinished || latest.processedCanvases <= 0) {
    return
  }

  isRefreshingProjectData.value = true
  try {
    await props.onFinished(latest)
  } catch (error: unknown) {
    toast.add({
      title: 'Refresh failed',
      description: extractApiErrorMessage(error, 'Imported pages but failed to refresh project data'),
      color: 'warning'
    })
  } finally {
    isRefreshingProjectData.value = false
  }
}

async function refreshJob() {
  if (!job.value) return
  try {
    const latest = await $fetch<IiifImportJob>(`/api/workspaces/${props.workspaceId}/projects/${props.projectId}/iiif-import/jobs/${job.value.id}`)
    job.value = latest
    iiifImportJobsStore.upsertJob(latest)
    if (isTerminalJobStatus(latest.status)) {
      stopPolling()
      await handleFinishedJob(latest)
    } else {
      schedulePoll()
    }
  } catch (error: unknown) {
    stopPolling()
    toast.add({
      title: 'Status refresh failed',
      description: extractApiErrorMessage(error, 'Failed to refresh IIIF import status'),
      color: 'error'
    })
  }
}

async function refreshPreviewJob() {
  if (!preview.value) return
  try {
    const latest = await $fetch<PreviewJobResponse>(`/api/workspaces/${props.workspaceId}/projects/${props.projectId}/iiif-import/preview-jobs/${preview.value.id}`)
    preview.value = latest
    if (latest.status === 'FAILED') {
      stopPreviewPolling()
      return
    }
    if (!isPreviewReady.value) {
      schedulePreviewPoll()
    } else {
      stopPreviewPolling()
    }
  } catch (error: unknown) {
    stopPreviewPolling()
    toast.add({
      title: 'Preview refresh failed',
      description: extractApiErrorMessage(error, 'Failed to refresh IIIF preview status'),
      color: 'error'
    })
  }
}

async function cancelImport() {
  if (!job.value) return
  isCancelling.value = true
  try {
    job.value = await $fetch<IiifImportJob>(`/api/workspaces/${props.workspaceId}/projects/${props.projectId}/iiif-import/jobs/${job.value.id}`, {
      method: 'DELETE'
    })
    iiifImportJobsStore.upsertJob(job.value)
    stopPolling()
    if (job.value && isTerminalJobStatus(job.value.status)) {
      await handleFinishedJob(job.value)
    }
  } catch (error: unknown) {
    toast.add({
      title: 'Cancel failed',
      description: extractApiErrorMessage(error, 'Failed to cancel IIIF import'),
      color: 'error'
    })
  } finally {
    isCancelling.value = false
  }
}

function resetPreview() {
  preview.value = null
  job.value = null
  selectedCanvasIds.value = []
  rangeStart.value = null
  rangeEnd.value = null
  hasReportedJobFinished.value = false
  stopPolling()
  stopPreviewPolling()
}

async function close(imported: boolean) {
  stopPolling()
  stopPreviewPolling()
  emit('close', imported)
}

onMounted(() => {
  realtimeUnsubscribe = realtime.subscribe((message) => {
    if (message.type !== 'JOB_UPDATED') return
    const payload = message.payload as { kind?: unknown, jobId?: unknown } | null
    if (payload?.kind !== 'IIIF_IMPORT' || payload.jobId !== job.value?.id || realtimeRefreshTimer) return
    realtimeRefreshTimer = setTimeout(() => {
      realtimeRefreshTimer = null
      void refreshJob()
    }, 50)
  })
})

watch([
  () => realtime.connectionStatus.value,
  () => realtime.isPageVisible.value
], ([, pageVisible], previous) => {
  const [, previouslyVisible] = previous ?? []
  if (!pageVisible) {
    stopPreviewPolling()
  } else if (previouslyVisible === false && isPreviewRunning.value) {
    void refreshPreviewJob()
  }
  if (pageVisible && previouslyVisible === false && job.value && !isTerminalJobStatus(job.value.status)) {
    void refreshJob()
    return
  }
  schedulePoll()
})

onBeforeUnmount(() => {
  stopPolling()
  stopPreviewPolling()
  if (realtimeRefreshTimer) clearTimeout(realtimeRefreshTimer)
  realtimeUnsubscribe?.()
})

function shouldRefreshProjectPages(): boolean {
  if (!job.value) return false
  return job.value.processedCanvases > 0
}

function isCanvasSelected(canvasId: string): boolean {
  return selectedCanvasIds.value.includes(canvasId)
}

function setCanvasSelected(canvasId: string, selected: boolean | 'indeterminate') {
  if (selected === 'indeterminate') return
  const next = new Set(selectedCanvasIds.value)
  if (selected) {
    next.add(canvasId)
  } else {
    next.delete(canvasId)
  }
  selectedCanvasIds.value = orderedSelectedCanvasIds(next)
}

function orderedSelectedCanvasIds(ids: Iterable<string>): string[] {
  const selected = new Set(ids)
  return importableCanvases.value
    .filter(canvas => selected.has(canvas.canvasId))
    .map(canvas => canvas.canvasId)
}

function selectAllImportableCanvases() {
  selectedCanvasIds.value = importableCanvases.value.map(canvas => canvas.canvasId)
  rangeStart.value = importableCanvases.value[0]?.index ?? null
  rangeEnd.value = importableCanvases.value[importableCanvases.value.length - 1]?.index ?? null
}

function clearCanvasSelection() {
  selectedCanvasIds.value = []
}

function applyCanvasRange() {
  if (rangeStart.value == null || rangeEnd.value == null) {
    toast.add({
      title: 'Range required',
      description: 'Choose a start and end canvas index first.',
      color: 'warning'
    })
    return
  }

  const start = Math.min(rangeStart.value, rangeEnd.value)
  const end = Math.max(rangeStart.value, rangeEnd.value)
  selectedCanvasIds.value = importableCanvases.value
    .filter(canvas => canvas.index >= start && canvas.index <= end)
    .map(canvas => canvas.canvasId)
}

function submitCurrentStep() {
  if (currentStep.value === 'source') {
    void requestPreview()
    return
  }
  if (currentStep.value === 'preview' && isPreviewReady.value) {
    void startImport()
  }
}
</script>

<template>
  <UiResponsiveSlideover
    header-accent
    side="right"
    :ui="{ content: 'w-full max-w-[96vw] sm:max-w-[92vw] xl:max-w-[1120px] flex flex-col' }"
    :close="{ onClick: () => close(shouldRefreshProjectPages()) }"
  >
    <template #header>
      <UiSlideoverHeader title="Import IIIF" icon="i-lucide-image-plus" description="Preview and import pages from an IIIF source." />
    </template>

    <template #body>
      <UForm :id="formId" class="space-y-5" @submit="submitCurrentStep">
        <template v-if="currentStep === 'source'">
          <div class="space-y-2">
            <p class="text-sm text-muted">
              Import a public IIIF Presentation manifest into this project. Each importable canvas becomes a page with one local `iiif` image variant.
            </p>
            <UTabs
              v-model="sourceMode"
              :items="sourceTabs"
              :content="false"
              color="neutral"
              class="w-full"
              :ui="{ trigger: 'grow justify-center' }"
            />
          </div>

          <div v-if="sourceMode === 'url'" class="space-y-2">
            <UFormField label="Manifest URL" required>
              <UInput
                v-model="manifestUrl"
                placeholder="https://example.org/iiif/manifest.json"
              />
            </UFormField>
          </div>

          <div v-else class="space-y-2">
            <UFormField label="Manifest File" required>
              <UFileUpload
                v-model="manifestFile"
                accept=".json,application/json,application/ld+json"
                dropzone
                icon="i-lucide-file-up"
                label="Drop manifest here"
                description="JSON or JSON-LD; drag and drop or click to browse"
                class="min-h-40 w-full"
              />
            </UFormField>
          </div>
        </template>

        <template v-else-if="currentStep === 'preview' && preview">
          <UAlert
            v-if="preview.errorMessage"
            icon="i-lucide-circle-alert"
            color="error"
            variant="subtle"
            title="Preview failed"
            :description="preview.errorMessage"
          />

          <section class="overflow-hidden rounded-md border border-default">
            <div class="flex items-start gap-3 p-4">
              <div class="flex size-10 shrink-0 items-center justify-center rounded-md bg-elevated">
                <UIcon
                  :name="isCollectionPreview ? 'i-lucide-library' : 'i-lucide-book-open'"
                  class="size-5 text-muted"
                />
              </div>
              <div class="min-w-0 flex-1">
                <h3 class="line-clamp-2 font-semibold text-highlighted">
                  {{ preview.manifest?.label || 'IIIF manifest' }}
                </h3>
                <p class="mt-0.5 truncate text-sm text-muted">
                  {{ manifestMeta }}
                </p>
              </div>
            </div>

            <div v-if="isPreviewRunning" class="space-y-2 border-t border-default px-4 py-3">
              <div class="flex items-center justify-between gap-3 text-sm">
                <span class="text-muted">{{ preview.phase || 'Preparing preview' }}</span>
                <span class="tabular-nums text-muted">{{ preview.processedCanvases }} / {{ preview.totalCanvases || '…' }}</span>
              </div>
              <UProgress :model-value="previewProgressValue" :max="100" size="sm" />
            </div>

            <dl class="grid grid-cols-2 divide-default border-t border-default sm:grid-cols-4 sm:divide-x">
              <div
                v-for="stat in previewStats"
                :key="stat.label"
                class="px-4 py-3"
              >
                <dt class="text-xs text-muted">
                  {{ stat.label }}
                </dt>
                <dd class="mt-0.5 text-lg font-semibold tabular-nums text-highlighted">
                  {{ stat.value }}
                </dd>
                <dd v-if="stat.hint" class="text-xs text-dimmed">
                  {{ stat.hint }}
                </dd>
              </div>
            </dl>
          </section>

          <section class="space-y-3">
            <h3 class="text-sm font-semibold text-highlighted">
              Import options
            </h3>
            <div class="divide-y divide-default rounded-md border border-default">
              <div class="grid gap-3 p-4 sm:grid-cols-[10rem_1fr]">
                <div>
                  <div class="text-sm font-medium text-highlighted">
                    Images
                  </div>
                  <div class="text-xs text-muted">
                    Where the page images live
                  </div>
                </div>
                <URadioGroup
                  v-if="canLinkImages"
                  v-model="imageMode"
                  :items="imageModeItems"
                  variant="card"
                  orientation="horizontal"
                  :ui="{ fieldset: 'grid gap-2 sm:grid-cols-2', item: 'items-start' }"
                />
                <p v-else class="text-sm text-default">
                  Downloaded into LAREX
                  <span class="text-muted">· about {{ formatBytes(preview.estimatedStorageBytes) }} of workspace storage</span>
                </p>
              </div>

              <div class="grid gap-3 p-4 sm:grid-cols-[10rem_1fr]">
                <div>
                  <div class="text-sm font-medium text-highlighted">
                    Annotations
                  </div>
                  <div class="text-xs text-muted">
                    OCR and transcriptions
                  </div>
                </div>
                <p v-if="annotationAvailability.length === 0" class="text-sm text-muted">
                  The manifest links no transcriptions or OCR that LAREX can import.
                </p>
                <div v-else class="space-y-3">
                  <div class="flex flex-wrap gap-1.5">
                    <UBadge
                      v-for="entry in annotationAvailability"
                      :key="entry.kind"
                      color="neutral"
                      variant="subtle"
                    >
                      {{ entry.label }}
                      <span class="tabular-nums text-muted">{{ entry.canvasCount }}/{{ preview.importableCanvasCount }}</span>
                    </UBadge>
                  </div>
                  <USelect
                    v-model="annotationSource"
                    :items="annotationSourceItems"
                    class="w-full sm:max-w-sm"
                    aria-label="Annotation source"
                  />
                  <p
                    v-if="annotationSample && annotationSource !== 'NONE'"
                    class="flex items-start gap-1.5 text-xs"
                    :class="annotationSample.imported ? 'text-success' : 'text-muted'"
                  >
                    <UIcon
                      :name="annotationSample.imported ? 'i-lucide-circle-check' : 'i-lucide-info'"
                      class="mt-px size-3.5 shrink-0"
                    />
                    <span v-if="annotationSample.imported">
                      Checked {{ annotationSample.canvasLabel }}: {{ annotationSample.format }},
                      {{ annotationSample.regionCount }} {{ annotationSample.regionCount === 1 ? 'region' : 'regions' }},
                      {{ annotationSample.lineCount }} {{ annotationSample.lineCount === 1 ? 'line' : 'lines' }}.
                    </span>
                    <span v-else>
                      Checked {{ annotationSample.canvasLabel }}: {{ annotationSample.message }}
                    </span>
                  </p>
                  <p v-if="annotationSource !== 'NONE'" class="text-xs text-muted">
                    Imported annotations become the page's PAGE XML. Replacing an existing page keeps its previous PAGE XML as a version.
                  </p>
                </div>
              </div>
            </div>
          </section>

          <UAlert
            v-if="preview.warnings.length > 0"
            icon="i-lucide-triangle-alert"
            color="warning"
            variant="subtle"
            title="Preview warnings"
            :description="preview.warnings.join(' ')"
            :ui="{ title: 'text-sm', description: 'text-xs' }"
          />

          <section v-if="selectedConflictCanvases.length > 0" class="space-y-3">
            <h3 class="text-sm font-semibold text-highlighted">
              Pages that already exist
              <span class="font-normal text-muted">· {{ selectedConflictCanvases.length }}</span>
            </h3>
            <div class="divide-y divide-default rounded-md border border-warning/40">
              <div
                v-for="canvas in selectedConflictCanvases"
                :key="canvas.canvasId"
                class="space-y-3 p-4"
              >
                <div>
                  <div class="text-sm font-medium text-highlighted">
                    {{ canvas.canvasLabel }}
                    <span class="font-normal text-muted">→ {{ canvas.conflict?.existingPageName }}</span>
                  </div>
                  <div class="text-xs text-muted">
                    {{ canvas.conflict?.message }}
                  </div>
                </div>

                <URadioGroup
                  v-model="ensureResolutionState(canvas.canvasId).action"
                  orientation="horizontal"
                  :items="[
                    { label: 'Skip', value: 'KEEP_EXISTING' },
                    { label: 'Rename', value: 'RENAME' },
                    { label: 'Replace IIIF image', value: 'REPLACE' }
                  ]"
                />

                <UFormField
                  v-if="resolutions[canvas.canvasId]?.action === 'RENAME'"
                  label="New page name"
                  class="sm:max-w-sm"
                >
                  <UInput v-model="ensureResolutionState(canvas.canvasId).pageName" class="w-full" />
                </UFormField>
              </div>
            </div>
          </section>

          <section class="space-y-3">
            <div class="flex flex-wrap items-end justify-between gap-3">
              <h3 class="text-sm font-semibold text-highlighted">
                Canvases
                <span class="font-normal text-muted">· {{ selectedImportableCanvasCount }} of {{ preview.importableCanvasCount }} selected</span>
              </h3>
              <div class="flex flex-wrap items-center gap-2">
                <div class="flex items-center gap-1.5 text-sm text-muted">
                  <UInput
                    v-model="rangeStart"
                    type="number"
                    min="1"
                    size="sm"
                    class="w-20"
                    aria-label="First canvas of range"
                  />
                  <span>to</span>
                  <UInput
                    v-model="rangeEnd"
                    type="number"
                    min="1"
                    size="sm"
                    class="w-20"
                    aria-label="Last canvas of range"
                  />
                  <UButton
                    type="button"
                    color="neutral"
                    variant="outline"
                    size="sm"
                    @click="applyCanvasRange"
                  >
                    Select range
                  </UButton>
                </div>
                <USeparator orientation="vertical" class="h-5" />
                <UButton
                  type="button"
                  color="neutral"
                  variant="ghost"
                  size="sm"
                  @click="selectAllImportableCanvases"
                >
                  All
                </UButton>
                <UButton
                  type="button"
                  color="neutral"
                  variant="ghost"
                  size="sm"
                  @click="clearCanvasSelection"
                >
                  None
                </UButton>
              </div>
            </div>

            <div ref="previewScrollerRef" class="max-h-[32rem] overflow-y-auto rounded-md border border-default">
              <div
                class="relative w-full"
                :style="{ height: `${totalPreviewSize}px` }"
              >
                <div
                  v-for="{ item, canvas } in virtualPreviewRows"
                  :key="String(item.key)"
                  :ref="measurePreviewRow"
                  :data-index="item.index"
                  class="absolute left-0 top-0 w-full border-b border-default last:border-b-0"
                  :style="{ transform: `translateY(${item.start}px)` }"
                >
                  <div
                    class="flex items-start gap-3 px-4 py-2.5"
                    :class="canvas.importable
                      ? ['cursor-pointer hover:bg-elevated/50', { 'opacity-60': !isCanvasSelected(canvas.canvasId) }]
                      : 'opacity-60'"
                    @click="canvas.importable && setCanvasSelected(canvas.canvasId, !isCanvasSelected(canvas.canvasId))"
                  >
                    <UCheckbox
                      :model-value="isCanvasSelected(canvas.canvasId)"
                      :disabled="!canvas.importable"
                      :aria-label="`Import canvas ${canvas.index}`"
                      class="mt-0.5"
                      @click.stop
                      @update:model-value="setCanvasSelected(canvas.canvasId, $event)"
                    />
                    <span class="w-8 shrink-0 pt-px text-right font-mono text-xs tabular-nums text-dimmed">
                      {{ canvas.index }}
                    </span>
                    <div class="min-w-0 flex-1">
                      <div class="flex items-baseline gap-2">
                        <span class="truncate text-sm font-medium text-highlighted">
                          {{ canvas.canvasLabel }}
                        </span>
                        <span
                          v-if="canvas.pageName && canvas.pageName !== canvas.canvasLabel"
                          class="truncate text-xs text-muted"
                        >
                          → {{ canvas.pageName }}
                        </span>
                      </div>
                      <div class="mt-0.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-muted">
                        <span v-if="isCollectionPreview && canvas.sourceManifestLabel" class="truncate">
                          {{ canvas.sourceManifestLabel }}
                        </span>
                        <span v-if="imageMode !== 'LINK'" class="tabular-nums">
                          {{ formatCanvasEstimatedSize(canvas.estimatedBytes) }}
                        </span>
                        <UBadge
                          v-for="kind in canvas.annotationKinds ?? []"
                          :key="kind"
                          color="neutral"
                          variant="soft"
                          size="sm"
                        >
                          {{ annotationKindLabel(kind) }}
                        </UBadge>
                      </div>
                      <p v-if="canvas.warnings.length > 0" class="mt-1 text-xs text-warning">
                        {{ canvas.warnings.join(' ') }}
                      </p>
                    </div>
                    <UBadge
                      v-if="!canvas.importable"
                      color="warning"
                      variant="subtle"
                      size="sm"
                    >
                      Skipped
                    </UBadge>
                    <UBadge
                      v-else-if="canvas.conflict"
                      color="warning"
                      variant="subtle"
                      size="sm"
                    >
                      Page exists
                    </UBadge>
                  </div>
                </div>
              </div>
            </div>
          </section>
        </template>

        <template v-else-if="currentStep === 'running' && job">
          <UAlert
            color="info"
            variant="subtle"
            :title="job.status === 'PENDING' ? 'IIIF import queued' : 'IIIF import running'"
            :description="job.status === 'PENDING'
              ? `Position ${job.queuePosition ?? '…'} in the download queue`
              : job.manifest?.label || undefined"
          >
            <template #icon>
              <UIcon
                :name="job.status === 'PENDING' ? 'i-lucide-clock-3' : 'i-lucide-loader-circle'"
                :class="['size-5', { 'animate-spin': job.status !== 'PENDING' }]"
              />
            </template>
          </UAlert>

          <div class="space-y-2">
            <div class="flex justify-between text-sm">
              <span>{{ job.status === 'PENDING' ? 'Waiting for download slot' : jobProgressValue === null ? 'Preparing import' : 'Import progress' }}</span>
              <span>
                {{ job.processedCanvases + job.skippedCanvases + job.failedCanvases }} / {{ job.totalCanvases }}
                <template v-if="jobProgressValue !== null">
                  ({{ job.progressPercent }}%)
                </template>
              </span>
            </div>
            <UProgress
              :model-value="jobProgressValue"
            />
          </div>

          <p v-if="isRefreshingProjectData" class="text-xs text-muted">
            Refreshing project data…
          </p>

          <div class="grid grid-cols-3 gap-3 text-sm">
            <div class="rounded-sm border border-default p-3">
              <div class="text-muted">
                Imported
              </div>
              <div class="font-medium">
                {{ job.processedCanvases }}
              </div>
            </div>
            <div class="rounded-sm border border-default p-3">
              <div class="text-muted">
                Skipped
              </div>
              <div class="font-medium">
                {{ job.skippedCanvases }}
              </div>
            </div>
            <div class="rounded-sm border border-default p-3">
              <div class="text-muted">
                Failed
              </div>
              <div class="font-medium">
                {{ job.failedCanvases }}
              </div>
            </div>
          </div>
        </template>

        <template v-else-if="currentStep === 'done' && job">
          <UAlert
            :icon="jobOutcomeTone === 'success' ? 'i-lucide-check-circle' : jobOutcomeTone === 'warning' ? 'i-lucide-triangle-alert' : 'i-lucide-alert-circle'"
            :color="jobOutcomeTone"
            variant="subtle"
            :title="jobOutcomeTitle"
            :description="jobOutcomeDescription"
          />

          <div class="grid grid-cols-3 gap-3 text-sm">
            <div class="rounded-sm border border-default p-3">
              <div class="text-muted">
                Imported
              </div>
              <div class="font-medium">
                {{ job.processedCanvases }}
              </div>
            </div>
            <div class="rounded-sm border border-default p-3">
              <div class="text-muted">
                Skipped
              </div>
              <div class="font-medium">
                {{ job.skippedCanvases }}
              </div>
            </div>
            <div class="rounded-sm border border-default p-3">
              <div class="text-muted">
                Failed
              </div>
              <div class="font-medium">
                {{ job.failedCanvases }}
              </div>
            </div>
          </div>

          <div v-if="job.results.length > 0" class="space-y-2">
            <div class="text-sm font-medium">
              Results
            </div>
            <div class="h-full overflow-y-auto space-y-2">
              <div
                v-for="result in job.results"
                :key="`${result.canvasId}-${result.status}`"
                class="rounded-sm border border-default p-3"
              >
                <div class="flex items-start justify-between gap-3">
                  <div>
                    <div class="font-medium">
                      {{ result.canvasLabel }}
                    </div>
                    <div class="text-xs text-muted">
                      {{ result.finalPageName || result.requestedPageName }}
                    </div>
                    <div class="text-xs text-muted">
                      {{ result.message }}
                    </div>
                  </div>
                  <UBadge
                    :color="result.status === 'IMPORTED' ? 'success' : result.status === 'SKIPPED' ? 'warning' : 'error'"
                    variant="subtle"
                  >
                    {{ result.status }}
                  </UBadge>
                </div>
              </div>
            </div>
          </div>
        </template>
      </UForm>
    </template>

    <template #footer>
      <div class="flex justify-end gap-2">
        <UiDialogAction
          v-if="currentStep === 'source'"
          shortcut="cancel"
          color="neutral"
          variant="ghost"
          @click="close(false)"
        >
          Cancel
        </UiDialogAction>

        <UiDialogAction
          v-if="currentStep === 'preview'"
          shortcut="cancel"
          color="neutral"
          variant="ghost"
          @click="resetPreview"
        >
          Back
        </UiDialogAction>

        <UiDialogAction
          v-if="currentStep === 'running'"
          shortcut="discard"
          color="warning"
          variant="ghost"
          :loading="isCancelling"
          @click="cancelImport"
        >
          Cancel Import
        </UiDialogAction>

        <UiDialogAction
          v-if="currentStep === 'done' && (job?.failedCanvases ?? 0) > 0"
          shortcut="secondary"
          color="neutral"
          variant="ghost"
          :loading="isRetryingFailedImport"
          @click="retryFailedImport"
        >
          Retry Failed
        </UiDialogAction>

        <UiDialogAction
          v-if="currentStep === 'done'"
          shortcut="cancel"
          color="primary"
          variant="solid"
          @click="close(shouldRefreshProjectPages())"
        >
          Close
        </UiDialogAction>

        <UiDialogAction
          v-if="currentStep === 'source'"
          shortcut="primary"
          type="submit"
          :form="formId"
          color="primary"
          variant="solid"
          :loading="isLoadingPreview"
          :disabled="(sourceMode === 'url' && !manifestUrl.trim()) || (sourceMode === 'file' && !manifestFile)"
        >
          Preview Import
        </UiDialogAction>

        <UiDialogAction
          v-if="currentStep === 'preview' && isPreviewRunning"
          shortcut="primary"
          color="primary"
          variant="solid"
          :loading="true"
          disabled
        >
          Preparing Preview
        </UiDialogAction>

        <UiDialogAction
          v-if="currentStep === 'preview' && isPreviewReady"
          shortcut="primary"
          type="submit"
          :form="formId"
          color="primary"
          variant="solid"
          :loading="isStartingImport"
          :disabled="!hasImportableCanvases || selectedImportableCanvasCount === 0"
        >
          Start Import
        </UiDialogAction>
      </div>
    </template>
  </UiResponsiveSlideover>
</template>
