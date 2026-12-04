import { type Commander, ConstrainToParentCommand, DeletePolygonCommand, DeletePolylineCommand, DeleteSelectedElementsCommand, ChangeRegionLabelCommand, ChangeRegionKindCommand, DuplicateElementCommand, SimplifyPolygonCommand, BufferPolygonCommand, FitToBoundingBoxCommand, ConvexHullCommand, createReparentCommand, UpdateReadingOrderCommand, CompoundCommand, CreateTableGridCommand, BuildTableFromRegionsCommand, AssignTextLinesToCellsCommand, TableStructureCommand, CreateGridFromCellsCommand, RepairTableCommand, type ReparentMove } from '@/commands'
import type { CommandContext } from '@/commands/editor/types'
import { MergeElementsCommand } from '@/commands/editor/merge-elements-command'
import { getEditorSession } from '@/session/editor/editor-session'
import type { RenderablePolygon, RenderablePolyline } from '@/types/editor/rendering'
import type { ActionTargetSelection } from '@/types/action'
import type { ReadingOrder, ReadingOrderNode, ReadingOrderGroup, Region, RegionRef, RegionKind, TextContentVariantData } from '@/models/editor'
import { ALL_REGION_KINDS, ALL_TEXT_REGION_SUBTYPES, ALL_GRAPHIC_REGION_SUBTYPES, ALL_CHART_REGION_SUBTYPES, isTextRegion, PolygonType } from '@/models/editor'
import { useEditorStore } from '@/stores/editor/editor.store'
import type { LabelDefinition } from '@/models/editor/labels'
import { getRegionKindDisplayName, getRegionKindIcon } from '@/utils/editor/region-colors'
import { clearLarexRegionLabelMetadata, findRegionLabelDefinitionForRegion, resolvePageXmlRegionLabel, resolvePageXmlRegionMapping, resolveRegionLabelDisplayName } from '@/utils/editor/page-label-mapping'
import { createScopedLogger } from '@/services/editor/logger-service'
import type { MergeSettings } from '@/components/editor/slideover/merge-settings.vue'
import { useOverlayDialogs } from '@/composables/editor/use-overlay-dialogs'
import { showEditorDeleteUndoToast } from '@/composables/editor/use-editor-delete-undo-toast'
import { showTableRepairResult } from '@/composables/editor/use-table-issues'
import { findRegionRecursive, toPolygonElementType, type PolygonElementType } from '@/utils/editor/pcgts-editor-primitives'
import { buildTableModel, readTableCells } from '@/utils/editor/table/table-model'
import { canApplyTableOperation, cellsRemovedBy, type TableOperation } from '@/utils/editor/table/table-structure'
import { withTableReadingOrder, type TableReadingDirection } from '@/utils/editor/table/table-reading-order'
import { isRepairableTableIssue, validateTable } from '@/utils/editor/table/table-validation'
import { tableToCsv, tableToHtml, type TableExportFormat } from '@/utils/editor/table/table-export'
import { resolveFullTextLineValue } from '@/components/editor/text/shared/full-text-lines'
import { isPageFrameType } from '@/utils/editor/page-frame'
import { createReparentRules, type ReparentRules } from '@/utils/editor/reparent-rules'

const log = createScopedLogger('EditorCommand')

const POLYGON_ELEMENT_LABELS: Record<PolygonElementType, string> = {
  region: 'Region',
  textline: 'Text Line',
  word: 'Word',
  glyph: 'Glyph'
}

const POLYGON_CHILD_DESCRIPTIONS: Record<PolygonElementType, string> = {
  region: 'nested regions, textlines, words, glyphs and baselines',
  textline: 'words, glyphs and its baseline',
  word: 'glyphs',
  glyph: 'children'
}

const REPARENT_LABELS: Record<string, { childLabel: string, parentLabel: string } | undefined> = {
  [PolygonType.REGION]: { childLabel: 'Region', parentLabel: 'Region' },
  [PolygonType.TEXTLINE]: { childLabel: 'Text Line', parentLabel: 'Region' },
  [PolygonType.WORD]: { childLabel: 'Word', parentLabel: 'Text Line' },
  [PolygonType.GLYPH]: { childLabel: 'Glyph', parentLabel: 'Word' }
}

const REPARENT_PARENT_ICONS: Record<string, string | undefined> = {
  [PolygonType.TEXTLINE]: 'i-lucide-type',
  [PolygonType.WORD]: 'i-lucide-whole-word'
}

export interface ContextMenuItem {
  id: string
  label: string
  icon?: string
  color?: string
  labelDefinition?: LabelDefinition
  danger?: boolean
  disabled?: boolean
  submenu?: ContextMenuItem[]
}

export type ContextMenuTargetType = 'polygon' | 'polyline' | 'selection' | 'page'

export interface ContextMenuSelection {
  polygonIds: string[]
  polylineIds: string[]
  polygons: RenderablePolygon[]
  polylines: RenderablePolyline[]
}

export interface ContextMenuTarget {
  type: ContextMenuTargetType
  element: RenderablePolygon | RenderablePolyline | null
  selection?: ContextMenuSelection
}

export interface TableGridOptions {
  rows: number
  columns: number
  headerRows: number
  moveTextLines: boolean
}

export interface PendingTableGrid {
  polygon: RenderablePolygon
  textLineCount: number
}

export interface ContextMenuState {
  visible: Ref<boolean>
  x: Ref<number>
  y: Ref<number>
  target: Ref<ContextMenuTarget | null>
  items: Ref<ContextMenuItem[]>
}

/**
 * Type guard for ReadingOrderGroup
 */
function isGroup(node: ReadingOrderNode): node is ReadingOrderGroup {
  return 'elements' in node && Array.isArray((node as ReadingOrderGroup).elements)
}

/**
 * Check if a region is in the reading order
 */
function isRegionInReadingOrder(readingOrder: ReadingOrder | undefined, regionId: string): boolean {
  if (!readingOrder) return false

  function search(node: ReadingOrderNode): boolean {
    if (isGroup(node)) {
      return node.elements.some(child => search(child))
    }
    return (node as RegionRef).regionRef === regionId
  }

  return readingOrder.root.elements.some(element => search(element))
}

/**
 * Add a region to the reading order (append to root)
 */
function addToReadingOrder(readingOrder: ReadingOrder, regionId: string): ReadingOrder {
  const newRef: RegionRef = {
    kind: 'RegionRef',
    id: `ro_${regionId}_${Date.now()}`,
    regionRef: regionId
  }

  return {
    root: {
      ...readingOrder.root,
      elements: [...readingOrder.root.elements, newRef]
    }
  }
}

/**
 * Remove a region from the reading order (recursively searches all groups)
 */
function removeFromReadingOrder(readingOrder: ReadingOrder, regionId: string): ReadingOrder {
  function filterNode(node: ReadingOrderNode): ReadingOrderNode | null {
    if (isGroup(node)) {
      const filteredElements = node.elements
        .map(child => filterNode(child))
        .filter((child): child is ReadingOrderNode => child !== null)

      return {
        ...node,
        elements: filteredElements
      }
    }

    return (node as RegionRef).regionRef === regionId ? null : node
  }

  const filteredElements = readingOrder.root.elements
    .map(element => filterNode(element))
    .filter((element): element is ReadingOrderNode => element !== null)

  return {
    root: {
      ...readingOrder.root,
      elements: filteredElements
    }
  }
}

/**
 * Build submenu items for changing region type.
 * Creates nested submenus for region kinds that have subtypes.
 */
function buildRegionTypeSubmenu(currentKind?: RegionKind): ContextMenuItem[] {
  const items: ContextMenuItem[] = []

  for (const kind of ALL_REGION_KINDS) {
    const isCurrent = kind === currentKind
    const displayName = getRegionKindDisplayName(kind)
    const icon = getRegionKindIcon(kind)

    let submenu: ContextMenuItem[] | undefined

    if (kind === 'TextRegion') {
      submenu = ALL_TEXT_REGION_SUBTYPES.map(subtype => ({
        id: `region-type-${kind}-${subtype}`,
        label: formatSubtypeLabel(subtype),
        icon: 'i-lucide-type'
      }))
    } else if (kind === 'GraphicRegion') {
      submenu = ALL_GRAPHIC_REGION_SUBTYPES.map(subtype => ({
        id: `region-type-${kind}-${subtype}`,
        label: formatSubtypeLabel(subtype),
        icon: 'i-lucide-image'
      }))
    } else if (kind === 'ChartRegion') {
      submenu = ALL_CHART_REGION_SUBTYPES.map(subtype => ({
        id: `region-type-${kind}-${subtype}`,
        label: formatSubtypeLabel(subtype),
        icon: 'i-lucide-bar-chart'
      }))
    }

    items.push({
      id: `region-type-${kind}`,
      label: displayName + (isCurrent ? ' ✓' : ''),
      icon,
      submenu
    })
  }

  return items
}

