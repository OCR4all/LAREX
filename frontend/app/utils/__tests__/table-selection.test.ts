import { describe, expect, it } from 'vitest'
import { resolveSelectionRange } from '../table-selection'

const ids = ['p1', 'p2', 'p3', 'p4', 'p5']

describe('resolveSelectionRange', () => {
  it('returns the rows from the anchor down to the target', () => {
    expect(resolveSelectionRange(ids, 'p2', 'p4')).toEqual(['p2', 'p3', 'p4'])
  })

  it('returns the rows from the target up to the anchor', () => {
    expect(resolveSelectionRange(ids, 'p5', 'p1')).toEqual(ids)
  })

  it('returns only the target without an anchor', () => {
    expect(resolveSelectionRange(ids, null, 'p3')).toEqual(['p3'])
  })

  it('returns only the target when the anchor is no longer listed', () => {
    expect(resolveSelectionRange(ids, 'gone', 'p3')).toEqual(['p3'])
  })

  it('returns nothing when the target is not listed', () => {
    expect(resolveSelectionRange(ids, 'p1', 'gone')).toEqual([])
  })
})
