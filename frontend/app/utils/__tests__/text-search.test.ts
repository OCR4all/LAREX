import { describe, expect, it } from 'vitest'
import type { LocationQuery } from 'vue-router'
import {
  activeTextSearchFilterCount,
  createDefaultTextSearchFilters,
  parseRegionToken,
  parseTextSearchFilters,
  regionTypeLabel,
  textIndexLabel,
  textIndexRole,
  textSearchFiltersToQuery,
  textSearchRequestBody
} from '@/utils/text-search'
import { addPageFilterRow, createDefaultPageFilterState } from '@/utils/page-filter'

function routeQuery(query: Record<string, string | string[] | undefined>): LocationQuery {
  return Object.fromEntries(Object.entries(query).filter(([, value]) => value !== undefined)) as LocationQuery
}

describe('workspace text search filters', () => {
  it('reads filters from the route query and drops invalid values', () => {
    const filters = parseTextSearchFilters({
      indices: ['1', '0', 'x', '-3', '1'],
      projectIds: 'project-a',
      comments: 'with',
      pageFilter: '{not json',
      regionTypes: ['region|kind=TextRegion|textType=heading'],
      minConfidence: '0',
      maxConfidence: '0.6'
    })

    expect(filters).toEqual({
      target: 'text',
      indices: [-1, 0, 1],
      projectIds: ['project-a'],
      comments: 'with',
      regionTypes: ['region|kind=TextRegion|textType=heading'],
      minConfidence: null,
      maxConfidence: 0.6,
      pageFilter: createDefaultPageFilterState()
    })
  })

  it('round-trips filters through the query', () => {
    const filters = { ...createDefaultTextSearchFilters(), indices: [0, 2], comments: 'without' as const, minConfidence: 0.25 }
    const query = textSearchFiltersToQuery(filters)

    expect(query).toMatchObject({ indices: ['0', '2'], comments: 'without', minConfidence: '0.25', pageFilter: undefined })
    expect(parseTextSearchFilters(routeQuery(query))).toEqual(filters)
  })

  it('leaves out text-only filters when searching comments', () => {
    const filters = {
      ...createDefaultTextSearchFilters(),
      target: 'comments' as const,
      indices: [1],
      comments: 'with' as const,
      projectIds: ['project-a'],
      maxConfidence: 0.5
    }

    expect(textSearchFiltersToQuery(filters)).toEqual({
      target: 'comments',
      indices: undefined,
      projectIds: ['project-a'],
      comments: undefined,
      regionTypes: undefined,
      minConfidence: undefined,
      maxConfidence: undefined,
      pageFilter: undefined
    })
    expect(activeTextSearchFilterCount(filters)).toBe(1)
  })
})

describe('workspace text search page filter', () => {
  it('keeps page filter rows in the query, even before they have a value', () => {
    const empty = addPageFilterRow(createDefaultPageFilterState(), 'labels')
    const filters = { ...createDefaultTextSearchFilters(), pageFilter: empty }
    const parsed = parseTextSearchFilters(routeQuery(textSearchFiltersToQuery(filters)))

    expect(parsed.pageFilter.visibleFilters).toEqual(['labels'])
    expect(activeTextSearchFilterCount(parsed)).toBe(0)
    expect(textSearchRequestBody('fox', 'auto', parsed, 0, 20).pageFilter).toBeNull()
  })

  it('sends active page filters with the search request', () => {
    const pageFilter = { ...addPageFilterRow(createDefaultPageFilterState(), 'workflowStates'), workflowStates: ['DONE' as const] }
    const filters = { ...createDefaultTextSearchFilters(), pageFilter }
    const parsed = parseTextSearchFilters(routeQuery(textSearchFiltersToQuery(filters)))

    expect(activeTextSearchFilterCount(parsed)).toBe(1)
    expect(textSearchRequestBody('fox', 'exact', parsed, 20, 20)).toMatchObject({
      q: 'fox',
      offset: 20,
      match: 'exact',
      pageFilter: { workflowStates: ['DONE'], filterOperator: 'and' }
    })
  })
})

describe('workspace text search labels', () => {
  it('names text indices and their project role', () => {
    expect(textIndexLabel(-1)).toBe('No index')
    expect(textIndexLabel(2)).toBe('Index 2')
    expect(textIndexRole(0, 0, [1])).toBe('GT')
    expect(textIndexRole(1, 0, [1])).toBe('OCR')
    expect(textIndexRole(3, 0, [1])).toBeNull()
  })

  it('names region types', () => {
    expect(regionTypeLabel('TextRegion', 'heading')).toBe('Text: heading')
    expect(regionTypeLabel('LineDrawingRegion', null)).toBe('Line Drawing')
    expect(regionTypeLabel(null, null)).toBe('Region')
  })

  it('reads region kind and type from filter tokens', () => {
    expect(parseRegionToken('region|kind=TextRegion|textType=foot%20note')).toEqual({ kind: 'TextRegion', type: 'foot note' })
    expect(parseRegionToken('region|kind=TableRegion|subType=ledger')).toEqual({ kind: 'TableRegion', type: 'ledger' })
    expect(parseRegionToken('region|kind=ImageRegion')).toEqual({ kind: 'ImageRegion', type: null })
  })
})
