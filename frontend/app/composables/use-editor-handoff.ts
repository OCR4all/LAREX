import type { PageFilterState } from '@/utils/page-filter'

export type EditorHandoff = {
  selections: Array<{ projectId: string, projectName: string, pageIds: string[] }>
  filterState: PageFilterState
  focus: { projectId: string, pageId: string } | null
  textSearch: string
  commentSearch: string
}

export function useEditorHandoff() {
  return useState<EditorHandoff | null>('editor-handoff', () => null)
}
