<script setup lang="ts">
import { useEditorSessionStore } from '@/stores/editor/editor.session.store'
import { PolygonType } from '@/models/editor'
import type { RenderablePolygon, RenderablePolyline } from '@/types/editor/rendering'
import type { DropdownMenuItem, SelectMenuItem } from '@nuxt/ui'
import { useFloatingAnchorPosition } from '@/composables/editor/use-floating-anchor-position'
import { EDITOR_WORKSPACE_FLOATING_ANCHOR_ID, ensureEditorSession, getEditorSession } from '@/session/editor/editor-session'
import {
  getOrCreateSessionCommander,
  jumpSessionCommandHistory,
  redoSessionCommand,
  undoSessionCommand
} from '@/session/editor/canvas-commander'
import type { Commander } from '@/commands/editor/commander'
import type { EditorCanvasControls } from '@/types/editor/canvas-controls'
import type { LayoutViewMode, TextModeSubmode, ToolbarLayout, VirtualKeyboardMode } from '@/stores/editor/types'
import type { FloatingControlOffset } from '@/utils/editor/floating-anchor-position'
import { isPageFrameType, type PageFrameKind } from '@/utils/editor/page-frame'

const editorStore = useEditorStore()
const uiStore = useEditorUiStore()
const sessionStore = useEditorSessionStore()

const emit = defineEmits<{
  merge: []
  requestPageFocusMode: [enabled: boolean]
}>()

type HistoryItem = ReturnType<Commander['getDetailedHistory']>[number]
type ModeViewValue = `layout:${LayoutViewMode}` | `text:${TextModeSubmode}`
type ModeViewOptionBase = {
  value: ModeViewValue
  modeLabel: 'Layout' | 'Text'
  label: string
  description: string
  icon: string
  kbds?: string[]
}
type LayoutModeViewOption = ModeViewOptionBase & {
  mode: 'layout'
  view: LayoutViewMode
}
type TextModeViewOption = ModeViewOptionBase & {
  mode: 'text'
  view: TextModeSubmode
}
type ModeViewOption = LayoutModeViewOption | TextModeViewOption
type ModeViewGroupLabel = SelectMenuItem & {
  type: 'label'
  label: string
  value: ModeViewValue
}

function toolbarLayoutItem(label: string, icon: string, layout: ToolbarLayout): DropdownMenuItem {
  return {
    label,
    icon,
    type: 'checkbox',
    checked: editorStore.toolbarLayout === layout,
    onSelect() {
      editorStore.setToolbarLayout(layout)
    }
  }
}

const toolbarLayoutItems = computed<DropdownMenuItem[][]>(() => [
  [toolbarLayoutItem('Floating', 'i-lucide-panel-bottom-dashed', 'floating')],
  [
    toolbarLayoutItem('Top (Docked)', 'i-lucide-panel-top', 'docked-top'),
    toolbarLayoutItem('Bottom (Docked)', 'i-lucide-panel-bottom', 'docked-bottom'),
    toolbarLayoutItem('Left (Docked)', 'i-lucide-panel-left', 'docked-left'),
    toolbarLayoutItem('Right (Docked)', 'i-lucide-panel-right', 'docked-right')
  ]
])

const toolbarLayoutIcon = computed(() => {
  switch (editorStore.toolbarLayout) {
    case 'floating':
      return 'i-lucide-panel-bottom-dashed'
    case 'docked-top':
      return 'i-lucide-panel-top'
    case 'docked-bottom':
      return 'i-lucide-panel-bottom'
    case 'docked-left':
      return 'i-lucide-panel-left'
    case 'docked-right':
      return 'i-lucide-panel-right'
    default:
      return 'i-lucide-panel-top'
  }
})

const props = defineProps({
  canvasId: {
    type: String,
    default: null
  },
  pageFocusModeBusy: {
    type: Boolean,
    default: false
  }
})

const toolbarActiveModeClass = 'bg-inverted/20 text-highlighted hover:bg-inverted/25 active:bg-inverted/30 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-inverted/25'
const toolbarActiveToolClass = 'bg-primary-600 text-white hover:bg-primary-500 active:bg-primary-700 dark:bg-primary-500 dark:text-white dark:hover:bg-primary-400 dark:active:bg-primary-600 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primary-500'
const toolbarActiveDropdownItemClass = 'text-white before:bg-primary-600 data-highlighted:text-white data-highlighted:before:bg-primary-500 data-[state=open]:text-white data-[state=open]:before:bg-primary-500 dark:text-white dark:before:bg-primary-500 dark:data-highlighted:text-white dark:data-highlighted:before:bg-primary-400 dark:data-[state=open]:text-white dark:data-[state=open]:before:bg-primary-400'
const toolbarActiveDropdownItemUi = {
  itemLeadingIcon: 'text-white group-data-highlighted:text-white group-data-[state=open]:text-white dark:text-white dark:group-data-highlighted:text-white dark:group-data-[state=open]:text-white',
  itemTrailingIcon: 'text-white group-data-highlighted:text-white group-data-[state=open]:text-white dark:text-white dark:group-data-highlighted:text-white dark:group-data-[state=open]:text-white'
} as const
const toolbarSeparatorUi = {
  border: 'dark:border-accented'
} as const

function activeToolClass(active: boolean): string | undefined {
  return active ? toolbarActiveToolClass : undefined
}

function activeModeClass(active: boolean): string | undefined {
  return active ? toolbarActiveModeClass : undefined
}

function activeDropdownItemClass(active: boolean): string {
  return active ? toolbarActiveDropdownItemClass : ''
}

function activeDropdownItemUi(active: boolean): typeof toolbarActiveDropdownItemUi | undefined {
  return active ? toolbarActiveDropdownItemUi : undefined
}

const currentCanvasId = computed(() => props.canvasId ?? editorStore.activeCanvasId)

const isFloating = computed(() => {
  return editorStore.toolbarLayout === 'floating'
})

const isVertical = computed(() => {
  return ['docked-left', 'docked-right'].includes(editorStore.toolbarLayout)
})

const modeViewMenuSide = computed<'top' | 'bottom' | 'left' | 'right'>(() => {
  if (editorStore.toolbarLayout === 'docked-left') return 'right'
  if (editorStore.toolbarLayout === 'docked-right') return 'left'
  if (editorStore.toolbarLayout === 'docked-top') return 'bottom'
  return 'top'
})

const toolbarStyle = computed(() => {
  switch (editorStore.toolbarLayout) {
    case 'floating':
      return 'border border-default rounded-xl shadow-2xl'

    case 'docked-top':
      return 'row-start-1 col-span-full border-b border-default'

    case 'docked-bottom':
      return 'row-start-2 col-span-full border-t border-default'

    case 'docked-left':
      return 'col-start-1 row-span-full h-full border-r border-default'

    case 'docked-right':
      return 'col-start-2 row-span-full h-full border-l border-default'

    default:
      return 'row-start-1 col-span-full'
  }
})

const toolbarShellRef = ref<HTMLElement | null>(null)
const DEFAULT_FLOATING_TOOLBAR_BOTTOM_GAP = 56
const DEFAULT_FLOATING_TOOLBAR_BOTTOM = 56
const {
  style: floatingToolbarStyle,
  isDragging: isDraggingToolbar,
  startDrag: startToolbarDrag
} = useFloatingAnchorPosition({
  enabled: isFloating,
  anchorId: EDITOR_WORKSPACE_FLOATING_ANCHOR_ID,
  shellRef: toolbarShellRef,
  placement: 'toolbar',
  fallbackSize: { width: 360, height: 48 },
  gap: DEFAULT_FLOATING_TOOLBAR_BOTTOM_GAP,
  includeFixedPosition: true,
  viewportMargin: { bottom: DEFAULT_FLOATING_TOOLBAR_BOTTOM },
  getOffset: () => uiStore.toolbarFloatingOffset,
  setOffset: (offset: FloatingControlOffset | null) => {
    if (!offset) return
    uiStore.setToolbarFloatingOffset(offset.dx, offset.dy, { persist: false })
  }
})

const effectiveUiMode = computed(() => editorStore.effectiveUiMode(currentCanvasId.value))

const perPanelUiModeModel = computed({
  get: () => editorStore.uiModeScope === 'per-canvas',
  set: next => editorStore.setUiModeScope(next ? 'per-canvas' : 'global')
})

const currentCanvasState = computed<EditorCanvasControls | undefined>(() => {
  const id = currentCanvasId.value
  if (!id) return undefined
  if (import.meta.client) {
    return ensureEditorSession(id).controls.value ?? undefined
  }
  return getEditorSession(id)?.controls.value ?? undefined
})