function isLabelMatchCurrent(label: LabelDefinition, currentKind?: RegionKind, currentSubtype?: string, currentCustom?: string): boolean {
  if (!currentKind) return false
  return Boolean(findRegionLabelDefinitionForRegion([label], {
    regionKind: currentKind,
    regionSubtype: currentSubtype,
    regionCustom: currentCustom
  }))
}

function buildLabelSetSubmenu(labels: LabelDefinition[], currentKind?: RegionKind, currentSubtype?: string, currentCustom?: string): ContextMenuItem[] {
  const ungrouped: ContextMenuItem[] = []
  const grouped = new Map<string, ContextMenuItem[]>()

  for (const label of labels) {
    const isCurrent = isLabelMatchCurrent(label, currentKind, currentSubtype, currentCustom)
    const item: ContextMenuItem = {
      id: `label-set-${label.id}`,
      label: label.name + (isCurrent ? ' ✓' : ''),
      color: label.color,
      labelDefinition: label
    }

    if (label.group) {
      if (!grouped.has(label.group)) grouped.set(label.group, [])
      grouped.get(label.group)!.push(item)
    } else {
      ungrouped.push(item)
    }
  }

  const groupedItems = Array.from(grouped.entries()).map(([group, items]) => ({
    id: `label-group-${group}`,
    label: group,
    submenu: items
  }))

  return [...groupedItems, ...ungrouped]
}

/**
 * Format a subtype label for display (e.g., "page-number" → "Page Number")
 */
function formatSubtypeLabel(subtype: string): string {
  return subtype
    .split('-')
    .map(word => word.charAt(0).toUpperCase() + word.slice(1))
    .join(' ')
}

function unique(ids: string[]): string[] {
  return Array.from(new Set(ids.filter(Boolean)))
}

function formatElementCount(count: number, singular: string, plural = `${singular}s`): string {
  return `${count} ${count === 1 ? singular : plural}`
}

function getCommonRegionState(regions: RenderablePolygon[]): { kind?: RegionKind, subtype?: string, custom?: string } {
  const first = regions[0]
  if (!first) return {}

  const sameKind = regions.every(region => region.regionKind === first.regionKind)
  const sameSubtype = regions.every(region => region.regionSubtype === first.regionSubtype)
  const sameCustom = regions.every(region => region.regionCustom === first.regionCustom)

  return {
    kind: sameKind ? first.regionKind : undefined,
    subtype: sameSubtype ? first.regionSubtype : undefined,
    custom: sameCustom ? first.regionCustom : undefined
  }
}

function parseRegionTypeMenuItemId(itemId: string): { newKind: RegionKind, newSubtype?: string } | null {
  if (!itemId.startsWith('region-type-')) return null

  const parts = itemId.replace('region-type-', '').split('-')
  const kindParts: string[] = []
  const subtypeParts: string[] = []
  let foundRegion = false

  for (const part of parts) {
    if (!foundRegion) {
      kindParts.push(part)
      if (part === 'Region' || part.endsWith('Region')) {
        foundRegion = true
      }
    } else {
      subtypeParts.push(part)
    }
  }

  if (kindParts.length === 0) return null

  return {
    newKind: kindParts.join('') as RegionKind,
    newSubtype: subtypeParts.length > 0 ? subtypeParts.join('-') : undefined
  }
}

/**
 * Composable for managing editor commands and context menus.
 * Handles command execution, undo/redo, and context menu interactions.
 */
