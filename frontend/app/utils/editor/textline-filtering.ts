import type { Region } from '@/models/editor'
import { isTextRegion } from '@/models/editor'
import { matchesTextIndex } from '@/utils/text-index'

export type PresenceFilter = 'all' | 'with' | 'without'
export type TextlineAdditionalFilter = 'empty' | 'matchingFilter' | 'dictionaryMismatch'

export interface TextlineFilters {
  gt: PresenceFilter
  comments: PresenceFilter
  diff: PresenceFilter
}

interface FilterableTextline {
  hasGtVariant: boolean
  comments?: string
  textContentVariants: Array<{ index?: number, text: string }>
}

function matchesPresence(value: boolean, filter: PresenceFilter): boolean {
  return filter === 'all' || value === (filter === 'with')
}

export function matchesTextlineFilters(line: FilterableTextline, filters: TextlineFilters, gtIndex: number): boolean {
  if (!matchesPresence(line.hasGtVariant, filters.gt)) return false
  if (!matchesPresence(Boolean(line.comments?.trim()), filters.comments)) return false

  if (filters.diff !== 'all') {
    const gtText = line.textContentVariants.find(variant => matchesTextIndex(variant.index, gtIndex))?.text ?? ''
    const hasMismatch = line.textContentVariants.some(variant => !matchesTextIndex(variant.index, gtIndex) && variant.text !== gtText)
    if (!matchesPresence(hasMismatch, filters.diff)) return false
  }

  return true
}

type CommentCarrier = { comments?: string, textContentVariants?: Array<{ comments?: string }> }

function carrierComments(element: CommentCarrier | undefined): string[] {
  if (!element) return []
  return [element.comments, ...(element.textContentVariants ?? []).map(variant => variant.comments)]
    .filter((comment): comment is string => typeof comment === 'string' && comment.trim().length > 0)
}

export function collectTextlineComments(regions: Region[] | undefined): Map<string, string[]> {
  const byId = new Map<string, string[]>()
  const visit = (items: Region[] | undefined, inherited: string[]) => {
    for (const region of items ?? []) {
      const regionComments = [...inherited, ...carrierComments(region as CommentCarrier)]
      if (isTextRegion(region)) {
        for (const textLine of region.textLines ?? []) {
          if (!textLine?.id) continue
          const comments = [...regionComments, ...carrierComments(textLine)]
          for (const word of textLine.words ?? []) {
            comments.push(...carrierComments(word))
            for (const glyph of word.glyphs ?? []) comments.push(...carrierComments(glyph))
          }
          byId.set(textLine.id, comments)
        }
      }
      visit(region.regions, regionComments)
    }
  }
  visit(regions, [])
  return byId
}

export function matchesCommentQuery(comments: string[] | undefined, query: string): boolean {
  const needle = query.trim().toLowerCase()
  if (!needle) return true
  return (comments ?? []).some(comment => comment.toLowerCase().includes(needle))
}