const drawingMode = computed(() => currentCanvasState.value?.drawingMode?.value || DRAWING_MODES.SELECT)
const selectedPolygonIndex = computed(() => currentCanvasState.value?.selectedPolygonIndex?.value ?? -1)

const activeCommander = computed<Commander | null>(() => {
  if (!import.meta.client) return null
  const canvasId = currentCanvasId.value
  if (!canvasId) return null
  return getOrCreateSessionCommander(canvasId)
})

const detachedCommanderState = ref<ReturnType<Commander['getState']>>({
  currentIndex: -1,
  totalCount: 0,
  canUndo: false,
  canRedo: false
})

function syncDetachedCommanderState(): void {
  const commander = activeCommander.value
  detachedCommanderState.value = commander
    ? commander.getState()
    : {
        currentIndex: -1,
        totalCount: 0,
        canUndo: false,
        canRedo: false
      }
}

const canUndo = computed(() => {
  if (getTextViewHistoryDraft(currentCanvasId.value)?.hasChanges.value) return true
  if (currentCanvasState.value?.canUndo) return currentCanvasState.value.canUndo.value
  return detachedCommanderState.value.canUndo
})
const canRedo = computed(() => {
  if (getTextViewHistoryDraft(currentCanvasId.value)?.hasChanges.value) return false
  if (currentCanvasState.value?.canRedo) return currentCanvasState.value.canRedo.value
  return detachedCommanderState.value.canRedo
})
const canEditCurrentCanvas = computed(() => currentCanvasState.value?.isCanvasEditable?.value ?? false)

const selectedRegionType = computed({
  get: () => currentCanvasState.value?.regionType?.value ?? PolygonType.REGION,
  set: (value) => {
    if (!value) return
    currentCanvasState.value?.setRegionType?.(value)
  }
})

const selectedViewMode = computed({
  get: () => currentCanvasState.value?.viewMode?.value ?? VIEW_MODES.DEFAULT,
  set: (mode) => {
    if (!mode) return
    currentCanvasState.value?.setViewMode?.(mode)
  }
})

const historyItems = ref<HistoryItem[]>([])

const historyDropdownItems = computed(() => {
  const currentIndex = currentCanvasState.value?.historyState?.currentIndex
    ?? detachedCommanderState.value.currentIndex
    ?? -1

  if (historyItems.value.length === 0) {
    return [{ label: 'No commands in history', disabled: true }]
  }

  const initialStateItem = {
    label: `0. Initial state${currentIndex === -1 ? ' →' : ''}`,
    disabled: currentIndex === -1,
    onSelect: () => handleHistoryItemClick(-1)
  }

  const commandItems = historyItems.value.map(item => ({
    label: `${item.index + 1}. ${item.description}${item.isCurrent ? ' →' : ''}`,
    disabled: item.index === currentIndex,
    onSelect: () => handleHistoryItemClick(item.index)
  }))

  return [initialStateItem, ...commandItems]
})

const updateHistoryItems = () => {
  syncDetachedCommanderState()
  const commander = currentCanvasState.value?.commander ?? activeCommander.value
  historyItems.value = commander ? commander.getDetailedHistory() : []
}

watch(
  () => {
    const canvasId = currentCanvasId.value
    if (!canvasId || !import.meta.client) return [null, null] as const
    const session = getEditorSession(canvasId)
    return [
      session?.document.value ?? null,
      session?.controls.value?.historyState?.currentIndex ?? null
    ] as const
  },
  () => {
    updateHistoryItems()
  },
  { immediate: true }
)

const handleHistoryItemClick = (targetIndex: number) => {
  if (currentCanvasState.value?.jumpToHistory) {
    currentCanvasState.value.jumpToHistory(targetIndex)
    updateHistoryItems()
    return
  }

  const canvasId = currentCanvasId.value
  if (!canvasId) return

  if (jumpSessionCommandHistory(canvasId, targetIndex)) {
    updateHistoryItems()
  }
}

const isSelectMode = computed(() => drawingMode.value === DRAWING_MODES.SELECT)
const isMoveMode = computed(() => drawingMode.value === DRAWING_MODES.MOVE)
const isPolygonMode = computed(() => drawingMode.value === DRAWING_MODES.POLYGON)
const isRectangleMode = computed(() => drawingMode.value === DRAWING_MODES.RECTANGLE)
const isPolylineMode = computed(() => drawingMode.value === DRAWING_MODES.POLYLINE)
const isCutLineMode = computed(() => drawingMode.value === DRAWING_MODES.CUT_LINE)
const isCutPolygonMode = computed(() => drawingMode.value === DRAWING_MODES.CUT_POLYGON)
const isCutRectangleMode = computed(() => drawingMode.value === DRAWING_MODES.CUT_RECTANGLE)
const isCutMode = computed(() => isCutLineMode.value || isCutPolygonMode.value || isCutRectangleMode.value)

const isTextUiMode = computed(() => effectiveUiMode.value === 'text')
const isTextVisualMode = computed(() => isTextUiMode.value && uiStore.textModeSubmode === 'visual')
const supportsTextDiff = computed(() =>
  isTextUiMode.value && (uiStore.textModeSubmode === 'visual' || uiStore.textModeSubmode === 'expert')
)
function textViewToggleModel(key: 'showComments' | 'showDiff' | 'showRecognition', fallback = false) {
  return computed({
    get: () => sessionStore.textViewSettings[key] ?? fallback,
    set: (next: boolean) => {
      sessionStore.updateTextViewSettings(current => ({ ...current, [key]: Boolean(next) }))
    }
  })
}
const showCommentsModel = textViewToggleModel('showComments')
const showDiffModel = textViewToggleModel('showDiff')
const showRecognitionModel = textViewToggleModel('showRecognition', true)
const textFontSizeModel = computed({
  get: () => uiStore.textViewFontSize,
  set: (next: number) => {
    const parsed = Number(next)
    uiStore.setTextViewFontSize(Number.isFinite(parsed) ? Math.max(8, Math.min(32, parsed)) : 30)
  }
})
const commentsLabel = computed(() => showCommentsModel.value ? 'Hide comments' : 'Show comments')
const diffLabel = computed(() => showDiffModel.value ? 'Hide text differences' : 'Show text differences')
const recognitionLabel = computed(() => showRecognitionModel.value ? 'Hide recognition text' : 'Show recognition text')
const hasProjectCodec = computed(() =>
  Boolean(editorStore.projectCodecId) || (editorStore.projectCodecCharacters?.length ?? 0) > 0
)
const hasProjectDictionary = computed(() => Boolean(editorStore.projectDictionaryId))
const codecCheckActive = computed(() => hasProjectCodec.value && uiStore.highlightUnknownCodecChars)
const dictionaryCheckActive = computed(() => hasProjectDictionary.value && uiStore.highlightUnknownDictionaryTokens)
const codecCheckLabel = computed(() => {
  if (!hasProjectCodec.value) return 'Assign a project codec to enable codec checks'
  return codecCheckActive.value ? 'Disable codec check' : 'Enable codec check'
})
const dictionaryCheckLabel = computed(() => {
  if (!hasProjectDictionary.value) return 'Assign a project dictionary to enable dictionary checks'
  return dictionaryCheckActive.value ? 'Disable dictionary check' : 'Enable dictionary check'
})

const editorModeModel = computed({
  get: () => effectiveUiMode.value,
  set: (mode: 'layout' | 'text') => {
    uiStore.setUiMode(mode, currentCanvasId.value)
  }
})

const textModeSubmodeModel = computed({
  get: () => uiStore.textModeSubmode,
  set: (next: TextModeSubmode) => {
    uiStore.setTextModeSubmode(next)
  }
})

