<script setup lang="ts">
import { LazyDictionarySlideoverBrowser } from '#components'
import { getEditorSession } from '@/session/editor/editor-session'
import { PolygonType } from '@/models/editor'
import type { TextContentVariantData } from '@/models/editor'
import type { Point } from '@/models/editor/types'
import { worldToImage } from '@/utils/editor/coordinates'
import { collectTextlineComments, matchesCommentQuery, matchesTextlineFilters } from '@/utils/editor/textline-filtering'
import { matchesTextIndex, textIndexOf, variantIndexFor } from '@/utils/text-index'
import type { PresenceFilter } from '@/utils/editor/textline-filtering'
import { getRegionColor } from '@/utils/editor/region-colors'
import {
  findRegionLabelDefinitionForRegion,
  resolveRegionLabelDisplayName
} from '@/utils/editor/page-label-mapping'
import type { RegionKind } from '@/models/editor/region'
import { DeletePolygonCommand, ReorderTextLinesCommand, UpdateTextlineCommentCommand } from '@/commands'
import { useEditorCollaboration } from '@/composables/editor/use-editor-collaboration'
import { showEditorDeleteUndoToast } from '@/composables/editor/use-editor-delete-undo-toast'
import { createScopedLogger } from '@/services/editor/logger-service'
import { useEditorSessionStore } from '@/stores/editor/editor.session.store'
import type { KeyboardItem, KeyboardLayout } from '@/types/virtual-keyboard'
import type { LabelDefinition } from '@/types/label-set'
import { findTextLineRecursive } from '@/utils/editor/pcgts-editor-primitives'
import {
  collectRegionIdsInReadingOrder,
  collectTextlineExplicitOrders,
  compareTextlineSortEntries,
  getTextlineSortAnchor
} from '@/utils/editor/textline-navigation'
import { tokenizeForDictionary } from '../shared/text-highlighting'
import { computeTextLineReadingDirectionMap } from './reading-direction'
import {
  compareConfidenceLowFirst,
  createVariantFilterState,
  filterTextContentVariants,
  revealTextVariants,
  getMinVariantConfidence,
  hasConfidenceFilter
} from './variant-filtering'
import { createTextlineVariantsUpdateCommand } from '../shared/textline-variant-update'
import { serializeFullTextComment } from '../shared/full-text-comments'
import {
  getVisibleTextContentVariantTextareas,
  focusNextSameIndex,
  focusTextContentVariantAtOffset,
  focusTextFieldInContext
} from '../shared/text-field-navigation'
import {
  createTextViewCommandContext,
  getRequestErrorMessage,
  getTextViewRuntimeControls,
  lowestFreeIndex,
  normalizeTextContentVariants,
  sortByIndex
} from '../shared/text-view-runtime'

const log = createScopedLogger('TextView')

const props = defineProps<{ canvasId?: string | null }>()

const editorStore = useEditorStore()
const uiStore = useEditorUiStore()
const sessionStore = useEditorSessionStore()
const workspaceStore = useWorkspaceStore()
const collaboration = useEditorCollaboration()
const toast = useToast()

const projectId = computed(() => sessionStore.projectId ?? undefined)
const {
  textContent: filterTextContent,
  getMatchingTextLineIds
} = usePageFilter(projectId)

const overlay = useOverlay()
const dictionaryBrowserSlideover = overlay.create(LazyDictionarySlideoverBrowser)
const {
  ensureTokenResults,
  getTokenResult,
  invalidateToken: invalidateDictionaryToken,
  isTokenPending
} = useDictionaryTokenLookup()

const rootEl = ref<HTMLElement | null>(null)

const searchQuery = computed({
  get: () => textViewSettings.value.searchQuery ?? '',
  set: (next: string) => {
    sessionStore.updateTextViewSettings(current => ({
      ...current,
      searchQuery: next
    }))
  }
})
const commentQueryModel = computed({
  get: () => textViewSettings.value.commentQuery ?? '',
  set: (next: string) => {
    sessionStore.updateTextViewSettings(current => ({
      ...current,
      commentQuery: next
    }))
  }
})
const hidesEmptyRegions = computed(() => searchQuery.value.trim().length > 0 || commentQueryModel.value.trim().length > 0)
const sortOrder = ref<'asc' | 'desc' | 'confidence'>('asc')
const additionalFilters = ref<Array<'empty' | 'matchingFilter' | 'dictionaryMismatch'>>([])
const commentsFilter = ref<PresenceFilter>('all')
const diffFilter = ref<PresenceFilter>('all')

const collapsedRegionIds = ref<Set<string>>(new Set())
const orderOverrideByRegion = ref<Record<string, string[]>>({})
const selectedTextlineId = ref<string | null>(null)

const matchingTextLineIds = ref<Set<string>>(new Set())
const isLoadingMatchingTextLines = ref(false)

const isCanvasEditable = computed(() => {
  const canvasId = effectiveCanvasId.value
  if (!canvasId) return true
  const controls = getEditorSession(canvasId)?.controls.value
  return controls?.isCanvasEditable?.value ?? collaboration.canEditCanvas(canvasId)
})

const reorderEnabled = computed(() => {
  return isCanvasEditable.value
    && sortOrder.value === 'asc'
    && !hasActiveLocalFilters.value
    && searchQuery.value.trim().length === 0
})

const virtualKeyboardMode = computed(() => uiStore.virtualKeyboardMode)
const { keyboards, selectedLayout, selectedKeyboardId } = useVirtualKeyboards()
const selectedWorkspaceId = computed(() => workspaceStore.selectedWorkspaceId as string | null)
const { allow } = useActionVisibility()
const canEditSelectedKeyboard = computed(() => allow(selectedLayout.value?.capabilities?.canEdit))

const effectiveCanvasId = computed(() => props.canvasId ?? editorStore.activeCanvasId)
const isLoadingAnnotations = computed(() => {
  const canvasId = effectiveCanvasId.value
  if (!canvasId) return false
  return editorStore.canvases[canvasId]?.isLoadingAnnotations === true
})

const effectiveImageUrl = computed(() => {
  const canvasId = effectiveCanvasId.value
  if (!canvasId) return ''
  return editorStore.canvases[canvasId]?.imageSrc ?? ''
})

const effectiveImageSize = computed(() => {
  const canvasId = effectiveCanvasId.value
  if (!canvasId) return undefined

  const canvasImageSize = editorStore.canvases[canvasId]?.imageSize
  if (canvasImageSize && canvasImageSize.width > 1 && canvasImageSize.height > 1) {
    return canvasImageSize
  }

  const session = getEditorSession(canvasId)
  const doc = session?.document.value
  if (doc?.page?.imageWidth && doc?.page?.imageHeight) {
    return { width: doc.page.imageWidth, height: doc.page.imageHeight }
  }

  return undefined
})

const textViewSettings = computed(() => sessionStore.textViewSettings)

const padding = computed(() => uiStore.textViewPadding)
const fontSize = computed(() => uiStore.textViewFontSize)
const cutoutHeight = computed(() => uiStore.textViewCutoutHeight)
const textItemLayout = computed(() => uiStore.textItemLayout)
const codecCharacters = computed(() => editorStore.projectCodecCharacters ?? [])
const hasProjectCodec = computed(() => {
  return Boolean(editorStore.projectCodecId) || (codecCharacters.value?.length ?? 0) > 0
})
const highlightUnknownCodecChars = computed(() => uiStore.highlightUnknownCodecChars && hasProjectCodec.value)
const includeWhitespaceInCodecHighlight = computed(() => uiStore.includeWhitespaceInCodecHighlight)
const hasProjectDictionary = computed(() => {
  return Boolean(editorStore.projectDictionaryId)
})
const highlightUnknownDictionaryTokens = computed(() => uiStore.highlightUnknownDictionaryTokens && hasProjectDictionary.value)
const canQuickAddToDictionary = computed(() => Boolean(editorStore.projectDictionaryCanEdit) && !editorStore.projectDictionaryLocked)
const canCheckDictionaryTokens = computed(() => {
  return Boolean(
    selectedWorkspaceId.value
    && editorStore.projectDictionaryId
  )
})

