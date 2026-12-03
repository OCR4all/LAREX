import { isTerminalActionRun, actionRunStatusColor } from '@/utils/action-run-status'
import type { ActiveUpload } from '@/stores/upload.store'
import type { TrackedWorkflowRun, TrackedActionRun } from '@/stores/action-runs.store'
import type { BackgroundJob } from '@/stores/background-jobs.store'
import type { IiifImportJob } from '@/types/iiif-import'

export type JobStatusColor = 'primary' | 'success' | 'error' | 'warning' | 'neutral'

export type StatusJob
  = | {
    kind: 'upload'
    id: string
    title: string
    subtitle: string
    status: string
    statusLabel: string
    progress: number | null
    progressLabel: string
    color: JobStatusColor
    icon: string
    active: boolean
    terminal: boolean
    upload: ActiveUpload
  }
  | {
    kind: 'action'
    id: string
    title: string
    subtitle: string
    status: string
    statusLabel: string
    progress: number | null
    progressLabel: string
    color: JobStatusColor
    icon: string
    active: boolean
    terminal: boolean
    run: TrackedActionRun
  }
  | {
    kind: 'workflow'
    id: string
    title: string
    subtitle: string
    status: string
    statusLabel: string
    progress: number | null
    progressLabel: string
    color: JobStatusColor
    icon: string
    active: boolean
    terminal: boolean
    workflow: TrackedWorkflowRun
    steps: { name: string, runId?: string, status: string, statusLabel: string }[]
  }
  | {
    kind: 'background'
    id: string
    title: string
    subtitle: string
    status: string
    statusLabel: string
    progress: number | null
    progressLabel: string
    color: JobStatusColor
    icon: string
    active: boolean
    terminal: boolean
    backgroundJob: BackgroundJob
  }
  | {
    kind: 'iiif'
    id: string
    title: string
    subtitle: string
    status: string
    statusLabel: string
    progress: number | null
    progressLabel: string
    color: JobStatusColor
    icon: string
    active: boolean
    terminal: boolean
    iiifJob: IiifImportJob
  }

const uploadStatusLabels: Record<string, string> = {
  PENDING: 'Pending',
  UPLOADING: 'Uploading',
  PROCESSING: 'Processing',
  COMPLETED: 'Completed',
  FAILED: 'Failed',
  CANCELLED: 'Cancelled'
}

const actionStatusLabels: Record<string, string> = {
  QUEUED: 'Queued',
  PENDING: 'Pending',
  DISPATCHING: 'Dispatching',
  RUNNING: 'Running',
  IMPORTING_RESULTS: 'Importing',
  COMPLETED: 'Completed',
  COMPLETED_WITH_ISSUES: 'Completed with issues',
  FAILED: 'Failed',
  CANCEL_REQUESTED: 'Cancelling',
  CANCELLED: 'Cancelled'
}

export function isActiveUpload(status: ActiveUpload['status']): boolean {
  return status === 'PENDING' || status === 'UPLOADING' || status === 'PROCESSING'
}

export function isTerminalUpload(status: ActiveUpload['status']): boolean {
  return status === 'COMPLETED' || status === 'FAILED' || status === 'CANCELLED'
}

export function isActiveAction(status: TrackedActionRun['status']): boolean {
  return status === 'QUEUED'
    || status === 'PENDING'
    || status === 'DISPATCHING'
    || status === 'RUNNING'
    || status === 'IMPORTING_RESULTS'
    || status === 'CANCEL_REQUESTED'
}

export function isTerminalAction(status: TrackedActionRun['status']): boolean {
  return isTerminalActionRun(status)
}

export function isActiveBackgroundJob(status: BackgroundJob['status']): boolean {
  return status === 'PENDING' || status === 'RUNNING'
}

export function isTerminalBackgroundJob(status: BackgroundJob['status']): boolean {
  return status === 'COMPLETED' || status === 'FAILED'
}

