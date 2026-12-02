export type LinkedImageDownloadStatus = {
  running: boolean
  total: number
  completed: number
  failed: number
  remaining: number
  lastError: string | null
}

type StartLinkedImageDownloadOptions = {
  projectId: string
  projectName?: string | null
  workspaceId?: string | null
  onFinished?: (status: LinkedImageDownloadStatus) => void | Promise<void>
}

const POLL_MS = 1500

const activeProjectIds = shallowRef<ReadonlySet<string>>(new Set())

function setActive(projectId: string, active: boolean) {
  const next = new Set(activeProjectIds.value)
  if (active) next.add(projectId)
  else next.delete(projectId)
  activeProjectIds.value = next
}

function endpoint(projectId: string): string {
  return `/api/projects/${projectId}/linked-images/materialize`
}

function wait(ms: number): Promise<void> {
  return new Promise(resolve => setTimeout(resolve, ms))
}

function progressSubtitle(status: LinkedImageDownloadStatus): string {
  const processed = status.completed + status.failed
  return `${processed} of ${status.total} ${status.total === 1 ? 'image' : 'images'}${status.failed > 0 ? ` · ${status.failed} failed` : ''}`
}

function requestErrorMessage(error: unknown): string {
  const data = (error as { data?: { message?: string } })?.data
  return data?.message || (error instanceof Error ? error.message : '') || 'The linked images could not be downloaded.'
}

export function useLinkedImageDownloads() {
  const { runBackgroundJob } = useBackgroundDownloads()

  function isDownloading(projectId: string): boolean {
    return activeProjectIds.value.has(projectId)
  }

  async function start(options: StartLinkedImageDownloadOptions): Promise<void> {
    if (isDownloading(options.projectId)) return
    setActive(options.projectId, true)
    try {
      const status = await runBackgroundJob<LinkedImageDownloadStatus>({
        workspaceId: options.workspaceId,
        title: 'Download linked images',
        subtitle: options.projectName ?? 'Starting',
        statusLabel: 'Downloading',
        completedLabel: 'Downloaded',
        icon: 'i-lucide-hard-drive-download',
        task: async (controls) => {
          let current: LinkedImageDownloadStatus
          try {
            current = await $fetch<LinkedImageDownloadStatus>(endpoint(options.projectId), { method: 'POST' })
            while (current.running) {
              controls.update({
                subtitle: progressSubtitle(current),
                progressPercent: current.total > 0
                  ? Math.round(((current.completed + current.failed) / current.total) * 100)
                  : null
              })
              await wait(POLL_MS)
              current = await $fetch<LinkedImageDownloadStatus>(endpoint(options.projectId))
            }
          } catch (error) {
            throw new Error(requestErrorMessage(error), { cause: error })
          }
          if (current.total > 0 && current.completed === 0 && current.failed > 0) {
            throw new Error(current.lastError || 'No linked image could be downloaded.')
          }
          controls.update({
            subtitle: current.failed > 0
              ? `${current.completed} downloaded · ${current.failed} still linked`
              : `${current.completed} ${current.completed === 1 ? 'image' : 'images'} downloaded`,
            detail: current.failed > 0 && current.lastError ? current.lastError : undefined
          })
          return current
        }
      })
      await options.onFinished?.(status)
    } catch {
      return
    } finally {
      setActive(options.projectId, false)
    }
  }

  return {
    isDownloading,
    start
  }
}