const gtIndexModel = computed(() => editorStore.projectTextDefaultGtIndex ?? 0)
const recognitionIndicesModel = computed(() => editorStore.projectTextDefaultRecognitionIndices ?? [1])
const gtTextequivIndexKey = computed(() => String(variantIndexFor(gtIndexModel.value) ?? ''))

const showDiffModel = computed({
  get: () => textViewSettings.value.showDiff,
  set: (next) => {
    sessionStore.updateTextViewSettings(current => ({
      ...current,
      showDiff: Boolean(next)
    }))
  }
})

const confidenceRangeModel = computed({
  get: () => textViewSettings.value.confidenceRange,
  set: (next) => {
    const min = Math.max(0, Math.min(1, Number(next?.[0] ?? 0)))
    const max = Math.max(0, Math.min(1, Number(next?.[1] ?? 1)))
    sessionStore.updateTextViewSettings(current => ({
      ...current,
      confidenceRange: min <= max ? [min, max] : [max, min]
    }))
  }
})

const selectedIndicesModel = computed({
  get: () => textViewSettings.value.selectedIndices,
  set: (next) => {
    const parsed = (Array.isArray(next) ? next : [])
      .map(v => Number.parseInt(String(v), 10))
      .filter(v => Number.isFinite(v) && v >= 0)
    const newIndices = [...new Set(parsed)].sort((a, b) => a - b)
    sessionStore.updateTextViewSettings(current => ({
      ...current,
      selectedIndices: newIndices
    }))
  }
})

const filterUnindexedModel = computed({
  get: () => textViewSettings.value.filterUnindexed,
  set: (next: boolean) => {
    sessionStore.updateTextViewSettings(current => ({ ...current, filterUnindexed: Boolean(next) }))
  }
})

const availableIndices = computed(() => {
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const indices = new Set<number>()
  for (const polygon of runtime?.polygons ?? []) {
    if (polygon.type !== PolygonType.TEXTLINE) continue
    for (const variant of polygon.textContentVariants ?? []) {
      if (typeof variant.index === 'number' && Number.isFinite(variant.index) && variant.index >= 0) {
        indices.add(variant.index)
      }
    }
  }
  return [...indices].sort((a, b) => a - b)
})

const hasUnindexed = computed(() => {
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  return (runtime?.polygons ?? []).some(polygon => polygon.type === PolygonType.TEXTLINE
    && (polygon.textContentVariants ?? []).some(variant => typeof variant.index !== 'number'
      || !Number.isFinite(variant.index) || variant.index < 0))
})

const showNonAssignedIndicesModel = computed(() => !uiStore.textViewHideNonAssignedIndices)

const gtFilterModel = computed({
  get: () => textViewSettings.value.gtFilter,
  set: (next: PresenceFilter) => {
    sessionStore.updateTextViewSettings(current => ({
      ...current,
      gtFilter: next
    }))
  }
})

const showCommentsModel = computed(() => textViewSettings.value.showComments)
const focusMode = computed(() => textViewSettings.value.focusMode)

function normalizeSingleLineText(value: string): string {
  return value.replace(/[ \t]*\r?\n+[ \t]*/g, ' ')
}

function looksLikeWorldCoords(points: Point[]): boolean {
  if (points.length === 0) return false
  return points.every(p => Math.abs(p.x) <= 2 && Math.abs(p.y) <= 2)
}

function toImagePoints(points: Point[]): Point[] {
  const imageSize = effectiveImageSize.value
  if (!imageSize) return points
  if (!looksLikeWorldCoords(points)) return points
  return points.map(p => worldToImage(p, imageSize))
}

type CreateGtPayload = {
  gtIndex: number
  sourceRecognitionIndex?: number
  sourceRecognitionText?: string
}

function findFirstRecognitionCandidate(textline: { recognitionCandidates?: Array<{ index?: number, text: string }> }) {
  return textline.recognitionCandidates?.find(candidate => candidate.text.trim().length > 0)
}

function triggerCreateGtForSelectedTextline(): boolean {
  if (!isCanvasEditable.value) return false
  const selectedId = selectedTextlineId.value
  if (!selectedId) return false

  const selectedLine = displayTextlines.value.find(tl => tl.id === selectedId)
  if (!selectedLine) return false

  const regionId = selectedLine.parentId ?? '__unassigned__'
  if (collapsedRegionIds.value.has(regionId)) return false
  if (selectedLine.hasGtVariant) return false

  const source = findFirstRecognitionCandidate(selectedLine)
  if (!source) return false

  return handleCreateGtFromRecognition(selectedLine.id, {
    gtIndex: gtIndexModel.value,
    sourceRecognitionIndex: source.index,
    sourceRecognitionText: source.text
  })
}

function getRenderedTextlineOrder(): typeof displayTextlines.value {
  const ordered: typeof displayTextlines.value = []

  for (const region of regionMeta.value) {
    const regionTextlines = textlinesByRegion.value.get(region.id) ?? []
    if (hidesEmptyRegions.value && regionTextlines.length === 0) continue
    if (collapsedRegionIds.value.has(region.id)) continue
    ordered.push(...regionTextlines)
  }

  return ordered
}

function findVisibleGtTextarea(textlineId: string): HTMLTextAreaElement | undefined {
  return getVisibleTextContentVariantTextareas(rootEl)
    .find(textarea =>
      textarea.dataset.textlineId === textlineId
      && textarea.dataset.textequivIndex === gtTextequivIndexKey.value
    )
}

// Lines far from the visible area render only a placeholder, so the target line is rendered before its field is looked up.
const forcedRenderTextlineId = ref<string | null>(null)
// Tab navigation wraps between the first and last field, so both ends stay rendered.
const edgeTextlineIds = computed(() => {
  const ordered = getRenderedTextlineOrder()
  return new Set([ordered[0]?.id, ordered.at(-1)?.id].filter((id): id is string => Boolean(id)))
})

function focusGtTextarea(textlineId: string): void {
  forcedRenderTextlineId.value = textlineId
  void nextTick(() => {
    const textarea = findVisibleGtTextarea(textlineId)
    if (textarea) focusTextFieldInContext(textarea)
    if (forcedRenderTextlineId.value === textlineId) forcedRenderTextlineId.value = null
  })
}

function focusAdjacentTextlineGtField(direction: 1 | -1): boolean {
  if (!isCanvasEditable.value) return false

  const active = document.activeElement
  if (!(active instanceof HTMLTextAreaElement)) return false
  if (active.dataset.textequivIndex !== gtTextequivIndexKey.value) return false

  const currentTextlineId = active.dataset.textlineId ?? selectedTextlineId.value
  if (!currentTextlineId) return false

  const orderedTextlines = getRenderedTextlineOrder()
  if (orderedTextlines.length === 0) return false

  const currentIndex = orderedTextlines.findIndex(textline => textline.id === currentTextlineId)
  const fallbackIndex = direction === 1 ? 0 : orderedTextlines.length - 1
  const nextIndex = currentIndex >= 0
    ? (currentIndex + direction + orderedTextlines.length) % orderedTextlines.length
    : fallbackIndex
  const nextTextline = orderedTextlines[nextIndex]
  if (!nextTextline) return false

  if (!nextTextline.hasGtVariant) {
    const source = findFirstRecognitionCandidate(nextTextline)
    const created = handleCreateGtFromRecognition(nextTextline.id, {
      gtIndex: gtIndexModel.value,
      sourceRecognitionIndex: source?.index,
      sourceRecognitionText: source?.text
    })
    if (!created) return false
  }

  focusGtTextarea(nextTextline.id)
  return true
}

