import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { extractApiErrorMessage } from '@/utils/api-error'
import { useTrackedUpload } from '../use-tracked-upload'

function createUploadStore() {
  return {
    registerUpload: vi.fn(),
    updateUploadProgress: vi.fn(),
    updateFileProgress: vi.fn(),
    completeUpload: vi.fn()
  }
}

describe('runTrackedProcessing', () => {
  let uploadStore: ReturnType<typeof createUploadStore>

  beforeEach(() => {
    uploadStore = createUploadStore()
    vi.stubGlobal('useUploadStore', () => uploadStore)
    vi.stubGlobal('useUploadSessionActions', () => ({}))
    vi.stubGlobal('extractApiErrorMessage', extractApiErrorMessage)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('reports task progress as processing items and completes the session', async () => {
    const { runTrackedProcessing } = useTrackedUpload()
    const file = new File(['zip'], 'project.zip', { type: 'application/zip' })

    const result = await runTrackedProcessing({
      title: 'Importing project package',
      workspaceId: 'ws-1',
      files: [{ file }],
      task: async (reportProgress) => {
        reportProgress(1, 3)
        reportProgress(3, 3)
        return 'done'
      }
    })

    expect(result).toBe('done')
    const sessionId = uploadStore.registerUpload.mock.calls[0]?.[0]
    expect(uploadStore.updateUploadProgress).toHaveBeenCalledWith(sessionId, {
      processingCompletedItems: 1,
      processingTotalItems: 3,
      processingProgressPercent: 33
    })
    expect(uploadStore.updateUploadProgress).toHaveBeenCalledWith(sessionId, {
      processingCompletedItems: 3,
      processingTotalItems: 3,
      processingProgressPercent: 100
    })
    expect(uploadStore.completeUpload).toHaveBeenCalledWith(sessionId, 'COMPLETED')
  })

  it('marks the session failed with the API error message', async () => {
    const { runTrackedProcessing } = useTrackedUpload()
    const file = new File(['zip'], 'project.zip', { type: 'application/zip' })
    const failure = Object.assign(new Error('failed'), { data: { message: 'Package is corrupt' } })

    await expect(runTrackedProcessing({
      title: 'Importing project package',
      workspaceId: 'ws-1',
      files: [{ file }],
      task: async () => {
        throw failure
      }
    })).rejects.toBe(failure)

    const sessionId = uploadStore.registerUpload.mock.calls[0]?.[0]
    expect(uploadStore.completeUpload).toHaveBeenCalledWith(sessionId, 'FAILED', 'Package is corrupt')
  })
})