const modeViewOptions = computed<ModeViewOption[]>(() => [
  {
    value: `layout:${VIEW_MODES.DEFAULT}`,
    mode: 'layout',
    modeLabel: 'Layout',
    view: VIEW_MODES.DEFAULT,
    label: 'Hierarchy',
    description: 'Browse and edit the region hierarchy.',
    icon: 'i-lucide-layers',
    kbds: getTooltipProps('defaultView').kbds
  },
  {
    value: `layout:${VIEW_MODES.TEXTLINE}`,
    mode: 'layout',
    modeLabel: 'Layout',
    view: VIEW_MODES.TEXTLINE,
    label: 'Text lines',
    description: 'Focus selection and editing on text-line geometry.',
    icon: 'i-lucide-type',
    kbds: getTooltipProps('textlineView').kbds
  },
  {
    value: `layout:${VIEW_MODES.BASELINE}`,
    mode: 'layout',
    modeLabel: 'Layout',
    view: VIEW_MODES.BASELINE,
    label: 'Baselines',
    description: 'Focus selection and editing on baselines.',
    icon: 'i-lucide-baseline',
    kbds: getTooltipProps('baselineView').kbds
  },
  {
    value: `layout:${VIEW_MODES.WORD}`,
    mode: 'layout',
    modeLabel: 'Layout',
    view: VIEW_MODES.WORD,
    label: 'Words',
    description: 'Focus selection and editing on word geometry.',
    icon: 'i-lucide-whole-word',
    kbds: getTooltipProps('wordView').kbds
  },
  {
    value: `layout:${VIEW_MODES.GLYPH}`,
    mode: 'layout',
    modeLabel: 'Layout',
    view: VIEW_MODES.GLYPH,
    label: 'Glyphs',
    description: 'Focus selection and editing on glyph geometry.',
    icon: 'i-lucide-letter-text',
    kbds: getTooltipProps('glyphView').kbds
  },
  {
    value: `layout:${VIEW_MODES.FRAME}`,
    mode: 'layout',
    modeLabel: 'Layout',
    view: VIEW_MODES.FRAME,
    label: 'Page frame',
    description: 'Edit the page Border and PrintSpace.',
    icon: 'i-lucide-frame',
    kbds: getTooltipProps('frameView').kbds
  },
  {
    value: 'text:visual',
    mode: 'text',
    modeLabel: 'Text',
    view: 'visual',
    label: 'Canvas',
    description: 'Correct ground truth directly on the page canvas.',
    icon: 'i-lucide-notebook-pen',
    kbds: getTooltipProps('textCanvasView').kbds
  },
  {
    value: 'text:expert',
    mode: 'text',
    modeLabel: 'Text',
    view: 'expert',
    label: 'List',
    description: 'Review text lines with search, sorting, and filters.',
    icon: 'i-lucide-list-filter',
    kbds: getTooltipProps('textListView').kbds
  },
  {
    value: 'text:full',
    mode: 'text',
    modeLabel: 'Text',
    view: 'full',
    label: 'Full text',
    description: 'Edit the full transcription beside the page canvas.',
    icon: 'i-lucide-columns-2',
    kbds: getTooltipProps('textFullView').kbds
  }
])

const modeViewMenuItems = computed<Array<Array<ModeViewGroupLabel | ModeViewOption>>>(() => [
  [
    {
      type: 'label',
      label: 'Layout',
      value: `layout:${VIEW_MODES.DEFAULT}`
    },
    ...modeViewOptions.value.filter(option => option.mode === 'layout')
  ],
  [
    {
      type: 'label',
      label: 'Text',
      value: 'text:visual'
    },
    ...modeViewOptions.value.filter(option => option.mode === 'text')
  ]
])

const modeViewModel = computed<ModeViewValue>({
  get: (): ModeViewValue => {
    if (isTextUiMode.value) return `text:${textModeSubmodeModel.value}`
    return `layout:${selectedViewMode.value}`
  },
  set: (value: ModeViewValue) => {
    const option = modeViewOptions.value.find(item => item.value === value)
    if (option) selectModeView(option)
  }
})

const activeModeViewOption = computed<ModeViewOption>(() =>
  modeViewOptions.value.find(option => option.value === modeViewModel.value)
  ?? modeViewOptions.value[0]!
)
const modeViewLabel = computed(() =>
  `${activeModeViewOption.value.modeLabel} · ${activeModeViewOption.value.label}`
)
const modeViewAriaLabel = computed(() =>
  `Editor mode and view: ${activeModeViewOption.value.modeLabel}, ${activeModeViewOption.value.label}`
)

const selectedPolygon = computed<RenderablePolygon | undefined>(() => {
  const list = currentCanvasState.value?.polygons as RenderablePolygon[] | undefined
  const idx = selectedPolygonIndex.value
  if (!list || idx < 0 || idx >= list.length) return undefined
  return list[idx]
})

const isSelectedRegion = computed(() => selectedPolygon.value?.type === PolygonType.REGION)
const isSelectedTextline = computed(() => selectedPolygon.value?.type === PolygonType.TEXTLINE)
const isSelectedWord = computed(() => selectedPolygon.value?.type === PolygonType.WORD)
const isSelectedGlyph = computed(() => selectedPolygon.value?.type === PolygonType.GLYPH)
/** Check if selected region is a TextRegion (can contain TextLines) */
const isSelectedTextRegion = computed(() =>
  isSelectedRegion.value && selectedPolygon.value?.regionKind === 'TextRegion'
)

const selectedTextlineHasBaseline = computed(() => {
  if (!isSelectedTextline.value) return false
  const textlineId = selectedPolygon.value?.id
  if (!textlineId) return false
  const baselines = (currentCanvasState.value?.polylines as RenderablePolyline[] | undefined) ?? []
  return baselines.some(b => b.parentId === textlineId)
})

const canCreateRegion = computed(() =>
  canEditCurrentCanvas.value && !isSelectedTextline.value && !isSelectedWord.value && !isSelectedGlyph.value
)
/**
 * TextLines can be created:
 * 1. When a TextRegion is selected (traditional mode)
 * 2. When in Textline view mode (auto-parent mode - will create helper region if needed)
 */
const canCreateTextline = computed(() =>
  canEditCurrentCanvas.value && (isSelectedTextRegion.value || selectedViewMode.value === VIEW_MODES.TEXTLINE)
)
/**
 * Words can be created:
 * 1. When a TextLine is selected (traditional mode)
 * 2. When in Word view mode (auto-parent mode - will create helper textline/region if needed)
 */
const canCreateWord = computed(() =>
  canEditCurrentCanvas.value && (isSelectedTextline.value || selectedViewMode.value === VIEW_MODES.WORD)
)
/**
 * Glyphs can be created:
 * 1. When a Word is selected (traditional mode)
 * 2. When in Glyph view mode (auto-parent mode - will create helper word/textline/region if needed)
 */
const canCreateGlyph = computed(() =>
  canEditCurrentCanvas.value && (isSelectedWord.value || selectedViewMode.value === VIEW_MODES.GLYPH)
)
/**
 * Baselines can be created:
 * 1. When a TextLine is selected and has no baseline yet (traditional mode)
 * 2. When in Baseline view mode (auto-parent mode - will create helper textline/region if needed)
 */
const canCreateBaseline = computed(() =>
  canEditCurrentCanvas.value && ((isSelectedTextline.value && !selectedTextlineHasBaseline.value) || selectedViewMode.value === VIEW_MODES.BASELINE)
)

const selectedPolygonIds = computed(() => currentCanvasState.value?.selectedPolygonIds?.value ?? [])
const selectedPolylineIds = computed(() => currentCanvasState.value?.selectedPolylineIds?.value ?? [])

const MERGEABLE_POLYGON_TYPES = new Set<string | undefined>([PolygonType.REGION, PolygonType.TEXTLINE, PolygonType.WORD, PolygonType.GLYPH])

const canMerge = computed(() => {
  if (!canEditCurrentCanvas.value) return false
  if (selectedPolylineIds.value.length > 0) return false
  if (selectedPolygonIds.value.length < 2) return false

  const polygonList = currentCanvasState.value?.polygons as RenderablePolygon[] | undefined
  if (!polygonList) return false

  const selectedPolygons = polygonList.filter(p => selectedPolygonIds.value.includes(p.id))
  if (selectedPolygons.length < 2) return false

  const types = new Set(selectedPolygons.map(p => p.type))
  return types.size === 1 && MERGEABLE_POLYGON_TYPES.has(selectedPolygons[0]?.type)
})

const handleMerge = () => {
  if (!canMerge.value) return
  emit('merge')
}

const handleToggleActionWand = () => {
  if (!canEditCurrentCanvas.value) return
  const controls = currentCanvasId.value ? getEditorSession(currentCanvasId.value)?.controls.value : null
  controls?.toggleSelectMode?.()
  uiStore.toggleActionWand()
}

function cancelActionWand() {
  if (uiStore.actionWandActive) {
    uiStore.setActionWandActive(false)
  }
}

type ToolEntry = 'region' | 'textline' | 'word' | 'glyph' | 'baseline' | PageFrameKind
type PolygonToolEntry = Exclude<ToolEntry, 'baseline'>

function canActivateEntry(entry: ToolEntry) {
  if (!canEditCurrentCanvas.value) return false
  if (entry === 'region') return canCreateRegion.value
  if (entry === 'textline') return canCreateTextline.value
  if (entry === 'word') return canCreateWord.value
  if (entry === 'glyph') return canCreateGlyph.value
  if (isPageFrameType(entry)) return true
  return canCreateBaseline.value
}