useTextViewShortcutScope({
  canvasId: effectiveCanvasId,
  rootEl,
  handlers: {
    nextTextField: () => {
      focusTextContentVariantAtOffset(rootEl, 1)
      return true
    },
    nextTextlineGtField: () => focusAdjacentTextlineGtField(1),
    prevTextlineGtField: () => focusAdjacentTextlineGtField(-1),
    prevTextField: () => {
      focusTextContentVariantAtOffset(rootEl, -1)
      return true
    },
    blurTextField: () => {
      const active = document.activeElement
      if (!(active instanceof HTMLElement)) return false
      active.blur()
      return true
    },
    nextSameIndexField: () => {
      focusNextSameIndex(rootEl)
      return true
    },
    createGtFromRecognition: () => triggerCreateGtForSelectedTextline()
  }
})

const currentPageId = computed(() => {
  const canvasId = effectiveCanvasId.value
  if (!canvasId) return null
  return editorStore.canvases[canvasId]?.pageId ?? null
})

watch([() => additionalFilters.value.includes('matchingFilter'), currentPageId, filterTextContent], async ([matchingFilter, pageId, textContentFilter]) => {
  if (!matchingFilter || !pageId || !textContentFilter?.trim()) {
    matchingTextLineIds.value = new Set()
    return
  }

  isLoadingMatchingTextLines.value = true
  try {
    const ids = await getMatchingTextLineIds(pageId)
    matchingTextLineIds.value = new Set(ids)
  } catch (error) {
    log.error('Failed to fetch matching text line IDs:', error)
    matchingTextLineIds.value = new Set()
  } finally {
    isLoadingMatchingTextLines.value = false
  }
}, { immediate: true })

const hasTextContentFilter = computed(() => Boolean(filterTextContent.value?.trim()))
const activeTextHighlightQuery = computed(() => {
  const backendQuery = filterTextContent.value?.trim() ?? ''
  if (backendQuery) return backendQuery
  return searchQuery.value.trim()
})

const textLineReadingDirectionById = computed(() => {
  const canvasId = effectiveCanvasId.value
  if (!canvasId) return {}
  const session = getEditorSession(canvasId)
  return computeTextLineReadingDirectionMap(session?.document.value?.page)
})

function regionColor(regionKind: string | undefined, regionSubtype: string | undefined, regionCustom?: string): string {
  if (!regionKind) return '#666'

  const labelSet = editorStore.labelSet
  if (labelSet) {
    const match = findRegionLabelDefinitionForRegion(labelSet.labels as LabelDefinition[], {
      regionKind,
      regionSubtype,
      regionCustom
    })
    if (match?.color) {
      return match.color
    }
  }

  return getRegionColor(regionKind as RegionKind, regionSubtype ?? undefined)
}

function toggleRegion(regionId: string): void {
  const next = new Set(collapsedRegionIds.value)
  if (next.has(regionId)) next.delete(regionId)
  else next.add(regionId)
  collapsedRegionIds.value = next
}

function expandAll(): void {
  collapsedRegionIds.value = new Set()
}

function collapseAll(regionIds: string[]): void {
  collapsedRegionIds.value = new Set(regionIds)
}

function setRegionOrderOverride(regionId: string, orderedIds: string[]): void {
  orderOverrideByRegion.value = {
    ...orderOverrideByRegion.value,
    [regionId]: [...orderedIds]
  }
}

function handleSelectTextline(textlineId: string): void {
  selectedTextlineId.value = textlineId

  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  runtime?.selectPolylineById?.(null, { zoomToFit: false })
  runtime?.selectPolygonById?.(textlineId, { zoomToFit: false })

  if (!runtime?.selectPolygonById) {
    if (effectiveCanvasId.value === editorStore.activeCanvasId) {
      editorStore.clearBaselineSelection()
      editorStore.selectRegionById(textlineId)
    }
  }
}

function persistRegionOrder(regionId: string, orderedTextLineIds: string[]): void {
  if (!isCanvasEditable.value) return
  if (regionId === '__unassigned__') return

  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  if (!runtime?.commander) return

  runtime.commander.execute(
    new ReorderTextLinesCommand({
      parentTextRegionId: regionId,
      orderedTextLineIds
    }),
    createTextViewCommandContext(effectiveCanvasId.value)
  )
}

function handleDeleteTextline(textlineId: string): void {
  if (!isCanvasEditable.value) return
  const canvasId = effectiveCanvasId.value
  if (!canvasId) return
  const runtime = getTextViewRuntimeControls(canvasId, editorStore)
  if (!runtime?.commander) return

  const deleteCommand = new DeletePolygonCommand({ polygonId: textlineId })
  runtime.commander.execute(deleteCommand, createTextViewCommandContext(canvasId))
  if (selectedTextlineId.value === textlineId) selectedTextlineId.value = null
  showEditorDeleteUndoToast({
    title: `Deleted text line "${textlineId}"`,
    commander: runtime.commander,
    command: deleteCommand,
    canvasId
  })
}

function handleUpdateTextlineComment(textlineId: string, comment: string): void {
  if (!isCanvasEditable.value) return
  const canvasId = effectiveCanvasId.value
  if (!canvasId) return

  const session = getEditorSession(canvasId)
  const pcGts = session?.document.value
  if (!session || !pcGts) return

  const hit = findTextLineRecursive(pcGts.page.regions, textlineId)
  if (!hit) return

  const nextComment = serializeFullTextComment(comment)
  if (hit.textLine.comments === nextComment) return
  const runtime = getTextViewRuntimeControls(canvasId, editorStore)
  if (!runtime?.commander) return

  runtime.commander.execute(
    new UpdateTextlineCommentCommand({ textlineId, comment: nextComment }),
    createTextViewCommandContext(canvasId)
  )
}

function canMoveTextline(regionId: string, textlineId: string, direction: -1 | 1): boolean {
  if (!reorderEnabled.value) return false
  if (regionId === '__unassigned__') return false

  const list = textlinesByRegion.value.get(regionId) ?? []
  const fromIndex = list.findIndex(item => item.id === textlineId)
  if (fromIndex < 0) return false

  const toIndex = fromIndex + direction
  return toIndex >= 0 && toIndex < list.length
}

function handleMoveTextline(regionId: string, textlineId: string, direction: -1 | 1): void {
  if (!canMoveTextline(regionId, textlineId, direction)) return

  const list = textlinesByRegion.value.get(regionId) ?? []
  const orderedIds = list.map(item => item.id)
  const fromIndex = orderedIds.indexOf(textlineId)
  if (fromIndex < 0) return
  const toIndex = fromIndex + direction
  if (toIndex < 0 || toIndex >= orderedIds.length) return

  const [movedId] = orderedIds.splice(fromIndex, 1)
  if (!movedId) return
  orderedIds.splice(toIndex, 0, movedId)

  setRegionOrderOverride(regionId, orderedIds)
  persistRegionOrder(regionId, orderedIds)
}

function commitTextContentVariants(textlineId: string, nextTextContentVariants: TextContentVariantData[] | undefined): void {
  if (!isCanvasEditable.value) return
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  if (!runtime?.commander) return

  const canvasId = effectiveCanvasId.value
  const pageRegions = canvasId
    ? getEditorSession(canvasId)?.document.value?.page?.regions
    : undefined
  runtime.commander.execute(
    createTextlineVariantsUpdateCommand({
      pageRegions,
      textlineId,
      nextTextContentVariants,
      gtIndex: gtIndexModel.value
    }),
    createTextViewCommandContext(canvasId)
  )
}