export function isActiveIiifImport(status: IiifImportJob['status']): boolean {
  return status === 'PENDING' || status === 'IMPORTING'
}

export function isTerminalIiifImport(status: IiifImportJob['status']): boolean {
  return status === 'COMPLETED' || status === 'FAILED' || status === 'CANCELLED'
}

export function getUploadStatusColor(status: ActiveUpload['status']): JobStatusColor {
  if (status === 'COMPLETED') return 'success'
  if (status === 'FAILED' || status === 'CANCELLED') return 'error'
  return 'primary'
}

export function getActionStatusColor(status: TrackedActionRun['status']): JobStatusColor {
  return actionRunStatusColor(status)
}

export function getBackgroundJobStatusColor(status: BackgroundJob['status']): JobStatusColor {
  if (status === 'COMPLETED') return 'success'
  if (status === 'FAILED') return 'error'
  if (status === 'PENDING') return 'warning'
  return 'primary'
}

export function getIiifImportStatusColor(status: IiifImportJob['status']): JobStatusColor {
  if (status === 'COMPLETED') return 'success'
  if (status === 'FAILED' || status === 'CANCELLED') return 'error'
  if (status === 'PENDING') return 'warning'
  return 'primary'
}

export function getUploadStatusLabel(upload: ActiveUpload): string {
  if (isIndeterminateProcessing(upload)) return 'Processing'
  if (upload.status === 'PROCESSING') return 'Converting'
  return uploadStatusLabels[upload.status] || upload.status
}

function isIndeterminateProcessing(upload: ActiveUpload): boolean {
  return upload.status === 'PROCESSING' && Boolean(upload.processingIndeterminate)
}

function getUploadJobProgress(upload: ActiveUpload): number | null {
  if (isIndeterminateProcessing(upload)) return null
  return upload.status === 'PROCESSING' ? upload.processingProgressPercent : upload.progressPercent
}

function getUploadJobProgressLabel(upload: ActiveUpload): string {
  if (isIndeterminateProcessing(upload)) return 'Processing'
  return `${getUploadJobProgress(upload)}%`
}

export function getUploadedFileCount(upload: ActiveUpload): number {
  return Math.min(upload.totalFiles, upload.uploadedFiles)
}

export function getSettledFileCount(upload: ActiveUpload): number {
  const settledByFileState = upload.files.filter(file =>
    file.status === 'completed'
    || file.status === 'failed'
    || file.status === 'conflict'
    || file.status === 'skipped'
  ).length
  const settledBySessionState = upload.processedFiles + upload.failedFiles
  const settledCount = Math.max(settledByFileState, settledBySessionState)
  return upload.status === 'COMPLETED' ? Math.max(settledCount, upload.totalFiles) : settledCount
}

export function getUploadProgressSummary(upload: ActiveUpload): string {
  if (upload.status === 'PENDING' || upload.status === 'UPLOADING') {
    return `${getUploadedFileCount(upload)} / ${upload.totalFiles} files uploaded`
  }
  if (isIndeterminateProcessing(upload)) {
    return 'Uploaded · processing on the server'
  }
  if (upload.status === 'PROCESSING') {
    const completed = upload.processingCompletedItems
    const total = upload.processingTotalItems
    const workSummary = total > 0
      ? `${completed} / ${total} conversion steps processed`
      : `${getSettledFileCount(upload)} / ${upload.totalFiles} files processed`
    return upload.processingCurrentFileName
      ? `${workSummary} · ${upload.processingCurrentFileName}`
      : workSummary
  }
  return `${getSettledFileCount(upload)} / ${upload.totalFiles} files processed`
}

export function getJobKey(job: StatusJob): string {
  return `${job.kind}:${job.id}`
}

export function getJobWorkspaceId(job: StatusJob): string | null {
  if (job.kind === 'background') return job.backgroundJob.workspaceId ?? null
  if (job.kind === 'upload') return job.upload.workspaceId
  if (job.kind === 'workflow') return job.workflow.workspaceId
  if (job.kind === 'action') return job.run.workspaceId
  return job.iiifJob.workspaceId
}