type ShapeOption = 'polygon' | 'rectangle' | 'polyline'

const preferredShapeByEntry = reactive<Record<PolygonToolEntry, ShapeOption>>({
  region: 'rectangle',
  textline: 'rectangle',
  word: 'rectangle',
  glyph: 'rectangle',
  border: 'rectangle',
  printspace: 'rectangle'
})

function getPrimaryShapeForEntry(entry: ToolEntry): ShapeOption {
  if (entry === 'baseline') return 'polyline'

  return preferredShapeByEntry[entry]
}

function getIconForShape(option: ShapeOption): string {
  if (option === 'rectangle') return 'i-lucide-square'
  if (option === 'polyline') return 'i-lucide-activity'
  return 'i-lucide-pen-tool'
}

function getEntryShortcutId(entry: PolygonToolEntry, shape: ShapeOption) {
  return `${entry}${shape === 'rectangle' ? 'Rectangle' : 'Polygon'}` as const
}

function getToolShortcutId(entry: ToolEntry, shape: ShapeOption) {
  return entry === 'baseline' ? 'baseline' : getEntryShortcutId(entry, shape)
}

/** Creation tools in menu order, with the copy that tells them apart in the toolbar. */
const CREATE_TOOL_ENTRIES: Array<{ entry: ToolEntry, label: string, tag: string, unavailableHint: string }> = [
  { entry: 'region', label: 'Region', tag: 'Region', unavailableHint: 'Deselect the text line, word or glyph first' },
  { entry: 'textline', label: 'Text line', tag: 'Line', unavailableHint: 'Select a text region or use the Text lines view' },
  { entry: 'word', label: 'Word', tag: 'Word', unavailableHint: 'Select a text line or use the Words view' },
  { entry: 'glyph', label: 'Glyph', tag: 'Glyph', unavailableHint: 'Select a word or use the Glyphs view' },
  { entry: 'baseline', label: 'Baseline', tag: 'Base', unavailableHint: 'Select a text line without a baseline or use the Baselines view' },
  { entry: PolygonType.BORDER, label: 'Border', tag: 'Border', unavailableHint: '' },
  { entry: PolygonType.PRINT_SPACE, label: 'Print space', tag: 'Print', unavailableHint: '' }
]

const SHAPE_LABELS: Record<ShapeOption, string> = {
  rectangle: 'Rectangle',
  polygon: 'Polygon',
  polyline: 'Polyline'
}

const SHAPE_DESCRIPTIONS: Record<ShapeOption, string> = {
  rectangle: 'Drag to draw a rectangle.',
  polygon: 'Click to place points, double-click to finish.',
  polyline: 'Click along the line, double-click to finish.'
}

function getShapesForEntry(entry: ToolEntry): ShapeOption[] {
  return entry === 'baseline' ? ['polyline'] : ['rectangle', 'polygon']
}

const lastCreateEntry = ref<ToolEntry>('region')

/** The tool currently drawing, if any. */
const activeCreateEntry = computed<ToolEntry | null>(() => {
  if (!isPolygonMode.value && !isRectangleMode.value && !isPolylineMode.value) return null
  const entry = CREATE_TOOL_ENTRIES.find(item => item.entry === selectedRegionType.value)?.entry
  return entry ?? null
})

/**
 * The tool the primary button starts: the active one, else the last used one,
 * else the first tool that is available in the current selection/view.
 */
const primaryCreateEntry = computed<ToolEntry>(() => {
  if (activeCreateEntry.value) return activeCreateEntry.value
  const inFrameView = selectedViewMode.value === VIEW_MODES.FRAME
  const candidates = CREATE_TOOL_ENTRIES.filter(item => isPageFrameType(item.entry) === inFrameView)
  const last = candidates.find(item => item.entry === lastCreateEntry.value)
  if (last && canActivateEntry(last.entry)) return last.entry
  return candidates.find(item => canActivateEntry(item.entry))?.entry ?? candidates[0]!.entry
})

const primaryCreateTool = computed(() => {
  const meta = CREATE_TOOL_ENTRIES.find(item => item.entry === primaryCreateEntry.value)!
  const shape = getPrimaryShapeForEntry(meta.entry)
  const tooltip = getTooltipProps(getToolShortcutId(meta.entry, shape))
  const available = !!currentCanvasState.value && canActivateEntry(meta.entry)
  return {
    ...meta,
    shape,
    icon: getIconForShape(shape),
    available,
    tooltip: available ? tooltip : { text: `${tooltip.text}: ${meta.unavailableHint}`, kbds: tooltip.kbds }
  }
})

const availableCreateToolEntries = computed(() => {
  if (!currentCanvasState.value) return []
  const inFrameView = selectedViewMode.value === VIEW_MODES.FRAME
  return CREATE_TOOL_ENTRIES.filter(item =>
    item.entry === activeCreateEntry.value
    || (isPageFrameType(item.entry) === inFrameView && canActivateEntry(item.entry))
  )
})

const createToolMenuIcon = computed(() => {
  const side = modeViewMenuSide.value
  if (side === 'bottom') return 'i-lucide-chevron-down'
  if (side === 'left') return 'i-lucide-chevron-left'
  if (side === 'right') return 'i-lucide-chevron-right'
  return 'i-lucide-chevron-up'
})

const actionWandTooltip = 'Action wand'

const handleToggleSelectMode = () => {
  cancelActionWand()
  if (currentCanvasState.value?.toggleSelectMode) {
    currentCanvasState.value.toggleSelectMode()
  }
}

const handleToggleMoveMode = () => {
  cancelActionWand()
  if (currentCanvasState.value?.toggleMoveMode) {
    currentCanvasState.value.toggleMoveMode()
  }
}

const handleUndo = () => {
  getTextViewHistoryDraft(currentCanvasId.value)?.commit()
  if (currentCanvasState.value?.handleUndo) {
    currentCanvasState.value.handleUndo()
    updateHistoryItems()
    return
  }

  const canvasId = currentCanvasId.value
  if (!canvasId) return

  if (undoSessionCommand(canvasId)) {
    updateHistoryItems()
  }
}

const handleRedo = () => {
  getTextViewHistoryDraft(currentCanvasId.value)?.commit()
  if (currentCanvasState.value?.handleRedo) {
    currentCanvasState.value.handleRedo()
    updateHistoryItems()
    return
  }

  const canvasId = currentCanvasId.value
  if (!canvasId) return

  if (redoSessionCommand(canvasId)) {
    updateHistoryItems()
  }
}

function setEntryAndMode(entry: ToolEntry, option?: ShapeOption) {
  if (!currentCanvasState.value) return
  if (!canActivateEntry(entry)) return
  cancelActionWand()

  const next = option ?? getPrimaryShapeForEntry(entry)

  if (entry !== 'baseline') {
    preferredShapeByEntry[entry] = next
  }

  lastCreateEntry.value = entry
  selectedRegionType.value = entry

  if (next === 'polygon') {
    currentCanvasState.value.togglePolygonMode?.()
  } else if (next === 'rectangle') {
    currentCanvasState.value.toggleRectangleMode?.()
  } else {
    currentCanvasState.value.togglePolylineMode?.()
  }
}

// Tools picked via keyboard shortcuts bypass setEntryAndMode, so remember them here.
watchEffect(() => {
  const entry = activeCreateEntry.value
  if (!entry) return

  lastCreateEntry.value = entry
  if (entry !== 'baseline' && (isPolygonMode.value || isRectangleMode.value)) {
    preferredShapeByEntry[entry] = isRectangleMode.value ? 'rectangle' : 'polygon'
  }
})

const virtualKeyboardMode = computed(() => uiStore.virtualKeyboardMode)
const { hasKeyboards } = useVirtualKeyboardAvailability()
const isCompact = computed(() => uiStore.toolbarCompact)
const pageFocusModeLabel = computed(() => uiStore.pageFocusMode
  ? 'Disable Focus mode (one page per session)'
  : 'Enable Focus mode (one page per session)'
)
const imageResolutionCanvas = computed(() => {
  const id = currentCanvasId.value
  return id ? editorStore.canvases[id] : undefined
})
const isFullResolution = computed(() => imageResolutionCanvas.value?.originalImage === true)
const imageResolutionLabel = computed(() => isFullResolution.value ? 'Full Resolution' : 'Preview')
const imageResolutionLoading = computed(() => {
  const status = currentCanvasState.value?.imageLoadStatus?.value
  return status === 'idle' || status === 'loading'
})
const imageResolutionTooltip = computed(() => {
  const mode = imageResolutionLabel.value
  const target = isFullResolution.value ? 'Preview' : 'Full Resolution'
  const status = currentCanvasState.value?.imageLoadStatus?.value
  if (imageResolutionLoading.value) return `Loading ${mode}. Click to switch to ${target}.`
  if (status === 'error') return `${mode} could not be loaded. Click to switch to ${target}.`
  return `Current image: ${mode}. Click to switch to ${target}.`
})
function toggleImageResolution(): void {
  const canvas = imageResolutionCanvas.value
  if (canvas?.imageSrc) editorStore.setCanvasOriginalImage(canvas.id, !canvas.originalImage)
}