function handleAddTextContentVariant(textlineId: string): void {
  if (!isCanvasEditable.value) return
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const regions = runtime?.polygons ?? []
  const region = regions.find(r => r.id === textlineId)
  if (!region) return

  const current = normalizeTextContentVariants(region.textContentVariants)
  const newIndex = lowestFreeIndex(current)
  current.push({ unicode: '', index: newIndex })
  current.sort(sortByIndex)

  commitTextContentVariants(textlineId, current)
}

function handleRemoveTextContentVariant(textlineId: string, arrayPos: number): void {
  if (!isCanvasEditable.value) return
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const regions = runtime?.polygons ?? []
  const region = regions.find(r => r.id === textlineId)
  if (!region) return

  const current = normalizeTextContentVariants(region.textContentVariants)
  if (arrayPos < 0 || arrayPos >= current.length) return

  current.splice(arrayPos, 1)
  commitTextContentVariants(textlineId, current)
}

function handleCommitTextContentVariant(textlineId: string, pos: number, text: string): void {
  if (!isCanvasEditable.value) return
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const regions = runtime?.polygons ?? []
  const region = regions.find(r => r.id === textlineId)
  if (!region) return

  const current = normalizeTextContentVariants(region.textContentVariants)
  const te = current[pos]
  if (!te) return
  te.unicode = normalizeSingleLineText(text)
  current.sort(sortByIndex)

  commitTextContentVariants(textlineId, current)
}

function handleUpdateTextContentVariantComment(textlineId: string, pos: number, comment: string): void {
  if (!isCanvasEditable.value) return
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const region = runtime?.polygons.find(r => r.id === textlineId)
  if (!region) return

  const current = normalizeTextContentVariants(region.textContentVariants)
  const variant = current[pos]
  if (!variant) return

  const nextComment = serializeFullTextComment(comment)
  if (variant.comments === nextComment) return
  variant.comments = nextComment
  commitTextContentVariants(textlineId, current)
}

function handleCreateGtFromRecognition(textlineId: string, payload: CreateGtPayload): boolean {
  if (!isCanvasEditable.value) return false
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const regions = runtime?.polygons ?? []
  const region = regions.find(r => r.id === textlineId)
  if (!region) return false

  const current = normalizeTextContentVariants(region.textContentVariants)
  if (current.some(t => matchesTextIndex(t.index, payload.gtIndex))) return false

  const sourceText = typeof payload.sourceRecognitionText === 'string'
    ? payload.sourceRecognitionText
    : typeof payload.sourceRecognitionIndex === 'number'
      ? current.find(t => t.index === payload.sourceRecognitionIndex)?.unicode
      : ''

  current.push({
    unicode: normalizeSingleLineText(sourceText ?? ''),
    index: variantIndexFor(payload.gtIndex)
  })
  current.sort(sortByIndex)
  commitTextContentVariants(textlineId, current)
  return true
}

function firstFreeKeyboardCell(layout: KeyboardLayout): { x: number, y: number } | null {
  const occupied = new Set<string>()
  for (const item of layout.items ?? []) {
    const width = Math.max(1, Number(item.w ?? 1))
    for (let offset = 0; offset < width; offset++) {
      occupied.add(`${item.x + offset}:${item.y}`)
    }
  }

  for (let y = 0; y < layout.rows; y++) {
    for (let x = 0; x < layout.cols; x++) {
      if (!occupied.has(`${x}:${y}`)) return { x, y }
    }
  }

  return null
}

async function handleQuickAddCodecCharacter(char: string) {
  const workspaceId = selectedWorkspaceId.value
  const codecId = editorStore.projectCodecId
  const activeProjectId = sessionStore.projectId
  if (!workspaceId || !codecId || !activeProjectId) return

  try {
    const updated = await $fetch<{ id: string, codec?: string[] }>(`/api/workspaces/${workspaceId}/codecs/${codecId}/characters`, {
      method: 'POST',
      body: { character: char }
    })
    editorStore.setProjectCodec(updated.id ?? codecId, updated.codec ?? [], activeProjectId)
    await refreshNuxtData(wsKey(workspaceId, 'codecs', codecId))
    await refreshNuxtData(wsKey(workspaceId, 'codecs', 'list'))
    toast.add({ title: 'Added to codec', description: `Character "${char}" appended to the project codec.`, color: 'success' })
  } catch (error: unknown) {
    toast.add({
      title: 'Could not add to codec',
      description: getRequestErrorMessage(error),
      color: 'error'
    })
  }
}

async function handleQuickAddDictionaryToken(token: string) {
  const workspaceId = selectedWorkspaceId.value
  const dictionaryId = editorStore.projectDictionaryId
  if (!workspaceId || !dictionaryId || !canQuickAddToDictionary.value) return

  try {
    await $fetch(`/api/workspaces/${workspaceId}/dictionaries/${dictionaryId}/entries`, {
      method: 'POST',
      body: { form: token, fromEditor: true }
    })
    invalidateDictionaryToken(workspaceId, dictionaryId, token)
    await refreshNuxtData(wsKey(workspaceId, 'dictionaries', dictionaryId))
    await refreshNuxtData(wsKey(workspaceId, 'dictionaries', 'list'))
    toast.add({ title: 'Added to dictionary', description: `Token "${token}" appended to the project dictionary.`, color: 'success' })
  } catch (error: unknown) {
    toast.add({
      title: 'Could not add to dictionary',
      description: getRequestErrorMessage(error),
      color: 'error'
    })
  }
}

async function handleQuickAddKeyboardCharacter(char: string) {
  if (!canEditSelectedKeyboard.value) return

  const workspaceId = selectedWorkspaceId.value
  const keyboardId = selectedKeyboardId.value
  if (!workspaceId || !keyboardId) return

  try {
    const layout = await $fetch<KeyboardLayout>(`/api/workspaces/${workspaceId}/virtual-keyboards/${keyboardId}`)
    const freeCell = firstFreeKeyboardCell(layout)
    if (!freeCell) {
      toast.add({
        title: 'Keyboard is full',
        description: 'No free key cell found. Open the keyboard editor to rearrange keys.',
        color: 'warning'
      })
      return
    }

    const nextItems: KeyboardItem[] = [...(layout.items ?? []), {
      id: Date.now(),
      x: freeCell.x,
      y: freeCell.y,
      w: 1,
      char,
      shiftChar: char
    }]

    await $fetch(`/api/workspaces/${workspaceId}/virtual-keyboards/${keyboardId}`, {
      method: 'PUT',
      body: {
        ...layout,
        items: nextItems
      }
    })
    await refreshNuxtData(wsKey(workspaceId, 'virtual-keyboards', 'list'))
    await refreshNuxtData(wsKey(workspaceId, 'virtual-keyboards', keyboardId))
    toast.add({ title: 'Added to keyboard', description: `Character "${char}" appended to the selected keyboard.`, color: 'success' })
  } catch (error: unknown) {
    toast.add({
      title: 'Could not add to keyboard',
      description: getRequestErrorMessage(error),
      color: 'error'
    })
  }
}

function handleOpenCodecEditor() {
  if (!editorStore.projectCodecId) {
    toast.add({ title: 'No project codec configured', color: 'warning' })
    return
  }
  navigateTo(`/codecs/${editorStore.projectCodecId}`)
}

function handleOpenDictionaryEditor() {
  const dictionaryId = editorStore.projectDictionaryId
  const workspaceId = selectedWorkspaceId.value
  if (!dictionaryId || !workspaceId) {
    toast.add({ title: 'No project dictionary configured', color: 'warning' })
    return
  }
  dictionaryBrowserSlideover.open({
    workspaceId,
    dictionaryId
  })
}

