<script setup lang="ts">
import type { DropdownMenuItem } from '@nuxt/ui'
import ActionRunLogsModal from '@/components/action/run-logs-modal.vue'
import type {
  StatusJob
} from '@/utils/status-center'

function uploadErrorMessage(message: string): string {
  return message.trimStart().startsWith('Invalid PAGE XML:')
    ? 'Upload failed: invalid PAGE XML.'
    : message
}

withDefaults(defineProps<{
  showClose?: boolean
  showMinimize?: boolean
  minimized?: boolean
  compact?: boolean
}>(), {
  showClose: false,
  showMinimize: false,
  minimized: false,
  compact: false
})

const emit = defineEmits<{
  close: []
  toggleMinimized: []
}>()

const uploadStore = useUploadStore()
const uploadSessionActions = useUploadSessionActions()
const actionRunsStore = useActionRunsStore()
const backgroundJobsStore = useBackgroundJobsStore()
const iiifImportJobsStore = useIiifImportJobsStore()
const toast = useToast()
const workspaceStore = useWorkspaceStore()
const { user } = useUserSession()
const overlay = useOverlay()
const creatorLabels = useState<Record<string, string>>('app.statusCenter.creatorLabels', () => ({}))
const resolvingCreatorIds = new Set<string>()
const realtime = useRealtimeSocket()
const UChatShimmer = resolveComponent('UChatShimmer')
const {
  issues,
  retryIssue,
  resolveIssue,
  isRetrying
} = useStatusIssues()

const {
  autoOpenJobsPanel,
  jobs,
  scopedJobs,
  scopedOwnJobs,
  currentWorkspaceOnly,
  filteredJobs,
  jobScope,
  activeJobs,
  activeCountLabel,
  completedCountLabel,
  issueCountLabel,
  headerTitle,
  overallProgress
} = useStatusCenter()

const filteredTerminalJobs = computed(() => filteredJobs.value.filter(job => job.terminal))
const scopeTabs = computed(() => [
  { label: `My jobs (${scopedOwnJobs.value.length})`, value: 'mine' },
  { label: `All visible jobs (${scopedJobs.value.length})`, value: 'all' }
])
const settingsItems = computed<DropdownMenuItem[]>(() => [
  {
    label: 'Auto-show new jobs',
    type: 'checkbox',
    checked: autoOpenJobsPanel.value,
    onUpdateChecked: (checked: boolean) => { autoOpenJobsPanel.value = checked },
    onSelect: (event: Event) => event.preventDefault()
  },
  {
    label: 'Current workspace only',
    type: 'checkbox',
    checked: currentWorkspaceOnly.value,
    disabled: !workspaceStore.currentWorkspace,
    onUpdateChecked: (checked: boolean) => { currentWorkspaceOnly.value = checked },
    onSelect: (event: Event) => event.preventDefault()
  }
])

watch(jobs, async (currentJobs) => {
  const ids = [...new Set(currentJobs.map(getJobCreatorId))].filter((id): id is string =>
    !!id && id !== user.value?.id && !(id in creatorLabels.value) && !resolvingCreatorIds.has(id)
  )
  ids.forEach(id => resolvingCreatorIds.add(id))
  try {
    for (let start = 0; start < ids.length; start += 100) {
      const batch = ids.slice(start, start + 100)
      const labels = await $fetch<Record<string, string>>('/api/users/labels', { query: { ids: batch.join(',') } })
      creatorLabels.value = { ...creatorLabels.value, ...Object.fromEntries(batch.map(id => [id, labels[id] || id])) }
    }
  } catch {
    // The creator ID remains available if the user directory cannot be reached.
  } finally {
    ids.forEach(id => resolvingCreatorIds.delete(id))
  }
}, { immediate: true })

