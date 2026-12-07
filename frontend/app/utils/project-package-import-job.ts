import type {
  ProjectPackageImportJobStatus,
  ProjectPackageImportOptions,
  ProjectPackageImportResult
} from '@/types/project-package-import'

const DEFAULT_POLL_INTERVAL_MS = 1000
const MAX_CONSECUTIVE_POLL_FAILURES = 5
const NON_RETRYABLE_POLL_STATUSES = new Set([400, 401, 403, 404])

type ProjectPackageImportJobOptions = {
  workspaceId: string
  importOptions: ProjectPackageImportOptions
  onProgress?: (importedPages: number, totalPages: number) => void
  pollIntervalMs?: number
  wait?: (ms: number) => Promise<void>
}

export class ProjectPackageImportJobError extends Error {
  readonly data: { message: string, code?: string }

  constructor(message: string, code?: string | null) {
    super(message)
    this.name = 'ProjectPackageImportJobError'
    this.data = code ? { message, code } : { message }
  }
}

function waitFor(ms: number) {
  return new Promise<void>(resolve => setTimeout(resolve, ms))
}

function pollErrorStatus(error: unknown): number | undefined {
  if (!error || typeof error !== 'object') return undefined
  const record = error as { statusCode?: unknown, status?: unknown }
  if (typeof record.statusCode === 'number') return record.statusCode
  if (typeof record.status === 'number') return record.status
  return undefined
}

export async function runProjectPackageImportJob(
  options: ProjectPackageImportJobOptions
): Promise<ProjectPackageImportResult> {
  const base = `/api/workspaces/${options.workspaceId}/projects/import-package`
  const wait = options.wait ?? waitFor
  const pollIntervalMs = options.pollIntervalMs ?? DEFAULT_POLL_INTERVAL_MS

  let status = await $fetch<ProjectPackageImportJobStatus>(`${base}/confirm`, {
    method: 'POST',
    body: options.importOptions
  })
  let consecutiveFailures = 0

  while (true) {
    options.onProgress?.(status.importedPages, status.totalPages)
    if (status.state === 'COMPLETED' && status.result) {
      return status.result
    }
    if (status.state === 'FAILED' || status.state === 'COMPLETED') {
      throw new ProjectPackageImportJobError(
        status.message || 'Failed to import project package',
        status.code
      )
    }

    await wait(pollIntervalMs)
    try {
      status = await $fetch<ProjectPackageImportJobStatus>(`${base}/jobs/${status.jobId}`)
      consecutiveFailures = 0
    } catch (error) {
      consecutiveFailures += 1
      const errorStatus = pollErrorStatus(error)
      if (
        (errorStatus !== undefined && NON_RETRYABLE_POLL_STATUSES.has(errorStatus))
        || consecutiveFailures >= MAX_CONSECUTIVE_POLL_FAILURES
      ) {
        throw error
      }
    }
  }
}