function handleOpenKeyboardEditor() {
  if (!selectedKeyboardId.value) {
    toast.add({ title: 'No virtual keyboard selected', color: 'warning' })
    return
  }
  navigateTo(`/virtual-keyboard/${selectedKeyboardId.value}`)
}

function handleCommitTextContentVariantIndex(textlineId: string, pos: number, toIndex: number | undefined): void {
  if (!isCanvasEditable.value) return
  if (toIndex !== undefined && (!Number.isInteger(toIndex) || toIndex < 0)) return

  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const regions = runtime?.polygons ?? []
  const region = regions.find(r => r.id === textlineId)
  if (!region) return

  const current = normalizeTextContentVariants(region.textContentVariants)
  const from = current[pos]
  if (!from) return

  if (toIndex === undefined) {
    from.index = undefined
    current.sort(sortByIndex)
    commitTextContentVariants(textlineId, current)
    return
  }

  const toPos = current.findIndex(t => t.index === toIndex)
  if (toPos >= 0 && toPos !== pos) {
    const tmp = from.index
    current[toPos]!.index = tmp
  }
  from.index = toIndex
  current.sort(sortByIndex)

  commitTextContentVariants(textlineId, current)
}

function variantRole(index: number | undefined): 'gt' | 'recognition' | 'nonAssigned' {
  const textIndex = textIndexOf(index)
  if (textIndex === gtIndexModel.value) return 'gt'
  if (recognitionIndicesModel.value.includes(textIndex)) return 'recognition'
  return 'nonAssigned'
}

const textlineExplicitOrderById = computed(() => {
  void uiStore.readingOrderVersion

  const canvasId = effectiveCanvasId.value
  const regions = canvasId
    ? getEditorSession(canvasId)?.document.value?.page?.regions
    : undefined
  return collectTextlineExplicitOrders(regions)
})

const textlines = computed(() => {
  const canvasId = effectiveCanvasId.value
  if (!canvasId) return []

  const runtime = getTextViewRuntimeControls(canvasId, editorStore)
  const regions = runtime?.polygons ?? []
  const variantFilterState = createVariantFilterState({
    selectedIndices: selectedIndicesModel.value,
    filterUnindexed: filterUnindexedModel.value,
    confidenceRange: confidenceRangeModel.value
  })

  const textlineRegions = regions.filter(r => r.type === PolygonType.TEXTLINE)

  const result = textlineRegions.map((tl) => {
    const allTextContentVariants = normalizeTextContentVariants(tl.textContentVariants)
      .map((te, pos) => ({
        pos,
        index: typeof te.index === 'number' && Number.isFinite(te.index) && te.index >= 0 ? te.index : undefined,
        text: te.unicode ?? '',
        confidence: te.confidence,
        comments: te.comments
      }))

    const filteredTextContentVariants = filterTextContentVariants(allTextContentVariants, variantFilterState)
      .sort((a, b) => {
        const ai = typeof a.index === 'number' ? a.index : -1
        const bi = typeof b.index === 'number' ? b.index : -1
        return ai - bi
      })

    const visibleTextContentVariants = showNonAssignedIndicesModel.value
      ? filteredTextContentVariants
      : filteredTextContentVariants.filter(te => variantRole(te.index) !== 'nonAssigned')

    const lineConfidence = getMinVariantConfidence(visibleTextContentVariants)
    const matchesVariantFilter = !variantFilterState.hasVariantFilter || filteredTextContentVariants.length > 0
    const matchesAssignedVisibility = !variantFilterState.hasVariantFilter || visibleTextContentVariants.length > 0
    const hasGtVariant = allTextContentVariants.some(te => matchesTextIndex(te.index, gtIndexModel.value))
    const recognitionCandidates = recognitionIndicesModel.value.flatMap((idx: number) =>
      allTextContentVariants.filter(te => matchesTextIndex(te.index, idx) && te.text.trim().length > 0)
    )

    return {
      id: tl.id,
      label: tl.label ?? tl.id,
      parentId: tl.parentId,
      comments: tl.comments,
      points: toImagePoints(tl.points),
      readingDirection: textLineReadingDirectionById.value[tl.id],
      textContentVariants: visibleTextContentVariants,
      allTextContentVariants,
      hiddenTextContentVariants: allTextContentVariants.filter(te => te.text.trim().length > 0
        && !visibleTextContentVariants.includes(te)
        && (showNonAssignedIndicesModel.value || variantRole(te.index) !== 'nonAssigned')),
      hasAnyText: allTextContentVariants.some(te => te.text.trim().length > 0),
      hasGtVariant,
      recognitionCandidates,
      lineConfidence,
      matchesVariantFilter,
      matchesAssignedVisibility
    }
  })

  // Region grouping happens later and keeps this relative order within each region.
  const textlineSortOrder = uiStore.textlineSortOrder
  const explicitOrderById = textlineExplicitOrderById.value
  return result
    .filter(tl => tl.matchesVariantFilter && tl.matchesAssignedVisibility)
    .map(tl => ({
      tl,
      entry: { id: tl.id, explicitOrder: explicitOrderById.get(tl.id), ...getTextlineSortAnchor(tl.points) }
    }))
    .sort((a, b) => compareTextlineSortEntries(a.entry, b.entry, textlineSortOrder))
    .map(item => item.tl)
})

function handleRevealHiddenText(textlineId: string, indices: Array<number | undefined>) {
  const hidden = (textlines.value.find(tl => tl.id === textlineId)?.hiddenTextContentVariants ?? [])
    .filter(te => indices.includes(te.index))
  if (hidden.length === 0) return
  sessionStore.updateTextViewSettings(current => revealTextVariants(current, hidden))
}

const dictionaryTokensOnPage = computed(() => {
  const tokens = textlines.value.flatMap(textline =>
    textline.textContentVariants
      .filter(variant => variantRole(variant.index) === 'gt')
      .flatMap(variant => tokenizeForDictionary(variant.text))
  )
  return [...new Set(tokens)]
})

watch([canCheckDictionaryTokens, selectedWorkspaceId, () => editorStore.projectDictionaryId, dictionaryTokensOnPage], async ([enabled, workspaceId, dictionaryId, tokens]) => {
  if (!enabled || !workspaceId || !dictionaryId || !Array.isArray(tokens) || tokens.length === 0) {
    return
  }

  try {
    await ensureTokenResults({
      workspaceId,
      dictionaryId,
      tokens,
      includeSuggestions: false
    })
  } catch {
    // Leave the text visible even if dictionary checks fail.
  }
}, { immediate: true })

function textlineHasDictionaryMismatch(textline: { textContentVariants: Array<{ index?: number, text: string }> }): boolean {
  const workspaceId = selectedWorkspaceId.value
  const dictionaryId = editorStore.projectDictionaryId
  if (!canCheckDictionaryTokens.value || !workspaceId || !dictionaryId) return false

  const tokens = textline.textContentVariants
    .filter(variant => variantRole(variant.index) === 'gt')
    .flatMap(variant => tokenizeForDictionary(variant.text))

  if (tokens.length === 0) return false

  let hasLoadedResult = false
  for (const token of tokens) {
    if (isTokenPending(workspaceId, dictionaryId, token)) continue
    const result = getTokenResult(workspaceId, dictionaryId, token)
    if (!result) continue
    hasLoadedResult = true
    if (!result.known) return true
  }

  return hasLoadedResult ? false : false
}

const selectedTextlineIdFromSharedSelection = computed(() => {
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const polygonSelection = runtime?.selectedPolygonId?.value ?? null
  if (typeof polygonSelection === 'string' && polygonSelection.length > 0) {
    return polygonSelection
  }

  const fallback = editorStore.activeSelectedRegionId
  return typeof fallback === 'string' && fallback.length > 0 ? fallback : null
})

