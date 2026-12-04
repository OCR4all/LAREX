import { normalizeLegacyLabelFilterValues } from '@/utils/editor/page-filter-tokens'
import type { PageWorkflowState } from '@/types/project-page'
import { parseRegionToken, regionTypeLabel } from '@/utils/text-search'

export const PAGE_CONFIDENCE_ELEMENT_TYPE_OPTIONS = [
  { label: 'Page', value: 'PAGE' },
  { label: 'Coords', value: 'COORDS' },
  { label: 'TextEquiv', value: 'TEXTEQUIV' },
  { label: 'ReadingOrder', value: 'READING_ORDER' },
  { label: 'Baseline', value: 'BASELINE' },
  { label: 'AlternativeImage', value: 'ALTERNATIVE_IMAGE' }
] as const

export type PageConfidenceElementType = typeof PAGE_CONFIDENCE_ELEMENT_TYPE_OPTIONS[number]['value']
export type AnnotationPresence = 'with_xml' | 'without_xml' | null
export type XmlAttributeOperator = 'exists' | 'not_exists' | 'equals' | 'not_equals' | 'contains' | 'not_contains'
export type SingletonPageFilterType = 'workflowStates' | 'annotationPresence' | 'labels' | 'textContent' | 'textSearch' | 'textMismatch' | 'tags' | 'confidence' | 'comments' | 'openSubtasks' | 'changesRequested'
export type PageFilterType = SingletonPageFilterType | 'xmlAttribute'

export interface XmlAttributeFilterRow {
  id: string
  elementName: string
  attributeName: string
  operator: XmlAttributeOperator
  value: string
  negated?: boolean
}

export interface PageFilterState {
  labelIds: string[]
  textContent: string
  textSearch: string
  hasTextMismatch: boolean
  tags: string[]
  filterOperator: 'and' | 'or'
  confidenceRange: [number, number]
  confidenceElementTypes: PageConfidenceElementType[]
  hasComments: boolean
  commentText: string
  onlyWithOpenSubtasks: boolean
  changesRequested: boolean
  workflowStates: PageWorkflowState[]
  annotationPresence: AnnotationPresence
  xmlAttributeFilters: XmlAttributeFilterRow[]
  visibleFilters: SingletonPageFilterType[]
  negatedFilters: SingletonPageFilterType[]
}

export interface PageFilterResult {
  pageIds: Set<string>
  count: number
}

export interface IndexStats {
  totalPages: number
  indexedTextContentPages: number
  indexedLabelPages: number
  indexedXmlAttributePages: number
  pagesNeedingIndex: number
}

export interface LabelWithCount {
  labelId: string
  pageCount: number
}

export interface XmlAttributeWithCount {
  elementName: string
  attributeName: string
  pageCount: number
}

const DEFAULT_FILTER_STATE: PageFilterState = {
  labelIds: [],
  textContent: '',
  textSearch: '',
  hasTextMismatch: false,
  tags: [],
  filterOperator: 'and',
  confidenceRange: [0, 1],
  confidenceElementTypes: [],
  hasComments: false,
  commentText: '',
  onlyWithOpenSubtasks: false,
  changesRequested: false,
  workflowStates: [],
  annotationPresence: null,
  xmlAttributeFilters: [],
  visibleFilters: [],
  negatedFilters: []
}

const VALID_CONFIDENCE_ELEMENT_TYPES = new Set<PageConfidenceElementType>(PAGE_CONFIDENCE_ELEMENT_TYPE_OPTIONS.map(option => option.value))
const VALID_WORKFLOW_STATES = new Set<PageWorkflowState>(['OPEN', 'IN_REVIEW', 'DONE'])
const VALID_SINGLETON_FILTERS = new Set<SingletonPageFilterType>([
  'workflowStates', 'annotationPresence', 'labels', 'textContent', 'textSearch', 'textMismatch', 'tags', 'confidence', 'comments', 'openSubtasks', 'changesRequested'
])
const VALID_XML_OPERATORS = new Set<XmlAttributeOperator>([
  'exists', 'not_exists', 'equals', 'not_equals', 'contains', 'not_contains'
])
const VALUE_XML_OPERATORS = new Set<XmlAttributeOperator>(['equals', 'not_equals', 'contains', 'not_contains'])