const isTextCanvasMode = computed(() =>
  isTextUiMode.value && (uiStore.textModeSubmode === 'visual' || uiStore.textModeSubmode === 'full')
)
const forcedLayoutViewModeByCanvasId = ref<Record<string, LayoutViewMode>>({})

function selectModeView(option: ModeViewOption): void {
  if (option.mode === 'text') {
    textModeSubmodeModel.value = option.view
    editorModeModel.value = 'text'
    return
  }

  const canvasId = currentCanvasId.value
  if (canvasId && forcedLayoutViewModeByCanvasId.value[canvasId]) {
    const { [canvasId]: _discardedRestoreMode, ...nextMap } = forcedLayoutViewModeByCanvasId.value
    forcedLayoutViewModeByCanvasId.value = nextMap
  }

  editorModeModel.value = 'layout'
  selectedViewMode.value = option.view
}

watch(
  () => [currentCanvasId.value, isTextCanvasMode.value, effectiveUiMode.value, selectedViewMode.value] as const,
  ([canvasId, textCanvasMode, uiMode, currentView]) => {
    if (!canvasId) return
    const controls = currentCanvasState.value
    if (!controls) return

    if (textCanvasMode) {
      if (!forcedLayoutViewModeByCanvasId.value[canvasId]) {
        forcedLayoutViewModeByCanvasId.value = {
          ...forcedLayoutViewModeByCanvasId.value,
          [canvasId]: currentView as LayoutViewMode
        }
      }
      if (currentView !== VIEW_MODES.TEXTLINE) {
        controls.setViewMode?.(VIEW_MODES.TEXTLINE, { persistAsLayoutPreference: false })
      }
      return
    }

    if (uiMode !== 'layout') return
    const restoreMode = forcedLayoutViewModeByCanvasId.value[canvasId]
    if (!restoreMode) return

    const { [canvasId]: _restoredMode, ...nextMap } = forcedLayoutViewModeByCanvasId.value
    forcedLayoutViewModeByCanvasId.value = nextMap

    const explicitlySelectedMode = uiStore.lastLayoutViewMode
    const targetMode = explicitlySelectedMode === currentView
      ? explicitlySelectedMode
      : restoreMode

    if (targetMode !== currentView) {
      controls.setViewMode?.(targetMode, { persistAsLayoutPreference: true })
    }
  },
  { immediate: true }
)

const showVirtualKeyboardControls = computed(() => !isCompact.value || hasKeyboards.value)
const canUseEditTools = computed(() => !!currentCanvasState.value && canEditCurrentCanvas.value)
const showImageResolutionTool = computed(() => !isCompact.value || !!imageResolutionCanvas.value?.imageSrc)
const showSelectTool = computed(() => !isCompact.value || !!currentCanvasState.value)
const showMoveTool = computed(() => !isCompact.value || canUseEditTools.value)
const showCreateTools = computed(() => !isCompact.value || availableCreateToolEntries.value.length > 0)
const showCutTools = computed(() => !isCompact.value || canUseEditTools.value)
const showMergeTool = computed(() => !isCompact.value || (!!currentCanvasState.value && canMerge.value))
const showActionTool = computed(() => !isCompact.value || canUseEditTools.value)
const showLayoutEditTools = computed(() =>
  showSelectTool.value || showMoveTool.value || showCreateTools.value || showCutTools.value || showMergeTool.value || showActionTool.value
)
const showCodecCheck = computed(() => !isCompact.value || hasProjectCodec.value)
const showDictionaryCheck = computed(() => !isCompact.value || hasProjectDictionary.value)
const hasUndoRedoRuntime = computed(() => Boolean(currentCanvasState.value || activeCommander.value))
const showUndoTool = computed(() => !isCompact.value || (hasUndoRedoRuntime.value && canUndo.value))
const showRedoTool = computed(() => !isCompact.value || (hasUndoRedoRuntime.value && canRedo.value))
const showHistoryTool = computed(() => !isCompact.value || hasUndoRedoRuntime.value)
const showUndoGroup = computed(() => showUndoTool.value || showRedoTool.value || showHistoryTool.value)

const vkModeIcon = computed(() => {
  switch (virtualKeyboardMode.value) {
    case 'floating': return 'i-lucide-app-window'
    default: return 'i-lucide-keyboard-off'
  }
})

const cycleVirtualKeyboardMode = () => {
  const modes: VirtualKeyboardMode[] = ['off', 'floating']
  const currentMode = virtualKeyboardMode.value ?? 'off'
  const currentIndex = modes.indexOf(currentMode)
  const nextMode: VirtualKeyboardMode = currentIndex >= 0
    ? (modes[(currentIndex + 1) % modes.length] ?? 'off')
    : 'off'
  uiStore.setVirtualKeyboardMode(nextMode)
}

function toggleCodecCheck(): void {
  if (!hasProjectCodec.value) return
  uiStore.setHighlightUnknownCodecChars(!uiStore.highlightUnknownCodecChars)
}

function toggleDictionaryCheck(): void {
  if (!hasProjectDictionary.value) return
  uiStore.setHighlightUnknownDictionaryTokens(!uiStore.highlightUnknownDictionaryTokens)
}

function toggleComments(): void {
  showCommentsModel.value = !showCommentsModel.value
}

function toggleDiff(): void {
  showDiffModel.value = !showDiffModel.value
}

function toggleRecognition(): void {
  showRecognitionModel.value = !showRecognitionModel.value
}

const vkDropdownItems = computed(() => [
  [
    {
      label: 'Off',
      icon: 'i-lucide-keyboard-off',
      onSelect: () => uiStore.setVirtualKeyboardMode('off')
    },
    {
      label: 'Floating',
      icon: 'i-lucide-app-window',
      onSelect: () => uiStore.setVirtualKeyboardMode('floating')
    }
  ]
])

/** One group per element type; the label explains why a type is unavailable right now. */
const createToolMenuItems = computed<DropdownMenuItem[][]>(() => (isCompact.value ? availableCreateToolEntries.value : CREATE_TOOL_ENTRIES).map((meta) => {
  const available = !!currentCanvasState.value && canActivateEntry(meta.entry)
  return [
    {
      type: 'label' as const,
      label: meta.label,
      description: available ? undefined : meta.unavailableHint,
      ui: { itemDescription: 'font-normal' }
    },
    ...getShapesForEntry(meta.entry).map(shape => ({
      label: SHAPE_LABELS[shape],
      description: SHAPE_DESCRIPTIONS[shape],
      icon: getIconForShape(shape),
      kbds: getTooltipProps(getToolShortcutId(meta.entry, shape)).kbds,
      disabled: !available,
      checked: activeCreateEntry.value === meta.entry && getPrimaryShapeForEntry(meta.entry) === shape,
      onSelect: () => setEntryAndMode(meta.entry, shape)
    }))
  ]
}))

const cutDropdownItems = computed(() => [
  [
    {
      label: 'Cut Line',
      icon: 'i-lucide-scissors',
      kbds: getTooltipProps('cutLine').kbds,
      disabled: !currentCanvasState.value || !canEditCurrentCanvas.value,
      active: isCutLineMode.value,
      class: activeDropdownItemClass(isCutLineMode.value),
      ui: activeDropdownItemUi(isCutLineMode.value),
      onSelect: () => handleToggleCutMode('line')
    },
    {
      label: 'Cut Rectangle',
      icon: 'i-carbon-cut-out',
      kbds: getTooltipProps('cutRectangle').kbds,
      disabled: !currentCanvasState.value || !canEditCurrentCanvas.value,
      active: isCutRectangleMode.value,
      class: activeDropdownItemClass(isCutRectangleMode.value),
      ui: activeDropdownItemUi(isCutRectangleMode.value),
      onSelect: () => handleToggleCutMode('rectangle')
    },
    {
      label: 'Cut Polygon',
      icon: 'i-ooui-cut-ltr',
      kbds: getTooltipProps('cutPolygon').kbds,
      disabled: !currentCanvasState.value || !canEditCurrentCanvas.value,
      active: isCutPolygonMode.value,
      class: activeDropdownItemClass(isCutPolygonMode.value),
      ui: activeDropdownItemUi(isCutPolygonMode.value),
      onSelect: () => handleToggleCutMode('polygon')
    }
  ]
])

