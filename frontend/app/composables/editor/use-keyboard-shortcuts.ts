import { shallowReactive, type ComputedRef, type Ref } from 'vue'
import { useEventListener } from '@vueuse/core'
import type { Commander } from '@/commands'
import { DeleteSelectedElementsCommand } from '@/commands/editor/delete-selected-elements-command'
import { DRAWING_MODES, type DrawingMode, VIEW_MODES } from '@/composables/editor/use-canvas-control'
import type { ViewMode } from '@/types/editor/rendering'
import { PolygonType } from '@/models/editor'
import { isPageFrameType, type PageFrameKind } from '@/utils/editor/page-frame'
import { findRegionRecursive } from '@/utils/editor/pcgts-editor-primitives'
import { neighbourCell, type TableDirection } from '@/utils/editor/table/table-layout'
import { buildTableModel } from '@/utils/editor/table/table-model'
import {
  SHORTCUT_DEFINITIONS,
  SHORTCUT_HELP_GROUPS,
  getEffectiveShortcutBindings,
  serializeKeyboardEventToBinding,
  type ShortcutCommandId,
  type ShortcutDefinition,
  type ShortcutScope
} from '@/composables/editor/shortcut-registry'
import { getTooltipProps } from '@/composables/editor/use-shortcut-bindings'
import { getEditorSession } from '@/session/editor/editor-session'
import type { EditorCanvasControls } from '@/types/editor/canvas-controls'
import type { TextModeSubmode } from '@/stores/editor/types'
import {
  isTypingSafeShortcut,
  isTypingTarget,
  shouldIgnoreGlobalShortcutForTypingTarget
} from '@/utils/editor/keyboard-shortcut-target'

export { SHORTCUT_DEFINITIONS, SHORTCUT_HELP_GROUPS, getTooltipProps }
export type {
  ShortcutCommandId as ShortcutKey,
  ShortcutDefinition,
  ShortcutHelpGroupId
} from '@/composables/editor/shortcut-registry'

type TextViewShortcutHandlers = Pick<Record<ShortcutCommandId, () => boolean>, 'nextTextField' | 'nextTextlineGtField' | 'prevTextlineGtField' | 'prevTextField' | 'blurTextField' | 'nextSameIndexField' | 'createGtFromRecognition'>

interface RegisteredTextViewShortcutScope {
  rootEl: Ref<HTMLElement | null>
  handlers?: TextViewShortcutHandlers
  historyDraft?: { hasChanges: ComputedRef<boolean>, commit: () => void }
}

const textViewScopeRegistry = shallowReactive(new Map<string, RegisteredTextViewShortcutScope>())

export function getTextViewHistoryDraft(canvasId: string | null | undefined) {
  return canvasId ? textViewScopeRegistry.get(canvasId)?.historyDraft : undefined
}

interface NavigablePolygon {
  id: string
  parentId?: string
  type?: string
  tableCell?: { tableId: string }
}

export interface KeyboardShortcutsOptions {
  canvasId: Ref<string | null>
  isDrawingMode: Ref<boolean>
  drawingMode: Ref<DrawingMode>
  viewMode: Ref<ViewMode>
  selectedPolygonIds: Ref<string[]>
  selectedPolylineIds: Ref<string[]>
  polygons: Ref<NavigablePolygon[]> | ComputedRef<NavigablePolygon[]>
  polylines: Ref<{ id: string, parentId?: string }[]> | ComputedRef<{ id: string, parentId?: string }[]>
  selectedPolygonIndex: Ref<number>
  selectedPolylineIndex: Ref<number>
  callbacks: {
    handleUndo: () => void
    handleRedo: () => void
    setDrawingMode: (mode: DrawingMode) => void
    setViewMode: (mode: ViewMode) => void
    selectPolygonByIndex: (index: number) => void
    selectPolylineByIndex: (index: number) => void
    clearSelection: () => void
    selectAll: () => void
    zoomIn: () => void
    zoomOut: () => void
    fitToContent: () => void
    resetView: () => void
    centerOnSelection: () => void
    addHoveredToReadingOrder?: () => boolean
    toggleLeftSidebar?: () => void
    toggleRightSidebar?: () => void
    deleteSelected?: () => void
    toggleShortcutsHelp?: () => void
    mergeSelected?: () => void
    setRegionType?: (type: 'region' | 'textline' | 'word' | 'glyph' | 'baseline' | PageFrameKind) => void
    setCutMode?: (mode: 'line' | 'polygon' | 'rectangle') => void
    setUiMode?: (mode: 'layout' | 'text') => void
    setLayoutViewMode?: (mode: ViewMode) => void
    setTextViewMode?: (mode: TextModeSubmode) => void
    toggleVirtualKeyboard?: () => void
    saveDocument?: () => void
    createGtFromRecognition?: () => boolean
    reviewApprove?: () => void
    reviewRequestChanges?: () => void
    nextImage?: () => void
    prevImage?: () => void
    closeActiveTab?: () => void
    closeActiveTabAndNextPage?: () => void
    closeActiveTabAndPrevPage?: () => void
  }
}