export const PAGE_FILTER_DEFINITIONS: ReadonlyArray<{ type: PageFilterType, label: string, description: string, icon: string }> = [
  { type: 'workflowStates', label: 'Page state', description: 'Open, in review, or done', icon: 'i-lucide-list-checks' },
  { type: 'annotationPresence', label: 'Annotation', description: 'With or without XML', icon: 'i-lucide-file-code-2' },
  { type: 'labels', label: 'Labels', description: 'PAGE label definitions', icon: 'i-lucide-tags' },
  { type: 'textSearch', label: 'Text search', description: 'Words in any text index, like workspace search', icon: 'i-lucide-search' },
  { type: 'textContent', label: 'Text content', description: 'TextEquiv/Unicode contains', icon: 'i-lucide-text-search' },
  { type: 'textMismatch', label: 'Text diff mismatches', description: 'Recognition text differs from ground truth', icon: 'i-lucide-diff' },
  { type: 'tags', label: 'Tags', description: 'Page tags', icon: 'i-lucide-tag' },
  { type: 'confidence', label: 'Confidence', description: 'PAGE @conf range', icon: 'i-lucide-gauge' },
  { type: 'comments', label: 'Comments', description: 'Pages containing comments', icon: 'i-lucide-message-square' },
  { type: 'openSubtasks', label: 'Open tasks', description: 'Your incomplete Tasks', icon: 'i-lucide-square-check-big' },
  { type: 'changesRequested', label: 'Changes requested', description: 'Pages sent back by a reviewer', icon: 'i-lucide-message-square-warning' },
  { type: 'xmlAttribute', label: 'PAGE XML attribute', description: 'Source attribute presence or value', icon: 'i-lucide-brackets' }
]

export const XML_ATTRIBUTE_OPERATOR_OPTIONS: ReadonlyArray<{ label: string, value: XmlAttributeOperator }> = [
  { label: 'Exists', value: 'exists' },
  { label: 'Does not exist', value: 'not_exists' },
  { label: 'Equals', value: 'equals' },
  { label: 'Does not equal', value: 'not_equals' },
  { label: 'Contains', value: 'contains' },
  { label: 'Does not contain', value: 'not_contains' }
]

export function xmlAttributeOperatorTakesValue(operator: XmlAttributeOperator): boolean {
  return VALUE_XML_OPERATORS.has(operator)
}

export function pageFilterLabel(type: PageFilterType): string {
  return PAGE_FILTER_DEFINITIONS.find(definition => definition.type === type)?.label ?? type
}

let rowSequence = 0

export function createDefaultPageFilterState(): PageFilterState {
  return {
    ...DEFAULT_FILTER_STATE,
    labelIds: [],
    tags: [],
    confidenceRange: [0, 1],
    confidenceElementTypes: [],
    workflowStates: [],
    xmlAttributeFilters: [],
    visibleFilters: [],
    negatedFilters: []
  }
}

function createRowId(): string {
  rowSequence += 1
  return `xml-attribute-${Date.now()}-${rowSequence}`
}

export function normalizeConfidenceRange(input: unknown): [number, number] {
  if (!Array.isArray(input) || input.length < 2) return [0, 1]
  const min = Math.max(0, Math.min(1, Number(input[0] ?? 0)))
  const max = Math.max(0, Math.min(1, Number(input[1] ?? 1)))
  return min <= max ? [min, max] : [max, min]
}

export function normalizeConfidenceElementTypes(input: unknown): PageConfidenceElementType[] {
  if (!Array.isArray(input)) return []
  return [...new Set(input.flatMap((value) => {
    if (typeof value !== 'string') return []
    const normalized = value.trim().toUpperCase() as PageConfidenceElementType
    return VALID_CONFIDENCE_ELEMENT_TYPES.has(normalized) ? [normalized] : []
  }))]
}

export function normalizeWorkflowStates(input: unknown): PageWorkflowState[] {
  if (!Array.isArray(input)) return []
  return [...new Set(input.filter((value): value is PageWorkflowState =>
    typeof value === 'string' && VALID_WORKFLOW_STATES.has(value as PageWorkflowState)
  ))]
}

function normalizeXmlAttributeFilters(input: unknown): XmlAttributeFilterRow[] {
  if (!Array.isArray(input)) return []
  return input.flatMap((raw) => {
    if (!raw || typeof raw !== 'object') return []
    const value = raw as Record<string, unknown>
    const operator = typeof value.operator === 'string' && VALID_XML_OPERATORS.has(value.operator as XmlAttributeOperator)
      ? value.operator as XmlAttributeOperator
      : 'exists'
    return [{
      id: typeof value.id === 'string' && value.id ? value.id : createRowId(),
      elementName: typeof value.elementName === 'string' ? value.elementName : '',
      attributeName: typeof value.attributeName === 'string' ? value.attributeName : '',
      operator,
      value: typeof value.value === 'string' ? value.value : '',
      negated: value.negated === true
    }]
  })
}