export function useEditorCommand(
  commander: Commander,
  canvasId: string,
  polygons: RenderablePolygon[],
  polylines: RenderablePolyline[],
  clearHoverAndSelectionCallback: () => void,
  selectedPolygonIds: Ref<string[]> = ref([]),
  selectedPolylineIds: Ref<string[]> = ref([]),
  openMergeSettingsSlideover?: (kinds: RegionKind[]) => Promise<MergeSettings | null>
) {
  const editorStore = useEditorStore()
  const dialogs = useOverlayDialogs()

  const contextMenuVisible = ref(false)
  const contextMenuX = ref(0)
  const contextMenuY = ref(0)
  const contextMenuTarget = ref<ContextMenuTarget | null>(null)
  const contextMenuItems = ref<ContextMenuItem[]>()

  const pendingBufferPolygon = ref<RenderablePolygon | null>(null)

  const pendingPropertiesTarget = ref<ContextMenuTarget | null>(null)

  /**
   * Apply buffer to pending polygon
   */
  function applyBuffer(distance: number): void {
    if (!pendingBufferPolygon.value) return

    const polygon = pendingBufferPolygon.value
    const elementType = toPolygonElementType(polygon.type)
    const session = getEditorSession(canvasId)
    const commandCtx: CommandContext | undefined = session ? { canvasId, session } : undefined

    commander.execute(new BufferPolygonCommand({ elementId: polygon.id, elementType, distance }), commandCtx)
    pendingBufferPolygon.value = null
  }

  /**
   * Cancel pending buffer operation
   */
  function cancelBuffer(): void {
    pendingBufferPolygon.value = null
  }

  const pendingTableGrid = ref<PendingTableGrid | null>(null)

  function findSessionRegion(regionId: string): Region | undefined {
    const regions = getEditorSession(canvasId)?.document.value?.page?.regions
    return regions ? findRegionRecursive(regions, regionId)?.region : undefined
  }

  function tableCellCount(regionId: string): number {
    const region = findSessionRegion(regionId)
    return region?.kind === 'TableRegion' ? readTableCells(region).length : 0
  }

  function openTableGrid(regionId: string, polygon?: RenderablePolygon): void {
    const region = findSessionRegion(regionId)
    const target = polygon ?? polygons.find(p => p.id === regionId)
    if (!region || !target || tableCellCount(regionId) > 0) return
    pendingTableGrid.value = {
      polygon: target,
      textLineCount: isTextRegion(region) ? region.textLines?.length ?? 0 : 0
    }
  }

  function openTableGridForNewTable(regionId: string): void {
    if (findSessionRegion(regionId)?.kind === 'TableRegion') openTableGrid(regionId)
  }

  function showTableError(title: string, error: unknown): void {
    useToast().add({
      title,
      description: error instanceof Error ? error.message : undefined,
      color: 'error'
    })
  }

  function applyTableGrid(options: TableGridOptions): void {
    const pending = pendingTableGrid.value
    if (!pending) return
    pendingTableGrid.value = null
    try {
      commander.execute(new CreateTableGridCommand({ regionId: pending.polygon.id, ...options }), getCommandContext())
    } catch (error) {
      showTableError('Could not create table grid', error)
    }
  }

  function cancelTableGrid(): void {
    pendingTableGrid.value = null
  }

  function canBuildTableFromSelection(polygonsInSelection: RenderablePolygon[]): boolean {
    if (polygonsInSelection.length < 2) return false
    if (polygonsInSelection.some(p => p.type !== PolygonType.REGION || p.regionKind === 'TableRegion')) return false
    return new Set(polygonsInSelection.map(p => p.parentId ?? null)).size === 1
  }

  function buildTableFromSelection(selection: ContextMenuSelection): void {
    try {
      const result = commander.execute(new BuildTableFromRegionsCommand({ regionIds: selection.polygonIds }), getCommandContext())
      if (result) {
        clearSelectionRefs()
        clearHoverAndSelectionCallback()
      }
    } catch (error) {
      showTableError('Could not build table', error)
    }
  }

  const tableMenuOperations = new Map<string, { tableId: string, operation: TableOperation }>()

  function tableOperationItem(tableId: string, operation: TableOperation, label: string, icon: string, danger = false): ContextMenuItem {
    const id = `table-op-${tableMenuOperations.size}`
    tableMenuOperations.set(id, { tableId, operation })
    const table = findSessionRegion(tableId)
    const disabled = !table || !canApplyTableOperation(buildTableModel(table), operation)
    return { id, label, icon, disabled, danger }
  }

  function tableCellMenuItems(polygon: RenderablePolygon): ContextMenuItem[] {
    const cell = polygon.tableCell
    if (!cell) return []
    const table = findSessionRegion(cell.tableId)
    if (!table || !buildTableModel(table).grid) return []
    const { tableId, row, col } = cell
    const lastRow = row + cell.rowSpan - 1
    const lastCol = col + cell.colSpan - 1
    const submenu = [
      tableOperationItem(tableId, { kind: 'split-row', row }, 'Split Row', 'i-lucide-between-horizontal-start'),
      tableOperationItem(tableId, { kind: 'split-column', col }, 'Split Column', 'i-lucide-between-vertical-start'),
      tableOperationItem(tableId, { kind: 'merge-row-with-next', row: lastRow }, 'Merge Row with Next', 'i-lucide-fold-vertical'),
      tableOperationItem(tableId, { kind: 'merge-column-with-next', col: lastCol }, 'Merge Column with Next', 'i-lucide-fold-horizontal'),
      ...(cell.rowSpan > 1 || cell.colSpan > 1
        ? [tableOperationItem(tableId, { kind: 'split-cell', cellId: polygon.id }, 'Split Cell', 'i-lucide-grid-2x2')]
        : []),
      tableOperationItem(tableId, { kind: 'set-header-row', row, header: !cell.header }, cell.header ? 'Unmark Header Row' : 'Mark as Header Row', 'i-lucide-heading'),
      tableOperationItem(tableId, { kind: 'delete-row', row }, 'Delete Row', 'i-lucide-trash-2', true),
      tableOperationItem(tableId, { kind: 'delete-column', col }, 'Delete Column', 'i-lucide-trash-2', true),
      ...tableActionItems(tableId)
    ]
    return [{ id: 'table-cell', label: 'Table', icon: 'i-lucide-table', submenu }]
  }

  function selectionTableMenuItems(selected: RenderablePolygon[]): ContextMenuItem[] {
    const tableIds = new Set(selected.map(p => p.tableCell?.tableId))
    const [tableId] = tableIds
    if (selected.length < 2 || tableIds.size !== 1 || !tableId) return []
    return [tableOperationItem(tableId, { kind: 'merge-cells', cellIds: selected.map(p => p.id) }, 'Merge Cells', 'i-lucide-merge')]
  }

  function runTableOperation(tableId: string, operation: TableOperation): void {
    const table = findSessionRegion(tableId)
    if (!table) return
    const removed = new Set(cellsRemovedBy(buildTableModel(table), operation))
    const lineCount = (table.regions ?? [])
      .filter(child => removed.has(child.id))
      .reduce((sum, child) => sum + (isTextRegion(child) ? child.textLines?.length ?? 0 : 0), 0)
    const command = new TableStructureCommand({ tableId, operation })
    try {
      commander.execute(command, getCommandContext())
      if (operation.kind === 'merge-cells') clearSelectionRefs()
    } catch (error) {
      showTableError('Could not change the table', error)
      return
    }
    if (lineCount > 0) {
      showEditorDeleteUndoToast({
        title: operation.kind === 'delete-row' ? 'Deleted table row' : 'Deleted table column',
        description: `Removed ${formatElementCount(removed.size, 'cell')} with ${formatElementCount(lineCount, 'text line')}.`,
        commander,
        command,
        canvasId
      })
    }
  }

  function generateTableReadingOrder(tableId: string, direction: TableReadingDirection): void {
    const session = getEditorSession(canvasId)
    const table = findSessionRegion(tableId)
    if (!session?.document.value?.page || !table) return
    commander.execute(new UpdateReadingOrderCommand({
      readingOrder: withTableReadingOrder(session.document.value.page.readingOrder, buildTableModel(table), direction)
    }), { canvasId, session })
  }

  function exportTable(tableId: string, format: TableExportFormat): void {
    const table = findSessionRegion(tableId)
    if (!table) return
    const model = buildTableModel(table)
    const gtIndex = editorStore.projectTextDefaultGtIndex ?? 0
    const recognitionIndices = editorStore.projectTextDefaultRecognitionIndices ?? [1]
    const texts = new Map((table.regions ?? []).map(cell => [cell.id, isTextRegion(cell)
      ? (cell.textLines ?? [])
          .map(line => resolveFullTextLineValue(line.textContentVariants as TextContentVariantData[] | undefined, gtIndex, recognitionIndices).text)
          .join('\n')
      : '']))
    const content = format === 'csv' ? `\uFEFF${tableToCsv(model, texts)}` : tableToHtml(model, texts, `Table ${tableId}`)
    const url = URL.createObjectURL(new Blob([content], { type: format === 'csv' ? 'text/csv;charset=utf-8' : 'text/html;charset=utf-8' }))
    const link = document.createElement('a')
    link.href = url
    link.download = `${tableId}.${format}`
    link.click()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  }

  function assignTextLinesToCells(tableId: string): void {
    const { moved } = commander.execute(new AssignTextLinesToCellsCommand({ tableId }), getCommandContext())
    useToast().add({
      title: moved > 0
        ? `Moved ${moved} text line${moved === 1 ? '' : 's'} into table cells`
        : 'All text lines are already in their cells',
      color: moved > 0 ? 'success' : 'neutral'
    })
  }

  function closeProperties(): void {
    pendingPropertiesTarget.value = null
  }

  function isRegionInCurrentReadingOrder(regionId: string): boolean {
    const session = getEditorSession(canvasId)
    const readingOrder = session?.document.value?.page?.readingOrder
    return isRegionInReadingOrder(readingOrder, regionId)
  }

  function toggleReadingOrder(regionId: string): void {
    const session = getEditorSession(canvasId)
    if (!session?.document.value?.page) return

    const page = session.document.value.page
    if (!page.readingOrder) {
      page.readingOrder = {
        root: {
          kind: 'OrderedGroup',
          id: 'ro_root',
          elements: []
        }
      }
    }

    const inReadingOrder = isRegionInReadingOrder(page.readingOrder, regionId)
    const nextReadingOrder = inReadingOrder
      ? removeFromReadingOrder(page.readingOrder, regionId)
      : addToReadingOrder(page.readingOrder, regionId)

    const commandCtx: CommandContext = { canvasId, session }
    commander.execute(new UpdateReadingOrderCommand({
      readingOrder: nextReadingOrder
    }), commandCtx)
  }

  function duplicatePolygon(polygonId: string): void {
    const polygon = polygons.find(p => p.id === polygonId)
    if (!polygon) return
    const session = getEditorSession(canvasId)
    const commandCtx: CommandContext | undefined = session ? { canvasId, session } : undefined
    commander.execute(new DuplicateElementCommand({
      elementId: polygon.id,
      elementType: 'polygon',
      parentId: polygon.parentId
    }), commandCtx)
  }

  function duplicatePolyline(polylineId: string): void {
    const polyline = polylines.find(p => p.id === polylineId)
    if (!polyline) return
    const session = getEditorSession(canvasId)
    const commandCtx: CommandContext | undefined = session ? { canvasId, session } : undefined
    commander.execute(new DuplicateElementCommand({
      elementId: polyline.id,
      elementType: 'polyline',
      parentId: polyline.parentId
    }), commandCtx)
  }

  function toReparentMenuItem(p: RenderablePolygon): ContextMenuItem {
    return {
      id: `reparent-to-${p.id}`,
      label: p.label && p.label !== p.id ? `${p.label} (${p.id})` : p.id,
      icon: p.regionKind ? getRegionKindIcon(p.regionKind) : REPARENT_PARENT_ICONS[p.type ?? ''] ?? 'i-lucide-square'
    }
  }

  function buildReparentSubmenu(rules: ReparentRules, elementIds: string[]): ContextMenuItem[] {
    const targetIds = rules.targetIdsFor(elementIds)
    return polygons
      .filter(p => targetIds.has(p.id))
      .map(toReparentMenuItem)
  }

  function movesOneLevelUp(rules: ReparentRules, ids: string[]): ReparentMove[] {
    const topmostIds = new Set(rules.withoutDescendants(ids))
    return polygons
      .filter(p => topmostIds.has(p.id) && p.type === PolygonType.REGION)
      .flatMap((p) => {
        const newParentId = rules.parentIdOneLevelUp(p.id)
        return newParentId === undefined ? [] : [{ id: p.id, type: p.type, newParentId }]
      })
  }

  function movesInto(rules: ReparentRules, ids: string[], newParentId: string | null): ReparentMove[] {
    const movable = new Set(rules.movableInto(ids, newParentId))
    return polygons
      .filter(p => movable.has(p.id))
      .map(p => ({ id: p.id, type: p.type, newParentId }))
  }

  function buildHierarchyMenuItems(selected: RenderablePolygon[]): ContextMenuItem[] {
    const type = selected[0]?.type
    const labels = REPARENT_LABELS[type ?? '']
    if (!labels || selected.some(p => p.type !== type)) return []

    const ids = selected.map(p => p.id)
    const rules = createReparentRules(polygons)
    const targets = buildReparentSubmenu(rules, ids)
    const moveToParent: ContextMenuItem[] = targets.length > 0
      ? [{
          id: 'reparent',
          label: selected.length > 1
            ? `Move ${formatElementCount(selected.length, labels.childLabel)} to ${labels.parentLabel}`
            : `Move to ${labels.parentLabel}`,
          icon: 'i-lucide-move',
          submenu: targets
        }]
      : []
    if (type !== PolygonType.REGION) return moveToParent

    const submenu: ContextMenuItem[] = []
    if (selected.length === 1) {
      const containedCount = rules.containedSiblingRegionIds(ids[0]!).length
      if (containedCount > 0) {
        submenu.push({
          id: 'move-contained-inside',
          label: `Move ${formatElementCount(containedCount, 'Contained Region')} Inside`,
          icon: 'i-lucide-list-indent-increase'
        })
      }
      const childCount = rules.childRegionIdsMovableOut(ids[0]!).length
      if (childCount > 0) {
        submenu.push({
          id: 'move-children-out',
          label: `Move ${formatElementCount(childCount, 'Child Region')} Out`,
          icon: 'i-lucide-list-indent-decrease'
        })
      }
    }

    const outMoves = movesOneLevelUp(rules, ids)
    if (outMoves.length > 0) {
      submenu.push({ id: 'move-out-of-parent', label: 'Move Out of Parent', icon: 'i-lucide-corner-left-up' })
    }
    const topLevelMoves = movesInto(rules, ids, null)
    if (topLevelMoves.length > 0 && outMoves.some(move => move.newParentId !== null)) {
      submenu.push({ id: 'move-to-top-level', label: 'Move to Top Level', icon: 'i-lucide-arrow-up-to-line' })
    }
    submenu.push(...moveToParent)

    return submenu.length > 0
      ? [{ id: 'hierarchy', label: 'Hierarchy', icon: 'i-lucide-list-tree', submenu }]
      : []
  }

  function executeMoves(moves: ReparentMove[], description: string): void {
    if (moves.length === 0) return
    commander.execute(createReparentCommand(moves, description), getCommandContext())
  }

  function runHierarchyAction(itemId: string, selected: RenderablePolygon[]): boolean {
    const ids = selected.map(p => p.id)
    const rules = createReparentRules(polygons)
    const firstId = ids[0]
    if (!firstId) return false

    if (itemId.startsWith('reparent-to-')) {
      const labels = REPARENT_LABELS[selected[0]!.type ?? '']
      const moves = movesInto(rules, ids, itemId.replace('reparent-to-', ''))
      executeMoves(moves, `Move ${formatElementCount(moves.length, labels?.childLabel ?? 'Element')} to ${labels?.parentLabel ?? 'parent'}`)
      return true
    }

    switch (itemId) {
      case 'move-contained-inside': {
        const moves = movesInto(rules, rules.containedSiblingRegionIds(firstId), firstId)
        executeMoves(moves, `Move ${formatElementCount(moves.length, 'contained region')} inside`)
        return true
      }
      case 'move-children-out': {
        const moves = movesOneLevelUp(rules, rules.childRegionIdsMovableOut(firstId))
        executeMoves(moves, `Move ${formatElementCount(moves.length, 'child region')} out`)
        return true
      }
      case 'move-out-of-parent': {
        const moves = movesOneLevelUp(rules, ids)
        executeMoves(moves, `Move ${formatElementCount(moves.length, 'region')} out of parent`)
        return true
      }
      case 'move-to-top-level': {
        const moves = movesInto(rules, ids, null)
        executeMoves(moves, `Move ${formatElementCount(moves.length, 'region')} to top level`)
        return true
      }
      default:
        return false
    }
  }

  function getPolygonSelectionContext(polygon: RenderablePolygon): ContextMenuSelection | null {
    const ids = unique(selectedPolygonIds.value)
    if (ids.length <= 1 || !ids.includes(polygon.id)) return null

    const selectedPolygons = polygons.filter(p => ids.includes(p.id))
    if (selectedPolygons.length <= 1) return null

    return {
      polygonIds: selectedPolygons.map(p => p.id),
      polylineIds: [],
      polygons: selectedPolygons,
      polylines: []
    }
  }

  function getPolylineSelectionContext(polyline: RenderablePolyline): ContextMenuSelection | null {
    const ids = unique(selectedPolylineIds.value)
    if (ids.length <= 1 || !ids.includes(polyline.id)) return null

    const selectedPolylines = polylines.filter(p => ids.includes(p.id))
    if (selectedPolylines.length <= 1) return null

    return {
      polygonIds: [],
      polylineIds: selectedPolylines.map(p => p.id),
      polygons: [],
      polylines: selectedPolylines
    }
  }

  function getCurrentPageId(): string | null {
    return editorStore.canvases[canvasId]?.pageId ?? null
  }

  function dispatchActionTargetPicked(payload: { targetSelection: ActionTargetSelection, targetSummary: string }): void {
    window.dispatchEvent(new CustomEvent('larex:editor-action-target', { detail: payload }))
  }

  function getActionTargetForPolygon(polygon: RenderablePolygon): { targetSelection: ActionTargetSelection, targetSummary: string } | null {
    const pageId = getCurrentPageId()
    if (!pageId) return null

    if (polygon.type === PolygonType.TEXTLINE) {
      return {
        targetSelection: {
          type: 'TEXT_LINE',
          pages: [{ pageId, regionIds: [], textLineIds: [polygon.id] }]
        },
        targetSummary: `Textline ${polygon.label || polygon.id}`
      }
    }

    return {
      targetSelection: {
        type: 'REGION',
        pages: [{ pageId, regionIds: [polygon.id], textLineIds: [] }]
      },
      targetSummary: `${resolveRegionLabelDisplayName(editorStore.labelSet?.labels, polygon, polygon.label || polygon.regionKind || 'Region') ?? 'Region'} ${polygon.id}`
    }
  }

  function getActionTargetForSelection(selection: ContextMenuSelection): { targetSelection: ActionTargetSelection, targetSummary: string } | null {
    const pageId = getCurrentPageId()
    if (!pageId || selection.polylineIds.length > 0 || selection.polygonIds.length === 0) return null

    const polygonTypes = new Set(selection.polygons.map(p => p.type))
    if (polygonTypes.size !== 1) return null

    const [polygonType] = Array.from(polygonTypes)
    if (polygonType === PolygonType.TEXTLINE) {
      return {
        targetSelection: {
          type: 'TEXT_LINE',
          pages: [{ pageId, regionIds: [], textLineIds: selection.polygonIds }]
        },
        targetSummary: `${selection.polygonIds.length} ${selection.polygonIds.length === 1 ? 'textline' : 'textlines'}`
      }
    }

    if (polygonType === PolygonType.REGION) {
      return {
        targetSelection: {
          type: 'REGION',
          pages: [{ pageId, regionIds: selection.polygonIds, textLineIds: [] }]
        },
        targetSummary: `${selection.polygonIds.length} ${selection.polygonIds.length === 1 ? 'region' : 'regions'}`
      }
    }

    return null
  }

  function getActionTargetForPage(): { targetSelection: ActionTargetSelection, targetSummary: string } | null {
    const pageId = getCurrentPageId()
    if (!pageId) return null

    return {
      targetSelection: {
        type: 'PAGE',
        pages: [{ pageId, regionIds: [], textLineIds: [] }]
      },
      targetSummary: 'Current page'
    }
  }

  function runActionForContextMenuTarget(target: ContextMenuTarget): void {
    const payload = target.type === 'selection'
      ? (target.selection ? getActionTargetForSelection(target.selection) : null)
      : target.type === 'polygon'
        ? getActionTargetForPolygon(target.element as RenderablePolygon)
        : target.type === 'page'
          ? getActionTargetForPage()
          : null

    if (!payload) return
    dispatchActionTargetPicked(payload)
  }

  function showContextMenuForSelection(event: MouseEvent, clickedElement: RenderablePolygon | RenderablePolyline, selection: ContextMenuSelection): void {
    const polygonCount = selection.polygonIds.length
    const polylineCount = selection.polylineIds.length
    const totalCount = polygonCount + polylineCount
    const selectedPolygons = selection.polygons
    const polygonTypes = new Set(selectedPolygons.map(p => p.type))
    const allRegions = polygonCount > 1 && polygonTypes.size === 1 && selectedPolygons[0]?.type === PolygonType.REGION

    contextMenuTarget.value = {
      type: 'selection',
      element: clickedElement,
      selection
    }
    contextMenuX.value = event.clientX
    contextMenuY.value = event.clientY

    const menuItems: ContextMenuItem[] = []
    tableMenuOperations.clear()

    if (allRegions) {
      const { kind, subtype, custom } = getCommonRegionState(selectedPolygons)
      const labelSet = editorStore.labelSet
      const regionTypeSubmenu = labelSet && labelSet.labels.length > 0
        ? buildLabelSetSubmenu(labelSet.labels, kind, subtype, custom)
        : buildRegionTypeSubmenu(kind)
      menuItems.push({
        id: 'change-region-type',
        label: `Change Type for ${formatElementCount(polygonCount, 'Region')}`,
        icon: 'i-lucide-replace',
        submenu: regionTypeSubmenu
      })

      menuItems.push(...selectionTableMenuItems(selectedPolygons))

      if (canBuildTableFromSelection(selectedPolygons)) {
        menuItems.push({
          id: 'build-table-from-selection',
          label: 'Build Table from Selection',
          icon: 'i-lucide-table'
        })
      }

      const session = getEditorSession(canvasId)
      const readingOrder = session?.document.value?.page?.readingOrder
      const selectedRegionIds = selectedPolygons.map(p => p.id)
      if (selectedRegionIds.some(id => !isRegionInReadingOrder(readingOrder, id))) {
        menuItems.push({
          id: 'add-selection-to-reading-order',
          label: 'Add Selection to Reading Order',
          icon: 'i-lucide-book-plus'
        })
      }
      if (selectedRegionIds.some(id => isRegionInReadingOrder(readingOrder, id))) {
        menuItems.push({
          id: 'remove-selection-from-reading-order',
          label: 'Remove Selection from Reading Order',
          icon: 'i-lucide-book-open'
        })
      }
    }

    if (polygonCount > 1) menuItems.push(...buildHierarchyMenuItems(selectedPolygons))

    if (getActionTargetForSelection(selection)) {
      menuItems.push({
        id: 'run-action',
        label: 'Run Action',
        icon: 'i-lucide-wand-sparkles'
      })
    }

    const mergeState = canMergeSelection(selection.polygonIds, selection.polylineIds)
    if (mergeState.canMerge && mergeState.elementType) {
      menuItems.push({
        id: 'merge-selection',
        label: `Merge ${formatElementCount(polygonCount, POLYGON_ELEMENT_LABELS[mergeState.elementType])}`,
        icon: 'i-lucide-merge'
      })
    }

    if (polygonCount > 1 && polylineCount === 0) {
      menuItems.push({
        id: 'shape-tools',
        label: 'Shape Tools',
        icon: 'i-lucide-shapes',
        submenu: [
          { id: 'constrain-selection-to-parent', label: 'Constrain to Parent', icon: 'i-lucide-crop', disabled: !selection.polygons.some(p => p.parentId) },
          { id: 'simplify-selection', label: 'Simplify Selection', icon: 'i-lucide-minimize-2' },
          { id: 'convex-hull-selection', label: 'Convex Hull Selection', icon: 'i-lucide-octagon' },
          { id: 'fit-selection-to-bbox', label: 'Bounding Box', icon: 'i-lucide-square' }
        ]
      })
    }

    if (!selectedPolygons.some(p => isPageFrameType(p.type))) {
      menuItems.push({
        id: 'duplicate-selection',
        label: `Duplicate ${formatElementCount(totalCount, 'Element')}`,
        icon: 'i-lucide-copy'
      })
    }

    menuItems.push(
      {
        id: 'delete-selection',
        label: `Delete ${formatElementCount(totalCount, 'Element')}`,
        icon: 'i-lucide-trash-2',
        danger: true
      }
    )

    contextMenuItems.value = menuItems
    contextMenuVisible.value = true
  }

  function tableMenuItems(polygon: RenderablePolygon): ContextMenuItem[] {
    if (polygon.regionKind !== 'TableRegion') {
      return polygon.tableCell ? [] : [{ id: 'convert-to-table', label: 'Convert to Table...', icon: 'i-lucide-table' }]
    }
    if (tableCellCount(polygon.id) === 0) {
      return [{ id: 'create-table-grid', label: 'Create Table Grid...', icon: 'i-lucide-grid-3x3' }]
    }
    return tableActionItems(polygon.id)
  }

  function tableActionItems(tableId: string): ContextMenuItem[] {
    const table = findSessionRegion(tableId)
    return [
      ...(table && validateTable(table).some(isRepairableTableIssue)
        ? [{ id: 'repair-table', label: 'Repair Table', icon: 'i-lucide-wrench' }]
        : []),
      ...(table && !table.grid?.rows?.length
        ? [{ id: 'create-grid-from-cells', label: 'Create Grid from Cells', icon: 'i-lucide-grid-3x3' }]
        : []),
      { id: 'assign-lines-to-cells', label: 'Assign Text Lines to Cells', icon: 'i-lucide-table-properties' },
      {
        id: 'table-reading-order',
        label: 'Generate Reading Order',
        icon: 'i-lucide-list-ordered',
        submenu: [
          { id: 'table-reading-order-rows', label: 'Row by Row', icon: 'i-lucide-arrow-right' },
          { id: 'table-reading-order-columns', label: 'Column by Column', icon: 'i-lucide-arrow-down' }
        ]
      },
      {
        id: 'table-export',
        label: 'Export Table',
        icon: 'i-lucide-download',
        submenu: [
          { id: 'table-export-csv', label: 'CSV', icon: 'i-lucide-file-spreadsheet' },
          { id: 'table-export-html', label: 'HTML', icon: 'i-lucide-file-code' }
        ]
      }
    ]
  }

  /**
   * Show context menu for a polygon at the given screen position
   */
  function showTableContextMenuForPolygon(event: MouseEvent, polygon: RenderablePolygon): void {
    tableMenuOperations.clear()
    const selection = getPolygonSelectionContext(polygon)
    const selectionItems = selection && polygon.tableCell ? selectionTableMenuItems(selection.polygons) : []
    contextMenuTarget.value = selection && selectionItems.length > 0
      ? { type: 'selection', element: polygon, selection }
      : { type: 'polygon', element: polygon }
    contextMenuX.value = event.clientX
    contextMenuY.value = event.clientY
    contextMenuItems.value = polygon.tableCell
      ? [...selectionItems, ...tableCellMenuItems(polygon).flatMap(item => item.submenu ?? [item])]
      : polygon.regionKind === 'TableRegion' ? tableMenuItems(polygon) : []
    contextMenuVisible.value = true
  }

  function commentMenuItem(polygon: RenderablePolygon): ContextMenuItem {
    return {
      id: 'edit-comment',
      label: polygon.comments?.trim() ? 'Edit comment' : 'Add comment',
      icon: 'i-lucide-message-square'
    }
  }

  function showContextMenuForPolygon(event: MouseEvent, polygon: RenderablePolygon): void {
    const selection = getPolygonSelectionContext(polygon)
    if (selection) {
      showContextMenuForSelection(event, polygon, selection)
      return
    }

    const isRegion = polygon.type === 'region'
    const isTextLine = polygon.type === 'textline'

    contextMenuTarget.value = {
      type: 'polygon',
      element: polygon
    }
    contextMenuX.value = event.clientX
    contextMenuY.value = event.clientY

    const menuItems: ContextMenuItem[] = []
    tableMenuOperations.clear()

    if (isRegion) {
      const labelSet = editorStore.labelSet
      const regionTypeSubmenu = labelSet && labelSet.labels.length > 0
        ? buildLabelSetSubmenu(labelSet.labels, polygon.regionKind, polygon.regionSubtype, polygon.regionCustom)
        : buildRegionTypeSubmenu(polygon.regionKind)
      menuItems.push({
        id: 'change-region-type',
        label: 'Change Type',
        icon: 'i-lucide-replace',
        submenu: regionTypeSubmenu
      })
      menuItems.push(commentMenuItem(polygon))
      menuItems.push(...tableMenuItems(polygon), ...tableCellMenuItems(polygon))
    } else if (polygon.type === 'textline' || polygon.type === 'word' || polygon.type === 'glyph') {
      menuItems.push(commentMenuItem(polygon))
    }

    const session = getEditorSession(canvasId)
    const readingOrder = session?.document.value?.page?.readingOrder
    const inReadingOrder = isRegionInReadingOrder(readingOrder, polygon.id)

    menuItems.push(...buildHierarchyMenuItems([polygon]))

    if (isRegion) {
      menuItems.push({
        id: inReadingOrder ? 'remove-from-reading-order' : 'add-to-reading-order',
        label: inReadingOrder ? 'Remove from Reading Order' : 'Add to Reading Order',
        icon: inReadingOrder ? 'i-lucide-book-open' : 'i-lucide-book-plus'
      })
    }

    if (isRegion || isTextLine) {
      menuItems.push({
        id: 'run-action',
        label: 'Run Action',
        icon: 'i-lucide-wand-sparkles'
      })
    }

    if (!isPageFrameType(polygon.type)) {
      menuItems.push({
        id: 'duplicate',
        label: 'Duplicate',
        icon: 'i-lucide-copy'
      })
    }

    menuItems.push(
      {
        id: 'shape-tools',
        label: 'Shape Tools',
        icon: 'i-lucide-shapes',
        submenu: [
          { id: 'constrain-to-parent', label: 'Constrain to Parent', icon: 'i-lucide-crop', disabled: !polygon.parentId },
          { id: 'simplify-polygon', label: 'Simplify', icon: 'i-lucide-minimize-2' },
          { id: 'convex-hull', label: 'Convex Hull', icon: 'i-lucide-octagon' },
          { id: 'fit-to-bbox', label: 'Bounding Box', icon: 'i-lucide-square' },
          { id: 'buffer-polygon', label: 'Expand / Shrink...', icon: 'i-lucide-move-diagonal' }
        ]
      },
      {
        id: 'delete',
        label: 'Delete',
        icon: 'i-lucide-trash-2',
        danger: true
      }
    )

    contextMenuItems.value = menuItems

    contextMenuVisible.value = true
  }

  /**
   * Show only the region type choices after a region has just been created.
   */
  function showRegionTypeMenuForPolygon(event: MouseEvent, polygon: RenderablePolygon): void {
    if (polygon.type !== PolygonType.REGION) return

    const labelSet = editorStore.labelSet
    contextMenuTarget.value = {
      type: 'polygon',
      element: polygon
    }
    contextMenuX.value = event.clientX
    contextMenuY.value = event.clientY
    contextMenuItems.value = labelSet && labelSet.labels.length > 0
      ? buildLabelSetSubmenu(labelSet.labels, polygon.regionKind, polygon.regionSubtype, polygon.regionCustom)
      : buildRegionTypeSubmenu(polygon.regionKind)
    contextMenuVisible.value = true
  }

  function showContextMenuForCanvas(event: MouseEvent): void {
    contextMenuTarget.value = {
      type: 'page',
      element: null
    }
    contextMenuX.value = event.clientX
    contextMenuY.value = event.clientY
    contextMenuItems.value = [
      {
        id: 'run-action',
        label: 'Run Action',
        icon: 'i-lucide-wand-sparkles'
      }
    ]
    contextMenuVisible.value = true
  }

  /**
   * Show context menu for a polyline at the given screen position
   */
  function showContextMenuForPolyline(event: MouseEvent, polyline: RenderablePolyline): void {
    const selection = getPolylineSelectionContext(polyline)
    if (selection) {
      showContextMenuForSelection(event, polyline, selection)
      return
    }

    contextMenuTarget.value = {
      type: 'polyline',
      element: polyline
    }
    contextMenuX.value = event.clientX
    contextMenuY.value = event.clientY
    contextMenuItems.value = [
      {
        id: 'duplicate',
        label: 'Duplicate',
        icon: 'i-lucide-copy'
      },
      {
        id: 'delete',
        label: 'Delete Baseline',
        icon: 'i-lucide-trash-2',
        danger: true
      }
    ]

    contextMenuVisible.value = true
  }

  /**
   * Close the context menu
   */
  function closeContextMenu(): void {
    contextMenuVisible.value = false
    contextMenuTarget.value = null
    contextMenuItems.value = []
  }

  function getCommandContext(): CommandContext | undefined {
    const session = getEditorSession(canvasId)
    return session ? { canvasId, session } : undefined
  }

  function clearSelectionRefs(): void {
    selectedPolygonIds.value = []
    selectedPolylineIds.value = []
  }

  async function confirmBulkRegionKindChange(commands: ChangeRegionKindCommand[], newKind: RegionKind): Promise<boolean> {
    const commandCtx = getCommandContext()
    const textLinesToRemove = commands.reduce((sum, command) => sum + command.wouldRemoveTextLines(commandCtx), 0)
    if (textLinesToRemove <= 0) return true

    return await dialogs.confirm({
      title: 'Change Type',
      message: `Converting to ${getRegionKindDisplayName(newKind)} will remove ${textLinesToRemove} text line${textLinesToRemove === 1 ? '' : 's'}. Continue?`,
      confirmLabel: 'Continue',
      cancelLabel: 'Cancel',
      confirmColor: 'warning'
    })
  }

  async function applyLabelDefinitionToSelection(selection: ContextMenuSelection, labelDefinition: LabelDefinition): Promise<void> {
    const mapping = labelDefinition.mapping?.pageXml
    const baseMapping = resolvePageXmlRegionMapping(mapping)
    if (!baseMapping) return
    const newKind = baseMapping.regionType as RegionKind

    const selectedRegions = selection.polygons.filter(p => p.type === PolygonType.REGION)
    if (selectedRegions.length === 0) return

    const commands = selectedRegions.map((polygon) => {
      const resolved = resolvePageXmlRegionLabel(labelDefinition, polygon.regionCustom)
      if (!resolved) throw new Error(`Label "${labelDefinition.name}" has no valid PAGE XML mapping.`)

      return new ChangeRegionKindCommand({
        regionId: polygon.id,
        newKind,
        newSubtype: resolved.type,
        updateCustom: true,
        newCustom: resolved.custom
      })
    })

    if (!(await confirmBulkRegionKindChange(commands, newKind))) return
    commander.execute(new CompoundCommand(commands, `Change type for ${selectedRegions.length} regions`), getCommandContext())
  }

  async function applyRegionTypeToSelection(selection: ContextMenuSelection, itemId: string): Promise<void> {
    const parsed = parseRegionTypeMenuItemId(itemId)
    if (!parsed) return

    const selectedRegions = selection.polygons.filter(p => p.type === PolygonType.REGION)
    if (selectedRegions.length === 0) return

    const commands = selectedRegions.map(polygon => new ChangeRegionKindCommand({
      regionId: polygon.id,
      newKind: parsed.newKind,
      newSubtype: parsed.newSubtype,
      updateCustom: true,
      newCustom: clearLarexRegionLabelMetadata(polygon.regionCustom)
    }))

    if (!(await confirmBulkRegionKindChange(commands, parsed.newKind))) return
    commander.execute(new CompoundCommand(commands, `Change type for ${selectedRegions.length} regions`), getCommandContext())
  }

  function deleteSelection(selection: ContextMenuSelection): void {
    const totalCount = selection.polygonIds.length + selection.polylineIds.length
    if (totalCount === 0) return

    const childParentIds = new Set(selection.polygonIds)
    const childCount = polygons.filter(p => p.parentId && childParentIds.has(p.parentId)).length
      + polylines.filter(p => p.parentId && childParentIds.has(p.parentId)).length

    clearHoverAndSelectionCallback()
    clearSelectionRefs()
    const deleteCommand = new DeleteSelectedElementsCommand({
      polygonIds: selection.polygonIds,
      polylineIds: selection.polylineIds
    })
    commander.execute(deleteCommand, getCommandContext())
    showEditorDeleteUndoToast({
      title: `Deleted ${formatElementCount(totalCount, 'element')}`,
      description: childCount > 0 ? `Also removed ${formatElementCount(childCount, 'child element')}.` : undefined,
      commander,
      command: deleteCommand,
      canvasId
    })
  }

  function duplicateSelection(selection: ContextMenuSelection): void {
    const commands = [
      ...selection.polygons.map(polygon => new DuplicateElementCommand({
        elementId: polygon.id,
        elementType: 'polygon' as const,
        parentId: polygon.parentId
      })),
      ...selection.polylines.map(polyline => new DuplicateElementCommand({
        elementId: polyline.id,
        elementType: 'polyline' as const,
        parentId: polyline.parentId
      }))
    ]

    if (commands.length === 0) return
    commander.execute(new CompoundCommand(commands, `Duplicate ${commands.length} selected elements`), getCommandContext())
  }

  function updateSelectionReadingOrder(selection: ContextMenuSelection, action: 'add' | 'remove'): void {
    const session = getEditorSession(canvasId)
    if (!session?.document.value?.page) return

    const page = session.document.value.page
    if (!page.readingOrder) {
      page.readingOrder = {
        root: {
          kind: 'OrderedGroup',
          id: 'ro_root',
          elements: []
        }
      }
    }

    const selectedRegionIds = selection.polygons
      .filter(p => p.type === PolygonType.REGION)
      .map(p => p.id)

    let nextReadingOrder = page.readingOrder
    for (const regionId of selectedRegionIds) {
      const inReadingOrder = isRegionInReadingOrder(nextReadingOrder, regionId)
      if (action === 'add' && !inReadingOrder) {
        nextReadingOrder = addToReadingOrder(nextReadingOrder, regionId)
      } else if (action === 'remove' && inReadingOrder) {
        nextReadingOrder = removeFromReadingOrder(nextReadingOrder, regionId)
      }
    }

    commander.execute(new UpdateReadingOrderCommand({
      readingOrder: nextReadingOrder
    }), { canvasId, session })
  }

  function constrainPolygonsToParent(ids: string[]): void {
    try {
      commander.execute(new ConstrainToParentCommand(ids), getCommandContext())
    } catch (error) {
      useToast().add({
        title: 'Could not constrain shapes to parent',
        description: error instanceof Error ? error.message : 'Check the polygon geometry and try again.',
        color: 'error'
      })
    }
  }

  function executePolygonSelectionShapeCommand(
    selection: ContextMenuSelection,
    factory: (polygon: RenderablePolygon) => SimplifyPolygonCommand | ConvexHullCommand | FitToBoundingBoxCommand,
    description: string
  ): void {
    if (selection.polygons.length === 0 || selection.polylineIds.length > 0) return
    const commands = selection.polygons.map(factory)
    commander.execute(new CompoundCommand(commands, description), getCommandContext())
  }

  async function mergeSelection(selection: ContextMenuSelection): Promise<void> {
    const result = await mergeSelected(selection.polygonIds, openMergeSettingsSlideover)
    if (result) clearSelectionRefs()
  }

  /**
   * Handle context menu item selection
   */
  function runTableAction(itemId: string, tableId: string, commandCtx: CommandContext | undefined): boolean {
    switch (itemId) {
      case 'create-grid-from-cells':
        try {
          commander.execute(new CreateGridFromCellsCommand({ tableId }), commandCtx)
        } catch (error) {
          showTableError('Could not create table grid', error)
        }
        return true
      case 'repair-table':
        try {
          showTableRepairResult(commander.execute(new RepairTableCommand({ tableId }), commandCtx)?.remaining.length ?? 0)
        } catch (error) {
          showTableError('Could not repair table', error)
        }
        return true
      case 'table-export-csv':
      case 'table-export-html':
        exportTable(tableId, itemId === 'table-export-csv' ? 'csv' : 'html')
        return true
      case 'table-reading-order-rows':
      case 'table-reading-order-columns':
        generateTableReadingOrder(tableId, itemId.endsWith('rows') ? 'rows' : 'columns')
        return true
      case 'assign-lines-to-cells':
        assignTextLinesToCells(tableId)
        return true
      default:
        return false
    }
  }

  async function handleContextMenuSelect(item: ContextMenuItem): Promise<void> {
    if (!contextMenuTarget.value) return

    const commandCtx = getCommandContext()

    const target = contextMenuTarget.value

    const tableOperation = tableMenuOperations.get(item.id)
    if (tableOperation) {
      runTableOperation(tableOperation.tableId, tableOperation.operation)
      return
    }

    const targetPolygon = target.element as RenderablePolygon | undefined
    const targetTableId = targetPolygon?.tableCell?.tableId
      ?? (targetPolygon?.regionKind === 'TableRegion' ? targetPolygon.id : undefined)
    if (targetTableId && runTableAction(item.id, targetTableId, commandCtx)) return

    if (target.type === 'selection' && target.selection) {
      const selection = target.selection

      if (item.labelDefinition) {
        await applyLabelDefinitionToSelection(selection, item.labelDefinition)
        return
      }

      if (item.id.startsWith('region-type-')) {
        await applyRegionTypeToSelection(selection, item.id)
        return
      }

      if (runHierarchyAction(item.id, selection.polygons)) return

      switch (item.id) {
        case 'run-action':
          runActionForContextMenuTarget(target)
          break
        case 'delete-selection':
          deleteSelection(selection)
          break
        case 'duplicate-selection':
          duplicateSelection(selection)
          break
        case 'merge-selection':
          await mergeSelection(selection)
          break
        case 'build-table-from-selection':
          buildTableFromSelection(selection)
          break
        case 'add-selection-to-reading-order':
          updateSelectionReadingOrder(selection, 'add')
          break
        case 'remove-selection-from-reading-order':
          updateSelectionReadingOrder(selection, 'remove')
          break
        case 'constrain-selection-to-parent':
          constrainPolygonsToParent(selection.polygonIds)
          break
        case 'simplify-selection':
          executePolygonSelectionShapeCommand(
            selection,
            (polygon) => {
              const elementType = toPolygonElementType(polygon.type)
              return new SimplifyPolygonCommand({ elementId: polygon.id, elementType })
            },
            `Simplify ${selection.polygons.length} selected polygons`
          )
          break
        case 'convex-hull-selection':
          executePolygonSelectionShapeCommand(
            selection,
            (polygon) => {
              const elementType = toPolygonElementType(polygon.type)
              return new ConvexHullCommand({ elementId: polygon.id, elementType })
            },
            `Convex hull for ${selection.polygons.length} selected polygons`
          )
          break
        case 'fit-selection-to-bbox':
          executePolygonSelectionShapeCommand(
            selection,
            (polygon) => {
              const elementType = toPolygonElementType(polygon.type)
              return new FitToBoundingBoxCommand({ elementId: polygon.id, elementType })
            },
            `Fit ${selection.polygons.length} selected polygons to bounding boxes`
          )
          break
      }
      return
    }

    if (item.labelDefinition && target.type === 'polygon') {
      const polygon = target.element as RenderablePolygon
      const resolved = resolvePageXmlRegionLabel(item.labelDefinition, polygon.regionCustom)
      if (!resolved) return
      const newKind = resolved.regionType as RegionKind

      const changeKindCommand = new ChangeRegionKindCommand({
        regionId: polygon.id,
        newKind,
        newSubtype: resolved.type,
        updateCustom: true,
        newCustom: resolved.custom
      })

      const textLinesToRemove = changeKindCommand.wouldRemoveTextLines(commandCtx)
      if (textLinesToRemove > 0) {
        const confirmed = await dialogs.confirm({
          title: 'Change Type',
          message: `Converting to ${getRegionKindDisplayName(newKind)} will remove ${textLinesToRemove} text line${textLinesToRemove === 1 ? '' : 's'}. Continue?`,
          confirmLabel: 'Continue',
          cancelLabel: 'Cancel',
          confirmColor: 'warning'
        })
        if (!confirmed) return
      }

      commander.execute(changeKindCommand, commandCtx)
      if (newKind === 'TableRegion' && polygon.regionKind !== 'TableRegion') openTableGrid(polygon.id, polygon)
      return
    }

    if (item.id.startsWith('region-type-')) {
      if (target.type === 'polygon') {
        const polygon = target.element as RenderablePolygon
        const parsed = parseRegionTypeMenuItemId(item.id)
        if (!parsed) return

        const changeKindCommand = new ChangeRegionKindCommand({
          regionId: polygon.id,
          newKind: parsed.newKind,
          newSubtype: parsed.newSubtype,
          updateCustom: true,
          newCustom: clearLarexRegionLabelMetadata(polygon.regionCustom)
        })

        const textLinesToRemove = changeKindCommand.wouldRemoveTextLines(commandCtx)
        if (textLinesToRemove > 0) {
          const confirmed = await dialogs.confirm({
            title: 'Change Type',
            message: `Converting to ${getRegionKindDisplayName(parsed.newKind)} will remove ${textLinesToRemove} text line${textLinesToRemove === 1 ? '' : 's'}. Continue?`,
            confirmLabel: 'Continue',
            cancelLabel: 'Cancel',
            confirmColor: 'warning'
          })
          if (!confirmed) return
        }

        commander.execute(changeKindCommand, commandCtx)
        if (parsed.newKind === 'TableRegion' && polygon.regionKind !== 'TableRegion') openTableGrid(polygon.id, polygon)
      }
      return
    }

    if (item.id.startsWith('label-')) {
      if (target.type === 'polygon') {
        const polygon = target.element as RenderablePolygon
        const labelName = item.label

        const changeLabelCommand = new ChangeRegionLabelCommand({
          regionId: polygon.id,
          newLabel: labelName
        })
        commander.execute(changeLabelCommand, commandCtx)
      }
      return
    }

    if (target.type === 'polygon' && runHierarchyAction(item.id, [target.element as RenderablePolygon])) return

    switch (item.id) {
      case 'run-action':
        runActionForContextMenuTarget(target)
        break
      case 'delete':
        if (target.type === 'polygon') {
          deletePolygon((target.element as RenderablePolygon).id)
        } else if (target.type === 'polyline') {
          deletePolyline((target.element as RenderablePolyline).id)
        }
        break
      case 'add-to-reading-order':
        if (target.type === 'polygon') {
          addPolygonToReadingOrder((target.element as RenderablePolygon).id)
        }
        break
      case 'remove-from-reading-order':
        if (target.type === 'polygon') {
          removePolygonFromReadingOrder((target.element as RenderablePolygon).id)
        }
        break
      case 'duplicate':
        if (target.type === 'polygon') {
          const polygon = target.element as RenderablePolygon
          const cmd = new DuplicateElementCommand({
            elementId: polygon.id,
            elementType: 'polygon',
            parentId: polygon.parentId
          })
          commander.execute(cmd, commandCtx)
        } else if (target.type === 'polyline') {
          const polyline = target.element as RenderablePolyline
          const cmd = new DuplicateElementCommand({
            elementId: polyline.id,
            elementType: 'polyline',
            parentId: polyline.parentId
          })
          commander.execute(cmd, commandCtx)
        }
        break
      case 'constrain-to-parent':
        if (target.type === 'polygon') constrainPolygonsToParent([target.element!.id])
        break
      case 'simplify-polygon':
        if (target.type === 'polygon') {
          const polygon = target.element as RenderablePolygon
          const elementType = toPolygonElementType(polygon.type)
          commander.execute(new SimplifyPolygonCommand({ elementId: polygon.id, elementType }), commandCtx)
        }
        break
      case 'convex-hull':
        if (target.type === 'polygon') {
          const polygon = target.element as RenderablePolygon
          const elementType = toPolygonElementType(polygon.type)
          commander.execute(new ConvexHullCommand({ elementId: polygon.id, elementType }), commandCtx)
        }
        break
      case 'fit-to-bbox':
        if (target.type === 'polygon') {
          const polygon = target.element as RenderablePolygon
          const elementType = toPolygonElementType(polygon.type)
          commander.execute(new FitToBoundingBoxCommand({ elementId: polygon.id, elementType }), commandCtx)
        }
        break
      case 'buffer-polygon':
        if (target.type === 'polygon') {
          pendingBufferPolygon.value = target.element as RenderablePolygon
        }
        break
      case 'convert-to-table':
      case 'create-table-grid':
        if (target.type === 'polygon') openTableGrid(target.element!.id, target.element as RenderablePolygon)
        break
    }
  }

  /**
   * Add a polygon to the reading order
   */
  function addPolygonToReadingOrder(polygonId: string): boolean {
    const session = getEditorSession(canvasId)
    if (!session?.document.value?.page) return false

    const page = session.document.value.page

    if (!page.readingOrder) {
      page.readingOrder = {
        root: {
          kind: 'OrderedGroup',
          id: 'ro_root',
          elements: []
        }
      }
    }

    if (isRegionInReadingOrder(page.readingOrder, polygonId)) {
      return false
    }

    const commandCtx: CommandContext = { canvasId, session }
    commander.execute(new UpdateReadingOrderCommand({
      readingOrder: addToReadingOrder(page.readingOrder, polygonId)
    }), commandCtx)

    log.debug('Added region to reading order:', polygonId)
    return true
  }

  /**
   * Remove a polygon from the reading order
   */
  function removePolygonFromReadingOrder(polygonId: string): void {
    const session = getEditorSession(canvasId)
    if (!session?.document.value?.page?.readingOrder) return

    const page = session.document.value.page
    if (!page.readingOrder) return

    const commandCtx: CommandContext = { canvasId, session }
    commander.execute(new UpdateReadingOrderCommand({
      readingOrder: removeFromReadingOrder(page.readingOrder, polygonId)
    }), commandCtx)

    log.debug('Removed region from reading order:', polygonId)
  }

  /**
   * Delete a polygon (with confirmation dialog)
   */
  function deletePolygon(polygonId: string): void {
    const polygon = polygons.find(p => p.id === polygonId)
    if (!polygon) return

    const hasPolygonChildren = polygons.some(p => p.parentId === polygonId)
    const hasPolylineChildren = polylines.some(p => p.parentId === polygonId)
    const hasChildren = hasPolygonChildren || hasPolylineChildren
    const displayLabel = polygon.type === PolygonType.REGION
      ? resolveRegionLabelDisplayName(editorStore.labelSet?.labels, polygon, polygon.label || polygon.id) ?? polygon.id
      : polygon.label || polygon.id
    const elementType = toPolygonElementType(polygon.type)
    const elementLabel = POLYGON_ELEMENT_LABELS[elementType]

    clearHoverAndSelectionCallback()

    const deleteCommand = new DeletePolygonCommand({ polygonId })
    commander.execute(deleteCommand, getCommandContext())
    showEditorDeleteUndoToast({
      title: `Deleted ${elementLabel.toLowerCase()} "${displayLabel}"`,
      description: hasChildren ? `Also removed its ${POLYGON_CHILD_DESCRIPTIONS[elementType]}.` : undefined,
      commander,
      command: deleteCommand,
      canvasId
    })
  }

  /**
   * Delete a polyline (with confirmation dialog)
   */
  function deletePolyline(polylineId: string): void {
    const polyline = polylines.find(p => p.id === polylineId)
    if (!polyline) return

    clearHoverAndSelectionCallback()

    const deleteCommand = new DeletePolylineCommand({ polylineId })
    commander.execute(deleteCommand, getCommandContext())
    showEditorDeleteUndoToast({
      title: `Deleted baseline "${polyline.label || polyline.id}"`,
      commander,
      command: deleteCommand,
      canvasId
    })
  }

  /**
   * Check if merge is possible (>1 same-type elements selected)
   */
  function canMergeSelection(selectedPolygonIds: string[], selectedPolylineIds: string[]): { canMerge: boolean, elementType: PolygonElementType | null } {
    if (selectedPolylineIds.length > 0) return { canMerge: false, elementType: null }
    if (selectedPolygonIds.length < 2) return { canMerge: false, elementType: null }

    const selectedPolygons = polygons.filter(p => selectedPolygonIds.includes(p.id))
    if (selectedPolygons.length < 2) return { canMerge: false, elementType: null }

    const types = new Set(selectedPolygons.map(p => p.type))
    if (types.size !== 1) return { canMerge: false, elementType: null }

    const type = selectedPolygons[0]?.type
    if (type === PolygonType.REGION || type === PolygonType.TEXTLINE || type === PolygonType.WORD || type === PolygonType.GLYPH) {
      return { canMerge: true, elementType: type }
    }

    return { canMerge: false, elementType: null }
  }

  /**
   * Get unique region kinds from selected polygons
   */
  function getSelectedRegionKinds(selectedPolygonIds: string[]): RegionKind[] {
    const selectedPolygons = polygons.filter(p => selectedPolygonIds.includes(p.id) && p.type === PolygonType.REGION)
    const kinds = new Set(selectedPolygons.map(p => p.regionKind).filter((k): k is RegionKind => !!k))
    return Array.from(kinds)
  }

  /**
   * Merge selected elements
   */
  async function mergeSelected(
    selectedPolygonIds: string[],
    mergeSettingsCallback?: (kinds: RegionKind[]) => Promise<MergeSettings | null>
  ): Promise<{ id: string } | undefined> {
    const { canMerge, elementType } = canMergeSelection(selectedPolygonIds, [])
    if (!canMerge || !elementType) return undefined

    const session = getEditorSession(canvasId)
    const commandCtx: CommandContext | undefined = session ? { canvasId, session } : undefined

    let targetKind: RegionKind | undefined
    let mergeChildren = true

    if (elementType === 'region') {
      const kinds = getSelectedRegionKinds(selectedPolygonIds)
      if (kinds.length > 1) {
        if (mergeSettingsCallback) {
          const settings = await mergeSettingsCallback(kinds)
          if (!settings) return undefined // User cancelled
          targetKind = settings.targetKind
          mergeChildren = settings.mergeChildren
        } else {
          targetKind = kinds[0]
        }
      } else {
        targetKind = kinds[0]
      }
    }

    const command = new MergeElementsCommand({
      elementIds: selectedPolygonIds,
      elementType,
      targetKind,
      mergeChildren
    })

    clearHoverAndSelectionCallback()
    return commander.execute(command, commandCtx)
  }

  return {
    contextMenuVisible,
    contextMenuX,
    contextMenuY,
    contextMenuTarget,
    contextMenuItems,

    pendingBufferPolygon,
    applyBuffer,
    cancelBuffer,

    pendingTableGrid,
    openTableGrid,
    openTableGridForNewTable,
    applyTableGrid,
    cancelTableGrid,

    pendingPropertiesTarget,
    closeProperties,
    isRegionInCurrentReadingOrder,
    toggleReadingOrder,
    addPolygonToReadingOrder,
    duplicatePolygon,
    duplicatePolyline,

    showContextMenuForPolygon,
    showTableContextMenuForPolygon,
    showRegionTypeMenuForPolygon,
    showContextMenuForPolyline,
    showContextMenuForCanvas,
    closeContextMenu,
    handleContextMenuSelect,
    deletePolygon,
    deletePolyline,
    canMergeSelection,
    getSelectedRegionKinds,
    mergeSelected
  }
}