watch([selectedTextlineIdFromSharedSelection, textlines], ([selectedId, lines]) => {
  if (!selectedId) {
    selectedTextlineId.value = null
    return
  }
  selectedTextlineId.value = lines.some(line => line.id === selectedId) ? selectedId : null
}, { immediate: true })

const totalTextlineCount = computed(() => {
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const polygons = runtime?.polygons ?? []
  return polygons.filter(p => p.type === PolygonType.TEXTLINE).length
})

const textlineCommentsById = computed(() => {
  void textlines.value
  const canvasId = effectiveCanvasId.value
  if (!canvasId || !commentQueryModel.value.trim()) return new Map<string, string[]>()
  return collectTextlineComments(getEditorSession(canvasId)?.document.value?.page?.regions)
})

const displayTextlines = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  let items = textlines.value.filter(line => matchesTextlineFilters(line, {
    gt: gtFilterModel.value,
    comments: commentsFilter.value,
    diff: diffFilter.value
  }, gtIndexModel.value))

  if (commentQueryModel.value.trim()) {
    const commentsById = textlineCommentsById.value
    items = items.filter(tl => matchesCommentQuery(commentsById.get(tl.id), commentQueryModel.value))
  }
  if (additionalFilters.value.includes('empty')) {
    items = items.filter(tl => !tl.hasAnyText)
  }
  if (additionalFilters.value.includes('dictionaryMismatch')) {
    items = items.filter(textlineHasDictionaryMismatch)
  }
  if (additionalFilters.value.includes('matchingFilter')) {
    if (matchingTextLineIds.value.size > 0) {
      items = items.filter(tl => matchingTextLineIds.value.has(tl.id))
    } else if (!isLoadingMatchingTextLines.value) {
      items = []
    }
  }

  if (q) {
    items = items.filter((tl) => {
      if (tl.id.toLowerCase().includes(q)) return true
      if ((tl.label ?? '').toLowerCase().includes(q)) return true
      return [...tl.textContentVariants, ...tl.hiddenTextContentVariants].some(te => te.text.toLowerCase().includes(q))
    })
  }

  if (sortOrder.value === 'confidence') {
    items.sort((a, b) => compareConfidenceLowFirst(a.lineConfidence, b.lineConfidence))
  } else if (sortOrder.value === 'desc') {
    items.reverse()
  }

  return items
})

const readingOrderRegionRank = computed(() => {
  void uiStore.readingOrderVersion

  const canvasId = effectiveCanvasId.value
  const readingOrder = canvasId
    ? getEditorSession(canvasId)?.document.value?.page?.readingOrder
    : undefined
  const orderedRegionIds = collectRegionIdsInReadingOrder(readingOrder)

  return new Map(orderedRegionIds.map((id, index) => [id, index]))
})

const regionMeta = computed(() => {
  const runtime = getTextViewRuntimeControls(effectiveCanvasId.value, editorStore)
  const polygons = runtime?.polygons ?? []
  const regionPolygons = polygons.filter(p => p.type === PolygonType.REGION)
  const regionById = new Map(regionPolygons.map(r => [r.id, r]))
  const regionRank = readingOrderRegionRank.value

  const parentIds = new Set<string>()
  for (const tl of textlines.value) {
    if (tl.parentId) parentIds.add(tl.parentId)
  }

  const regions = [...parentIds].map((id) => {
    const region = regionById.get(id)
    return {
      id,
      label: region
        ? resolveRegionLabelDisplayName(editorStore.labelSet?.labels, region, region.label ?? id) ?? id
        : id,
      regionSubtype: region?.regionSubtype,
      regionKind: region?.regionKind,
      color: regionColor(region?.regionKind, region?.regionSubtype, region?.regionCustom)
    }
  }).sort((a, b) => {
    if (sortOrder.value === 'asc' || sortOrder.value === 'desc') {
      const rankA = regionRank.get(a.id)
      const rankB = regionRank.get(b.id)
      if (rankA !== undefined && rankB !== undefined && rankA !== rankB) {
        return sortOrder.value === 'desc' ? rankB - rankA : rankA - rankB
      }
      if (rankA !== undefined && rankB === undefined) return -1
      if (rankA === undefined && rankB !== undefined) return 1
    }

    return a.label.localeCompare(b.label)
  })

  if (textlines.value.some(tl => !tl.parentId)) {
    regions.unshift({
      id: '__unassigned__',
      label: 'Unassigned',
      regionSubtype: undefined,
      regionKind: undefined,
      color: '#666'
    })
  }

  return regions
})

const textlinesByRegion = computed(() => {
  const map = new Map<string, typeof displayTextlines.value>()
  for (const region of regionMeta.value) map.set(region.id, [])

  for (const tl of displayTextlines.value) {
    const regionId = tl.parentId ?? '__unassigned__'
    const list = map.get(regionId) ?? []
    list.push(tl)
    map.set(regionId, list)
  }

  if (reorderEnabled.value) {
    for (const [regionId, list] of map) {
      const override = orderOverrideByRegion.value[regionId]
      if (!override || override.length === 0) continue
      const byId = new Map(list.map(tl => [tl.id, tl]))
      const next: typeof list = []
      for (const id of override) {
        const item = byId.get(id)
        if (!item) continue
        next.push(item)
        byId.delete(id)
      }
      for (const remaining of byId.values()) next.push(remaining)
      map.set(regionId, next)
    }
  }

  return map
})

const sortMenuItems = computed(() => [
  [
    {
      label: 'Reading order (asc)',
      icon: 'i-lucide-arrow-down-1-0',
      active: sortOrder.value === 'asc',
      activeColor: 'primary',
      activeVariant: 'solid',
      onSelect: () => { sortOrder.value = 'asc' }
    },
    {
      label: 'Reading order (desc)',
      icon: 'i-lucide-arrow-up-1-0',
      active: sortOrder.value === 'desc',
      activeColor: 'primary',
      activeVariant: 'solid',
      onSelect: () => { sortOrder.value = 'desc' }
    },
    {
      label: 'Confidence (low first)',
      icon: 'i-lucide-badge-percent',
      active: sortOrder.value === 'confidence',
      activeColor: 'primary',
      activeVariant: 'solid',
      onSelect: () => { sortOrder.value = 'confidence' }
    }
  ]
])

const gtFilterItems = [
  { label: 'All', value: 'all' },
  { label: 'With GT', value: 'with' },
  { label: 'Without GT', value: 'without' }
]
const commentsFilterItems = [
  { label: 'All', value: 'all' },
  { label: 'With', value: 'with' },
  { label: 'Without', value: 'without' }
]
const diffFilterItems = [
  { label: 'All', value: 'all' },
  { label: 'Mismatches', value: 'with' },
  { label: 'No mismatches', value: 'without' }
]
const additionalFilterItems = computed(() => [
  { label: 'Empty transcriptions', icon: 'i-lucide-type', value: 'empty' },
  { label: 'Dictionary mismatches', icon: 'i-lucide-book-x', value: 'dictionaryMismatch', disabled: !hasProjectDictionary.value },
  ...(hasTextContentFilter.value
    ? [{
        label: `Matching "${filterTextContent.value?.substring(0, 20)}${(filterTextContent.value?.length ?? 0) > 20 ? '…' : ''}"`,
        icon: 'i-lucide-list-filter',
        value: 'matchingFilter'
      }]
    : [])
])

function resetLineFilters(): void {
  gtFilterModel.value = 'all'
  commentsFilter.value = 'all'
  commentQueryModel.value = ''
  confidenceRangeModel.value = [0, 1]
  selectedIndicesModel.value = []
  filterUnindexedModel.value = false
  diffFilter.value = 'all'
  additionalFilters.value = []
}

