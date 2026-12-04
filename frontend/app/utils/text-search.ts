import type { LocationQuery, LocationQueryValue } from 'vue-router'
import type { WorkspaceTextSearchFilters, WorkspaceTextSearchMatch } from '@/types/search'
import type { PageFilterState } from '@/utils/page-filter'
import {
  activePageFilterCount,
  buildPageFilterRequestBody,
  createDefaultPageFilterState,
  hasPageFilterRows,
  normalizeStoredPageFilterState
} from '@/utils/page-filter'
import { UNINDEXED_TEXT_INDEX } from '@/utils/text-index'

type QueryValue = LocationQueryValue | LocationQueryValue[] | undefined

export const SEARCH_EXCLUDED_PAGE_FILTER_TYPES = ['textContent', 'textSearch', 'tags'] as const

export function createDefaultTextSearchFilters(): WorkspaceTextSearchFilters {
  return {
    target: 'text',
    indices: [],
    projectIds: [],
    comments: 'any',
    regionTypes: [],
    minConfidence: null,
    maxConfidence: null,
    pageFilter: createDefaultPageFilterState()
  }
}

function parsePageFilter(value: QueryValue): PageFilterState {
  const [raw] = queryValues(value)
  if (!raw) return createDefaultPageFilterState()
  try {
    const parsed = JSON.parse(raw) as unknown
    return parsed && typeof parsed === 'object'
      ? normalizeStoredPageFilterState(parsed as Record<string, unknown>)
      : createDefaultPageFilterState()
  } catch {
    return createDefaultPageFilterState()
  }
}

function serializePageFilter(state: PageFilterState): string | undefined {
  if (!hasPageFilterRows(state)) return undefined
  const defaults = createDefaultPageFilterState()
  const compact = Object.fromEntries(Object.entries(state)
    .filter(([key, value]) => JSON.stringify(value) !== JSON.stringify(defaults[key as keyof PageFilterState])))
  return JSON.stringify(compact)
}

function queryValues(value: QueryValue): string[] {
  const values = Array.isArray(value) ? value : [value]
  return values.filter((entry): entry is string => typeof entry === 'string' && entry.trim().length > 0)
}

function queryNumber(value: QueryValue): number | null {
  const [first] = queryValues(value)
  if (first === undefined) return null
  const parsed = Number(first)
  return Number.isFinite(parsed) ? Math.min(1, Math.max(0, parsed)) : null
}

export function parseTextSearchFilters(query: LocationQuery): WorkspaceTextSearchFilters {
  const comments = queryValues(query.comments)[0]
  const minConfidence = queryNumber(query.minConfidence)
  const maxConfidence = queryNumber(query.maxConfidence)
  return {
    target: queryValues(query.target)[0] === 'comments' ? 'comments' : 'text',
    indices: [...new Set(queryValues(query.indices)
      .map(Number)
      .filter(Number.isInteger)
      .map(index => index < 0 ? UNINDEXED_TEXT_INDEX : index))]
      .sort((a, b) => a - b),
    projectIds: [...new Set(queryValues(query.projectIds))],
    comments: comments === 'with' || comments === 'without' ? comments : 'any',
    regionTypes: [...new Set(queryValues(query.regionTypes))],
    minConfidence: minConfidence !== null && minConfidence > 0 ? minConfidence : null,
    maxConfidence: maxConfidence !== null && maxConfidence < 1 ? maxConfidence : null,
    pageFilter: parsePageFilter(query.pageFilter)
  }
}

export function textSearchFiltersToQuery(filters: WorkspaceTextSearchFilters): Record<string, string | string[] | undefined> {
  const textOnly = filters.target === 'text'
  return {
    target: textOnly ? undefined : filters.target,
    indices: textOnly && filters.indices.length ? filters.indices.map(String) : undefined,
    projectIds: filters.projectIds.length ? filters.projectIds : undefined,
    comments: textOnly && filters.comments !== 'any' ? filters.comments : undefined,
    regionTypes: filters.regionTypes.length ? filters.regionTypes : undefined,
    minConfidence: textOnly && filters.minConfidence !== null ? String(filters.minConfidence) : undefined,
    maxConfidence: textOnly && filters.maxConfidence !== null ? String(filters.maxConfidence) : undefined,
    pageFilter: serializePageFilter(filters.pageFilter)
  }
}

export function textSearchRequestBody(query: string, match: WorkspaceTextSearchMatch, filters: WorkspaceTextSearchFilters, offset: number, limit: number) {
  const textOnly = filters.target === 'text'
  return {
    q: query,
    limit,
    offset,
    match,
    target: filters.target,
    indices: textOnly ? filters.indices : [],
    projectIds: filters.projectIds,
    comments: textOnly ? filters.comments : 'any',
    regionTypes: filters.regionTypes,
    minConfidence: textOnly ? filters.minConfidence : null,
    maxConfidence: textOnly ? filters.maxConfidence : null,
    pageFilter: activePageFilterCount(filters.pageFilter) > 0 ? buildPageFilterRequestBody(filters.pageFilter) : null
  }
}

export function activeTextSearchFilterCount(filters: WorkspaceTextSearchFilters): number {
  const textOnly = filters.target === 'text'
  return [
    textOnly && filters.indices.length > 0,
    filters.projectIds.length > 0,
    textOnly && filters.comments !== 'any',
    filters.regionTypes.length > 0,
    textOnly && (filters.minConfidence !== null || filters.maxConfidence !== null)
  ].filter(Boolean).length + activePageFilterCount(filters.pageFilter)
}

export function textIndexLabel(textIndex: number): string {
  return textIndex === UNINDEXED_TEXT_INDEX ? 'No index' : `Index ${textIndex}`
}

export function textIndexRole(textIndex: number, gtIndex: number, recognitionIndices: number[]): 'GT' | 'OCR' | null {
  if (textIndex === gtIndex) return 'GT'
  if (recognitionIndices.includes(textIndex)) return 'OCR'
  return null
}

export function regionTypeLabel(kind?: string | null, type?: string | null): string {
  const kindLabel = (kind ?? 'Region')
    .replace(/Region$/, '')
    .replace(/([a-z])([A-Z])/g, '$1 $2')
    .trim() || 'Region'
  return type ? `${kindLabel}: ${type}` : kindLabel
}

export function parseRegionToken(token: string): { kind: string | null, type: string | null } {
  const values = new Map<string, string>()
  for (const part of token.split('|')) {
    const separator = part.indexOf('=')
    if (separator < 0) continue
    try {
      values.set(part.slice(0, separator), decodeURIComponent(part.slice(separator + 1)))
    } catch {
      values.set(part.slice(0, separator), part.slice(separator + 1))
    }
  }
  return {
    kind: values.get('kind') ?? null,
    type: values.get('textType') ?? values.get('subType') ?? null
  }
}

export function formatConfidence(confidence?: number | null): string | null {
  return typeof confidence === 'number' && Number.isFinite(confidence) ? `${Math.round(confidence * 100)}%` : null
}