function jobContext(job: StatusJob): string {
  const creatorId = getJobCreatorId(job)
  const creator = isOwnStatusJob(job, user.value?.id) ? 'You' : creatorId ? creatorLabels.value[creatorId] || creatorId : 'Unknown user'
  const workspaceId = getJobWorkspaceId(job)
  const workspace = workspaceStore.workspaces.find(value => value.id === workspaceId)
    || (workspaceStore.currentWorkspace?.id === workspaceId ? workspaceStore.currentWorkspace : null)
  const workspaceLabel = workspace
    ? getWorkspaceDisplayName({ name: workspace.name, isPersonal: workspace.isPersonal, ownerUsername: workspace.ownerUsername })
    : workspaceId ? 'Workspace unavailable' : 'Local job'
  const projectLabel = formatJobProjects(getJobProjects(job))
  return projectLabel ? `${creator} · ${workspaceLabel} · ${projectLabel}` : `${creator} · ${workspaceLabel}`
}

function jobContextTitle(job: StatusJob): string {
  const projects = getJobProjects(job)
  return projects.length > 1
    ? `${jobContext(job)}\n${projects.map(project => project.name).join('\n')}`
    : jobContext(job)
}

function openJobLogs(job: Extract<StatusJob, { kind: 'action' }>) {
  void overlay.create(ActionRunLogsModal, { destroyOnClose: true }).open({
    workspaceId: job.run.workspaceId,
    runId: job.id,
    title: `${job.title} logs`,
    description: `${jobContext(job)} · ${job.subtitle}`
  })
}

function openWorkflowStepLogs(job: Extract<StatusJob, { kind: 'workflow' }>, runId: string, name: string) {
  void overlay.create(ActionRunLogsModal, { destroyOnClose: true }).open({
    workspaceId: job.workflow.workspaceId, runId,
    title: `${name} logs`, description: `${job.title} · ${jobContext(job)}`
  })
}

const jobCollapseOverrides = ref<Map<string, boolean>>(new Map())
const dismissingJobKeys = ref<Set<string>>(new Set())
const clearingCompletedJobs = ref(false)

const realtimeStatus = computed(() => {
  if (realtime.connectionStatus.value === 'connected') {
    return { label: 'Realtime connected', icon: 'i-lucide-wifi', color: 'text-success' }
  }
  if (realtime.connectionStatus.value === 'connecting') {
    return { label: 'Reconnecting…', icon: 'i-lucide-loader-circle', color: 'text-warning' }
  }
  return { label: 'Using HTTP fallback', icon: 'i-lucide-wifi-off', color: 'text-warning' }
})

const fileStatusIcons: Record<string, string> = {
  pending: 'i-lucide-clock',
  uploading: 'i-lucide-upload',
  uploaded: 'i-lucide-check',
  processing: 'i-lucide-loader-circle',
  completed: 'i-lucide-check-circle',
  failed: 'i-lucide-x-circle',
  conflict: 'i-lucide-alert-triangle',
  skipped: 'i-lucide-skip-forward'
}

const issueSeverityMeta: Record<string, { color: 'error' | 'warning' | 'neutral', icon: string }> = {
  error: { color: 'error', icon: 'i-lucide-alert-circle' },
  warning: { color: 'warning', icon: 'i-lucide-triangle-alert' },
  info: { color: 'neutral', icon: 'i-lucide-info' }
}
const fallbackIssueSeverityMeta = issueSeverityMeta.warning!

watch(jobs, (currentJobs) => {
  const currentKeys = new Set(currentJobs.map(getJobKey))
  jobCollapseOverrides.value = new Map(Array.from(jobCollapseOverrides.value).filter(([key]) => currentKeys.has(key)))
})

function formatBytes(bytes: number): string {
  if (bytes === 0) return '0 B'
  const k = 1024
  const sizes = ['B', 'KB', 'MB', 'GB']
  const i = Math.floor(Math.log(bytes) / Math.log(k))
  return `${parseFloat((bytes / Math.pow(k, i)).toFixed(1))} ${sizes[i]}`
}

