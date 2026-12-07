import { afterEach, describe, expect, it, vi } from 'vitest'
import type {
  ProjectPackageImportJobStatus,
  ProjectPackageImportOptions,
  ProjectPackageImportResult
} from '@/types/project-package-import'
import { extractApiErrorMessage, isStorageQuotaError } from '../api-error'
import { ProjectPackageImportJobError, runProjectPackageImportJob } from '../project-package-import-job'

const importOptions: ProjectPackageImportOptions = {
  previewToken: 'preview-token',
  projectAction: 'AUTO',
  renamedProjectName: null,
  importResources: true,
  resourceActions: {}
}

const result: ProjectPackageImportResult = {
  workspaceId: 'ws-1',
  projectId: 'project-1',
  projectName: 'Imported project',
  pageCount: 2,
  imageCount: 2,
  xmlCount: 2,
  xmlVersionCount: 0,
  warnings: [],
  toolkitTargetIds: {}
}

function jobStatus(overrides: Partial<ProjectPackageImportJobStatus>): ProjectPackageImportJobStatus {
  return {
    jobId: 'job-1',
    state: 'RUNNING',
    importedPages: 0,
    totalPages: 2,
    result: null,
    message: null,
    code: null,
    ...overrides
  }
}

function stubFetch(responses: Array<ProjectPackageImportJobStatus | Error>) {
  const fetch = vi.fn(async () => {
    const next = responses.shift()
    if (!next) throw new Error('Unexpected request')
    if (next instanceof Error) throw next
    return next
  })
  vi.stubGlobal('$fetch', fetch)
  return fetch
}

function httpError(statusCode: number, message: string) {
  return Object.assign(new Error(`[GET] ${statusCode}`), { statusCode, data: { message } })
}

const noWait = async () => {}

describe('runProjectPackageImportJob', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('confirms the import and polls the job until it completes', async () => {
    const fetch = stubFetch([
      jobStatus({}),
      jobStatus({ importedPages: 1 }),
      jobStatus({ state: 'COMPLETED', importedPages: 2, result })
    ])
    const onProgress = vi.fn()

    const imported = await runProjectPackageImportJob({
      workspaceId: 'ws-1',
      importOptions,
      onProgress,
      wait: noWait
    })

    expect(imported).toEqual(result)
    expect(fetch).toHaveBeenNthCalledWith(1, '/api/workspaces/ws-1/projects/import-package/confirm', {
      method: 'POST',
      body: importOptions
    })
    expect(fetch).toHaveBeenNthCalledWith(2, '/api/workspaces/ws-1/projects/import-package/jobs/job-1')
    expect(fetch).toHaveBeenCalledTimes(3)
    expect(onProgress.mock.calls).toEqual([[0, 2], [1, 2], [2, 2]])
  })

  it('surfaces the backend failure message through the API error helpers', async () => {
    stubFetch([
      jobStatus({}),
      jobStatus({ state: 'FAILED', importedPages: 1, message: 'Project name \'A\' already exists in this workspace' })
    ])

    const error = await runProjectPackageImportJob({ workspaceId: 'ws-1', importOptions, wait: noWait })
      .catch((caught: unknown) => caught)

    expect(error).toBeInstanceOf(ProjectPackageImportJobError)
    expect(extractApiErrorMessage(error, 'Failed to import project package'))
      .toBe('Project name \'A\' already exists in this workspace')
  })

  it('keeps the error code of failed jobs so quota failures are recognised', async () => {
    stubFetch([
      jobStatus({ state: 'FAILED', message: 'Storage quota exceeded', code: 'STORAGE_QUOTA_EXCEEDED' })
    ])

    const error = await runProjectPackageImportJob({ workspaceId: 'ws-1', importOptions, wait: noWait })
      .catch((caught: unknown) => caught)

    expect(isStorageQuotaError(error)).toBe(true)
    expect(extractApiErrorMessage(error, 'fallback')).toBe('Storage quota exceeded')
  })

  it('rejects confirm errors without polling', async () => {
    const fetch = stubFetch([httpError(400, 'Project package preview has expired. Select the package again.')])

    const error = await runProjectPackageImportJob({ workspaceId: 'ws-1', importOptions, wait: noWait })
      .catch((caught: unknown) => caught)

    expect(extractApiErrorMessage(error, 'fallback'))
      .toBe('Project package preview has expired. Select the package again.')
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('keeps polling through transient status request failures', async () => {
    stubFetch([
      jobStatus({}),
      new Error('fetch failed'),
      httpError(502, 'Bad Gateway'),
      jobStatus({ state: 'COMPLETED', importedPages: 2, result })
    ])

    await expect(runProjectPackageImportJob({ workspaceId: 'ws-1', importOptions, wait: noWait }))
      .resolves.toEqual(result)
  })

  it('stops when the backend no longer knows the job', async () => {
    const fetch = stubFetch([
      jobStatus({}),
      httpError(404, 'Project package import is no longer tracked')
    ])

    const error = await runProjectPackageImportJob({ workspaceId: 'ws-1', importOptions, wait: noWait })
      .catch((caught: unknown) => caught)

    expect(extractApiErrorMessage(error, 'fallback')).toBe('Project package import is no longer tracked')
    expect(fetch).toHaveBeenCalledTimes(2)
  })

  it('gives up after repeated status request failures', async () => {
    const fetch = stubFetch([
      jobStatus({}),
      ...Array.from({ length: 5 }, () => new Error('fetch failed'))
    ])

    await expect(runProjectPackageImportJob({ workspaceId: 'ws-1', importOptions, wait: noWait }))
      .rejects.toThrow('fetch failed')
    expect(fetch).toHaveBeenCalledTimes(6)
  })

  it('waits the poll interval between status requests', async () => {
    stubFetch([
      jobStatus({}),
      jobStatus({ state: 'COMPLETED', importedPages: 2, result })
    ])
    const wait = vi.fn(async () => {})

    await runProjectPackageImportJob({ workspaceId: 'ws-1', importOptions, wait, pollIntervalMs: 250 })

    expect(wait).toHaveBeenCalledExactlyOnceWith(250)
  })
})