export function useTextViewShortcutScope(options: {
  canvasId: Ref<string | null | undefined> | ComputedRef<string | null | undefined>
} & RegisteredTextViewShortcutScope) {
  if (import.meta.server) return
  const previousCanvasId = ref<string | null>(null)
  const { rootEl, handlers, historyDraft } = options

  watchEffect(() => {
    const canvasId = options.canvasId.value ?? null
    const previous = previousCanvasId.value

    if (previous && previous !== canvasId) {
      textViewScopeRegistry.delete(previous)
    }

    if (canvasId) {
      textViewScopeRegistry.set(canvasId, { rootEl, handlers, historyDraft })
    }

    previousCanvasId.value = canvasId
  })

  onBeforeUnmount(() => {
    const canvasId = previousCanvasId.value
    if (canvasId) textViewScopeRegistry.delete(canvasId)
  })
}

function resolveActiveScope(
  event: KeyboardEvent,
  canvasId: string | null
): { scope: ShortcutScope, registration?: RegisteredTextViewShortcutScope } {
  if (!canvasId) return { scope: 'global' }

  const registration = textViewScopeRegistry.get(canvasId)
  if (!registration) return { scope: 'global' }

  const rootEl = registration.rootEl.value
  if (!rootEl) return { scope: 'global' }

  const target = event.target
  const isInsideTextView = target instanceof Node && rootEl.contains(target)
  const isBodyTarget = target === document.body

  if (isInsideTextView || isBodyTarget) {
    return { scope: 'text-view', registration }
  }

  return { scope: 'global' }
}