const currentSortLabel = computed(() => {
  switch (sortOrder.value) {
    case 'desc':
      return 'Reading order (desc)'
    case 'confidence':
      return 'Confidence (low first)'
    case 'asc':
    default:
      return 'Reading order (asc)'
  }
})

const hasCollapsedRegions = computed(() => {
  return regionMeta.value.some(region => collapsedRegionIds.value.has(region.id))
})

const activeLocalFilterCount = computed(() => [
  gtFilterModel.value !== 'all',
  commentsFilter.value !== 'all',
  commentQueryModel.value.trim().length > 0,
  diffFilter.value !== 'all',
  hasConfidenceFilter(confidenceRangeModel.value),
  selectedIndicesModel.value.length > 0 || filterUnindexedModel.value
].filter(Boolean).length + additionalFilters.value.length)

const hasActiveLocalFilters = computed(() => activeLocalFilterCount.value > 0)

const sectionMenuItems = computed(() => {
  const items = [[
    {
      label: 'Expand all sections',
      icon: 'i-lucide-unfold-vertical',
      active: !hasCollapsedRegions.value,
      activeColor: 'primary',
      activeVariant: 'solid',
      onSelect: () => { expandAll() }
    },
    {
      label: 'Collapse all sections',
      icon: 'i-lucide-fold-vertical',
      active: hasCollapsedRegions.value,
      activeColor: 'primary',
      activeVariant: 'solid',
      onSelect: () => { collapseAll(regionMeta.value.map(r => r.id)) }
    }
  ]]

  return items
})
</script>