export interface StatusJobProject {
  id: string
  name: string
}

export function getJobProjects(job: StatusJob): StatusJobProject[] {
  if (job.kind === 'action') {
    return job.run.projectId ? [{ id: job.run.projectId, name: job.run.projectLabel || job.run.projectName }] : []
  }
  if (job.kind === 'workflow') return [{ id: job.workflow.projectId, name: job.workflow.projectName }]
  if (job.kind === 'iiif') return [{ id: job.iiifJob.projectId, name: job.iiifJob.projectName }]
  return []
}

export function formatJobProjects(projects: StatusJobProject[]): string | null {
  if (projects.length === 0) return null
  if (projects.length === 1) return projects[0]!.name
  return `${projects.length} projects`
}

export function getJobCreatorId(job: StatusJob): string | null {
  if (job.kind === 'background') return null
  if (job.kind === 'upload') return job.upload.createdByUserId ?? null
  if (job.kind === 'workflow') return job.workflow.createdByUserId
  if (job.kind === 'action') return job.run.createdByUserId ?? null
  return job.iiifJob.createdByUserId ?? null
}

export function isOwnStatusJob(job: StatusJob, userId: string | null | undefined): boolean {
  // Background tasks and locally scheduled uploads originate in this browser.
  if (job.kind === 'background') return true
  if (job.kind === 'upload' && job.upload.locallyScheduled) return true
  const creatorId = getJobCreatorId(job)
  return !!userId && creatorId === userId
}

export function getJobTimestamp(job: StatusJob): number {
  if (job.kind === 'upload') return Date.parse(job.upload.created)
  if (job.kind === 'workflow') return Date.parse(job.workflow.created)
  if (job.kind === 'action') return Date.parse(job.run.created)
  if (job.kind === 'background') return Date.parse(job.backgroundJob.created)
  return Date.parse(job.iiifJob.created)
}