type CutToolMode = 'line' | 'polygon' | 'rectangle'
type CutShortcutId = 'cutLine' | 'cutPolygon' | 'cutRectangle'

const cutToolConfig: Record<CutToolMode, { icon: string, shortcutId: CutShortcutId }> = {
  line: {
    icon: 'i-lucide-scissors',
    shortcutId: 'cutLine'
  },
  polygon: {
    icon: 'i-ooui-cut-ltr',
    shortcutId: 'cutPolygon'
  },
  rectangle: {
    icon: 'i-carbon-cut-out',
    shortcutId: 'cutRectangle'
  }
}

const preferredCutMode = ref<CutToolMode>('line')

const activeCutMode = computed<CutToolMode | null>(() => {
  if (isCutLineMode.value) return 'line'
  if (isCutPolygonMode.value) return 'polygon'
  if (isCutRectangleMode.value) return 'rectangle'
  return null
})

watchEffect(() => {
  if (activeCutMode.value) {
    preferredCutMode.value = activeCutMode.value
  }
})

const primaryCutMode = computed<CutToolMode>(() => activeCutMode.value ?? preferredCutMode.value)
const primaryCutToolIcon = computed(() => cutToolConfig[primaryCutMode.value].icon)
const primaryCutTooltip = computed(() => getTooltipProps(cutToolConfig[primaryCutMode.value].shortcutId))

function handleToggleCutMode(mode: CutToolMode) {
  if (!currentCanvasState.value) return
  cancelActionWand()

  preferredCutMode.value = mode

  if (mode === 'line') {
    currentCanvasState.value.toggleCutLineMode?.()
  } else if (mode === 'polygon') {
    currentCanvasState.value.toggleCutPolygonMode?.()
  } else {
    currentCanvasState.value.toggleCutRectangleMode?.()
  }
}

const moreOptionsDropdownItems = computed<DropdownMenuItem[][]>(() => [
  [
    {
      label: 'Compact toolbar',
      icon: 'i-lucide-minimize-2',
      type: 'checkbox',
      checked: isCompact.value,
      onUpdateChecked(checked: boolean) {
        uiStore.setToolbarCompact(checked)
      },
      onSelect(e: Event) {
        e.preventDefault()
      }
    },
    {
      label: 'Toolbar position',
      icon: toolbarLayoutIcon.value,
      children: toolbarLayoutItems.value
    }
  ],
  [
    {
      label: 'Keyboard Shortcuts',
      icon: 'i-lucide-circle-help',
      onSelect: () => uiStore.toggleShortcutsHelp()
    },
    {
      label: 'Lock View',
      icon: perPanelUiModeModel.value ? 'i-lucide-unlock' : 'i-lucide-lock',
      type: 'checkbox',
      checked: !perPanelUiModeModel.value,
      onUpdateChecked(checked: boolean) {
        perPanelUiModeModel.value = !checked
      },
      onSelect(e: Event) {
        e.preventDefault()
      }
    }
  ]
])
</script>