<template>
  <div ref="rootEl" data-shortcut-scope="text-view" class="flex flex-col h-full">
    <div
      v-if="!focusMode"
      data-tour="editor-textline-list-toolbar"
      class="sticky top-0 z-30 border-b bg-default/95 px-3 py-2 backdrop-blur supports-[backdrop-filter]:bg-default/85"
    >
      <div class="flex flex-wrap items-center gap-2 md:flex-nowrap">
        <div class="flex min-w-0 shrink-0 items-center gap-2.5">
          <div class="flex items-center gap-2 min-w-0">
            <Icon name="i-lucide-layers" class="h-5 w-5 text-primary" />
            <h2 class="truncate text-base font-semibold">
              Textlines
            </h2>
          </div>
          <UBadge
            variant="solid"
            color="neutral"
            size="sm"
            class="shrink-0 font-mono"
          >
            {{ displayTextlines.length }}/{{ totalTextlineCount }}
          </UBadge>
        </div>

        <div class="order-3 basis-full md:order-2 md:min-w-[18rem] md:flex-1">
          <UInput
            v-model="searchQuery"
            icon="i-lucide-search"
            placeholder="Search textlines..."
            size="sm"
            class="w-full"
          />
        </div>

        <div class="order-2 ml-auto flex shrink-0 items-center gap-1 md:order-3">
          <UDropdownMenu :items="sortMenuItems" :content="{ align: 'end' }">
            <UButton
              color="neutral"
              :variant="sortOrder === 'asc' ? 'ghost' : 'soft'"
              size="sm"
              icon="i-lucide-arrow-up-down"
              :title="`Sort textlines (${currentSortLabel})`"
              :aria-label="`Sort textlines (${currentSortLabel})`"
            />
          </UDropdownMenu>

          <UPopover :content="{ align: 'end' }">
            <UButton
              :color="hasActiveLocalFilters ? 'primary' : 'neutral'"
              :variant="hasActiveLocalFilters ? 'soft' : 'ghost'"
              size="sm"
              icon="i-lucide-filter"
              data-tour="editor-textline-list-filters"
              :title="hasActiveLocalFilters ? `Filter textlines (${activeLocalFilterCount} active)` : 'Filter textlines'"
              :aria-label="hasActiveLocalFilters ? `Filter textlines (${activeLocalFilterCount} active)` : 'Filter textlines'"
            >
              <template v-if="hasActiveLocalFilters" #trailing>
                <UBadge size="xs" color="primary" variant="solid">
                  {{ activeLocalFilterCount }}
                </UBadge>
              </template>
            </UButton>
            <template #content>
              <div class="max-h-[min(82vh,760px)] w-88 max-w-[calc(100vw-2rem)] overflow-y-auto">
                <div class="sticky top-0 z-10 flex items-center justify-between gap-2 border-b border-default bg-default p-3">
                  <h3 class="text-sm font-semibold">
                    Filter textlines
                  </h3>
                  <UButton
                    label="Reset"
                    icon="i-lucide-filter-x"
                    color="neutral"
                    variant="ghost"
                    size="xs"
                    :disabled="!hasActiveLocalFilters"
                    @click="resetLineFilters"
                  />
                </div>
                <div class="space-y-4 p-3">
                  <EditorTextLineFilterOptions
                    v-model="gtFilterModel"
                    label="Ground truth"
                    icon="i-lucide-leaf"
                    :items="gtFilterItems"
                  />
                  <EditorTextLineFilterOptions
                    v-model="commentsFilter"
                    label="Comments"
                    icon="i-lucide-message-square-text"
                    :items="commentsFilterItems"
                  />
                  <UInput
                    v-model="commentQueryModel"
                    placeholder="Comment contains…"
                    icon="i-lucide-search"
                    size="sm"
                    class="w-full"
                    aria-label="Comment contains"
                    :ui="{ trailing: 'pe-1' }"
                  >
                    <template v-if="commentQueryModel" #trailing>
                      <UButton
                        color="neutral"
                        variant="link"
                        size="xs"
                        icon="i-lucide-x"
                        aria-label="Clear comment text filter"
                        @click="commentQueryModel = ''"
                      />
                    </template>
                  </UInput>
                  <EditorTextLineFilterOptions
                    v-model="diffFilter"
                    label="Diff"
                    icon="i-lucide-git-compare"
                    :items="diffFilterItems"
                  />
                  <USeparator />
                  <EditorTextLineVariantFilters
                    v-model:selected-indices="selectedIndicesModel"
                    v-model:filter-unindexed="filterUnindexedModel"
                    v-model:confidence-range="confidenceRangeModel"
                    :available-indices="availableIndices"
                    :has-unindexed="hasUnindexed"
                  />
                  <USeparator />
                  <UCheckboxGroup
                    v-model="additionalFilters"
                    legend="Additional filters"
                    :items="additionalFilterItems"
                    variant="table"
                    indicator="end"
                    size="sm"
                    :ui="{ item: 'px-2.5 py-2', label: 'flex items-center gap-2' }"
                  >
                    <template #label="{ item }">
                      <UIcon :name="item.icon" class="size-4 shrink-0" />
                      {{ item.label }}
                    </template>
                  </UCheckboxGroup>
                  <p class="text-xs text-muted">
                    All selected filters are combined.
                  </p>
                </div>
              </div>
            </template>
          </UPopover>

          <UDropdownMenu :items="sectionMenuItems" :content="{ align: 'end' }">
            <UButton
              color="neutral"
              :variant="hasCollapsedRegions ? 'soft' : 'ghost'"
              size="sm"
              icon="i-lucide-ellipsis-vertical"
              title="Textline actions"
              aria-label="Textline actions"
            />
          </UDropdownMenu>
        </div>
      </div>
    </div>

    <div
      class="min-h-0 flex-1 overflow-y-auto"
      :class="focusMode ? 'px-1 py-1' : 'px-3 py-2'"
    >
      <div
        v-if="isLoadingAnnotations && displayTextlines.length === 0"
        class="flex flex-col items-center justify-center py-8 text-muted"
      >
        <div class="flex items-center gap-2 mb-3">
          <Icon name="i-lucide-loader-2" class="h-5 w-5 animate-spin text-primary" />
          <p class="text-sm font-medium text-default">
            Loading annotations...
          </p>
        </div>
        <p class="text-xs mb-4">
          Textlines will appear as soon as the PAGE XML annotation is loaded.
        </p>
        <div class="w-full max-w-3xl space-y-3">
          <div
            v-for="i in 3"
            :key="`textview-loading-${i}`"
            class="rounded-lg border border-default/50 bg-elevated/40 p-3 space-y-2"
          >
            <div class="flex items-center gap-2">
              <USkeleton class="h-5 w-20" />
              <USkeleton class="h-4 w-14" />
            </div>
            <div class="grid grid-cols-1 gap-2 @md:grid-cols-2">
              <USkeleton class="h-20 w-full" />
              <USkeleton class="h-20 w-full" />
            </div>
          </div>
        </div>
      </div>
      <div v-else-if="displayTextlines.length === 0" class="flex flex-col items-center justify-center py-12 text-muted">
        <Icon name="i-lucide-search" class="h-8 w-8 mb-2 opacity-50" />
        <p class="text-sm">
          No textlines found
        </p>
        <p class="text-xs">
          Try adjusting your search
        </p>
      </div>
      <div v-else class="flex flex-col" :class="focusMode ? 'gap-1' : 'gap-3'">
        <div
          v-for="region in regionMeta"
          :key="region.id"
        >
          <template v-if="!hidesEmptyRegions || (textlinesByRegion.get(region.id)?.length ?? 0) > 0">
            <button
              v-if="!focusMode"
              type="button"
              class="w-full flex items-center gap-3 p-2 rounded-sm hover:bg-muted/50 transition-colors group sticky top-0 z-20 bg-default/95 backdrop-blur-sm"
            >
              <div class="w-1 h-8 rounded-sm" :style="{ backgroundColor: region.color }" />
              <div class="flex-1 flex items-center gap-2 min-w-0">
                <span class="font-medium text-sm truncate">{{ region.label }}</span>
                <UBadge
                  variant="solid"
                  color="neutral"
                  size="xs"
                  class="font-mono shrink-0"
                >
                  {{
                    (textlinesByRegion.get(region.id) ?? []).filter(tl => tl.hasAnyText).length
                  }}/{{ (textlinesByRegion.get(region.id) ?? []).length }}
                </UBadge>
                <span v-if="region.regionSubtype || region.regionKind" class="text-xs text-muted capitalize truncate">
                  {{ region.regionSubtype ?? region.regionKind }}
                </span>
              </div>
              <UButton
                color="neutral"
                variant="ghost"
                size="sm"
                class="h-7 w-7 shrink-0 justify-center p-0"
                @click.stop="toggleRegion(region.id)"
              >
                <Icon
                  name="i-lucide-chevron-down"
                  :class="[
                    'h-4 w-4 text-muted transition-transform duration-200 shrink-0',
                    collapsedRegionIds.has(region.id) && '-rotate-90'
                  ]"
                />
              </UButton>
            </button>

            <div
              v-show="focusMode || !collapsedRegionIds.has(region.id)"
              class="flex flex-col"
              :class="focusMode ? 'gap-1' : 'ml-3 pl-3 border-l-2 mt-2 gap-2'"
              :style="focusMode ? undefined : { borderLeftColor: region.color }"
            >
              <div
                v-if="(textlinesByRegion.get(region.id) ?? []).length === 0"
                class="py-4 text-center text-sm text-muted"
              >
                No textlines in this region
              </div>
              <div
                v-else
                class="flex flex-col"
                :class="focusMode ? 'gap-1' : 'gap-2'"
              >
                <template v-for="textline in (textlinesByRegion.get(region.id) ?? [])" :key="textline.id">
                  <EditorTextLineItem
                    :textline="textline"
                    :image-url="effectiveImageUrl"
                    :original-image="Boolean(effectiveCanvasId && editorStore.canvases[effectiveCanvasId]?.originalImage)"
                    :padding="padding"
                    :font-size="fontSize"
                    :cutout-height="cutoutHeight"
                    :layout="textItemLayout"
                    :focus-mode="focusMode"
                    :codec-characters="codecCharacters"
                    :highlight-unknown-codec-chars="highlightUnknownCodecChars"
                    :include-whitespace-in-codec-highlight="includeWhitespaceInCodecHighlight"
                    :highlight-unknown-dictionary-tokens="highlightUnknownDictionaryTokens"
                    :gt-index="gtIndexModel"
                    :recognition-indices="recognitionIndicesModel"
                    :has-gt-variant="textline.hasGtVariant"
                    :recognition-candidates="textline.recognitionCandidates"
                    :show-diff="showDiffModel"
                    :is-selected="selectedTextlineId === textline.id"
                    :keep-rendered="forcedRenderTextlineId === textline.id || edgeTextlineIds.has(textline.id)"
                    :text-highlight-query="activeTextHighlightQuery"
                    :show-comments="showCommentsModel"
                    :project-codec-id="editorStore.projectCodecId"
                    :project-dictionary-id="editorStore.projectDictionaryId"
                    :can-quick-add-to-dictionary="canQuickAddToDictionary"
                    :project-dictionary-locked="editorStore.projectDictionaryLocked"
                    :project-dictionary-case-sensitive="editorStore.projectDictionaryCaseSensitive"
                    :project-dictionary-unicode-normalization="editorStore.projectDictionaryUnicodeNormalization"
                    :selected-keyboard-id="selectedKeyboardId"
                    :has-virtual-keyboard="Boolean(selectedLayout)"
                    :can-quick-add-to-keyboard="canEditSelectedKeyboard"
                    :show-reorder-buttons="reorderEnabled && region.id !== '__unassigned__'"
                    :can-move-up="canMoveTextline(region.id, textline.id, -1)"
                    :can-move-down="canMoveTextline(region.id, textline.id, 1)"
                    :read-only="!isCanvasEditable"
                    @select-textline="handleSelectTextline"
                    @move-up-textline="handleMoveTextline(region.id, textline.id, -1)"
                    @move-down-textline="handleMoveTextline(region.id, textline.id, 1)"
                    @delete-textline="handleDeleteTextline"
                    @add-text-content-variant="handleAddTextContentVariant"
                    @remove-text-content-variant="handleRemoveTextContentVariant"
                    @update-text-content-variant="handleCommitTextContentVariant"
                    @update-text-content-variant-index="handleCommitTextContentVariantIndex"
                    @update-text-content-variant-comment="handleUpdateTextContentVariantComment"
                    @update-element-comment="handleUpdateTextlineComment"
                    @create-gt-from-recognition="handleCreateGtFromRecognition"
                    @reveal-hidden-text="handleRevealHiddenText"
                    @quick-add-codec-char="handleQuickAddCodecCharacter"
                    @quick-add-dictionary-token="handleQuickAddDictionaryToken"
                    @quick-add-keyboard-char="handleQuickAddKeyboardCharacter"
                    @open-codec-editor="handleOpenCodecEditor"
                    @open-dictionary-editor="handleOpenDictionaryEditor"
                    @open-keyboard-editor="handleOpenKeyboardEditor"
                  />
                </template>
              </div>
            </div>
          </template>
        </div>
        <!-- Scroll space after the last line, so keyboard navigation can center the last lines too. -->
        <div class="h-[50vh] shrink-0" aria-hidden="true" />
      </div>
    </div>

    <VirtualKeyboard
      v-if="virtualKeyboardMode === 'floating' && selectedLayout"
      :layout="selectedLayout"
      :layouts="keyboards ?? []"
      :editable="canEditSelectedKeyboard"
      :workspace-id="selectedWorkspaceId"
      @update:layout-id="selectedKeyboardId = $event"
    />
  </div>
</template>
