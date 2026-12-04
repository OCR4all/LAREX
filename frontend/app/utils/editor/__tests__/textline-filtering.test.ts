import { describe, expect, it } from 'vitest'
import type { Region } from '@/models/editor'
import { collectTextlineComments, matchesCommentQuery, matchesTextlineFilters, type TextlineFilters } from '../textline-filtering'

const all: TextlineFilters = { gt: 'all', comments: 'all', diff: 'all' }
const line = {
  hasGtVariant: true,
  comments: 'Review this line',
  textContentVariants: [{ index: 3, text: 'GT text' }, { index: 1, text: 'Other text' }]
}

describe('textline filters', () => {
  it('filters both sides of GT presence independently of visible variants', () => {
    const hiddenGt = { ...line, textContentVariants: [{ index: 1, text: 'OCR only' }] }
    expect(matchesTextlineFilters(hiddenGt, { ...all, gt: 'with' }, 3)).toBe(true)
    expect(matchesTextlineFilters(hiddenGt, { ...all, gt: 'without' }, 3)).toBe(false)
    expect(matchesTextlineFilters({ ...line, hasGtVariant: false }, { ...all, gt: 'without' }, 3)).toBe(true)
  })

  it('treats absent and whitespace-only comments as without comments', () => {
    for (const comments of [undefined, '', ' \n ']) {
      expect(matchesTextlineFilters({ ...line, comments }, { ...all, comments: 'without' }, 3)).toBe(true)
      expect(matchesTextlineFilters({ ...line, comments }, { ...all, comments: 'with' }, 3)).toBe(false)
    }
    expect(matchesTextlineFilters(line, { ...all, comments: 'with' }, 3)).toBe(true)
    expect(matchesTextlineFilters(line, { ...all, comments: 'without' }, 3)).toBe(false)
  })

  it('filters mismatches and matches using the configured GT index and visible variants', () => {
    expect(matchesTextlineFilters(line, { ...all, diff: 'with' }, 3)).toBe(true)
    expect(matchesTextlineFilters(line, { ...all, diff: 'without' }, 3)).toBe(false)
    const matching = { ...line, textContentVariants: [{ index: 3, text: 'Same' }, { index: 1, text: 'Same' }] }
    expect(matchesTextlineFilters(matching, { ...all, diff: 'without' }, 3)).toBe(true)
    expect(matchesTextlineFilters(matching, { ...all, diff: 'with' }, 3)).toBe(false)
    expect(matchesTextlineFilters({ ...line, textContentVariants: [] }, { ...all, diff: 'without' }, 3)).toBe(true)
  })

  it('combines GT, comments and diff filters with AND logic', () => {
    const filters: TextlineFilters = { gt: 'with', comments: 'with', diff: 'with' }
    expect(matchesTextlineFilters(line, filters, 3)).toBe(true)
    expect(matchesTextlineFilters({ ...line, hasGtVariant: false }, filters, 3)).toBe(false)
    expect(matchesTextlineFilters({ ...line, comments: '' }, filters, 3)).toBe(false)
    expect(matchesTextlineFilters({ ...line, textContentVariants: [] }, filters, 3)).toBe(false)
  })
})

describe('textline comment text', () => {
  const regions = [{
    id: 'r1',
    kind: 'TextRegion',
    comments: 'region note',
    textLines: [
      { id: 'l1', comments: 'line note' },
      { id: 'l2', textContentVariants: [{ comments: 'variant note' }], words: [{ id: 'w1', comments: 'word note', glyphs: [{ id: 'g1', textContentVariants: [{ comments: 'glyph note' }] }] }] }
    ],
    regions: [{ id: 'r2', kind: 'TextRegion', textLines: [{ id: 'l3' }] }]
  }] as unknown as Region[]

  it('collects comments of the line, its parts and its enclosing regions', () => {
    const byId = collectTextlineComments(regions)
    expect(byId.get('l1')).toEqual(['region note', 'line note'])
    expect(byId.get('l2')).toEqual(['region note', 'variant note', 'word note', 'glyph note'])
    expect(byId.get('l3')).toEqual(['region note'])
  })

  it('matches comment text case-insensitively and passes an empty query', () => {
    expect(matchesCommentQuery(['Word NOTE'], 'note')).toBe(true)
    expect(matchesCommentQuery(['line note'], 'glyph')).toBe(false)
    expect(matchesCommentQuery(undefined, 'note')).toBe(false)
    expect(matchesCommentQuery(undefined, '  ')).toBe(true)
  })
})