<template>
  <div
    data-tour="editor-toolbar"
    :class="[
      'z-50 print:hidden'
    ]"
    :style="floatingToolbarStyle"
  >
    <div
      ref="toolbarShellRef"
      :class="[
        'flex items-center justify-between dark:bg-neutral-900 bg-neutral-50 border-default',
        toolbarStyle,
        isVertical ? 'w-14 flex-col px-1 py-2 overflow-y-auto' : 'flex-row px-2 py-1 overflow-x-auto',
        isDraggingToolbar ? 'cursor-grabbing select-none' : ''
      ]"
    >
      <div class="flex items-center gap-1" :class="isVertical ? 'flex-col' : 'flex-row'">
        <template v-if="isFloating">
          <UTooltip :delay-duration="0" text="Drag toolbar">
            <UButton
              variant="ghost"
              size="sm"
              :icon="isVertical ? 'i-lucide-grip-horizontal' : 'i-lucide-grip-vertical'"
              color="neutral"
              aria-label="Drag toolbar"
              :class="[
                'touch-none shrink-0',
                isDraggingToolbar ? 'cursor-grabbing' : 'cursor-grab'
              ]"
              @pointerdown.prevent.stop="startToolbarDrag"
              @click.prevent.stop
            />
          </UTooltip>

          <USeparator
            :orientation="isVertical ? 'horizontal' : 'vertical'"
            class="h-6 mx-1"
            :ui="toolbarSeparatorUi"
          />
        </template>

        <UTooltip :delay-duration="0" :text="pageFocusModeLabel">
          <UButton
            variant="ghost"
            size="sm"
            icon="i-lucide-focus"
            color="neutral"
            :active="uiStore.pageFocusMode"
            :aria-pressed="uiStore.pageFocusMode"
            :aria-label="pageFocusModeLabel"
            :class="activeModeClass(uiStore.pageFocusMode)"
            :loading="pageFocusModeBusy"
            :disabled="pageFocusModeBusy"
            @click="emit('requestPageFocusMode', !uiStore.pageFocusMode)"
          />
        </UTooltip>

        <UTooltip v-if="showImageResolutionTool" :delay-duration="0" :text="imageResolutionTooltip">
          <UButton
            variant="ghost"
            size="sm"
            color="neutral"
            :icon="imageResolutionLoading ? 'i-lucide-loader-circle' : isFullResolution ? 'i-lucide-hd' : 'i-tabler-badge-sd'"
            :active="isFullResolution"
            :aria-pressed="isFullResolution"
            :aria-busy="imageResolutionLoading"
            :aria-label="`Image resolution: ${imageResolutionLabel}`"
            :class="activeModeClass(isFullResolution)"
            :ui="{ leadingIcon: imageResolutionLoading ? 'animate-spin' : '' }"
            :disabled="!imageResolutionCanvas?.imageSrc"
            @click="toggleImageResolution"
          />
        </UTooltip>

        <USeparator
          :orientation="isVertical ? 'horizontal' : 'vertical'"
          class="h-6 mx-1"
          :ui="toolbarSeparatorUi"
        />

        <template v-if="isTextUiMode">
          <template v-if="showVirtualKeyboardControls">
            <div class="flex items-center">
              <UFieldGroup>
                <UTooltip :delay-duration="0" v-bind="getTooltipProps('toggleVirtualKeyboard')">
                  <UButton
                    variant="ghost"
                    size="sm"
                    :icon="vkModeIcon"
                    :active="virtualKeyboardMode !== 'off'"
                    :aria-pressed="virtualKeyboardMode !== 'off'"
                    :aria-label="getTooltipProps('toggleVirtualKeyboard').text"
                    color="neutral"
                    :class="activeToolClass(virtualKeyboardMode !== 'off')"
                    :disabled="!hasKeyboards"
                    @click="cycleVirtualKeyboardMode"
                  />
                </UTooltip>
                <UDropdownMenu :items="vkDropdownItems" :popper="{ placement: 'top' }">
                  <UButton
                    variant="ghost"
                    size="sm"
                    icon="i-lucide-chevron-up"
                    color="neutral"
                    :active="virtualKeyboardMode !== 'off'"
                    :class="activeToolClass(virtualKeyboardMode !== 'off')"
                    :disabled="!hasKeyboards"
                    aria-label="Virtual keyboard mode"
                  />
                </UDropdownMenu>
              </UFieldGroup>
            </div>

            <USeparator
              :orientation="isVertical ? 'horizontal' : 'vertical'"
              class="h-6 mx-1"
              :ui="toolbarSeparatorUi"
            />
          </template>

          <div
            class="flex items-center gap-1"
            :class="isVertical ? 'flex-col' : 'flex-row'"
            data-tour="text-view-options"
          >
            <UTooltip :delay-duration="0" :text="commentsLabel">
              <UButton
                variant="ghost"
                size="sm"
                icon="i-lucide-message-square"
                color="neutral"
                :active="showCommentsModel"
                :aria-pressed="showCommentsModel"
                :aria-label="commentsLabel"
                :class="activeToolClass(showCommentsModel)"
                @click="toggleComments"
              />
            </UTooltip>

            <UTooltip v-if="supportsTextDiff" :delay-duration="0" :text="diffLabel">
              <UButton
                variant="ghost"
                size="sm"
                icon="i-lucide-file-diff"
                color="neutral"
                :active="showDiffModel"
                :aria-pressed="showDiffModel"
                :aria-label="diffLabel"
                :class="activeToolClass(showDiffModel)"
                @click="toggleDiff"
              />
            </UTooltip>

            <UTooltip v-if="isTextVisualMode" :delay-duration="0" :text="recognitionLabel">
              <UButton
                variant="ghost"
                size="sm"
                icon="i-lucide-scan-text"
                color="neutral"
                :active="showRecognitionModel"
                :aria-pressed="showRecognitionModel"
                :aria-label="recognitionLabel"
                :class="activeToolClass(showRecognitionModel)"
                @click="toggleRecognition"
              />
            </UTooltip>

            <UPopover :content="{ side: modeViewMenuSide, align: 'center', sideOffset: 8 }">
              <UTooltip :delay-duration="0" text="Text size">
                <UButton
                  variant="ghost"
                  size="sm"
                  icon="i-lucide-type"
                  color="neutral"
                  aria-label="Text size"
                />
              </UTooltip>

              <template #content>
                <div class="w-64 p-3">
                  <div class="mb-3 flex items-center justify-between gap-3">
                    <span class="text-sm font-medium">Text size</span>
                    <span class="text-sm font-semibold text-primary">{{ textFontSizeModel }}px</span>
                  </div>
                  <USlider
                    v-model="textFontSizeModel"
                    :min="8"
                    :max="32"
                    :step="1"
                    aria-label="Text size"
                  />
                </div>
              </template>
            </UPopover>
          </div>

          <USeparator
            :orientation="isVertical ? 'horizontal' : 'vertical'"
            class="h-6 mx-1"
            :ui="toolbarSeparatorUi"
          />

          <div
            v-if="showCodecCheck || showDictionaryCheck"
            class="flex items-center gap-1"
            :class="isVertical ? 'flex-col' : 'flex-row'"
            data-tour="text-checks"
          >
            <UTooltip v-if="showCodecCheck" :delay-duration="0" :text="codecCheckLabel">
              <UButton
                variant="ghost"
                size="sm"
                icon="i-lucide-badge-check"
                color="neutral"
                :active="codecCheckActive"
                :aria-pressed="codecCheckActive"
                :aria-label="codecCheckLabel"
                :class="activeToolClass(codecCheckActive)"
                :disabled="!hasProjectCodec"
                @click="toggleCodecCheck"
              />
            </UTooltip>

            <UTooltip v-if="showDictionaryCheck" :delay-duration="0" :text="dictionaryCheckLabel">
              <UButton
                variant="ghost"
                size="sm"
                icon="i-lucide-spell-check-2"
                color="neutral"
                :active="dictionaryCheckActive"
                :aria-pressed="dictionaryCheckActive"
                :aria-label="dictionaryCheckLabel"
                :class="activeToolClass(dictionaryCheckActive)"
                :disabled="!hasProjectDictionary"
                @click="toggleDictionaryCheck"
              />
            </UTooltip>
          </div>

          <USeparator
            v-if="showCodecCheck || showDictionaryCheck"
            :orientation="isVertical ? 'horizontal' : 'vertical'"
            class="h-6 mx-1"
            :ui="toolbarSeparatorUi"
          />

          <div
            v-if="showUndoGroup"
            data-tour="undo-redo"
            class="flex items-center gap-1"
            :class="isVertical ? 'flex-col' : 'flex-row'"
          >
            <UTooltip v-if="showUndoTool" :delay-duration="0" v-bind="getTooltipProps('undo')">
              <UButton
                variant="ghost"
                icon="i-lucide-undo"
                color="neutral"
                size="sm"
                :aria-label="getTooltipProps('undo').text"
                :disabled="!canUndo"
                @click="handleUndo"
              />
            </UTooltip>
            <UTooltip v-if="showRedoTool" :delay-duration="0" v-bind="getTooltipProps('redo')">
              <UButton
                variant="ghost"
                icon="i-lucide-redo"
                color="neutral"
                size="sm"
                :aria-label="getTooltipProps('redo').text"
                :disabled="!canRedo"
                @click="handleRedo"
              />
            </UTooltip>

            <UDropdownMenu v-if="showHistoryTool" :items="historyDropdownItems">
              <UTooltip :delay-duration="0" v-bind="getTooltipProps('history')">
                <UButton
                  variant="ghost"
                  icon="i-lucide-history"
                  color="neutral"
                  size="sm"
                  :aria-label="getTooltipProps('history').text"
                  :disabled="!hasUndoRedoRuntime"
                  @click="updateHistoryItems"
                />
              </UTooltip>
            </UDropdownMenu>
          </div>

          <USeparator
            v-if="showUndoGroup"
            :orientation="isVertical ? 'horizontal' : 'vertical'"
            class="h-6 mx-1"
            :ui="toolbarSeparatorUi"
          />
        </template>
        <template v-else>
          <UTooltip v-if="showSelectTool" :delay-duration="0" v-bind="getTooltipProps('selectMode')">
            <UButton
              variant="ghost"
              size="sm"
              icon="i-lucide-mouse-pointer-2"
              color="neutral"
              :active="isSelectMode && !uiStore.actionWandActive"
              :aria-pressed="isSelectMode && !uiStore.actionWandActive"
              :aria-label="getTooltipProps('selectMode').text"
              :class="activeToolClass(isSelectMode && !uiStore.actionWandActive)"
              :disabled="!currentCanvasState"
              @click="handleToggleSelectMode"
            />
          </UTooltip>

          <UTooltip v-if="showMoveTool" :delay-duration="0" v-bind="getTooltipProps('moveMode')">
            <UButton
              variant="ghost"
              size="sm"
              icon="i-lucide-move"
              color="neutral"
              :active="isMoveMode"
              :aria-pressed="isMoveMode"
              :aria-label="getTooltipProps('moveMode').text"
              :class="activeToolClass(isMoveMode)"
              :disabled="!currentCanvasState || !canEditCurrentCanvas"
              @click="handleToggleMoveMode"
            />
          </UTooltip>

          <USeparator
            v-if="(showSelectTool || showMoveTool) && (showCreateTools || showCutTools || showMergeTool || showActionTool)"
            :orientation="isVertical ? 'horizontal' : 'vertical'"
            class="h-6 mx-1"
            :ui="toolbarSeparatorUi"
          />

          <div v-if="showCreateTools" data-tour="create-tools" class="flex items-center">
            <UFieldGroup :orientation="isVertical ? 'vertical' : 'horizontal'">
              <UTooltip :delay-duration="0" v-bind="primaryCreateTool.tooltip">
                <UButton
                  variant="ghost"
                  :size="isFloating ? 'md' : 'sm'"
                  color="neutral"
                  :active="!!activeCreateEntry"
                  :aria-pressed="!!activeCreateEntry"
                  :aria-label="primaryCreateTool.tooltip.text"
                  :class="[activeToolClass(!!activeCreateEntry), 'relative gap-1.5']"
                  :disabled="!primaryCreateTool.available"
                  @click="setEntryAndMode(primaryCreateTool.entry, primaryCreateTool.shape)"
                >
                  <Icon :name="primaryCreateTool.icon" class="h-4 w-4 shrink-0" />
                  <span
                    :class="isVertical
                      ? 'absolute -bottom-0.5 right-0 rounded-sm bg-elevated px-0.5 text-[0.5625rem] font-semibold leading-3 uppercase'
                      : 'min-w-9 text-left text-xs font-medium'"
                  >
                    {{ isVertical ? primaryCreateTool.tag.charAt(0) : primaryCreateTool.tag }}
                  </span>
                </UButton>
              </UTooltip>

              <UDropdownMenu
                :items="createToolMenuItems"
                size="sm"
                :content="{ side: modeViewMenuSide, align: 'start' }"
                :ui="{
                  content: 'w-88 max-w-[calc(100vw-1rem)]',
                  label: 'text-[10px]/3',
                  itemDescription: 'whitespace-normal'
                }"
              >
                <UButton
                  variant="ghost"
                  size="sm"
                  :icon="createToolMenuIcon"
                  color="neutral"
                  :active="!!activeCreateEntry"
                  :class="activeToolClass(!!activeCreateEntry)"
                  :disabled="!currentCanvasState || !canEditCurrentCanvas"
                  aria-label="Creation tools"
                />

                <!-- Same trailing layout as the mode/view menu: shortcut keys, then a check on the active tool. -->
                <template #item-trailing="{ item }">
                  <div v-if="item.kbds?.length" class="flex items-center gap-1">
                    <UKbd v-for="kbd in item.kbds" :key="String(kbd)" size="sm">
                      {{ kbd }}
                    </UKbd>
                  </div>
                  <UIcon v-if="'checked' in item && item.checked" name="i-lucide-check" class="size-4 shrink-0 text-primary" />
                </template>
              </UDropdownMenu>
            </UFieldGroup>
          </div>

          <USeparator
            v-if="showCreateTools && (showCutTools || showMergeTool || showActionTool)"
            :orientation="isVertical ? 'horizontal' : 'vertical'"
            class="h-6 mx-1"
            :ui="toolbarSeparatorUi"
          />

          <div v-if="showCutTools && !isFloating" data-tour="cut-tools" class="contents">
            <UTooltip :delay-duration="0" v-bind="getTooltipProps('cutLine')">
              <UButton
                variant="ghost"
                size="sm"
                icon="i-lucide-scissors"
                color="neutral"
                :active="isCutLineMode"
                :aria-pressed="isCutLineMode"
                :aria-label="getTooltipProps('cutLine').text"
                :class="activeToolClass(isCutLineMode)"
                :disabled="!currentCanvasState || !canEditCurrentCanvas"
                @click="handleToggleCutMode('line')"
              />
            </UTooltip>

            <UTooltip :delay-duration="0" v-bind="getTooltipProps('cutRectangle')">
              <UButton
                variant="ghost"
                size="sm"
                icon="i-lucide-square-minus"
                color="neutral"
                :active="isCutRectangleMode"
                :aria-pressed="isCutRectangleMode"
                :aria-label="getTooltipProps('cutRectangle').text"
                :class="activeToolClass(isCutRectangleMode)"
                :disabled="!currentCanvasState || !canEditCurrentCanvas"
                @click="handleToggleCutMode('rectangle')"
              />
            </UTooltip>

            <UTooltip :delay-duration="0" v-bind="getTooltipProps('cutPolygon')">
              <UButton
                variant="ghost"
                size="sm"
                icon="i-lucide-pen-tool"
                color="neutral"
                :active="isCutPolygonMode"
                :aria-pressed="isCutPolygonMode"
                :aria-label="getTooltipProps('cutPolygon').text"
                :class="activeToolClass(isCutPolygonMode)"
                :disabled="!currentCanvasState || !canEditCurrentCanvas"
                @click="handleToggleCutMode('polygon')"
              />
            </UTooltip>
          </div>

          <div v-if="showCutTools && isFloating" data-tour="cut-tools" class="flex items-center">
            <UFieldGroup>
              <UTooltip :delay-duration="0" v-bind="primaryCutTooltip">
                <UButton
                  variant="ghost"
                  size="md"
                  color="neutral"
                  :active="isCutMode"
                  :aria-pressed="isCutMode"
                  :aria-label="primaryCutTooltip.text"
                  :class="activeToolClass(isCutMode)"
                  :disabled="!currentCanvasState || !canEditCurrentCanvas"
                  @click="handleToggleCutMode(preferredCutMode)"
                >
                  <Icon :name="primaryCutToolIcon" class="h-4 w-4" />
                </UButton>
              </UTooltip>

              <UDropdownMenu :items="cutDropdownItems" :popper="{ placement: 'top' }">
                <UButton
                  variant="ghost"
                  size="sm"
                  icon="i-lucide-chevron-up"
                  color="neutral"
                  :active="isCutMode"
                  :class="activeToolClass(isCutMode)"
                  :disabled="!currentCanvasState || !canEditCurrentCanvas"
                  aria-label="Cut tools"
                />
              </UDropdownMenu>
            </UFieldGroup>
          </div>

          <UTooltip v-if="showMergeTool" :delay-duration="0" v-bind="canMerge ? getTooltipProps('merge') : { text: 'Select 2+ elements of the same type to merge' }">
            <UButton
              variant="ghost"
              size="sm"
              icon="i-lucide-merge"
              color="neutral"
              :aria-label="canMerge ? getTooltipProps('merge').text : 'Merge selected elements'"
              :disabled="!currentCanvasState || !canMerge"
              @click="handleMerge"
            />
          </UTooltip>

          <UTooltip
            v-if="showActionTool"
            :delay-duration="0"
            :text="actionWandTooltip"
          >
            <UButton
              variant="ghost"
              size="sm"
              icon="i-lucide-wand-sparkles"
              color="neutral"
              :active="uiStore.actionWandActive"
              :aria-pressed="uiStore.actionWandActive"
              :aria-label="actionWandTooltip"
              :class="activeToolClass(uiStore.actionWandActive)"
              :disabled="!currentCanvasState || !canEditCurrentCanvas"
              @click="handleToggleActionWand"
            />
          </UTooltip>

          <USeparator
            v-if="showLayoutEditTools"
            :orientation="isVertical ? 'horizontal' : 'vertical'"
            class="h-6 mx-1"
            :ui="toolbarSeparatorUi"
          />

          <div
            v-if="showUndoGroup"
            data-tour="undo-redo"
            class="flex items-center gap-1"
            :class="isVertical ? 'flex-col' : 'flex-row'"
          >
            <UTooltip v-if="showUndoTool" :delay-duration="0" v-bind="getTooltipProps('undo')">
              <UButton
                variant="ghost"
                icon="i-lucide-undo"
                color="neutral"
                size="sm"
                :aria-label="getTooltipProps('undo').text"
                :disabled="!canUndo || !currentCanvasState"
                @click="handleUndo"
              />
            </UTooltip>
            <UTooltip v-if="showRedoTool" :delay-duration="0" v-bind="getTooltipProps('redo')">
              <UButton
                variant="ghost"
                icon="i-lucide-redo"
                color="neutral"
                size="sm"
                :aria-label="getTooltipProps('redo').text"
                :disabled="!canRedo || !currentCanvasState"
                @click="handleRedo"
              />
            </UTooltip>

            <UDropdownMenu v-if="showHistoryTool" :items="historyDropdownItems">
              <UTooltip :delay-duration="0" v-bind="getTooltipProps('history')">
                <UButton
                  variant="ghost"
                  icon="i-lucide-history"
                  color="neutral"
                  size="sm"
                  :aria-label="getTooltipProps('history').text"
                  :disabled="!currentCanvasState"
                  @click="updateHistoryItems"
                />
              </UTooltip>
            </UDropdownMenu>
          </div>

          <USeparator
            v-if="showUndoGroup"
            :orientation="isVertical ? 'horizontal' : 'vertical'"
            class="h-6 mx-1"
            :ui="toolbarSeparatorUi"
          />
        </template>
        <div
          data-tour="editor-mode-tabs"
          class="flex items-center"
        >
          <USelectMenu
            v-model="modeViewModel"
            data-tour="context-view-selector"
            :items="modeViewMenuItems"
            value-key="value"
            label-key="label"
            :search-input="false"
            size="sm"
            color="primary"
            variant="outline"
            :trailing="!isVertical"
            :aria-label="modeViewAriaLabel"
            :title="isVertical ? modeViewAriaLabel : undefined"
            :content="{ side: modeViewMenuSide, align: 'end' }"
            :class="isVertical ? 'w-12' : 'min-w-44'"
            :ui="{
              base: isVertical ? 'justify-center px-0 dark:bg-neutral-800' : 'justify-between dark:bg-neutral-800',
              content: 'w-88 max-w-[calc(100vw-1rem)] max-h-[min(26rem,var(--reka-combobox-content-available-height,26rem))]',
              itemDescription: 'whitespace-normal',
              itemTrailingIcon: 'text-primary'
            }"
          >
            <template #default>
              <span class="flex min-w-0 flex-1 items-center gap-1.5" :class="isVertical && 'justify-center'">
                <Icon :name="activeModeViewOption.icon" class="size-4 shrink-0" />
                <span v-if="!isVertical" class="truncate">
                  <span class="font-medium">{{ activeModeViewOption.modeLabel }}</span>
                  <span class="px-1 text-muted" aria-hidden="true">·</span>
                  <span>{{ activeModeViewOption.label }}</span>
                </span>
                <span v-else class="sr-only">{{ modeViewLabel }}</span>
              </span>
            </template>

            <template #item-trailing="{ item }">
              <div v-if="'kbds' in item && item.kbds?.length" class="flex items-center gap-1">
                <UKbd v-for="kbd in item.kbds" :key="kbd" size="sm">
                  {{ kbd }}
                </UKbd>
              </div>
            </template>
          </USelectMenu>
        </div>

        <USeparator
          :orientation="isVertical ? 'horizontal' : 'vertical'"
          class="h-6 mx-1"
          :ui="toolbarSeparatorUi"
        />

        <UDropdownMenu :items="moreOptionsDropdownItems">
          <UButton
            variant="ghost"
            icon="i-lucide-more-vertical"
            color="neutral"
            size="xs"
            aria-label="Toolbar settings"
          />
        </UDropdownMenu>
      </div>
    </div>
  </div>
</template>