export function useKeyboardShortcuts(options: KeyboardShortcutsOptions) {
  const {
    canvasId,
    selectedPolygonIds,
    selectedPolylineIds,
    polygons,
    polylines,
    selectedPolygonIndex,
    selectedPolylineIndex,
    viewMode,
    callbacks
  } = options

  const editorPreferences = useEditorPreferences()

  const resolvedBindings = computed(() =>
    getEffectiveShortcutBindings(editorPreferences.preferences.value.shortcutBindings)
  )

  const isInputFocused = () => isTypingTarget(document.activeElement)

  const getCommandContext = () => {
    const id = canvasId.value
    if (!id) return undefined
    const session = getEditorSession(id)
    return session ? { canvasId: id, session } : undefined
  }

  const getCommander = (): Commander | undefined => {
    const id = canvasId.value
    if (!id) return undefined
    const session = getEditorSession(id)
    const controls: EditorCanvasControls | null | undefined = session?.controls.value
    return controls?.commander
  }

  const isPolygonDeleted = (polygonId: string | undefined, deletedPolygonIds: Set<string>): boolean => {
    const parentById = new Map(polygons.value.map(polygon => [polygon.id, polygon.parentId]))
    const visited = new Set<string>()
    let current = polygonId
    while (current && !visited.has(current)) {
      if (deletedPolygonIds.has(current)) return true
      visited.add(current)
      current = parentById.get(current)
    }
    return false
  }

  const restoreSelectionAfterDeletion = (polygonIds: string[], polylineIds: string[]): void => {
    const deletedPolygonIds = new Set(polygonIds)
    const polylineIndex = selectedPolylineIndex.value
    const polyline = polylines.value[polylineIndex]
    if (polyline) {
      if (!polylineIds.includes(polyline.id) && !isPolygonDeleted(polyline.parentId, deletedPolygonIds)) {
        callbacks.selectPolylineByIndex(polylineIndex)
        return
      }
      callbacks.clearSelection()
      return
    }

    const polygonIndex = selectedPolygonIndex.value
    const polygon = polygons.value[polygonIndex]
    if (polygon && !isPolygonDeleted(polygon.id, deletedPolygonIds)) {
      callbacks.selectPolygonByIndex(polygonIndex)
      return
    }
    callbacks.clearSelection()
  }

  const deleteSelectedElements = (): boolean => {
    if (isInputFocused()) return false

    const ctx = getCommandContext()
    const commander = getCommander()
    if (!ctx || !commander) return false

    const controls = ctx.session.controls.value
    if (controls?.isCanvasEditable.value === false) return false
    if (controls?.deleteSelectedNodes?.()) return true

    // A clicked handle clears the selection set while keeping the active element.
    const hasSelectionSet = selectedPolygonIds.value.length > 0 || selectedPolylineIds.value.length > 0
    const polygon = polygons.value[selectedPolygonIndex.value]
    const polyline = polylines.value[selectedPolylineIndex.value]
    const polygonIds = hasSelectionSet ? [...selectedPolygonIds.value] : (!polyline && polygon ? [polygon.id] : [])
    const polylineIds = hasSelectionSet ? [...selectedPolylineIds.value] : (polyline ? [polyline.id] : [])
    if (polygonIds.length === 0 && polylineIds.length === 0) return false

    if (callbacks.deleteSelected) {
      callbacks.deleteSelected()
    } else {
      const command = new DeleteSelectedElementsCommand({
        polygonIds,
        polylineIds
      })
      restoreSelectionAfterDeletion(polygonIds, polylineIds)
      commander.execute(command, ctx)
    }

    return true
  }

  const navigateTableCells = (direction: TableDirection): boolean => {
    if (isInputFocused()) return false
    const tableId = polygons.value[selectedPolygonIndex.value]?.tableCell?.tableId
    const regions = canvasId.value ? getEditorSession(canvasId.value)?.document.value?.page?.regions : undefined
    const table = tableId && regions ? findRegionRecursive(regions, tableId)?.region : undefined
    if (!table) return false
    const target = neighbourCell(buildTableModel(table), polygons.value[selectedPolygonIndex.value]!.id, direction)
    const targetIndex = target ? polygons.value.findIndex(polygon => polygon.id === target.regionId) : -1
    if (targetIndex >= 0) callbacks.selectPolygonByIndex(targetIndex)
    return true
  }

  const navigateElements = (direction: 'next' | 'prev'): boolean => {
    if (isInputFocused()) return false

    const isPolygonSelected = selectedPolygonIndex.value >= 0
    const isPolylineSelected = selectedPolylineIndex.value >= 0

    const step = direction === 'next' ? 1 : -1
    const inFrameView = viewMode.value === VIEW_MODES.FRAME
    const findNavigablePolygonIndex = (startIndex: number): number => {
      for (let index = startIndex; index >= 0 && index < polygons.value.length; index += step) {
        if (isPageFrameType(polygons.value[index]?.type) === inFrameView) return index
      }
      return -1
    }

    if (isPolygonSelected) {
      const nextIndex = findNavigablePolygonIndex(selectedPolygonIndex.value + step)
      if (nextIndex >= 0) {
        callbacks.selectPolygonByIndex(nextIndex)
        return true
      }
      return false
    }

    if (isPolylineSelected) {
      const currentIndex = selectedPolylineIndex.value
      const nextIndex = direction === 'next'
        ? Math.min(currentIndex + 1, polylines.value.length - 1)
        : Math.max(currentIndex - 1, 0)

      if (nextIndex !== currentIndex) {
        callbacks.selectPolylineByIndex(nextIndex)
        return true
      }
      return false
    }

    const firstIndex = findNavigablePolygonIndex(direction === 'next' ? 0 : polygons.value.length - 1)
    if (firstIndex >= 0) {
      callbacks.selectPolygonByIndex(firstIndex)
      return true
    }

    return false
  }

  const runGlobalCommand = (
    commandId: ShortcutCommandId,
    options?: { allowWhileTyping?: boolean, typingSafe?: boolean }
  ): boolean => {
    const allowWhileTyping = options?.allowWhileTyping === true
    // Typing-safe Mod/Ctrl bindings run even when a text field has focus.
    const isBlockedByTyping = () => isInputFocused() && options?.typingSafe !== true

    switch (commandId) {
      case 'undo':
        if (isInputFocused() && !allowWhileTyping) return false
        getTextViewHistoryDraft(canvasId.value)?.commit()
        callbacks.handleUndo()
        return true
      case 'redo':
        if (isInputFocused() && !allowWhileTyping) return false
        getTextViewHistoryDraft(canvasId.value)?.commit()
        callbacks.handleRedo()
        return true
      case 'selectMode':
        if (isInputFocused()) return false
        callbacks.setDrawingMode(DRAWING_MODES.SELECT)
        return true
      case 'moveMode':
        if (isInputFocused()) return false
        callbacks.setDrawingMode(DRAWING_MODES.MOVE)
        return true
      case 'regionPolygon':
        if (isInputFocused()) return false
        callbacks.setRegionType?.('region')
        callbacks.setDrawingMode(DRAWING_MODES.POLYGON)
        return true
      case 'regionRectangle':
        if (isInputFocused()) return false
        callbacks.setRegionType?.('region')
        callbacks.setDrawingMode(DRAWING_MODES.RECTANGLE)
        return true
      case 'textlinePolygon':
        if (isInputFocused()) return false
        callbacks.setRegionType?.('textline')
        callbacks.setDrawingMode(DRAWING_MODES.POLYGON)
        return true
      case 'textlineRectangle':
        if (isInputFocused()) return false
        callbacks.setRegionType?.('textline')
        callbacks.setDrawingMode(DRAWING_MODES.RECTANGLE)
        return true
      case 'wordPolygon':
        if (isInputFocused()) return false
        callbacks.setRegionType?.('word')
        callbacks.setDrawingMode(DRAWING_MODES.POLYGON)
        return true
      case 'wordRectangle':
        if (isInputFocused()) return false
        callbacks.setRegionType?.('word')
        callbacks.setDrawingMode(DRAWING_MODES.RECTANGLE)
        return true
      case 'glyphPolygon':
        if (isInputFocused()) return false
        callbacks.setRegionType?.('glyph')
        callbacks.setDrawingMode(DRAWING_MODES.POLYGON)
        return true
      case 'glyphRectangle':
        if (isInputFocused()) return false
        callbacks.setRegionType?.('glyph')
        callbacks.setDrawingMode(DRAWING_MODES.RECTANGLE)
        return true
      case 'baseline':
        if (isInputFocused()) return false
        callbacks.setRegionType?.('baseline')
        callbacks.setDrawingMode(DRAWING_MODES.POLYLINE)
        return true
      case 'borderPolygon':
      case 'borderRectangle':
      case 'printspacePolygon':
      case 'printspaceRectangle':
        if (isInputFocused()) return false
        callbacks.setRegionType?.(commandId.startsWith('border') ? PolygonType.BORDER : PolygonType.PRINT_SPACE)
        callbacks.setDrawingMode(commandId.endsWith('Polygon') ? DRAWING_MODES.POLYGON : DRAWING_MODES.RECTANGLE)
        return true
      case 'cutLine':
        if (isInputFocused()) return false
        callbacks.setCutMode?.('line')
        return true
      case 'cutPolygon':
        if (isInputFocused()) return false
        callbacks.setCutMode?.('polygon')
        return true
      case 'cutRectangle':
        if (isInputFocused()) return false
        callbacks.setCutMode?.('rectangle')
        return true
      case 'defaultView':
        if (isBlockedByTyping()) return false
        if (callbacks.setLayoutViewMode) callbacks.setLayoutViewMode(VIEW_MODES.DEFAULT)
        else callbacks.setViewMode(VIEW_MODES.DEFAULT)
        return true
      case 'textlineView':
        if (isBlockedByTyping()) return false
        if (callbacks.setLayoutViewMode) callbacks.setLayoutViewMode(VIEW_MODES.TEXTLINE)
        else callbacks.setViewMode(VIEW_MODES.TEXTLINE)
        return true
      case 'wordView':
        if (isBlockedByTyping()) return false
        if (callbacks.setLayoutViewMode) callbacks.setLayoutViewMode(VIEW_MODES.WORD)
        else callbacks.setViewMode(VIEW_MODES.WORD)
        return true
      case 'glyphView':
        if (isBlockedByTyping()) return false
        if (callbacks.setLayoutViewMode) callbacks.setLayoutViewMode(VIEW_MODES.GLYPH)
        else callbacks.setViewMode(VIEW_MODES.GLYPH)
        return true
      case 'frameView':
        if (isBlockedByTyping()) return false
        if (callbacks.setLayoutViewMode) callbacks.setLayoutViewMode(VIEW_MODES.FRAME)
        else callbacks.setViewMode(VIEW_MODES.FRAME)
        return true
      case 'baselineView':
        if (isBlockedByTyping()) return false
        if (callbacks.setLayoutViewMode) callbacks.setLayoutViewMode(VIEW_MODES.BASELINE)
        else callbacks.setViewMode(VIEW_MODES.BASELINE)
        return true
      case 'textCanvasView':
        if (isBlockedByTyping()) return false
        callbacks.setTextViewMode?.('visual')
        return true
      case 'textListView':
        if (isBlockedByTyping()) return false
        callbacks.setTextViewMode?.('expert')
        return true
      case 'textFullView':
        if (isBlockedByTyping()) return false
        callbacks.setTextViewMode?.('full')
        return true
      case 'clearSelection':
        if (isInputFocused()) return false
        callbacks.clearSelection()
        return true
      case 'selectAll':
        if (isInputFocused()) return false
        callbacks.selectAll()
        return true
      case 'delete':
        return deleteSelectedElements()
      case 'merge':
        if (isInputFocused()) return false
        callbacks.mergeSelected?.()
        return true
      case 'nextElement':
        return navigateElements('next')
      case 'prevElement':
        return navigateElements('prev')
      case 'tableCellUp':
        return navigateTableCells('up')
      case 'tableCellDown':
        return navigateTableCells('down')
      case 'tableCellLeft':
        return navigateTableCells('left')
      case 'tableCellRight':
        return navigateTableCells('right')
      case 'zoomIn':
        if (isInputFocused()) return false
        callbacks.zoomIn()
        return true
      case 'zoomOut':
        if (isInputFocused()) return false
        callbacks.zoomOut()
        return true
      case 'fitToContent':
        if (isInputFocused()) return false
        callbacks.fitToContent()
        return true
      case 'resetView':
        if (isInputFocused()) return false
        callbacks.resetView()
        return true
      case 'centerOnSelection':
        if (isInputFocused()) return false
        callbacks.centerOnSelection()
        return true
      case 'addHoveredToReadingOrder':
        if (isInputFocused()) return false
        return callbacks.addHoveredToReadingOrder?.() ?? false
      case 'toggleLeftSidebar':
        if (isBlockedByTyping()) return false
        callbacks.toggleLeftSidebar?.()
        return true
      case 'toggleRightSidebar':
        if (isBlockedByTyping()) return false
        callbacks.toggleRightSidebar?.()
        return true
      case 'layoutMode':
        if (isInputFocused()) return false
        callbacks.setUiMode?.('layout')
        return true
      case 'textMode':
        if (isInputFocused()) return false
        callbacks.setUiMode?.('text')
        return true
      case 'toggleVirtualKeyboard':
        if (isInputFocused()) return false
        callbacks.toggleVirtualKeyboard?.()
        return true
      case 'save':
        if (isBlockedByTyping()) return false
        callbacks.saveDocument?.()
        return true
      case 'createGtFromRecognition':
        if (isBlockedByTyping()) return false
        // Clicking a line can leave focus outside the list, so this must not depend on the active scope.
        return callbacks.createGtFromRecognition?.()
          || textViewScopeRegistry.get(canvasId.value ?? '')?.handlers?.createGtFromRecognition()
          || false
      case 'reviewApprove':
        if (isBlockedByTyping()) return false
        callbacks.reviewApprove?.()
        return true
      case 'reviewRequestChanges':
        if (isBlockedByTyping()) return false
        callbacks.reviewRequestChanges?.()
        return true
      case 'nextImage':
        if (isInputFocused()) return false
        callbacks.nextImage?.()
        return true
      case 'prevImage':
        if (isInputFocused()) return false
        callbacks.prevImage?.()
        return true
      case 'closeActiveTab':
        if (isInputFocused()) return false
        callbacks.closeActiveTab?.()
        return true
      case 'closeActiveTabAndNextPage':
        if (isInputFocused()) return false
        callbacks.closeActiveTabAndNextPage?.()
        return true
      case 'closeActiveTabAndPrevPage':
        if (isInputFocused()) return false
        callbacks.closeActiveTabAndPrevPage?.()
        return true
      case 'showHelp':
        if (isInputFocused()) return false
        callbacks.toggleShortcutsHelp?.()
        return true
      case 'history':
      case 'nextTextField':
      case 'nextTextlineGtField':
      case 'prevTextlineGtField':
      case 'prevTextField':
      case 'blurTextField':
      case 'nextSameIndexField':
        return false
      default:
        return false
    }
  }

  const runScopedCommand = (
    commandId: ShortcutCommandId,
    registration: RegisteredTextViewShortcutScope | undefined
  ): boolean => {
    if (!registration?.handlers) return false

    switch (commandId) {
      case 'nextTextField':
      case 'nextTextlineGtField':
      case 'prevTextlineGtField':
      case 'prevTextField':
      case 'blurTextField':
      case 'nextSameIndexField':
        return registration.handlers[commandId]()
      default:
        return false
    }
  }

  const runCommand = (
    commandId: ShortcutCommandId,
    registration: RegisteredTextViewShortcutScope | undefined,
    options?: { isTextViewContext?: boolean, typingSafe?: boolean }
  ): boolean => {
    const definition = SHORTCUT_DEFINITIONS[commandId] as ShortcutDefinition
    if (definition.scope === 'text-view') {
      return runScopedCommand(commandId, registration)
    }

    return runGlobalCommand(commandId, { allowWhileTyping: options?.isTextViewContext, typingSafe: options?.typingSafe })
  }

  const onKeydown = (event: KeyboardEvent) => {
    const binding = serializeKeyboardEventToBinding(event)
    if (!binding) return

    const scopeState = resolveActiveScope(event, canvasId.value)
    const isTextViewContext = scopeState.scope === 'text-view'
    const candidateScopes: ShortcutScope[] = scopeState.scope === 'text-view'
      ? ['text-view', 'global']
      : ['global']

    for (const scope of candidateScopes) {
      for (const [commandId, definition] of Object.entries(SHORTCUT_DEFINITIONS) as Array<[ShortcutCommandId, ShortcutDefinition]>) {
        if (definition.scope !== scope) continue
        if (!(resolvedBindings.value[commandId] ?? []).includes(binding)) continue
        if (event.isComposing && (commandId === 'undo' || commandId === 'redo')) continue
        if (commandId === 'clearSelection' && binding === 'escape') continue
        if (
          scope === 'global'
          && shouldIgnoreGlobalShortcutForTypingTarget(commandId, isTextViewContext, event, binding)
        ) {
          continue
        }

        // Holding Delete after removing a corner must not remove its whole polygon.
        const handled = (commandId === 'delete' && event.repeat)
          || runCommand(commandId, scopeState.registration, {
            isTextViewContext,
            typingSafe: isTypingSafeShortcut(commandId, binding)
          })
        if (!handled) continue

        event.preventDefault()
        event.stopImmediatePropagation()
        event.stopPropagation()
        return
      }
    }
  }

  useEventListener('keydown', onKeydown, true)

  return {
    deleteSelectedElements,
    navigateElements,
    isInputFocused
  }
}