function canCancelJob(job: StatusJob): boolean {
  if (job.kind === 'background') return false
  if (job.kind === 'workflow') return job.workflow.canCancel && job.active && job.status !== 'CANCEL_REQUESTED'
  if (job.kind === 'upload') {
    return job.upload.cancelable !== false && isActiveUpload(job.upload.status)
  }
  if (job.kind === 'action') {
    return job.run.canCancel && isActiveAction(job.run.status)
  }
  return isActiveIiifImport(job.iiifJob.status)
}

function isCancellingJob(job: StatusJob): boolean {
  if (job.kind === 'background') return false
  if (job.kind === 'upload') return uploadStore.isCancelling(job.id)
  if (job.kind === 'action' || job.kind === 'workflow') return actionRunsStore.isCancelling(job.id)
  return iiifImportJobsStore.isCancelling(job.id)
}

function isJobCollapsed(job: StatusJob): boolean {
  return jobCollapseOverrides.value.get(getJobKey(job)) ?? !job.active
}

function toggleJobCollapsed(job: StatusJob) {
  const key = getJobKey(job)
  const next = new Map(jobCollapseOverrides.value)
  next.set(key, !isJobCollapsed(job))
  jobCollapseOverrides.value = next
}

function isDismissingJob(job: StatusJob): boolean {
  return dismissingJobKeys.value.has(getJobKey(job))
}

function canRetryJob(job: StatusJob): boolean {
  return job.kind === 'background' && job.status === 'FAILED' && backgroundJobsStore.canRetryJob(job.id)
}

function isRetryingJob(job: StatusJob): boolean {
  return job.kind === 'background' && backgroundJobsStore.isRetrying(job.id)
}

function setDismissingJob(job: StatusJob, value: boolean) {
  const key = getJobKey(job)
  const next = new Set(dismissingJobKeys.value)
  if (value) {
    next.add(key)
  } else {
    next.delete(key)
  }
  dismissingJobKeys.value = next
}

async function cancelJob(job: StatusJob) {
  if (!canCancelJob(job) || isCancellingJob(job)) return
  try {
    if (job.kind === 'upload') {
      await uploadSessionActions.cancelUploadBySessionId(job.id)
    } else if (job.kind === 'workflow') {
      await actionRunsStore.cancelWorkflowRun(job.workflow)
    } else if (job.kind === 'action') {
      await actionRunsStore.cancelRun(job.run)
    } else if (job.kind === 'iiif') {
      await iiifImportJobsStore.cancelJob(job.iiifJob)
    }
  } catch (error) {
    const message = error instanceof Error ? error.message : 'Could not cancel job.'
    toast.add({
      title: 'Cancel failed',
      description: message,
      color: 'error',
      icon: 'i-lucide-alert-circle'
    })
  }
}

async function dismissJob(job: StatusJob) {
  if (isDismissingJob(job)) return
  setDismissingJob(job, true)
  try {
    if (job.kind === 'upload') {
      uploadStore.removeUpload(job.id)
    } else if (job.kind === 'workflow') {
      await actionRunsStore.dismissWorkflowRun(job.workflow)
    } else if (job.kind === 'action') {
      await actionRunsStore.dismissRun(job.run)
    } else if (job.kind === 'background') {
      backgroundJobsStore.removeJob(job.id)
    } else {
      await iiifImportJobsStore.dismissJob(job.iiifJob)
    }
  } catch (error) {
    const message = error instanceof Error ? error.message : 'Could not persist dismissal.'
    toast.add({
      title: 'Dismissed locally',
      description: message,
      color: 'warning',
      icon: 'i-lucide-alert-triangle'
    })
  } finally {
    setDismissingJob(job, false)
  }
}

async function retryJob(job: StatusJob) {
  if (!canRetryJob(job) || isRetryingJob(job)) return
  try {
    await backgroundJobsStore.retryJob(job.id)
  } catch (error) {
    const message = error instanceof Error ? error.message : 'Could not retry job.'
    toast.add({
      title: 'Retry failed',
      description: message,
      color: 'error',
      icon: 'i-lucide-alert-circle'
    })
  }
}

