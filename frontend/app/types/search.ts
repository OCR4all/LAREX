import type { PageWorkflowState } from '@/types/project-page'
import type { PageFilterState } from '@/utils/page-filter'

export type WorkspaceTextSearchTarget = 'text' | 'comments'

export type WorkspaceTextSearchMatch = 'auto' | 'exact' | 'fuzzy'

export type WorkspaceTextSearchCommentFilter = 'any' | 'with' | 'without'

export type WorkspaceTextSearchElementKind = 'PAGE' | 'REGION' | 'LINE' | 'WORD' | 'GLYPH'

export type WorkspaceTextSearchVariant = {
  textIndex: number
  text: string
  html: string
  confidence?: number | null
  matched: boolean
}

export type WorkspaceTextSearchRegionType = {
  token: string
  kind?: string | null
  type?: string | null
}

export type WorkspaceTextSearchHit = {
  workspaceId: string
  projectId: string
  projectName: string
  pageId: string
  pageName: string
  pageState?: PageWorkflowState | null
  textLineId?: string | null
  regionId?: string | null
  elementKind?: WorkspaceTextSearchElementKind | null
  elementId?: string | null
  snippetHtml: string
  fullText: string
  score: number
  matchKind: string
  textIndex?: number | null
  matchedIndices: number[]
  confidence?: number | null
  gtIndex: number
  recognitionIndices: number[]
  variants: WorkspaceTextSearchVariant[]
  comments: string[]
  regionTypes: WorkspaceTextSearchRegionType[]
  previewUrl?: string | null
}

export type WorkspaceTextSearchFacets = {
  indices: Array<{ textIndex: number, count: number }>
  projects: Array<{ projectId: string, projectName: string, count: number }>
  regionTypes: Array<WorkspaceTextSearchRegionType & { count: number }>
}

export type WorkspaceTextSearchPageCluster = {
  pageId: string
  pageName: string
  hitCount: number
  topScore: number
  hits: WorkspaceTextSearchHit[]
}

export type WorkspaceTextSearchClusterGroup = {
  workspaceId: string
  projectId: string
  projectName: string
  hitCount: number
  topScore: number
  pages: WorkspaceTextSearchPageCluster[]
}

export type WorkspaceTextSearchResponse = {
  workspaceId: string
  query: string
  target: WorkspaceTextSearchTarget
  matchMode: string
  limit: number
  offset: number
  totalHits: number
  totalProjectCount: number
  fuzzyExpanded: boolean
  suggestedQuery?: string | null
  hits: WorkspaceTextSearchHit[]
  facets?: WorkspaceTextSearchFacets | null
}

export type WorkspaceTextSearchFilters = {
  target: WorkspaceTextSearchTarget
  indices: number[]
  projectIds: string[]
  comments: WorkspaceTextSearchCommentFilter
  regionTypes: string[]
  minConfidence: number | null
  maxConfidence: number | null
  pageFilter: PageFilterState
}

export type WorkspaceTextHitPages = {
  workspaceId: string
  query: string
  totalPages: number
  projects: Array<{ projectId: string, projectName: string, pageIds: string[] }>
}

export type SearchFacetItem<V> = {
  value: V
  label: string
  count: number
}