function deriveVisibleFilters(parsed: Record<string, unknown>, state: Omit<PageFilterState, 'visibleFilters' | 'negatedFilters'>): SingletonPageFilterType[] {
  if (Array.isArray(parsed.visibleFilters)) {
    return [...new Set(parsed.visibleFilters.filter((value): value is SingletonPageFilterType =>
      typeof value === 'string' && VALID_SINGLETON_FILTERS.has(value as SingletonPageFilterType)
    ))]
  }
  const visible: SingletonPageFilterType[] = []
  if (state.workflowStates.length) visible.push('workflowStates')
  if (state.annotationPresence) visible.push('annotationPresence')
  if (state.labelIds.length) visible.push('labels')
  if (state.textContent.trim()) visible.push('textContent')
  if (state.textSearch.trim()) visible.push('textSearch')
  if (state.hasTextMismatch) visible.push('textMismatch')
  if (state.tags.length) visible.push('tags')
  if (isConfidenceFilterActive(state)) visible.push('confidence')
  if (state.hasComments) visible.push('comments')
  if (state.onlyWithOpenSubtasks) visible.push('openSubtasks')
  if (state.changesRequested) visible.push('changesRequested')
  return visible
}

export function normalizeStoredPageFilterState(parsed: Record<string, unknown>): PageFilterState {
  const normalizedAnnotationPresence: AnnotationPresence = parsed.annotationPresence === 'with_xml' || parsed.annotationPresence === 'without_xml'
    ? parsed.annotationPresence
    : null
  const normalizedCommentText = typeof parsed.commentText === 'string' ? parsed.commentText : ''
  const state = {
    labelIds: normalizeLegacyLabelFilterValues(parsed.labelIds),
    textContent: typeof parsed.textContent === 'string' ? parsed.textContent : '',
    textSearch: typeof parsed.textSearch === 'string' ? parsed.textSearch : '',
    hasTextMismatch: parsed.hasTextMismatch === true,
    tags: Array.isArray(parsed.tags) ? parsed.tags.filter((tag): tag is string => typeof tag === 'string' && tag.trim().length > 0) : [],
    filterOperator: parsed.filterOperator === 'or' ? 'or' as const : 'and' as const,
    confidenceRange: normalizeConfidenceRange(parsed.confidenceRange),
    confidenceElementTypes: normalizeConfidenceElementTypes(parsed.confidenceElementTypes),
    hasComments: parsed.hasComments === true || normalizedCommentText.trim().length > 0,
    commentText: normalizedCommentText,
    onlyWithOpenSubtasks: parsed.onlyWithOpenSubtasks === true,
    changesRequested: parsed.changesRequested === true,
    workflowStates: normalizeWorkflowStates(parsed.workflowStates),
    annotationPresence: normalizedAnnotationPresence,
    xmlAttributeFilters: normalizeXmlAttributeFilters(parsed.xmlAttributeFilters)
  }
  const visibleFilters = deriveVisibleFilters(parsed, state)
  const storedNegatedFilters = parsed.negatedFilters
  const negatedFilters = Array.isArray(storedNegatedFilters)
    ? visibleFilters.filter(type => storedNegatedFilters.includes(type))
    : []
  return { ...state, visibleFilters, negatedFilters }
}

export function isConfidenceFilterActive(state: {
  readonly confidenceRange: readonly [number, number]
  readonly confidenceElementTypes: readonly PageConfidenceElementType[]
}): boolean {
  const [min, max] = state.confidenceRange
  return min > 0 || max < 1 || state.confidenceElementTypes.length > 0
}

export function isXmlAttributeFilterComplete(row: XmlAttributeFilterRow): boolean {
  if (!row.attributeName.trim()) return false
  return !VALUE_XML_OPERATORS.has(row.operator) || row.value.length > 0
}

export function hasPageFilterRows(state: PageFilterState): boolean {
  return state.visibleFilters.length > 0 || state.xmlAttributeFilters.length > 0
}

export function activePageFilterCount(state: PageFilterState): number {
  return Number(state.labelIds.length > 0)
    + Number(state.textContent.trim().length > 0)
    + Number(state.textSearch.trim().length > 0)
    + Number(state.hasTextMismatch)
    + Number(state.tags.length > 0)
    + Number(isConfidenceFilterActive(state))
    + Number(state.hasComments)
    + Number(state.onlyWithOpenSubtasks)
    + Number(state.changesRequested)
    + Number(state.workflowStates.length > 0)
    + Number(state.annotationPresence !== null)
    + state.xmlAttributeFilters.filter(isXmlAttributeFilterComplete).length
}

