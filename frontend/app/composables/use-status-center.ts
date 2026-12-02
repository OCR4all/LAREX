import {
  buildStatusJobs,
  getJobKey,
  getJobWorkspaceId,
  isOwnStatusJob,
  shouldAutoOpenStatusPopover
} from '@/utils/status-center'

const IIIF_FALLBACK_POLL_MS = 2500
const IIIF_AUDIT_POLL_MS = 5 * 60 * 1000
let jobPollTimer: ReturnType<typeof setTimeout> | null = null
let jobPollingWatchStop: (() => void) | null = null
let pollSubscriberCount = 0

function startPolling(
  iiifImportJobsStore: ReturnType<typeof useIiifImportJobsStore>,
  realtime: ReturnType<typeof useRealtimeSocket>
) {
  if (!import.meta.client) return
  if (jobPollTimer) clearTimeout(jobPollTimer)
  jobPollTimer = null
  if (!realtime.isPageVisible.value) return
  const delay = realtime.connectionStatus.value === 'connected'
    ? IIIF_AUDIT_POLL_MS
    : IIIF_FALLBACK_POLL_MS
  jobPollTimer = setTimeout(async () => {
    jobPollTimer = null
    if (iiifImportJobsStore.hasActiveJobs) {
      await iiifImportJobsStore.refreshActiveJobs()
    }
    startPolling(iiifImportJobsStore, realtime)
  }, delay)
}

function stopPolling() {
  if (jobPollTimer) {
    clearTimeout(jobPollTimer)
    jobPollTimer = null
  }
  jobPollingWatchStop?.()
  jobPollingWatchStop = null
}