export function buildStatusJobs(
  uploads: ActiveUpload[],
  runs: TrackedActionRun[],
  backgroundJobs: BackgroundJob[] = [],
  iiifImports: IiifImportJob[] = [],
  workflows: TrackedWorkflowRun[] = [],
  workflowChildIds: Set<string> = new Set(workflows.flatMap(run => run.stepRunIds))
): StatusJob[] {
  const uploadJobs: StatusJob[] = uploads.map(upload => ({
    kind: 'upload',
    id: upload.sessionId,
    title: upload.projectName,
    subtitle: getUploadProgressSummary(upload),
    status: upload.status,
    statusLabel: getUploadStatusLabel(upload),
    progress: getUploadJobProgress(upload),
    progressLabel: getUploadJobProgressLabel(upload),
    color: getUploadStatusColor(upload.status),
    icon: 'i-lucide-upload-cloud',
    active: isActiveUpload(upload.status),
    terminal: isTerminalUpload(upload.status),
    upload
  }))

  const actionJobs: StatusJob[] = runs.filter(run => !run.workflowRunId && !workflowChildIds.has(run.id)).map(run => ({
    kind: 'action',
    id: run.id,
    title: run.processorName,
    subtitle: run.datasetId
      ? `${run.datasetLabel || run.projectName} · ${run.inputCount || 0} input${run.inputCount === 1 ? '' : 's'}`
      : `${run.pageIds.length} page${run.pageIds.length === 1 ? '' : 's'}`,
    status: run.status,
    statusLabel: actionStatusLabels[run.status] || run.status,
    progress: run.progressPercent,
    progressLabel: `${run.progressPercent}%`,
    color: getActionStatusColor(run.status),
    icon: run.kind === 'INTEGRATION' ? 'i-lucide-plug' : run.kind === 'TRAINING' ? 'i-lucide-brain-circuit' : run.kind === 'EVALUATION' ? 'i-lucide-chart-no-axes-combined' : 'i-lucide-circle-play',
    active: isActiveAction(run.status),
    terminal: isTerminalAction(run.status),
    run
  }))

  const children = new Map(runs.map(run => [run.id, run]))
  const workflowJobs: StatusJob[] = workflows.map((workflow) => {
    const active = workflow.status === 'RUNNING' || workflow.status === 'CANCEL_REQUESTED'
    const steps = workflow.steps.map((step, index) => {
      const runId = workflow.stepRunIds[index]
      const child = runId ? children.get(runId) : undefined
      const status = workflow.status === 'COMPLETED' || index < workflow.stepRunIds.length - 1
        ? 'COMPLETED'
        : !active && runId && (!child || isActiveAction(child.status))
            ? workflow.status
            : child?.status ?? (runId ? workflow.status : active ? 'WAITING' : 'NOT_RUN')
      return { name: workflow.stepNames[index] || child?.processorName || `Step ${index + 1}`, runId, status,
        statusLabel: actionStatusLabels[status] || (status === 'WAITING' ? 'Waiting' : status === 'NOT_RUN' ? 'Not run' : status) }
    })
    const completed = steps.filter(step => step.status === 'COMPLETED').length
    const current = steps.find(step => step.runId && isActiveAction(step.status as TrackedActionRun['status']))
    const currentProgress = current?.runId ? children.get(current.runId)?.progressPercent ?? 0 : 0
    const progress = workflow.steps.length ? Math.round((completed * 100 + currentProgress) / workflow.steps.length) : 0
    return {
      kind: 'workflow', id: workflow.id, title: workflow.workflowName,
      subtitle: `${workflow.pageIds.length} page${workflow.pageIds.length === 1 ? '' : 's'}`,
      status: workflow.status, statusLabel: actionStatusLabels[workflow.status] || workflow.status,
      progress, progressLabel: `${completed} / ${steps.length} steps · ${progress}%`,
      color: getActionStatusColor(workflow.status), icon: 'i-lucide-workflow', active, terminal: !active, workflow, steps
    }
  })

  const localJobs: StatusJob[] = backgroundJobs.map(job => ({
    kind: 'background',
    id: job.id,
    title: job.title,
    subtitle: job.subtitle,
    status: job.status,
    statusLabel: job.statusLabel,
    progress: job.progressPercent,
    progressLabel: job.progressPercent === null ? job.statusLabel : `${job.progressPercent}%`,
    color: getBackgroundJobStatusColor(job.status),
    icon: job.icon,
    active: isActiveBackgroundJob(job.status),
    terminal: isTerminalBackgroundJob(job.status),
    backgroundJob: job
  }))

  const iiifJobs: StatusJob[] = iiifImports.map(job => ({
    kind: 'iiif',
    id: job.id,
    title: 'IIIF import',
    subtitle: `${job.totalCanvases} canvas${job.totalCanvases === 1 ? '' : 'es'}`,
    status: job.status,
    statusLabel: job.status === 'PENDING' ? 'Queued' : job.status === 'IMPORTING' ? 'Importing' : job.status.charAt(0) + job.status.slice(1).toLowerCase(),
    progress: job.status === 'PENDING' ? null : job.progressPercent,
    progressLabel: job.status === 'PENDING' ? 'Waiting' : `${job.progressPercent}%`,
    color: getIiifImportStatusColor(job.status),
    icon: 'i-lucide-images',
    active: isActiveIiifImport(job.status),
    terminal: isTerminalIiifImport(job.status),
    iiifJob: job
  }))

  return [...uploadJobs, ...actionJobs, ...workflowJobs, ...localJobs, ...iiifJobs].sort((left, right) => {
    if (left.active !== right.active) return left.active ? -1 : 1
    return getJobTimestamp(right) - getJobTimestamp(left)
  })
}

export function shouldAutoOpenStatusPopover(previousActiveCount: number, nextActiveCount: number): boolean {
  return nextActiveCount > previousActiveCount
}