export function buildPageFilterRequestBody(state: {
  readonly labelIds: readonly string[]
  readonly textContent: string
  readonly textSearch?: string
  readonly hasTextMismatch?: boolean
  readonly tags: readonly string[]
  readonly filterOperator: 'and' | 'or'
  readonly confidenceRange: readonly [number, number]
  readonly confidenceElementTypes: readonly PageConfidenceElementType[]
  readonly hasComments: boolean
  readonly commentText?: string
  readonly onlyWithOpenSubtasks: boolean
  readonly changesRequested: boolean
  readonly workflowStates?: readonly PageWorkflowState[]
  readonly annotationPresence?: AnnotationPresence
  readonly xmlAttributeFilters?: readonly XmlAttributeFilterRow[]
  readonly negatedFilters?: readonly SingletonPageFilterType[]
}): Record<string, unknown> {
  const confidenceActive = isConfidenceFilterActive(state)
  const xmlAttributeFilters = (state.xmlAttributeFilters ?? [])
    .filter(isXmlAttributeFilterComplete)
    .map(({ elementName, attributeName, operator, value, negated }) => ({
      elementName: elementName.trim() || null,
      attributeName: attributeName.trim(),
      operator,
      value: VALUE_XML_OPERATORS.has(operator) ? value : null,
      ...(negated && { negated: true })
    }))

  return {
    textContent: state.textContent.trim() || null,
    textQuery: state.textSearch?.trim() || null,
    hasTextMismatch: state.hasTextMismatch || null,
    labelIds: state.labelIds.length ? state.labelIds : null,
    tags: state.tags.length ? state.tags : null,
    confidenceMin: confidenceActive ? state.confidenceRange[0] : null,
    confidenceMax: confidenceActive ? state.confidenceRange[1] : null,
    confidenceElementTypes: confidenceActive && state.confidenceElementTypes.length ? state.confidenceElementTypes : null,
    hasComments: state.hasComments || null,
    commentText: state.hasComments && state.commentText?.trim() ? state.commentText.trim() : null,
    workflowStates: state.workflowStates?.length ? state.workflowStates : null,
    changesRequested: state.changesRequested || null,
    annotationPresence: state.annotationPresence ?? null,
    onlyWithOpenSubtasks: state.onlyWithOpenSubtasks || null,
    xmlAttributeFilters: xmlAttributeFilters.length ? xmlAttributeFilters : null,
    ...(state.negatedFilters?.length && { negatedFilters: state.negatedFilters }),
    filterOperator: state.filterOperator
  }
}

export function addPageFilterRow(state: PageFilterState, type: PageFilterType): PageFilterState {
  if (type === 'xmlAttribute') {
    return {
      ...state,
      xmlAttributeFilters: [...state.xmlAttributeFilters, {
        id: createRowId(),
        elementName: '',
        attributeName: '',
        operator: 'exists',
        value: ''
      }]
    }
  }
  if (state.visibleFilters.includes(type)) return state
  const next = { ...state, visibleFilters: [...state.visibleFilters, type] }
  if (type === 'comments') next.hasComments = true
  if (type === 'openSubtasks') next.onlyWithOpenSubtasks = true
  if (type === 'changesRequested') next.changesRequested = true
  if (type === 'textMismatch') next.hasTextMismatch = true
  return next
}

export function removePageFilterRow(state: PageFilterState, type: PageFilterType, rowId?: string): PageFilterState {
  if (type === 'xmlAttribute') {
    return { ...state, xmlAttributeFilters: state.xmlAttributeFilters.filter(row => row.id !== rowId) }
  }
  const next = {
    ...state,
    visibleFilters: state.visibleFilters.filter(value => value !== type),
    negatedFilters: state.negatedFilters.filter(value => value !== type)
  }
  if (type === 'workflowStates') next.workflowStates = []
  if (type === 'annotationPresence') next.annotationPresence = null
  if (type === 'labels') next.labelIds = []
  if (type === 'textContent') next.textContent = ''
  if (type === 'textSearch') next.textSearch = ''
  if (type === 'textMismatch') next.hasTextMismatch = false
  if (type === 'tags') next.tags = []
  if (type === 'confidence') {
    next.confidenceRange = [0, 1]
    next.confidenceElementTypes = []
  }
  if (type === 'comments') {
    next.hasComments = false
    next.commentText = ''
  }
  if (type === 'openSubtasks') next.onlyWithOpenSubtasks = false
  if (type === 'changesRequested') next.changesRequested = false
  return next
}

export function labelTokenName(token: string): string {
  if (token.startsWith('line|')) {
    const customKey = token.split('|').find(part => part.startsWith('customKey='))?.slice('customKey='.length)
    if (!customKey) return 'Line'
    try {
      return `Line: ${decodeURIComponent(customKey)}`
    } catch {
      return `Line: ${customKey}`
    }
  }
  const { kind, type } = parseRegionToken(token)
  return regionTypeLabel(kind, type)
}

export function pageLabelFilterItems(labels: readonly LabelWithCount[]): Array<{ label: string, value: string }> {
  return labels
    .map(label => ({ label: `${labelTokenName(label.labelId)} (${label.pageCount})`, value: label.labelId }))
    .sort((a, b) => a.label.localeCompare(b.label))
}