async function clearCompletedJobs() {
  if (clearingCompletedJobs.value) return
  clearingCompletedJobs.value = true
  try {
    await Promise.all(filteredTerminalJobs.value.map(dismissJob))
  } catch (error) {
    const message = error instanceof Error ? error.message : 'Could not persist all dismissals.'
    toast.add({
      title: 'Cleared locally',
      description: message,
      color: 'warning',
      icon: 'i-lucide-alert-triangle'
    })
  } finally {
    clearingCompletedJobs.value = false
  }
}

function closePanel() {
  emit('close')
}

function toggleMinimized() {
  emit('toggleMinimized')
}

function actionStatusDetail(job: Extract<StatusJob, { kind: 'action' }>) {
  if (job.run.queuePosition && job.run.queuePosition > 0) {
    return `Queue position ${job.run.queuePosition}`
  }
  return job.run.statusMessage || job.run.processorKey
}

function shouldUseJobShimmer(job: StatusJob) {
  return (job.kind === 'action' || job.kind === 'workflow' || job.kind === 'background' || job.kind === 'iiif') && job.active
}

function backgroundJobDetail(job: Extract<StatusJob, { kind: 'background' }>) {
  return job.backgroundJob.error || job.backgroundJob.detail || job.subtitle
}

function iiifJobDetail(job: Extract<StatusJob, { kind: 'iiif' }>) {
  if (job.iiifJob.queuePosition && job.iiifJob.queuePosition > 0) {
    return `Queue position ${job.iiifJob.queuePosition}`
  }
  if (job.iiifJob.status === 'IMPORTING') {
    return `${job.iiifJob.processedCanvases} / ${job.iiifJob.totalCanvases} canvases processed`
  }
  return job.iiifJob.errorMessage || job.subtitle
}
</script>

