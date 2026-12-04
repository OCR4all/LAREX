import type { PageFilterState } from '@/utils/page-filter'

export type EditorHandoff = {
  selections: Array<{ projectId: string, projectName: string, pageIds: string[] }>
  filterState: PageFilterState
  focus: { projectId: string, pageId: string } | null
  textSearch: string
  commentSearch: string
}

type StoredHandoff = { createdAt: number, handoff: EditorHandoff }

const STORAGE_PREFIX = 'larex-editor-handoff:'
const MAX_AGE_MS = 60 * 60 * 1000

function pruneStaleHandoffs(now: number) {
  for (let index = localStorage.length - 1; index >= 0; index--) {
    const key = localStorage.key(index)
    if (!key?.startsWith(STORAGE_PREFIX)) continue
    try {
      const stored = JSON.parse(localStorage.getItem(key) ?? '') as StoredHandoff
      if (now - stored.createdAt > MAX_AGE_MS) localStorage.removeItem(key)
    } catch {
      localStorage.removeItem(key)
    }
  }
}

export function storeEditorHandoff(handoff: EditorHandoff): string {
  const now = Date.now()
  pruneStaleHandoffs(now)
  const id = crypto.randomUUID()
  localStorage.setItem(`${STORAGE_PREFIX}${id}`, JSON.stringify({ createdAt: now, handoff } satisfies StoredHandoff))
  return id
}

export function takeEditorHandoff(id: string): EditorHandoff | null {
  const key = `${STORAGE_PREFIX}${id}`
  const raw = localStorage.getItem(key)
  localStorage.removeItem(key)
  if (!raw) return null
  try {
    const stored = JSON.parse(raw) as StoredHandoff
    return Date.now() - stored.createdAt > MAX_AGE_MS ? null : stored.handoff
  } catch {
    return null
  }
}