export function useStatusCenter() {
  const editorPreferences = useEditorPreferences()
  const autoOpenJobsPanel = computed({
    get: () => editorPreferences.preferences.value.autoOpenJobsPanel ?? true,
    set: (value: boolean) => editorPreferences.updatePreference(
      'autoOpenJobsPanel', value, { immediate: true }
    )
  })
  const { user } = useUserSession()
  const uploadStore = useUploadStore()
  const actionRunsStore = useActionRunsStore()
  const backgroundJobsStore = useBackgroundJobsStore()
  const iiifImportJobsStore = useIiifImportJobsStore()
  const realtime = useRealtimeSocket()
  const workspaceStore = useWorkspaceStore()
  const { issues, hasIssues } = useStatusIssues()
  const isOverlayOpen = useState('app.statusCenter.overlayOpen', () => false)
  const isOverlayMinimized = useState('app.statusCenter.overlayMinimized', () => false)
  const jobScope = useState<'mine' | 'all'>('app.statusCenter.jobScope', () => 'mine')
  const currentWorkspaceOnly = useState('app.statusCenter.currentWorkspaceOnly', () => false)
  const overlayAnchorId = useState<string | null>('app.statusCenter.overlayAnchorId', () => null)

  const jobs = computed(() => buildStatusJobs(
    uploadStore.uploadsArray,
    actionRunsStore.runsArray,
    backgroundJobsStore.jobsArray,
    iiifImportJobsStore.jobsArray,
    actionRunsStore.workflowRunsArray,
    new Set(Array.from(actionRunsStore.workflowRunsById.values()).flatMap(run => run.stepRunIds))
  ))
  const ownJobs = computed(() => jobs.value.filter(job => isOwnStatusJob(job, user.value?.id)))
  const scopedJobs = computed(() => currentWorkspaceOnly.value && workspaceStore.selectedWorkspaceId
    ? jobs.value.filter(job => getJobWorkspaceId(job) === workspaceStore.selectedWorkspaceId)
    : jobs.value)
  const scopedOwnJobs = computed(() => scopedJobs.value.filter(job => isOwnStatusJob(job, user.value?.id)))
  const filteredJobs = computed(() => jobScope.value === 'mine' ? scopedOwnJobs.value : scopedJobs.value)
  const ownActiveJobKeys = computed(() => ownJobs.value.filter(job => job.active).map(getJobKey))
  const activeJobs = computed(() => jobs.value.filter(job => job.active))
  const terminalJobs = computed(() => jobs.value.filter(job => job.terminal))
  const hasActiveJobs = computed(() => activeJobs.value.length > 0)

  const activeCountLabel = computed(() => `${activeJobs.value.length} active`)
  const completedCountLabel = computed(() => `${terminalJobs.value.length} done`)
  const issueCountLabel = computed(() => `${issues.value.length} issue${issues.value.length === 1 ? '' : 's'}`)

  const headerTitle = computed(() => {
    if (issues.value.length > 0 && activeJobs.value.length === 0) {
      return issues.value[0]?.severity === 'error' ? 'Attention required' : 'Jobs'
    }
    if (activeJobs.value.length === 0) return 'Jobs'
    if (activeJobs.value.length === 1) return activeJobs.value[0]?.statusLabel || 'Jobs'
    return 'Jobs'
  })

  const overallProgress = computed(() => {
    if (activeJobs.value.length === 0) return 0
    if (activeJobs.value.every(job => job.progress === null)) return null
    const total = activeJobs.value.reduce((sum, job) => sum + (job.progress ?? 0), 0)
    return Math.round(total / activeJobs.value.length)
  })

  onMounted(() => {
    pollSubscriberCount += 1
    if (pollSubscriberCount === 1) {
      startPolling(iiifImportJobsStore, realtime)
      jobPollingWatchStop = watch([
        () => realtime.connectionStatus.value,
        () => realtime.isPageVisible.value
      ], ([status, pageVisible], previous) => {
        const [, previouslyVisible] = previous ?? []
        startPolling(iiifImportJobsStore, realtime)
        if (pageVisible && previouslyVisible === false && status !== 'connected' && iiifImportJobsStore.hasActiveJobs) {
          void iiifImportJobsStore.refreshActiveJobs()
        }
      })
    }
    if (workspaceStore.selectedWorkspaceId) {
      void iiifImportJobsStore.refreshWorkspaceJobs(workspaceStore.selectedWorkspaceId)
      void actionRunsStore.refreshWorkspaceRuns(workspaceStore.selectedWorkspaceId).catch(() => {})
    }
  })

  watch(() => workspaceStore.selectedWorkspaceId, (workspaceId) => {
    if (import.meta.client && workspaceId) {
      void iiifImportJobsStore.refreshWorkspaceJobs(workspaceId)
      void actionRunsStore.refreshWorkspaceRuns(workspaceId).catch(() => {})
    }
  })

  onBeforeUnmount(() => {
    pollSubscriberCount = Math.max(0, pollSubscriberCount - 1)
    if (pollSubscriberCount === 0) {
      stopPolling()
    }
  })

  watch(ownActiveJobKeys, (keys, previousKeys) => {
    const previous = new Set(previousKeys)
    if (autoOpenJobsPanel.value && keys.some(key => !previous.has(key))) {
      jobScope.value = 'mine'
      // Ensure newly started jobs remain visible even after switching workspaces.
      if (ownJobs.value.some(job => keys.includes(getJobKey(job)) && !previous.has(getJobKey(job))
        && getJobWorkspaceId(job) !== workspaceStore.selectedWorkspaceId)) {
        currentWorkspaceOnly.value = false
      }
      isOverlayOpen.value = true
      isOverlayMinimized.value = false
    }
  })

  watch(() => issues.value.length, (count, previousCount) => {
    if (shouldAutoOpenStatusPopover(previousCount ?? 0, count)) {
      isOverlayOpen.value = true
      isOverlayMinimized.value = false
    }
  })

  function openOverlay(anchorId: string | null = null) {
    overlayAnchorId.value = anchorId
    isOverlayOpen.value = true
  }

  function closeOverlay() {
    isOverlayOpen.value = false
    overlayAnchorId.value = null
  }

  function toggleOverlay(anchorId: string | null = null) {
    if (isOverlayOpen.value && overlayAnchorId.value === anchorId) {
      closeOverlay()
      return
    }
    openOverlay(anchorId)
  }

  function toggleOverlayMinimized() {
    isOverlayMinimized.value = !isOverlayMinimized.value
  }

  function setOverlayAnchor(anchorId: string | null) {
    overlayAnchorId.value = anchorId
  }

  return {
    autoOpenJobsPanel,
    isOverlayOpen,
    isOverlayMinimized,
    overlayAnchorId,
    jobs,
    ownJobs,
    scopedJobs,
    scopedOwnJobs,
    currentWorkspaceOnly,
    filteredJobs,
    jobScope,
    activeJobs,
    terminalJobs,
    issues,
    hasIssues,
    hasActiveJobs,
    activeCountLabel,
    completedCountLabel,
    issueCountLabel,
    headerTitle,
    overallProgress,
    openOverlay,
    closeOverlay,
    toggleOverlay,
    toggleOverlayMinimized,
    setOverlayAnchor
  }
}