<template>
  <div
    :class="[
      minimized ? 'w-[min(16rem,calc(100vw-2rem))]' : compact ? 'w-[min(22rem,calc(100vw-2rem))]' : 'w-[min(28rem,calc(100vw-2rem))]',
      'overflow-hidden'
    ]"
  >
    <div :class="['flex items-center justify-between gap-3 border-b border-default', minimized || compact ? 'px-3 py-2' : 'px-4 py-3']">
      <div class="flex min-w-0 items-center gap-2">
        <UIcon :class="minimized ? 'size-4' : 'size-5'" name="i-lucide-activity" class="shrink-0 text-primary" />
        <div class="min-w-0">
          <p :class="minimized ? 'text-xs' : 'text-sm'" class="truncate font-semibold">
            {{ headerTitle }}
          </p>
          <p v-if="!minimized" class="truncate text-xs text-muted">
            {{ activeJobs.length > 0 ? activeCountLabel : issues.length > 0 ? issueCountLabel : completedCountLabel }}
          </p>
        </div>
      </div>
      <div class="flex items-center gap-1">
        <span
          role="img"
          :aria-label="realtimeStatus.label"
          :title="realtimeStatus.label"
          class="inline-flex shrink-0 items-center"
        >
          <UIcon
            :name="realtimeStatus.icon"
            :class="realtimeStatus.color"
            class="size-3.5"
            aria-hidden="true"
          />
        </span>
        <UDropdownMenu :items="settingsItems" :content="{ align: 'end' }">
          <UButton
            icon="i-lucide-ellipsis-vertical"
            color="neutral"
            variant="ghost"
            size="xs"
            aria-label="Job panel settings"
          />
        </UDropdownMenu>
        <UButton
          v-if="showMinimize"
          :icon="minimized ? 'i-lucide-chevron-up' : 'i-lucide-minus'"
          variant="ghost"
          size="xs"
          :aria-label="minimized ? 'Expand jobs panel' : 'Minimize jobs panel'"
          @click="toggleMinimized"
        />
        <UButton
          v-if="showClose"
          icon="i-lucide-x"
          variant="ghost"
          size="xs"
          aria-label="Close jobs panel"
          @click="closePanel"
        />
      </div>
    </div>

    <div v-if="minimized" class="px-3 py-2">
      <div class="flex items-center justify-between text-xs">
        <span class="text-muted">
          <template v-if="issues.length > 0">
            {{ issueCountLabel }}
          </template>
          <template v-else-if="activeJobs.length > 0">
            {{ activeJobs.length }} job{{ activeJobs.length === 1 ? '' : 's' }} running
          </template>
          <template v-else>
            {{ completedCountLabel }}
          </template>
        </span>
        <span v-if="activeJobs.length > 0" class="font-medium text-xs">
          {{ overallProgress === null ? 'Processing' : `${overallProgress}%` }}
        </span>
      </div>
      <UProgress
        v-if="activeJobs.length > 0"
        :model-value="overallProgress"
        size="xs"
        class="mt-0.5"
      />
    </div>

    <template v-else>
      <UTabs
        v-model="jobScope"
        :items="scopeTabs"
        variant="link"
        :content="false"
        class="px-3 pt-2"
        size="sm"
      />
      <div :class="[compact ? 'max-h-[min(60vh,24rem)]' : 'max-h-110', 'overflow-y-auto']">
        <div v-if="issues.length === 0 && filteredJobs.length === 0" class="px-4 py-6 text-center text-sm text-muted">
          No jobs to show
        </div>

        <div v-else class="divide-y divide-default">
          <div
            v-for="issue in issues"
            :key="issue.id"
            class="px-4 py-3"
          >
            <div class="flex items-start justify-between gap-3">
              <div class="flex min-w-0 items-start gap-2">
                <UIcon
                  :name="issueSeverityMeta[issue.severity]?.icon || fallbackIssueSeverityMeta.icon"
                  :class="issue.severity === 'error' ? 'text-error' : issue.severity === 'warning' ? 'text-warning' : 'text-muted'"
                  class="mt-0.5 size-4 shrink-0"
                />
                <div class="min-w-0">
                  <p class="truncate text-sm font-medium">
                    {{ issue.title }}
                  </p>
                  <p class="mt-1 text-xs text-muted">
                    {{ issue.message }}
                  </p>
                  <p class="mt-1 text-[11px] uppercase tracking-wide text-muted">
                    {{ issue.source.replace(/-/g, ' ') }}
                  </p>
                </div>
              </div>
              <UBadge
                :color="issueSeverityMeta[issue.severity]?.color || fallbackIssueSeverityMeta.color"
                size="xs"
                variant="soft"
              >
                {{ issue.severity }}
              </UBadge>
            </div>

            <div class="mt-2 flex items-center gap-2 pl-6">
              <UButton
                v-if="issue.retryLabel"
                variant="ghost"
                size="xs"
                icon="i-lucide-rotate-cw"
                :loading="isRetrying(issue.id)"
                @click="() => { void retryIssue(issue.id) }"
              >
                {{ issue.retryLabel }}
              </UButton>
              <UButton
                variant="ghost"
                size="xs"
                icon="i-lucide-x"
                @click="resolveIssue(issue.id)"
              >
                Dismiss
              </UButton>
            </div>
          </div>

          <div
            v-for="job in filteredJobs"
            :key="`${job.kind}:${job.id}`"
            class="px-4 py-3"
          >
            <div class="flex items-start justify-between gap-3">
              <div class="flex min-w-0 items-start gap-1">
                <UButton
                  :icon="isJobCollapsed(job) ? 'i-lucide-chevron-right' : 'i-lucide-chevron-down'"
                  variant="ghost"
                  size="xs"
                  class="-ml-1 mt-0.5 shrink-0"
                  :aria-label="isJobCollapsed(job) ? 'Expand job' : 'Collapse job'"
                  @click="toggleJobCollapsed(job)"
                />
                <UIcon :name="job.icon" class="mt-0.5 size-4 shrink-0 text-muted" />
                <div class="min-w-0">
                  <UChatShimmer
                    v-if="shouldUseJobShimmer(job)"
                    :text="job.title"
                    class="max-w-full text-sm font-medium"
                  />
                  <p v-else class="truncate text-sm font-medium">
                    {{ job.title }}
                  </p>
                  <p class="mt-0.5 truncate text-xs text-muted" :title="jobContextTitle(job)">
                    {{ jobContext(job) }}
                  </p>
                </div>
              </div>
              <UBadge :color="job.color" size="xs" variant="soft">
                {{ job.statusLabel }}
              </UBadge>
            </div>

            <Transition
              enter-active-class="transition-all duration-150 ease-out"
              enter-from-class="max-h-0 opacity-0"
              enter-to-class="max-h-80 opacity-100"
              leave-active-class="transition-all duration-150 ease-in"
              leave-from-class="max-h-80 opacity-100"
              leave-to-class="max-h-0 opacity-0"
            >
              <div v-if="!isJobCollapsed(job)" class="overflow-hidden pl-9">
                <div class="mb-2 mt-2">
                  <div class="mb-1 flex items-center justify-between gap-2 text-xs text-muted">
                    <span v-if="job.kind !== 'upload'" class="truncate">
                      <template v-if="job.kind === 'action'">
                        {{ actionStatusDetail(job) }}
                      </template>
                      <template v-else-if="job.kind === 'workflow'">
                        {{ job.subtitle }}
                      </template>
                      <template v-else-if="job.kind === 'background'">
                        {{ backgroundJobDetail(job) }}
                      </template>
                      <template v-else-if="job.kind === 'iiif'">
                        {{ iiifJobDetail(job) }}
                      </template>
                    </span>
                    <span class="shrink-0">{{ job.progressLabel }}</span>
                  </div>
                  <UProgress
                    :model-value="job.progress"
                    :color="job.color"
                    size="sm"
                  />
                </div>

                <p v-if="job.kind === 'action' && job.run.reportCounts" class="mt-1 text-xs text-muted">
                  {{ actionRunCountsLabel(job.run.reportCounts) }}
                </p>
                <p v-if="job.kind === 'upload' && job.upload.error" class="mt-1 text-xs text-error">
                  {{ uploadErrorMessage(job.upload.error) }}
                </p>
                <p v-if="job.kind === 'action' && job.run.errorMessage" class="mt-1 text-xs text-error">
                  {{ job.run.errorMessage }}
                </p>
                <p v-if="job.kind === 'background' && job.backgroundJob.error" class="mt-1 text-xs text-error">
                  {{ job.backgroundJob.error }}
                </p>
                <p v-if="job.kind === 'iiif' && job.iiifJob.errorMessage" class="mt-1 text-xs text-error">
                  {{ job.iiifJob.errorMessage }}
                </p>

                <template v-if="job.kind === 'workflow'">
                  <p v-if="job.workflow.errorMessage" class="mt-1 text-xs text-error">
                    {{ job.workflow.errorMessage }}
                  </p>
                  <ol class="mt-2 max-h-48 space-y-2 overflow-y-auto" aria-label="Workflow steps">
                    <li v-for="(step, index) in job.steps" :key="index" class="flex items-center gap-2 text-xs">
                      <UIcon
                        :name="step.status === 'COMPLETED' ? 'i-lucide-circle-check' : ['FAILED', 'CANCELLED', 'COMPLETED_WITH_ISSUES'].includes(step.status) ? 'i-lucide-circle-alert' : ['PENDING', 'QUEUED', 'DISPATCHING', 'RUNNING', 'IMPORTING_RESULTS', 'CANCEL_REQUESTED'].includes(step.status) ? 'i-lucide-loader-circle' : 'i-lucide-circle-dashed'"
                        :class="step.status === 'COMPLETED' ? 'text-success' : ['FAILED', 'CANCELLED', 'COMPLETED_WITH_ISSUES'].includes(step.status) ? 'text-error' : ['PENDING', 'QUEUED', 'DISPATCHING', 'RUNNING', 'IMPORTING_RESULTS', 'CANCEL_REQUESTED'].includes(step.status) ? 'animate-spin motion-reduce:animate-none text-primary' : 'text-muted'"
                        class="size-3.5 shrink-0"
                      />
                      <div class="min-w-0 flex-1">
                        <p class="truncate">
                          {{ index + 1 }}. {{ step.name }}
                        </p>
                        <p class="text-muted">
                          {{ step.statusLabel }}
                        </p>
                      </div>
                      <UButton
                        v-if="step.runId"
                        icon="i-lucide-scroll-text"
                        :aria-label="`Logs for step ${index + 1}: ${step.name}`"
                        color="neutral"
                        variant="ghost"
                        size="xs"
                        @click="openWorkflowStepLogs(job, step.runId, step.name)"
                      />
                    </li>
                  </ol>
                </template>

                <UCollapsible v-if="job.kind === 'upload' && job.upload.files.length > 0" class="mt-2">
                  <template #trigger="{ open }">
                    <UButton
                      variant="ghost"
                      size="xs"
                      class="w-full justify-between"
                      :trailing-icon="open ? 'i-lucide-chevron-up' : 'i-lucide-chevron-down'"
                    >
                      <span class="text-xs">Files</span>
                    </UButton>
                  </template>

                  <div class="mt-2 max-h-32 space-y-1 overflow-y-auto">
                    <div
                      v-for="file in job.upload.files.slice(0, 20)"
                      :key="file.id || file.fileName"
                      class="flex items-center gap-2 rounded-sm p-1 text-xs hover:bg-elevated"
                    >
                      <UIcon
                        :name="fileStatusIcons[file.status] || 'i-lucide-file'"
                        :class="file.status === 'completed' ? 'text-success' : file.status === 'failed' ? 'text-error' : file.status === 'processing' ? 'animate-spin motion-reduce:animate-none text-primary' : 'text-muted'"
                        class="size-3.5 shrink-0"
                      />
                      <div class="min-w-0 flex-1">
                        <p class="truncate">
                          {{ file.fileName }}
                        </p>
                        <p v-if="file.error" class="mt-1 break-words text-error">
                          {{ uploadErrorMessage(file.error) }}
                        </p>
                      </div>
                      <span class="shrink-0 text-muted">{{ formatBytes(file.fileSize) }}</span>
                    </div>
                    <div v-if="job.upload.totalFiles > job.upload.files.length" class="p-1 text-xs text-muted">
                      ... and {{ job.upload.totalFiles - job.upload.files.length }} more files
                    </div>
                  </div>
                </UCollapsible>

                <div class="mt-2 flex items-center gap-2">
                  <UButton
                    v-if="job.kind === 'action'"
                    variant="ghost"
                    color="neutral"
                    size="xs"
                    icon="i-lucide-scroll-text"
                    @click="openJobLogs(job)"
                  >
                    Logs
                  </UButton>
                  <UButton
                    v-if="canCancelJob(job)"
                    variant="ghost"
                    size="xs"
                    icon="i-lucide-ban"
                    :loading="isCancellingJob(job)"
                    @click="cancelJob(job)"
                  >
                    {{ job.kind === 'action' && job.run.status === 'CANCEL_REQUESTED' ? 'Force cancel' : 'Cancel' }}
                  </UButton>
                  <UButton
                    v-if="canRetryJob(job)"
                    variant="ghost"
                    size="xs"
                    icon="i-lucide-rotate-cw"
                    :loading="isRetryingJob(job)"
                    @click="retryJob(job)"
                  >
                    Retry
                  </UButton>
                  <UButton
                    v-if="job.terminal"
                    variant="ghost"
                    size="xs"
                    icon="i-lucide-trash-2"
                    :loading="isDismissingJob(job)"
                    @click="dismissJob(job)"
                  >
                    Dismiss
                  </UButton>
                </div>
              </div>
            </Transition>
          </div>
        </div>
      </div>
    </template>

    <div
      v-if="!minimized && filteredTerminalJobs.length > 0"
      class="border-t border-default px-4 py-2"
    >
      <UButton
        variant="ghost"
        size="xs"
        icon="i-lucide-check-check"
        class="w-full"
        :loading="clearingCompletedJobs"
        @click="clearCompletedJobs"
      >
        Clear completed
      </UButton>
    </div>
  </div>
</template>
