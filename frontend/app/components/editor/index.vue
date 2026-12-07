<script setup lang="ts">
import type { WatchStopHandle } from 'vue'
import { LazyEditorCommentsLabelsOverlay, LazyEditorElementLabelsOverlay, LazyEditorReadingOrderNumbersOverlay, LazyEditorRelationsLabelsOverlay, LazyEditorSlideoverLabelConflicts, LazyEditorSlideoverMergeSettings } from '#components'
import { getVisiblePolygonAtPoint, triangulatePolygon } from '@/utils/editor/hit-detection'
import { clipToWorldCoords, getWorldCoordsFromEvent, imageToWorld, pixelsToWorld, worldToClipCoords } from '@/utils/editor/coordinates'
import { getPagePanelId, parseCanvasId } from '@/stores/editor/editor.keys'
import { useEditorCollaboration } from '@/composables/editor/use-editor-collaboration'
import { useEditorCanvasCollaborationDisplay } from '@/composables/editor/use-editor-canvas-collaboration-display'
import { useEditorFollowMode } from '@/composables/editor/use-editor-follow-mode'
import { useEditorSelectionSync } from '@/composables/editor/use-editor-selection-sync'
import { CORRECTION_FONT_MAX, CORRECTION_FONT_MIN, useCanvasTextCorrection } from '@/composables/editor/use-canvas-text-correction'
import type { ContextMenuItem as EditorContextMenuItem, TableGridOptions } from '@/composables/editor/use-editor-command'
import { normalizeRelation } from '@/utils/editor/relations'
import { getEditorSession, useEditorSession, usePageVisibilityState } from '@/session/editor/editor-session'
import { useRelationsVisualization } from '@/composables/editor/use-relations-visualization'
import { useMoveInteraction } from '@/composables/editor/use-move-interaction'
import { useEditorCanvasInteractionBlocker } from '@/composables/editor/use-canvas-interaction-blocker'
import { CreateRelationCommand, UpdateRelationCommand, UpdateRegionCommentCommand, UpdateTextlineCommentCommand } from '@/commands'
import { PolygonType, type PcGts, type RegionKind, type Relation } from '@/models/editor'
import type { MergeSettings } from '@/components/editor/slideover/merge-settings.vue'
import type { ActionProcessingRenderTarget, CommentOverlayLabel, ElementOverlayLabel, RenderablePolygon, RenderablePolyline } from '@/types/editor/rendering'
import type { ActionTargetSelection } from '@/types/action'
import type { CanvasContextMenuItem, SelectionFocusMode, SelectionFocusOptions } from '@/types/editor/canvas-controls'
import { getViewModePolygonType, visibilityService } from '@/services/editor/visibility-service'
import {
  isCollaborationCanvasViewMode,
  normalizeCollaborationViewport,
  resolveCollaborationSelection,
  sameCollaborationViewport
} from '@/utils/editor/collaboration-view-sync'
import { isTextlinePolygonType } from '@/utils/editor/textline-navigation'
import { findRegionLabelConflicts } from '@/utils/editor/region-label-conflicts'
import { WORLD_COORD_THRESHOLD } from '@/utils/editor/editor-constants'
import { createPolygonElementLabel, createPolylineElementLabel } from '@/utils/editor/element-labels'
import { isTypingTarget } from '@/utils/editor/keyboard-shortcut-target'
import { isPageFrameId } from '@/utils/editor/page-frame'
import { resolveRegionLabelDisplayName } from '@/utils/editor/page-label-mapping'
import { findGlyphRecursive, findRegionRecursive, findTextLineRecursive, findWordRecursive } from '@/utils/editor/pcgts-editor-primitives'
import { reconcileShapes } from '@/utils/editor/reconcile-shapes'
import { DisplayLimitError } from '@/services/editor/raster-memory'
import type { ButtonProps } from '@nuxt/ui'

const CommentsLabelsOverlay = LazyEditorCommentsLabelsOverlay
const ElementLabelsOverlay = LazyEditorElementLabelsOverlay
const ReadingOrderNumbersOverlay = LazyEditorReadingOrderNumbersOverlay
const RelationsLabelsOverlay = LazyEditorRelationsLabelsOverlay

const props = defineProps({
  src: { type: String, required: true },
  canvasId: { type: String, required: true }
})

const editorStore = useEditorStore()
const editorDocumentStore = useEditorDocumentStore()
const editorUiStore = useEditorUiStore()
const actionRunsStore = useActionRunsStore()
const collaboration = useEditorCollaboration()
const session = useEditorSession(props.canvasId)
const toast = useToast()
const editorOverlay = useOverlay()
const defaultRegionLabel = computed(() => editorStore.labelSet?.getDefaultLabel())
const mergeSettingsSlideover = editorOverlay.create(LazyEditorSlideoverMergeSettings)
const labelConflictsSlideover = editorOverlay.create(LazyEditorSlideoverLabelConflicts)
const { isCanvasInteractionBlocked: isCanvasInteractionGloballyBlocked } = useEditorCanvasInteractionBlocker()

const colorMode = useColorMode()

function hexToRgba(hex: string, opacity: number): string {
  const r = parseInt(hex.slice(1, 3), 16)
  const g = parseInt(hex.slice(3, 5), 16)
  const b = parseInt(hex.slice(5, 7), 16)
  return `rgba(${r}, ${g}, ${b}, ${opacity})`
}

const editorBackgroundColor = computed(() => {
  const color = editorUiStore.backgroundColor || (colorMode.value === 'dark' ? '#1c1c19' : '#f0eee6')
  const opacity = editorUiStore.backgroundColor ? editorUiStore.backgroundOpacity : 1
  return hexToRgba(color, opacity)
})

const showCheckerboard = computed(() => editorUiStore.backgroundOpacity < 1)

const isLoadingAnnotations = computed(() => {
  return editorStore.canvases?.[props.canvasId]?.isLoadingAnnotations ?? false
})

type CanvasImageLoadStatus = 'idle' | 'loading' | 'ready' | 'error'

const imageLoadStatus = ref<CanvasImageLoadStatus>('idle')
const imageLoadRequestId = ref(0)
const actionResultRevealOpacity = ref(0)
const actionResultRevealTarget = ref<ActionProcessingRenderTarget | null>(null)

const isLoadingImage = computed(() => imageLoadStatus.value === 'loading' || imageLoadStatus.value === 'idle')
const hasImageLoadError = computed(() => imageLoadStatus.value === 'error')
const canShowCanvasContent = computed(() => imageLoadStatus.value === 'ready' && !isLoadingAnnotations.value)
const isApplyingActionResult = computed(() => (
  editorStore.canvases?.[props.canvasId]?.actionResultTransitionSequence != null
))
const actionResultTransitionRunId = computed(() => (
  editorStore.canvases?.[props.canvasId]?.actionResultTransitionRunId ?? null
))
const isActionResultTransitionVisible = computed(() => (
  isApplyingActionResult.value || actionResultRevealOpacity.value > 0
))
const canDisplayCanvasContent = computed(() => canShowCanvasContent.value || isActionResultTransitionVisible.value)
const showCanvasReadinessOverlay = computed(() => !canShowCanvasContent.value && !isActionResultTransitionVisible.value)
const canvasDisplayLimit = shallowRef<DisplayLimitError | null>(null)
const canvasDisplayLimitCopy = computed(() => {
  const limit = canvasDisplayLimit.value
  if (!limit) return null
  if (limit.limit === 'contexts') {
    return {
      icon: 'i-lucide-layers',
      title: 'Too many pages open',
      description: `Your browser can draw up to ${limit.capacity} pages at the same time. Close a page tab you don't need, then try again. Your other open pages and their changes are not affected.`
    }
  }
  return {
    icon: 'i-lucide-memory-stick',
    title: 'Not enough display memory',
    description: `Open page images use ${limit.inUse} of the ${limit.capacity} MB the editor may use. Close a page tab you don't need, then try again. Your other open pages and their changes are not affected.`
  }
})
const canvasDisplayLimitActions: ButtonProps[] = [{
  label: 'Try again',
  icon: 'i-lucide-refresh-cw',
  color: 'neutral',
  variant: 'outline',
  onClick: (event: MouseEvent) => {
    event.stopPropagation()
    retryCanvasImage()
  }
}]
const canvasReadinessLabel = computed(() => {
  if (canvasDisplayLimitCopy.value) return canvasDisplayLimitCopy.value.title
  if (hasImageLoadError.value) return 'Image could not be loaded'
  if (isLoadingImage.value && linkedImageHost.value) return `Loading linked image from ${linkedImageHost.value}...`
  if (isLoadingImage.value && isLoadingAnnotations.value) return 'Loading image and annotations...'
  if (isLoadingImage.value) return 'Loading image...'
  if (isLoadingAnnotations.value) return 'Loading annotations...'
  return 'Preparing canvas...'
})
const canvasImageErrorDescription = ref('The image request failed. Check the file and try again.')

const pageId = computed(() => {
  const fromStore = editorStore.canvases?.[props.canvasId]?.pageId
  if (fromStore) return fromStore

  if (typeof props.canvasId === 'string') {
    const parsed = parseCanvasId(props.canvasId)
    if (parsed?.pageId) return parsed.pageId
    if (props.canvasId.startsWith('editor:')) {
      return props.canvasId.slice('editor:'.length)
    }
  }

  return props.canvasId
})

const projectId = computed(() => {
  const fromStore = editorStore.canvases?.[props.canvasId]?.projectId
  if (fromStore) return fromStore
  return parseCanvasId(props.canvasId)?.projectId ?? null
})

const canvasState = computed(() => editorStore.canvases?.[props.canvasId] ?? null)
const displayedImageVariant = computed(() => {
  const page = editorStore.getPage(pageId.value, projectId.value ?? undefined)
  const variantId = canvasState.value?.imageVariantId
  return page?.imageVariants.find(candidate => candidate.id === variantId) ?? page?.imageVariants[0] ?? null
})
const linkedImageHost = computed(() => displayedImageVariant.value?.linkedHost ?? null)
const linkedImageUrl = computed(() => displayedImageVariant.value?.linkedUrl ?? null)

async function copyLinkedImageUrl() {
  if (!linkedImageUrl.value) return
  try {
    await navigator.clipboard.writeText(linkedImageUrl.value)
    toast.add({ title: 'Link copied', color: 'success', icon: 'i-lucide-check' })
  } catch {
    toast.add({ title: 'Could not copy the link', color: 'error' })
  }
}
const isComparisonCanvas = computed(() => Boolean(canvasState.value?.comparison))
const canvasLabelSet = computed(() => {
  const currentProjectId = projectId.value
  return currentProjectId ? (editorDocumentStore.labelSetByProjectId[currentProjectId] ?? null) : null
})
const isCanvasInteractionBlocked = computed(
  () => isCanvasInteractionGloballyBlocked.value && !isComparisonCanvas.value
)
const xmlFileId = computed(() => canvasState.value?.xmlFileId ?? null)
const selectedRegionId = computed(() => canvasState.value?.selectedRegionId ?? null)
const selectedBaselineId = computed(() => canvasState.value?.selectedBaselineId ?? null)
const canvasIdRef = computed(() => props.canvasId)
const remoteCollaborators = computed(() => collaboration.getCanvasCollaborators(props.canvasId))
const canvasEditor = computed(() => collaboration.getCanvasEditor(props.canvasId))
const canvasEditorPresence = computed(() => {
  const editorId = canvasEditor.value?.user.id
  if (!editorId) return null

  const editorMembers = (collaboration.getRoomForCanvas(props.canvasId)?.presence.members ?? [])
    .filter(member => member.user.id === editorId && member.presence)
    .sort((left, right) => {
      const activeDifference = Number(right.presence?.active === true) - Number(left.presence?.active === true)
      if (activeDifference !== 0) return activeDifference

      const leftUpdatedAt = left.presence?.updatedAt ?? left.lastSeenAt
      const rightUpdatedAt = right.presence?.updatedAt ?? right.lastSeenAt
      return rightUpdatedAt.localeCompare(leftUpdatedAt)
    })

  return editorMembers[0]?.presence ?? null
})
const isCanvasEditable = computed(() => collaboration.canEditCanvas(props.canvasId))
const isCollaborationResyncRequired = computed(() => collaboration.isCanvasResyncRequired(props.canvasId))
const isCanvasLeaseExpiringSoon = computed(() => collaboration.isCanvasLeaseExpiringSoon(props.canvasId))
const canvasLeaseSecondsUntilExpiry = computed(() => collaboration.getCanvasSecondsUntilExpiry(props.canvasId))
const hasCanvasLeaseExpiredLocally = computed(() => collaboration.hasCanvasLeaseExpiredLocally(props.canvasId))
const canReclaimCanvasEdit = computed(() => collaboration.canReclaimCanvasEdit(props.canvasId))
const pendingTakeover = computed(() => collaboration.getCanvasPendingTakeover(props.canvasId))
const canRequestTakeover = computed(() => collaboration.canRequestTakeoverCanvas(props.canvasId))
const canForceTakeover = computed(() => !isCanvasEditable.value && collaboration.canForceTakeoverCanvas(props.canvasId))
const collaborationSyncSuspended = ref(false)
const collaborationClick = ref<{ id: string, x: number, y: number } | null>(null)
let collaborationClickSequence = 0
let collaborationClickClearTimer: ReturnType<typeof setTimeout> | null = null
const isTakeoverActionPending = ref(false)
const forceTakeoverModalOpen = ref(false)
const canSaveBeforeTakeover = computed(() =>
  canForceTakeover.value
  && Boolean(session.document.value)
  && collaboration.isCollaborativeCanvas(props.canvasId)
  && !isCollaborationResyncRequired.value
  && !canvasState.value?.isLoadingAnnotations
)
const collaboratorsPopoverOpen = ref(false)
const {
  collaborationVisibleParticipants,
  editingParticipants,
  viewingParticipants,
  collaborationSummaryLabel,
  showCollaboratorsPopover,
  avatarSrc,
  collaborationAvatarStyle,
  collaboratorActivityLabel,
  collaboratorStatus
} = useEditorCanvasCollaborationDisplay({
  canvasId: canvasIdRef,
  hexToRgba
})

const hiddenPolygonIds = computed(() => usePageVisibilityState(pageId.value).value?.hiddenPolygonIds ?? [])
const hiddenPolylineIds = computed(() => usePageVisibilityState(pageId.value).value?.hiddenPolylineIds ?? [])

const activateEditor = () => editorStore.setActiveCanvas(props.canvasId)

const effectiveUiMode = computed(() => editorStore.effectiveUiMode(props.canvasId))
const isTextVisualMode = computed(() =>
  effectiveUiMode.value === 'text' && editorUiStore.textModeSubmode === 'visual'
)
const isTextFullMode = computed(() =>
  effectiveUiMode.value === 'text' && editorUiStore.textModeSubmode === 'full'
)
const isTextCanvasMode = computed(() => isTextVisualMode.value || isTextFullMode.value)
const renderEnabled = computed(() => effectiveUiMode.value !== 'text' || isTextCanvasMode.value)

const constrainToImage = computed(() => editorStore.globalSettings.constrainToImage)
const constrainToParent = computed(() => editorStore.globalSettings.constrainToParent)
const autoSelect = computed(() => editorStore.globalSettings.autoSelect)
const moveWithChildren = computed(() => editorStore.globalSettings.moveWithChildren)
const preventOverlapOnCreate = computed(() => editorStore.globalSettings.preventOverlapOnCreate)
const openRegionTypeMenuOnCreate = computed(() => editorStore.globalSettings.openRegionTypeMenuOnCreate)
const overlapMinAreaThreshold = computed(() => editorStore.globalSettings.cutMinAreaThreshold)

const currentImageSrc = ref(props.src)

const canvasControls = useCanvasControl(props.canvasId)
const regionLabelConflictSummary = computed(() => {
  // Command history is the stable canvas-level revision signal for apply/undo/redo.
  // Reading it here also refreshes conflicts for commands that mutate PAGE models in place.
  void canvasControls.historyState.currentIndex
  if (isComparisonCanvas.value) return findRegionLabelConflicts(null, null)
  const currentDocument = getEditorSession(props.canvasId)?.document.value
  return findRegionLabelConflicts(currentDocument?.page.regions, canvasLabelSet.value)
})
const regionLabelConflictGroups = computed(() => regionLabelConflictSummary.value.groups)
const regionLabelConflictIds = computed(() => regionLabelConflictSummary.value.regionIds)
const regionLabelConflictCount = computed(() => regionLabelConflictSummary.value.totalRegions)
const isCanvasWritable = computed(() => canvasControls.isCanvasEditable.value)
const canReceiveCanvasInput = computed(() => Boolean(canvasState.value))
const pageLockReason = computed(() => canvasControls.pageLockReason.value)
const pageLockActionName = computed(() => {
  const reason = pageLockReason.value
  const prefix = 'LAREX Action running:'
  if (!reason?.startsWith(prefix)) return null
  return reason.slice(prefix.length).trim() || 'Action'
})
const pageLockDescription = computed(() => {
  const reason = pageLockReason.value
  if (!reason) return null
  return pageLockActionName.value ? 'Action running' : reason
})

async function openLabelConflictResolver(): Promise<void> {
  const currentProjectId = projectId.value
  if (!currentProjectId || regionLabelConflictCount.value === 0) return
  const instance = labelConflictsSlideover.open({
    canvasId: props.canvasId,
    projectId: currentProjectId
  })
  const applied = await instance.result
  if (applied) {
    triggerRef(session.document)
  }
}

const canvas = ref<HTMLCanvasElement | null>(null)
const webglRenderer = useWebglRenderer(canvas)

async function loadCanvasImage(src: string, refresh = false): Promise<void> {
  if (!src) {
    imageLoadStatus.value = 'idle'
    return
  }

  const requestId = imageLoadRequestId.value + 1
  imageLoadRequestId.value = requestId
  imageLoadStatus.value = 'loading'
  canvasDisplayLimit.value = null

  try {
    if (!webglRenderer.gl()) webglRenderer.initGL(triangulatePolygon)
    await webglRenderer.loadAndRender(src, { original: canvasState.value?.originalImage === true, refresh })
    if (imageLoadRequestId.value !== requestId) return

    imageLoadStatus.value = 'ready'
    if (renderEnabled.value) {
      await nextTick()
      editorRenderer.render()
    }
  } catch (error) {
    if (imageLoadRequestId.value !== requestId) return

    imageLoadStatus.value = 'error'
    canvasImageErrorDescription.value = error instanceof Error ? error.message : 'Unable to display image'
    if (error instanceof DisplayLimitError) {
      canvasDisplayLimit.value = error
      return
    }
    console.error('Failed to load editor canvas image:', error)
  }
}

function retryCanvasImage() {
  void loadCanvasImage(currentImageSrc.value, true)
}

const editorState = useEditorState(session.spatialIndex)
const {
  polygons,
  polylines,
  spatialIndex,
  selectedPolygonIndex,
  selectedPolylineIndex,
  selectedPolygonIds,
  selectedPolylineIds,
  hoveredPolygonId,
  hoveredPolylineId,
  canvasDimensions,
  actions: stateActions
} = editorState

// The projection getters track document coordinates themselves. Watch the
// returned arrays for membership without traversing all projected points again.
watch(() => editorStore.regionsByCanvasId(props.canvasId), (newRegions) => {
  // The visibility service caches hierarchies per polygon object, and
  // unchanged polygons keep their object across document edits.
  if (reconcileShapes(polygons, newRegions || [])) visibilityService.clearCache()
}, { immediate: true, deep: 1 })

watch(() => editorStore.baselinesByCanvasId(props.canvasId), (newBaselines) => {
  reconcileShapes(polylines, newBaselines || [])
}, { immediate: true, deep: 1 })

canvasControls.polygons = polygons
canvasControls.polylines = polylines
canvasControls.spatialIndex = session.spatialIndex
canvasControls.selectedPolygonIndex = selectedPolygonIndex
canvasControls.selectedPolylineIndex = selectedPolylineIndex
canvasControls.hoveredPolygonId = hoveredPolygonId
canvasControls.hoveredPolylineId = hoveredPolylineId
canvasControls.selectedPolygonIds = selectedPolygonIds
canvasControls.selectedPolylineIds = selectedPolylineIds
canvasControls.hiddenPolygonIds = hiddenPolygonIds
canvasControls.hiddenPolylineIds = hiddenPolylineIds
canvasControls.pageId = pageId

const { isDrawingMode, isMoveMode, isPolygonMode, isRectangleMode, isPolylineMode, isCutLineMode, isCutPolygonMode, isCutRectangleMode, isCutMode } = canvasControls

const mouseInteraction = useMouseInteraction()
const view = mouseInteraction.view
canvasControls.view = view
canvasControls.setView = nextView => mouseInteraction.setView(nextView)
canvasControls.resetView = () => {
  mouseInteraction.resetView()
}

const emitPresence = useThrottleFn(() => {
  const targetProjectId = projectId.value
  const targetPageId = pageId.value
  const targetXmlId = xmlFileId.value
  if (!targetProjectId || !targetPageId || !targetXmlId) return

  if (!isCanvasEditable.value) {
    collaboration.updatePresence(props.canvasId, {
      projectId: targetProjectId,
      pageId: targetPageId,
      xmlId: targetXmlId,
      panelId: getPagePanelId(targetProjectId, targetPageId),
      canvasId: props.canvasId,
      variantId: canvasState.value?.imageVariantId ?? null,
      active: editorStore.activeCanvasId === props.canvasId
    })
    return
  }

  if (collaborationSyncSuspended.value) {
    return
  }

  let cursor = null as { x: number, y: number } | null
  const canvasElement = canvas.value as HTMLCanvasElement | null
  const position = mouseInteraction.actionState.position
  if (canvasElement && Number.isFinite(position.x) && Number.isFinite(position.y)) {
    const rect = canvasElement.getBoundingClientRect()
    const withinCanvas = position.x >= rect.left
      && position.x <= rect.right
      && position.y >= rect.top
      && position.y <= rect.bottom

    if (withinCanvas && canvasElement.clientWidth > 0 && canvasElement.clientHeight > 0) {
      const clipX = ((position.x - rect.left) / canvasElement.clientWidth) * 2 - 1
      const clipY = -(((position.y - rect.top) / canvasElement.clientHeight) * 2 - 1)
      cursor = clipToWorldCoords({ x: clipX, y: clipY }, view, aspectRatioScale.value)
    }
  }

  collaboration.updatePresence(props.canvasId, {
    projectId: targetProjectId,
    pageId: targetPageId,
    xmlId: targetXmlId,
    panelId: getPagePanelId(targetProjectId, targetPageId),
    canvasId: props.canvasId,
    variantId: canvasState.value?.imageVariantId ?? null,
    uiMode: editorStore.effectiveUiMode(props.canvasId),
    viewMode: canvasControls.viewMode.value,
    selectionId: selectedRegionId.value ?? selectedBaselineId.value,
    selectionKind: selectedRegionId.value ? 'region' : (selectedBaselineId.value ? 'baseline' : null),
    viewport: {
      zoom: view.zoom,
      offsetX: view.offsetX,
      offsetY: view.offsetY
    },
    cursor,
    click: collaborationClick.value,
    active: editorStore.activeCanvasId === props.canvasId
  })
}, 200, true, true)

const aspectRatioScale = computed(() => {
  const gl = webglRenderer.gl()
  const pageOrientation = session.document.value?.page?.orientation
  const orientationValue = Number(pageOrientation)
  const orientationDegrees = isFinite(orientationValue) ? orientationValue : 0
  const radians = -orientationDegrees * (Math.PI / 180)
  const rotationCos = Math.cos(radians)
  const rotationSin = Math.sin(radians)
  const glCanvas = gl?.canvas instanceof HTMLCanvasElement ? gl.canvas : null
  const canvasWidth = canvasDimensions.value.width || glCanvas?.clientWidth || 0
  const canvasHeight = canvasDimensions.value.height || glCanvas?.clientHeight || 0
  const rotationAspect = (canvasWidth > 0 && canvasHeight > 0) ? (canvasWidth / canvasHeight) : 1

  if (!gl) {
    return { scaleX: 1, scaleY: 1, rotationCos, rotationSin, rotationAspect }
  }

  if (canvasWidth === 0 || canvasHeight === 0) {
    return { scaleX: 1, scaleY: 1, rotationCos, rotationSin, rotationAspect }
  }

  const imageWidth = webglRenderer.imageSize.value.width
  const imageHeight = webglRenderer.imageSize.value.height

  if (imageWidth === 0 || imageHeight === 0) {
    return { scaleX: 1, scaleY: 1, rotationCos, rotationSin, rotationAspect }
  }

  const absCos = Math.abs(rotationCos)
  const absSin = Math.abs(rotationSin)
  const rotatedBoxWidth = imageWidth * absCos + imageHeight * absSin
  const rotatedBoxHeight = imageWidth * absSin + imageHeight * absCos

  if (rotatedBoxWidth === 0 || rotatedBoxHeight === 0) {
    return { scaleX: 1, scaleY: 1, rotationCos, rotationSin, rotationAspect }
  }

  const fitScale = Math.min(canvasWidth / rotatedBoxWidth, canvasHeight / rotatedBoxHeight)
  const scaleX = fitScale * (imageWidth / canvasWidth)
  const scaleY = fitScale * (imageHeight / canvasHeight)

  if (!isFinite(scaleX) || !isFinite(scaleY) || scaleX === 0 || scaleY === 0) {
    return { scaleX: 1, scaleY: 1, rotationCos, rotationSin, rotationAspect }
  }

  return { scaleX, scaleY, rotationCos, rotationSin, rotationAspect }
})

const pendingCreatedRegionTypeMenuId = ref<string | null>(null)

function handleRegionCreated(regionId: string, event: MouseEvent): void {
  if (!openRegionTypeMenuOnCreate.value) {
    void nextTick().then(() => editorCommands.openTableGridForNewTable(regionId))
    return
  }

  const clientX = event.clientX
  const clientY = event.clientY
  void nextTick().then(() => {
    const canvasElement = canvas.value
    if (!canvasElement || !polygons.some(polygon => polygon.id === regionId)) return

    pendingCreatedRegionTypeMenuId.value = regionId
    canvasElement.dispatchEvent(new MouseEvent('contextmenu', {
      bubbles: true,
      cancelable: true,
      clientX,
      clientY
    }))
  })
}

const polygonDrawing = usePolygonDraw(
  polygons, view, pixelsToWorld, constrainToImage, webglRenderer.imageSize,
  canvasControls.regionType, mouseInteraction, selectedPolygonIndex, constrainToParent,
  polygons, autoSelect, canvasControls.commander, props.canvasId, canvasControls.viewMode,
  preventOverlapOnCreate, overlapMinAreaThreshold, defaultRegionLabel, handleRegionCreated
)

const rectangleDrawing = useRectangleDrawing(
  polygons, constrainToImage, webglRenderer.imageSize, canvasControls.regionType,
  selectedPolygonIndex, constrainToParent, polygons, autoSelect, canvasControls.commander, props.canvasId, canvasControls.viewMode,
  preventOverlapOnCreate, overlapMinAreaThreshold, defaultRegionLabel, handleRegionCreated
)

const polygonEditing = usePolygonEditing(
  polygons, view, aspectRatioScale, constrainToImage, webglRenderer.imageSize,
  constrainToParent, spatialIndex, selectedPolylineIndex, canvasControls.viewMode, canvasControls.commander, props.canvasId,
  hiddenPolygonIds, hiddenPolylineIds
)

canvasControls.deleteSelectedNodes = () => isCanvasEditable.value
  && polygonEditing.deleteSelectedNodes(selectedPolygonIndex.value)

const hitTestHiddenPolylineIds = computed(() =>
  isTextCanvasMode.value ? polylines.map(polyline => polyline.id) : hiddenPolylineIds.value
)

watch(
  () => [polygons[selectedPolygonIndex.value]?.id, selectedPolylineIndex.value, canvasControls.drawingMode.value],
  () => polygonEditing.clearNodeSelection(),
  { flush: 'sync' }
)

const polylineDrawing = usePolylineDrawing(
  polylines, view, pixelsToWorld, constrainToImage, webglRenderer.imageSize,
  selectedPolygonIndex, polygons, constrainToParent, autoSelect,
  selectedPolylineIndex, canvasControls.commander, props.canvasId, canvasControls.viewMode,
  preventOverlapOnCreate, overlapMinAreaThreshold
)

const polylineEditing = usePolylineEditing(
  polylines, view, aspectRatioScale, constrainToImage, webglRenderer.imageSize,
  polygons, constrainToParent, spatialIndex, selectedPolygonIndex, selectedPolylineIndex,
  canvasControls.viewMode, canvasControls.commander,
  props.canvasId, hiddenPolygonIds, hitTestHiddenPolylineIds
)

const cutDrawing = useCutDrawing(
  polygons, view, pixelsToWorld, constrainToImage, webglRenderer.imageSize,
  canvasControls.commander, props.canvasId, selectedPolygonIndex, canvasControls.viewMode
)

canvasControls.cutDrawing = cutDrawing

const moveInteraction = useMoveInteraction(
  polygons, polylines, constrainToImage, constrainToParent, webglRenderer.imageSize,
  moveWithChildren, canvasControls.commander, props.canvasId,
  hiddenPolygonIds, hiddenPolylineIds, canvasControls.viewMode
)

async function openContextMergeSettingsSlideover(kinds: RegionKind[]): Promise<MergeSettings | null> {
  const instance = mergeSettingsSlideover.open({ availableKinds: kinds, defaultKind: kinds[0] })
  return await instance.result
}

const isCollaborationHeavyInteraction = computed(() => {
  if (!isCanvasEditable.value) return false

  return mouseInteraction.actionState.action === 'drag'
    || mouseInteraction.actionState.action === 'panning'
    || mouseInteraction.actionState.action === 'scrolling'
    || polygonEditing.draggedNodeInfo.isDragging
    || polylineEditing.draggedNodeInfo.isDragging
    || moveInteraction.state.isMoving
})

const editorCommands = useEditorCommand(
  canvasControls.commander,
  props.canvasId,
  polygons,
  polylines,
  stateActions.clearHoverAndSelectionStates,
  selectedPolygonIds,
  selectedPolylineIds,
  openContextMergeSettingsSlideover
)
canvasControls.addHoveredElementToReadingOrder = () => {
  const polygonId = hoveredPolygonId.value
  if (!polygonId) return false
  const polygon = polygons.find(candidate => candidate.id === polygonId)
  if (!polygon || polygon.type !== PolygonType.REGION) return false
  return editorCommands.addPolygonToReadingOrder(polygon.id)
}
const contextMenuOpen = ref(false)
const elementCommentOpen = ref(false)
const elementCommentId = ref<string | null>(null)
const elementCommentDraft = ref('')
const elementCommentReference = ref<{ getBoundingClientRect: () => DOMRect } | null>(null)

function closeElementComment(): void {
  elementCommentOpen.value = false
  elementCommentId.value = null
  elementCommentDraft.value = ''
}

const COMMENT_OWNER_LABELS: Partial<Record<PolygonType, string>> = {
  [PolygonType.REGION]: 'Region comment',
  [PolygonType.TEXTLINE]: 'Text line comment',
  [PolygonType.WORD]: 'Word comment',
  [PolygonType.GLYPH]: 'Glyph comment'
}
const elementCommentKind = ref<PolygonType>(PolygonType.REGION)
const elementCommentLabel = computed(() => COMMENT_OWNER_LABELS[elementCommentKind.value] ?? 'Comment')

function findCommentOwner(document: PcGts | null | undefined, kind: PolygonType, id: string): { comments?: string } | null {
  const regions = document?.page.regions ?? []
  switch (kind) {
    case PolygonType.REGION: return findRegionRecursive(regions, id)?.region ?? null
    case PolygonType.TEXTLINE: return findTextLineRecursive(regions, id)?.textLine ?? null
    case PolygonType.WORD: return findWordRecursive(regions, id)?.word ?? null
    case PolygonType.GLYPH: return findGlyphRecursive(regions, id)?.glyph ?? null
    default: return null
  }
}

async function openElementComment(): Promise<void> {
  const target = editorCommands.contextMenuTarget.value
  const kind = target?.type === 'polygon' ? target.element?.type as PolygonType | undefined : undefined
  const owner = isCanvasWritable.value && kind && target?.element
    ? findCommentOwner(session.document.value, kind, target.element.id)
    : null
  if (!owner || !kind || !target?.element) {
    editorCommands.closeContextMenu()
    contextMenuOpen.value = false
    return
  }

  const x = editorCommands.contextMenuX.value
  const y = editorCommands.contextMenuY.value
  elementCommentId.value = target.element.id
  elementCommentKind.value = kind
  elementCommentDraft.value = owner.comments ?? ''
  elementCommentReference.value = { getBoundingClientRect: () => new DOMRect(x, y, 0, 0) }
  editorCommands.closeContextMenu()
  contextMenuOpen.value = false
  await nextTick()
  elementCommentOpen.value = true
}

function saveElementComment(): void {
  const elementId = elementCommentId.value
  const currentSession = getEditorSession(props.canvasId)
  if (!elementId || !isCanvasWritable.value || !currentSession?.document.value) {
    closeElementComment()
    return
  }

  const kind = elementCommentKind.value
  const owner = findCommentOwner(currentSession.document.value, kind, elementId)
  if (!owner) {
    closeElementComment()
    return
  }

  const comment = elementCommentDraft.value.trim() || undefined
  if (comment !== owner.comments) {
    canvasControls.commander.execute(
      kind === PolygonType.REGION
        ? new UpdateRegionCommentCommand(elementId, comment)
        : new UpdateTextlineCommentCommand({ textlineId: elementId, comment }),
      { canvasId: props.canvasId, session: currentSession }
    )
  }
  closeElementComment()
}

type UiContextMenuItem = CanvasContextMenuItem

const mapContextMenuItems = (items: EditorContextMenuItem[] = []): UiContextMenuItem[] => {
  return items.map(item => ({
    label: item.label,
    icon: item.icon,
    color: item.danger ? 'error' : undefined,
    disabled: item.disabled,
    dotColor: item.color,
    onSelect: async () => {
      if (item.id === 'edit-comment') {
        await openElementComment()
        return
      }
      await editorCommands.handleContextMenuSelect(item)
      editorCommands.closeContextMenu()
      contextMenuOpen.value = false
    },
    children: item.submenu ? mapContextMenuItems(item.submenu) : undefined
  }))
}

const contextMenuItems = computed(() => mapContextMenuItems(editorCommands.contextMenuItems.value || []))

function handleContextMenuCloseAutoFocus(event: Event): void {
  if (elementCommentId.value) event.preventDefault()
}

function handleEditorCanvasContextMenu(event: MouseEvent): void {
  closeElementComment()
  const createdRegionId = pendingCreatedRegionTypeMenuId.value
  pendingCreatedRegionTypeMenuId.value = null

  if (!canShowCanvasContent.value || !isCanvasWritable.value || isCanvasInteractionBlocked.value) {
    event.preventDefault()
    event.stopPropagation()
    editorCommands.closeContextMenu()
    contextMenuOpen.value = false
    return
  }

  if (createdRegionId) {
    const region = polygons.find(polygon => polygon.id === createdRegionId)
    if (region) {
      editorCommands.showRegionTypeMenuForPolygon(event, region)
      return
    }
  }

  editorInteractions.handleCanvasContextMenu(event)
}

watch(contextMenuOpen, (open) => {
  if (!open) {
    editorCommands.closeContextMenu()
    refreshHoverAtLastPointer()
  }
})

watch(isCanvasWritable, (writable) => {
  if (!writable) closeElementComment()
})

const bufferSlideoverRef = ref<{ previewPoints: { x: number, y: number }[] | null } | null>(null)
const bufferPreviewPoints = computed(() => bufferSlideoverRef.value?.previewPoints ?? null)
const bufferPreviewPolygonId = computed(() => editorCommands.pendingBufferPolygon.value?.id ?? null)

const tableGridSlideoverRef = ref<{ previewLines: { x: number, y: number }[][] | null } | null>(null)

function handleTableGridClose(result: TableGridOptions | null) {
  if (result) {
    editorCommands.applyTableGrid(result)
  } else {
    editorCommands.cancelTableGrid()
  }
}

const propertiesTarget = computed(() => editorCommands.pendingPropertiesTarget.value)
const propertiesInReadingOrder = computed(() => {
  const target = propertiesTarget.value
  if (!target || target.type !== 'polygon') return false
  const polygon = target.element
  if (!polygon) return false
  if (polygon.type !== 'region') return false
  return editorCommands.isRegionInCurrentReadingOrder(polygon.id)
})

function handlePropertiesClose() {
  editorCommands.closeProperties()
}

function handlePropertiesDelete() {
  const target = propertiesTarget.value
  if (!target) return
  const element = target.element
  if (!element) return
  if (target.type === 'polygon') {
    editorCommands.deletePolygon(element.id)
  } else {
    editorCommands.deletePolyline(element.id)
  }
  editorCommands.closeProperties()
}

function handlePropertiesDuplicate() {
  const target = propertiesTarget.value
  if (!target) return
  const element = target.element
  if (!element) return
  if (target.type === 'polygon') {
    editorCommands.duplicatePolygon(element.id)
  } else {
    editorCommands.duplicatePolyline(element.id)
  }
  editorCommands.closeProperties()
}

function handlePropertiesToggleReadingOrder() {
  const target = propertiesTarget.value
  if (!target || target.type !== 'polygon') return
  const polygon = target.element
  if (!polygon) return
  if (polygon.type !== 'region') return
  editorCommands.toggleReadingOrder(polygon.id)
}

function handleBufferClose(result: { distance: number } | null) {
  if (result) {
    editorCommands.applyBuffer(result.distance)
  } else {
    editorCommands.cancelBuffer()
  }
}

const readingOrderOverlaySettings = computed(() => editorUiStore.readingOrderOverlay)
const relationsOverlaySettings = computed(() => editorUiStore.relationsOverlay)
const commentsOverlaySettings = computed(() => editorUiStore.commentsOverlay)

const readingOrder = computed(() => {
  void editorUiStore.readingOrderVersion
  return session.document.value?.page?.readingOrder
})

const readingOrderOptions = computed(() => ({
  showArrows: readingOrderOverlaySettings.value.showArrows,
  showGroupBounds: readingOrderOverlaySettings.value.showGroupBounds,
  showOrderNumbers: readingOrderOverlaySettings.value.showOrderNumbers,
  showAllRegions: readingOrderOverlaySettings.value.showAllRegions
}))

const polygonsRef = computed(() => polygons)
const { renderData: readingOrderRenderData } = useReadingOrderVisualization(
  readingOrder,
  polygonsRef,
  readingOrderOptions,
  hiddenPolygonIds,
  canvasLabelSet
)

const showReadingOrderOverlay = computed(() => readingOrderOverlaySettings.value.visible)

const relations = computed(() => session.document.value?.page?.relations)
const { renderData: relationRenderData } = useRelationsVisualization(
  relations,
  polygonsRef,
  computed(() => editorUiStore.relationsEditor.selectedRelationId),
  computed(() => editorUiStore.relationsEditor.draft),
  computed(() => editorUiStore.relationsEditor.pickerMode)
)
const showRelationsOverlay = computed(() =>
  relationsOverlaySettings.value.visible || editorUiStore.relationsEditor.pickerMode !== 'idle'
)
const showCommentsOverlay = computed(() => commentsOverlaySettings.value.visible)
const elementLabelsHeld = ref(false)
const showElementLabelsOverlay = computed(() =>
  elementLabelsHeld.value
  && editorStore.activeCanvasId === props.canvasId
  && renderEnabled.value
  && canShowCanvasContent.value
)

function normalizeCommentText(value: string | undefined): string | null {
  if (!value) return null
  const normalized = value.replace(/\s+/g, ' ').trim()
  return normalized.length > 0 ? normalized : null
}

function getPolygonLabelPosition(points: Array<{ x: number, y: number }>): { x: number, y: number } | null {
  if (points.length === 0) return null
  const totals = points.reduce(
    (acc, point) => ({ x: acc.x + point.x, y: acc.y + point.y }),
    { x: 0, y: 0 }
  )
  return {
    x: totals.x / points.length,
    y: totals.y / points.length
  }
}

const commentOverlayLabels = computed<CommentOverlayLabel[]>(() => {
  if (!showCommentsOverlay.value) return []

  const labels: CommentOverlayLabel[] = []
  const visibilityContext = {
    selectedPolygonIndex: selectedPolygonIndex.value,
    selectedPolylineIndex: selectedPolylineIndex.value,
    allPolygons: polygons,
    allPolylines: polylines,
    viewMode: canvasControls.viewMode?.value,
    hiddenPolygonIds: new Set(hiddenPolygonIds.value),
    hiddenPolylineIds: new Set(hiddenPolylineIds.value),
    temporaryHoverPolygonId: editorUiStore.temporaryHoverPolygonId,
    temporaryHoverPolylineId: editorUiStore.temporaryHoverPolylineId
  }

  for (const polygon of polygons) {
    const text = normalizeCommentText(polygon.comments)
    if (!text || !visibilityService.shouldShowPolygon(polygon, visibilityContext)) continue

    const position = getPolygonLabelPosition(polygon.points)
    if (!position) continue

    labels.push({
      id: polygon.id,
      position,
      text
    })
  }

  return labels
})

const elementOverlayLabels = computed<ElementOverlayLabel[]>(() => {
  if (!showElementLabelsOverlay.value) return []

  const labels: ElementOverlayLabel[] = []
  const hiddenPolygonSet = new Set(hiddenPolygonIds.value)
  const hiddenPolylineSet = new Set(hiddenPolylineIds.value)
  const viewMode = canvasControls.viewMode?.value
  const visibilityContext = {
    selectedPolygonIndex: selectedPolygonIndex.value,
    selectedPolylineIndex: selectedPolylineIndex.value,
    allPolygons: polygons,
    allPolylines: polylines,
    viewMode,
    hiddenPolygonIds: hiddenPolygonSet,
    hiddenPolylineIds: hiddenPolylineSet,
    temporaryHoverPolygonId: editorUiStore.temporaryHoverPolygonId,
    temporaryHoverPolylineId: editorUiStore.temporaryHoverPolylineId
  }
  const heatmapEnabled = editorUiStore.confidenceHeatmap.enabled
  const focusedPolygonType = getViewModePolygonType(viewMode)

  for (const polygon of polygons) {
    const visibleInHeatmap = heatmapEnabled
      && !!focusedPolygonType
      && polygon.type === focusedPolygonType
      && !hiddenPolygonSet.has(polygon.id)
    const visibleNormally = visibilityService.shouldShowPolygon(polygon, visibilityContext)
      || visibilityService.shouldRenderAsBackground(polygon, visibilityContext)
    if (!visibleInHeatmap && !visibleNormally) continue

    const label = createPolygonElementLabel(polygon, canvasLabelSet.value)
    if (label) labels.push(label)
  }

  if (isTextCanvasMode.value) return labels

  const polygonById = new Map(polygons.map(polygon => [polygon.id, polygon]))
  for (const polyline of polylines) {
    const visibleInHeatmap = heatmapEnabled
      && viewMode === 'baseline'
      && !hiddenPolylineSet.has(polyline.id)
    if (!visibleInHeatmap && !visibilityService.shouldShowPolyline(polyline, visibilityContext)) continue

    const parent = polyline.parentId ? polygonById.get(polyline.parentId) : undefined
    const label = createPolylineElementLabel(polyline, parent)
    if (label) labels.push(label)
  }

  return labels
})

const editorInteractions = useEditorInteractions(
  canvas, view, aspectRatioScale, polygons, polylines, selectedPolygonIndex, selectedPolylineIndex,
  selectedPolygonIds, selectedPolylineIds,
  hiddenPolygonIds, hitTestHiddenPolylineIds,
  isPolygonMode, isRectangleMode, isPolylineMode, isDrawingMode, isMoveMode, canvasControls.regionType, mouseInteraction,
  polygonDrawing, polylineDrawing, rectangleDrawing, polygonEditing, polylineEditing,
  editorCommands, canvasControls, webglRenderer.imageSize, moveInteraction, stateActions
)
canvasControls.selectAllInteractable = editorInteractions.selectAllInteractable

watch(isCanvasWritable, (writable) => {
  if (writable) return
  editorUiStore.setActionWandActive(false)
  editorInteractions.cancelActiveOperation?.()
  canvasControls.toggleSelectMode?.()
})

const bufferPreviewForRenderer = computed(() => {
  const tableGrid = editorCommands.pendingTableGrid.value
  const lines = tableGridSlideoverRef.value?.previewLines
  if (tableGrid && lines) return { polygonId: tableGrid.polygon.id, points: [], lines }
  const polygonId = bufferPreviewPolygonId.value
  const points = bufferPreviewPoints.value
  if (!polygonId || !points) return null
  return { polygonId, points }
})

const ACTION_ACTIVE_STATUSES = new Set(['PENDING', 'DISPATCHING', 'RUNNING', 'IMPORTING_RESULTS', 'CANCEL_REQUESTED'])

const activeActionProcessingTargets = computed<ActionProcessingRenderTarget | null>(() => {
  const currentProjectId = projectId.value
  const currentPageId = pageId.value
  if (!currentProjectId || !currentPageId) return null

  let page = false
  const polygonIds = new Set<string>()

  for (const run of actionRunsStore.runsArray) {
    if (run.projectId !== currentProjectId) continue
    const isTransitionRun = run.id === actionResultTransitionRunId.value
    if (!isTransitionRun && !ACTION_ACTIVE_STATUSES.has(run.status)) continue
    if (!isTransitionRun && !actionRunsStore.isActionRunPageActive(run.id, currentPageId)) continue
    if (isTransitionRun && !run.pageIds.includes(currentPageId)) continue

    const targetPage = run.targetSelection?.pages?.find(candidate => candidate.pageId === currentPageId)
    if (!run.targetSelection || run.targetSelection.type === 'PAGE' || !targetPage) {
      page = true
      continue
    }

    if (run.targetSelection.type === 'REGION') {
      for (const id of targetPage.regionIds ?? []) polygonIds.add(id)
    } else if (run.targetSelection.type === 'TEXT_LINE') {
      for (const id of targetPage.textLineIds ?? []) polygonIds.add(id)
    }
  }

  return page || polygonIds.size > 0
    ? { page, polygonIds: [...polygonIds] }
    : null
})
const actionProcessingTargets = computed<ActionProcessingRenderTarget | null>(() => {
  if (isActionResultTransitionVisible.value) {
    const target = isApplyingActionResult.value
      ? activeActionProcessingTargets.value ?? actionResultRevealTarget.value
      : actionResultRevealTarget.value
    return { ...(target ?? { page: true, polygonIds: [] }), opacity: actionResultRevealOpacity.value || 1 }
  }
  return activeActionProcessingTargets.value
})
const diffHighlights = computed(() => canvasState.value?.diffHighlights ?? undefined)

const editorRenderer = useEditorRenderer(
  canvas, polygons, polylines, selectedPolygonIndex, selectedPolylineIndex, selectedPolygonIds, selectedPolylineIds,
  hiddenPolygonIds, hiddenPolylineIds,
  hoveredPolygonId,
  isPolygonMode, isRectangleMode, isPolylineMode, isMoveMode, canvasDimensions, webglRenderer, aspectRatioScale, view,
  mouseInteraction, polygonDrawing, polylineDrawing, rectangleDrawing, polygonEditing,
  polylineEditing, triangulatePolygon, canvasControls.viewMode, canvasControls.regionType,
  renderEnabled,
  readingOrderRenderData,
  showReadingOrderOverlay,
  relationRenderData,
  showRelationsOverlay,
  cutDrawing,
  isCutMode,
  isCutLineMode,
  isCutPolygonMode,
  isCutRectangleMode,
  moveInteraction,
  bufferPreviewForRenderer,
  actionProcessingTargets,
  diffHighlights,
  regionLabelConflictIds,
  isTextCanvasMode
)
const renderStats = computed(() => editorRenderer.renderStats.value)
const exposeRenderDiagnostics = import.meta.env.DEV
let actionProcessingAnimationFrame: number | null = null
let actionResultRevealStartedAt: number | null = null
const actionResultRevealDuration = import.meta.client && window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : 600

function stopActionProcessingAnimation() {
  if (actionProcessingAnimationFrame === null) return
  cancelAnimationFrame(actionProcessingAnimationFrame)
  actionProcessingAnimationFrame = null
}

function startActionProcessingAnimation() {
  if (actionProcessingAnimationFrame !== null) return

  const animate = () => {
    if (!isApplyingActionResult.value && actionResultRevealOpacity.value > 0 && (canShowCanvasContent.value || hasImageLoadError.value)) {
      actionResultRevealStartedAt ??= performance.now()
      actionResultRevealOpacity.value = actionResultRevealDuration === 0
        ? 0
        : Math.max(0, 1 - (performance.now() - actionResultRevealStartedAt) / actionResultRevealDuration)
    }

    if (!actionProcessingTargets.value) {
      actionProcessingAnimationFrame = null
      actionResultRevealStartedAt = null
      actionResultRevealTarget.value = null
      nextTick(() => editorRenderer.render())
      return
    }

    editorRenderer.render()
    actionProcessingAnimationFrame = requestAnimationFrame(animate)
  }

  actionProcessingAnimationFrame = requestAnimationFrame(animate)
}

watch(isApplyingActionResult, (applying) => {
  if (!applying) return
  actionResultRevealStartedAt = null
  actionResultRevealOpacity.value = 1
  actionResultRevealTarget.value = activeActionProcessingTargets.value ?? { page: true, polygonIds: [] }
  startActionProcessingAnimation()
})

watch(actionProcessingTargets, (targets) => {
  if (targets) {
    startActionProcessingAnimation()
  } else {
    stopActionProcessingAnimation()
    nextTick(() => editorRenderer.render())
  }
}, { immediate: true })

function getCommandContext() {
  return { canvasId: props.canvasId, session }
}

function executeCreateRelationFromDraft() {
  if (!isCanvasWritable.value) {
    editorUiStore.cancelRelationPicking()
    return
  }

  const result = canvasControls.commander.execute(
    new CreateRelationCommand({
      relation: normalizeRelation(editorUiStore.relationsEditor.draft)
    }),
    getCommandContext()
  )

  if (!result?.id) return

  editorUiStore.setSelectedRelationId(result.id)
  editorUiStore.resetRelationDraft()
  editorUiStore.cancelRelationPicking()
}

function executeRepickRelationEndpoint(regionId: string, field: 'sourceRegionRef' | 'targetRegionRef') {
  if (!isCanvasWritable.value) {
    editorUiStore.cancelRelationPicking()
    return
  }

  const selectedRelationId = editorUiStore.relationsEditor.selectedRelationId
  const currentRelation = session.document.value?.page?.relations?.find(relation => relation.id === selectedRelationId)
  if (!selectedRelationId || !currentRelation) {
    editorUiStore.setRelationPickerRegionId(null)
    editorUiStore.cancelRelationPicking()
    return
  }

  const updatedRelation: Relation = {
    ...currentRelation,
    [field]: regionId
  }

  const result = canvasControls.commander.execute(
    new UpdateRelationCommand({
      relationId: selectedRelationId,
      relation: updatedRelation
    }),
    getCommandContext()
  )

  editorUiStore.setRelationPickerRegionId(null)
  editorUiStore.cancelRelationPicking()

  if (result?.id) {
    editorUiStore.setSelectedRelationId(result.id)
  }
}

watch(
  () => [
    editorUiStore.relationsEditor.pickerMode,
    editorUiStore.relationsEditor.draft.sourceRegionRef,
    editorUiStore.relationsEditor.draft.targetRegionRef
  ],
  ([pickerMode, sourceRegionRef, targetRegionRef]) => {
    if (pickerMode !== 'pick-target') return
    if (!sourceRegionRef || !targetRegionRef) return

    executeCreateRelationFromDraft()
  }
)

watch(
  () => [
    editorUiStore.relationsEditor.pickerMode,
    editorUiStore.relationsEditor.pickerRegionId
  ],
  ([pickerMode, pickedRegionId]) => {
    if (!pickedRegionId) return

    if (pickerMode === 'repick-source') {
      executeRepickRelationEndpoint(pickedRegionId, 'sourceRegionRef')
      return
    }

    if (pickerMode === 'repick-target') {
      executeRepickRelationEndpoint(pickedRegionId, 'targetRegionRef')
    }
  }
)

const showRenderStats = ref(false)
if (import.meta.env.DEV) {
  const toggleStats = (e: KeyboardEvent) => {
    if (e.ctrlKey && e.shiftKey && e.key === 'R') {
      showRenderStats.value = !showRenderStats.value
    }
  }
  useEventListener('keydown', toggleStats)
}

watch(() => webglRenderer.imageSize.value, (newSize) => {
  if (newSize && newSize.width > 0 && newSize.height > 0) {
    editorStore.setImageSize(newSize.width, newSize.height, props.canvasId)
  }
})

function resolveSelectionFocusMode(options?: SelectionFocusOptions): SelectionFocusMode {
  if (options?.focusMode) return options.focusMode
  return options?.zoomToFit === false ? 'none' : 'context'
}

function hasExplicitSelectionFocusMode(options?: SelectionFocusOptions): boolean {
  return typeof options?.focusMode === 'string' || options?.zoomToFit === false
}

function syncCanvasSelection(regionId: string | null, baselineId: string | null): void {
  const canvas = canvasState.value
  if (!canvas) return
  if (canvas.selectedRegionId !== regionId) canvas.selectedRegionId = regionId
  if (canvas.selectedBaselineId !== baselineId) canvas.selectedBaselineId = baselineId
}

function getLocalSingleSelectedPolygonId(): string | null {
  if (selectedPolygonIds.value.length > 1) return null
  if (selectedPolygonIds.value.length === 1) return selectedPolygonIds.value[0] ?? null
  const index = selectedPolygonIndex.value
  if (index < 0 || index >= polygons.length) return null
  return polygons[index]?.id ?? null
}

function getLocalSingleSelectedPolylineId(): string | null {
  if (selectedPolylineIds.value.length > 1) return null
  if (selectedPolylineIds.value.length === 1) return selectedPolylineIds.value[0] ?? null
  const index = selectedPolylineIndex.value
  if (index < 0 || index >= polylines.length) return null
  return polylines[index]?.id ?? null
}

function handleSelectPolygon(polygonId: string | null, options?: SelectionFocusOptions) {
  if (!polygonId) {
    stateActions.clearSelection()
    syncCanvasSelection(null, null)
    return
  }
  const targetIsFrame = isPageFrameId(polygonId)
  if (targetIsFrame !== (canvasControls.viewMode?.value === VIEW_MODES.FRAME)) {
    canvasControls.setViewMode?.(targetIsFrame ? VIEW_MODES.FRAME : VIEW_MODES.DEFAULT)
  }
  const index = stateActions.selectPolygonById(polygonId)
  if (index >= 0) {
    const polygon = polygons[index]
    syncCanvasSelection(polygon?.id ?? null, null)
    const defaultFocusMode = resolveSelectionFocusMode(options)
    const isImplicitTextlineFocus = !hasExplicitSelectionFocusMode(options)
      && isTextlinePolygonType(polygon?.type)
    const focusMode = isImplicitTextlineFocus && isTextVisualMode.value
      ? 'none'
      : isImplicitTextlineFocus && isTextFullMode.value
        ? 'fit-width'
        : defaultFocusMode
    if (polygon && focusMode === 'context') {
      editorInteractions.centerViewOnPolygon(polygon)
    } else if (polygon && focusMode === 'fit-width') {
      editorInteractions.centerViewOnPolygonFitWidth(polygon)
    }
  } else {
    syncCanvasSelection(null, null)
  }
}

function handleSelectPolyline(polylineId: string | null, options?: SelectionFocusOptions) {
  if (!polylineId) {
    stateActions.clearSelection()
    syncCanvasSelection(null, null)
    return
  }
  const index = stateActions.selectPolylineById(polylineId)
  if (index >= 0 && resolveSelectionFocusMode(options) !== 'none') {
    const polyline = polylines[index]
    syncCanvasSelection(null, polyline?.id ?? null)
    if (polyline) {
      editorInteractions.centerViewOnPolyline(polyline)
    }
  } else if (index >= 0) {
    syncCanvasSelection(null, polylines[index]?.id ?? null)
  } else {
    syncCanvasSelection(null, null)
  }
}

function handleHoverPolygon(polygonId: string | null) {
  stateActions.setHoveredPolygonId(polygonId)
  const index = polygons.findIndex(p => p.id === polygonId)
  polygonEditing.hoveredPolygonIndex.value = index >= 0 ? index : -1
  editorUiStore.setTemporaryHoverPolygonId(polygonId)
}

function handleUnhoverPolygon() {
  stateActions.setHoveredPolygonId(null)
  polygonEditing.hoveredPolygonIndex.value = -1
  editorUiStore.setTemporaryHoverPolygonId(null)
}

function handleHoverPolyline(polylineId: string | null) {
  stateActions.setHoveredPolylineId(polylineId)
  editorUiStore.setTemporaryHoverPolylineId(polylineId)
}

function handleUnhoverPolyline() {
  stateActions.setHoveredPolylineId(null)
  editorUiStore.setTemporaryHoverPolylineId(null)
}

canvasControls.selectPolygonById = handleSelectPolygon
canvasControls.selectPolylineById = handleSelectPolyline
canvasControls.hoverPolygonById = handleHoverPolygon
canvasControls.unhoverPolygon = handleUnhoverPolygon
canvasControls.hoverPolylineById = handleHoverPolyline
canvasControls.unhoverPolyline = handleUnhoverPolyline
canvasControls.contextMenuItemsForElement = (elementId, event) => {
  if (!canShowCanvasContent.value || !isCanvasWritable.value) return []
  const polygon = polygons.find(candidate => candidate.id === elementId)
  const polyline = polygon ? undefined : polylines.find(candidate => candidate.id === elementId)
  if (!polygon && !polyline) return []
  closeElementComment()
  if (polygon) editorCommands.showContextMenuForPolygon(event, polygon as RenderablePolygon)
  else editorCommands.showContextMenuForPolyline(event, polyline as RenderablePolyline)
  return mapContextMenuItems(editorCommands.contextMenuItems.value?.filter(item => item.id !== 'edit-comment'))
}
canvasControls.tableContextMenuItemsForPolygon = (polygonId, event) => {
  const polygon = polygons.find(candidate => candidate.id === polygonId)
  if (!polygon || !canShowCanvasContent.value || !isCanvasWritable.value) return []
  closeElementComment()
  editorCommands.showTableContextMenuForPolygon(event, polygon as RenderablePolygon)
  return mapContextMenuItems(editorCommands.contextMenuItems.value || [])
}

const regionIds = computed(() => polygons.map(polygon => polygon.id))
const baselineIds = computed(() => polylines.map(polyline => polyline.id))
const regionIdSet = computed(() => new Set(regionIds.value))
const baselineIdSet = computed(() => new Set(baselineIds.value))
const regionIdSignature = computed(() => regionIds.value.join('\u0000'))
const baselineIdSignature = computed(() => baselineIds.value.join('\u0000'))
const suppressViewerNavigationExit = ref(false)
let viewerStateUpdateGeneration = 0

function runSynchronizedViewerUpdate(update: () => void) {
  const generation = ++viewerStateUpdateGeneration
  suppressViewerNavigationExit.value = true
  try {
    update()
  } finally {
    void nextTick(() => {
      if (generation === viewerStateUpdateGeneration) {
        suppressViewerNavigationExit.value = false
      }
    })
  }
}

function clearSelectionAndResetToRoot() {
  stateActions.clearSelection()
  syncCanvasSelection(null, null)
  mouseInteraction.resetView()
}

function applyEditorCanvasState() {
  const presence = canvasEditorPresence.value
  if (!presence || !canShowCanvasContent.value || isCanvasEditable.value) return

  runSynchronizedViewerUpdate(() => {
    if (
      isCollaborationCanvasViewMode(presence.viewMode)
      && canvasControls.viewMode.value !== presence.viewMode
    ) {
      canvasControls.setViewMode(presence.viewMode, { persistAsLayoutPreference: false })
    }

    const selection = resolveCollaborationSelection(
      presence,
      regionIdSet.value,
      baselineIdSet.value
    )
    if (selection.status === 'missing') {
      clearSelectionAndResetToRoot()
      return
    }

    if (selection.status === 'root') {
      if (selectedRegionId.value || selectedBaselineId.value) {
        handleSelectPolygon(null, { focusMode: 'none' })
      }
    } else if (selection.kind === 'region') {
      if (selectedRegionId.value !== selection.id || selectedBaselineId.value) {
        handleSelectPolygon(selection.id, { focusMode: 'none' })
      }
    } else if (selectedBaselineId.value !== selection.id || selectedRegionId.value) {
      handleSelectPolyline(selection.id, { focusMode: 'none' })
    }

    const nextViewport = normalizeCollaborationViewport(presence.viewport)
    if (nextViewport && !sameCollaborationViewport(view, nextViewport)) {
      mouseInteraction.setView(nextViewport)
    }
  })
}

const canFollowEditor = computed(() =>
  !isCanvasEditable.value
  && Boolean(canvasEditor.value)
  && Boolean(canvasEditorPresence.value)
)
const editorFollowSyncKey = computed(() => [
  canvasEditor.value?.user.id ?? '',
  canvasEditorPresence.value?.updatedAt ?? '',
  canShowCanvasContent.value ? 'ready' : 'loading',
  regionIdSignature.value,
  baselineIdSignature.value
].join('\u0001'))
const editorFollow = useEditorFollowMode({
  canFollow: canFollowEditor,
  syncKey: editorFollowSyncKey,
  applyEditorState: applyEditorCanvasState
})
const viewerNavigationMode = editorFollow.mode
const viewerNavigationTabs = computed(() => [
  { label: 'Explore', icon: 'i-lucide-mouse-pointer-2', value: 'explore' },
  { label: 'Follow editor', icon: 'i-lucide-navigation', value: 'follow', disabled: !canFollowEditor.value }
])

function handleViewerNavigationChange(value: string | number) {
  if (value === 'explore') editorFollow.explore()
  else if (value === 'follow') editorFollow.follow()
}

function leaveFollowForLocalStateChange() {
  if (suppressViewerNavigationExit.value) return
  editorFollow.handleLocalInteraction()
}

useEditorSelectionSync({
  canvasSelection: () => [selectedRegionId.value, selectedBaselineId.value],
  localSelection: () => [getLocalSingleSelectedPolygonId(), getLocalSingleSelectedPolylineId()],
  context: () => [
    canShowCanvasContent.value,
    pageId.value,
    regionIdSignature.value,
    baselineIdSignature.value
  ],
  applyCanvasSelection: ([regionId, baselineId]) => {
    if (!canShowCanvasContent.value) return

    if (regionId) {
      if (!regionIdSet.value.has(regionId)) {
        runSynchronizedViewerUpdate(clearSelectionAndResetToRoot)
        return
      }
      if (
        polygons[selectedPolygonIndex.value]?.id !== regionId
        || selectedPolygonIds.value.length !== 1
        || selectedPolygonIds.value[0] !== regionId
      ) {
        runSynchronizedViewerUpdate(() => handleSelectPolygon(regionId, { focusMode: 'none' }))
      }
      return
    }

    if (baselineId) {
      if (!baselineIdSet.value.has(baselineId)) {
        runSynchronizedViewerUpdate(clearSelectionAndResetToRoot)
        return
      }
      if (
        polylines[selectedPolylineIndex.value]?.id !== baselineId
        || selectedPolylineIds.value.length !== 1
        || selectedPolylineIds.value[0] !== baselineId
      ) {
        runSynchronizedViewerUpdate(() => handleSelectPolyline(baselineId, { focusMode: 'none' }))
      }
    }
  },
  publishLocalSelection: ([polygonId, polylineId]) => {
    if (polygonId) {
      syncCanvasSelection(polygonId, null)
      return
    }
    if (polylineId) {
      syncCanvasSelection(null, polylineId)
      return
    }
    syncCanvasSelection(null, null)
  }
})

watch(
  () => [view.zoom, view.offsetX, view.offsetY] as const,
  leaveFollowForLocalStateChange
)

watch(
  () => canvasControls.viewMode.value,
  leaveFollowForLocalStateChange
)

watch(
  () => [selectedRegionId.value, selectedBaselineId.value] as const,
  leaveFollowForLocalStateChange
)

canvasControls.imageLoadStatus = imageLoadStatus

// Publish controls only after all runtime fields are attached.
// `session.controls` is a shallowRef, so late property mutations would not be reactive for consumers.
if (import.meta.client) {
  session.controls.value = canvasControls
}

useResizeObserver(canvas, (width, height) => {
  stateActions.updateCanvasDimensions(width, height)
  if (renderEnabled.value) {
    nextTick(() => editorRenderer.render())
  }
})

let interactionsAttached = false
let stopUiModeWatch: WatchStopHandle | null = null

function normalizeActionTargetViewMode(): 'default' | 'textline' | 'word' | 'glyph' | 'baseline' | undefined {
  const mode = canvasControls.viewMode?.value
  if (mode === 'default' || mode === 'textline' || mode === 'word' || mode === 'glyph' || mode === 'baseline') return mode
  return undefined
}

function buildActionTargetSelectionFromPolygon(clickedPolygon: RenderablePolygon): { targetSelection: ActionTargetSelection, targetSummary: string } | null {
  const currentPageId = pageId.value
  if (!currentPageId) return null

  // Actions target text lines at the finest level, so words and glyphs resolve to their line.
  let polygon: RenderablePolygon | undefined = clickedPolygon
  while (polygon && (polygon.type === PolygonType.WORD || polygon.type === PolygonType.GLYPH)) {
    const parentId: string | undefined = polygon.parentId
    polygon = parentId ? polygons.find(candidate => candidate.id === parentId) : undefined
  }
  if (!polygon) return null

  if (isTextlinePolygonType(polygon.type)) {
    return {
      targetSelection: {
        type: 'TEXT_LINE',
        pages: [{ pageId: currentPageId, regionIds: [], textLineIds: [polygon.id] }]
      },
      targetSummary: `Textline ${polygon.label || polygon.id}`
    }
  }

  return {
    targetSelection: {
      type: 'REGION',
      pages: [{ pageId: currentPageId, regionIds: [polygon.id], textLineIds: [] }]
    },
    targetSummary: `${resolveRegionLabelDisplayName(canvasLabelSet.value?.labels, polygon, polygon.label || polygon.regionKind || 'Region') ?? 'Region'} ${polygon.id}`
  }
}

function buildPageActionTargetSelection(): { targetSelection: ActionTargetSelection, targetSummary: string } | null {
  const currentPageId = pageId.value
  if (!currentPageId) return null
  return {
    targetSelection: {
      type: 'PAGE',
      pages: [{ pageId: currentPageId, regionIds: [], textLineIds: [] }]
    },
    targetSummary: 'Current page'
  }
}

function dispatchActionTargetPicked(payload: { targetSelection: ActionTargetSelection, targetSummary: string }) {
  window.dispatchEvent(new CustomEvent('larex:editor-action-target', { detail: payload }))
}

function handleActionWandMouseDown(event: MouseEvent) {
  if (isCanvasInteractionBlocked.value) return
  if (!editorUiStore.actionWandActive || event.button !== 0 || !canvas.value) return
  if (!isCanvasWritable.value) {
    editorUiStore.setActionWandActive(false)
    return
  }

  event.preventDefault()
  event.stopImmediatePropagation()
  activateEditor()

  const point = getWorldCoordsFromEvent(event, canvas.value, view, aspectRatioScale.value)
  const clickedPolygonIndex = getVisiblePolygonAtPoint(
    polygons,
    point,
    -1,
    spatialIndex,
    normalizeActionTargetViewMode(),
    new Set(hiddenPolygonIds.value)
  )

  let payload: { targetSelection: ActionTargetSelection, targetSummary: string } | null = null

  if (clickedPolygonIndex >= 0) {
    const polygon = polygons[clickedPolygonIndex]
    if (polygon) {
      payload = buildActionTargetSelectionFromPolygon(polygon)
    }
  } else {
    payload = buildPageActionTargetSelection()
  }

  editorUiStore.setActionWandActive(false)
  if (payload) {
    dispatchActionTargetPicked(payload)
  } else {
    toast.add({
      title: 'Action target unavailable',
      description: 'Open a page before running an Action.',
      color: 'warning'
    })
  }
}

function handleActionWandKeyDown(event: KeyboardEvent) {
  if (isCanvasInteractionBlocked.value) return
  if (!editorUiStore.actionWandActive || event.key !== 'Escape') return
  event.preventDefault()
  event.stopImmediatePropagation()
  editorUiStore.setActionWandActive(false)
}

function handleBlockedCanvasPointerEvent(event: Event) {
  if (!isCanvasInteractionBlocked.value) return false
  event.preventDefault()
  event.stopPropagation()
  return true
}

function handleEditorWheel(event: WheelEvent) {
  if (handleBlockedCanvasPointerEvent(event)) return
  editorFollow.handleLocalInteraction()
  editorInteractions.onWheel(event)
}

function handleEditorMouseDown(event: MouseEvent) {
  if (handleBlockedCanvasPointerEvent(event)) return
  if (event.button === 0) {
    editorFollow.handleLocalInteraction()
  }
  editorInteractions.onMouseDown(event)
}

function handleEditorDoubleClick(event: MouseEvent) {
  if (handleBlockedCanvasPointerEvent(event)) return
  editorInteractions.onDoubleClick(event)
}

let lastPointerPosition: { clientX: number, clientY: number } | null = null

function refreshHoverAtLastPointer(): void {
  if (!lastPointerPosition || isCanvasInteractionBlocked.value) return
  editorInteractions.onMouseMove(new MouseEvent('mousemove', lastPointerPosition))
}

function handleEditorMouseMove(event: MouseEvent) {
  if (isCanvasInteractionBlocked.value) {
    editorInteractions.cancelMarquee()
    return
  }
  lastPointerPosition = { clientX: event.clientX, clientY: event.clientY }
  if (contextMenuOpen.value) return
  editorInteractions.onMouseMove(event)
}

function handleEditorMouseUp(event: MouseEvent) {
  if (isCanvasInteractionBlocked.value) {
    editorInteractions.cancelMarquee()
    return
  }
  const publishClick = event.button === 0
    && isCanvasEditable.value
    && !mouseInteraction.hasMoved()
  editorInteractions.onMouseUp(event)
  if (publishClick) {
    publishEditorClick(event)
  }
}

function handleEditorMouseLeave() {
  if (isCanvasInteractionBlocked.value) {
    editorInteractions.cancelMarquee()
    return
  }
  editorInteractions.onMouseLeave()
}

function handleEditorKeyDown(event: KeyboardEvent) {
  if (event.key === 'Escape' && contextMenuOpen.value) {
    // Let the menu dismiss itself before its open-state watcher clears the items.
    return
  }

  if (isCanvasInteractionBlocked.value) return
  if (elementCommentOpen.value) {
    if (event.key === 'Escape') {
      event.preventDefault()
      closeElementComment()
    }
    return
  }

  if (
    event.key === 'Alt'
    && editorStore.activeCanvasId === props.canvasId
    && !isTypingTarget(event.target)
  ) {
    elementLabelsHeld.value = true
  }

  // The mode menu restores focus to its trigger after selecting Canvas.
  // Treat the first Tab there as correction navigation instead of toolbar traversal.
  const modeSelectorHasFocus = event.target instanceof Element
    && event.target.closest('[data-tour="context-view-selector"]') !== null
  if (
    event.key === 'Tab'
    && isTextVisualMode.value
    && editorStore.activeCanvasId === props.canvasId
    && selectedTextlinePolygon.value
    && modeSelectorHasFocus
  ) {
    event.preventDefault()
    event.stopPropagation()
    if (!navigateCanvasCorrectionTextline(event.shiftKey ? -1 : 1)) {
      queueCorrectionInputFocus()
    }
    return
  }

  if (event.key === 'Escape' && editorStore.activeCanvasId === props.canvasId) {
    editorFollow.handleLocalInteraction()
  }
  editorInteractions.onKeyDown(event)
}

function handleEditorKeyUp(event: KeyboardEvent) {
  if (event.key === 'Alt') {
    elementLabelsHeld.value = false
  }
}

function handleEditorWindowBlur() {
  elementLabelsHeld.value = false
  editorInteractions.cancelMarquee()
}

function publishEditorClick(event: MouseEvent) {
  if (!canvas.value) return

  const point = getWorldCoordsFromEvent(event, canvas.value, view, aspectRatioScale.value)
  if (!Number.isFinite(point.x) || !Number.isFinite(point.y)) return

  const clickId = `${Date.now()}:${++collaborationClickSequence}`
  collaborationClick.value = {
    id: clickId,
    x: point.x,
    y: point.y
  }
  emitPresence()

  if (collaborationClickClearTimer) {
    clearTimeout(collaborationClickClearTimer)
  }
  collaborationClickClearTimer = setTimeout(() => {
    if (collaborationClick.value?.id !== clickId) return
    collaborationClick.value = null
    emitPresence()
    collaborationClickClearTimer = null
  }, 900)
}

function attachInteractions() {
  if (interactionsAttached) return
  const el = canvas.value
  if (!el) return

  el.addEventListener('wheel', handleEditorWheel, { passive: false })
  el.addEventListener('mousedown', handleActionWandMouseDown, { capture: true })
  el.addEventListener('mousedown', activateEditor)
  el.addEventListener('mousedown', handleEditorMouseDown)
  el.addEventListener('dblclick', handleEditorDoubleClick)
  window.addEventListener('mousemove', handleEditorMouseMove)
  window.addEventListener('mouseup', handleEditorMouseUp)
  window.addEventListener('mouseleave', handleEditorMouseLeave)
  window.addEventListener('keydown', handleActionWandKeyDown, true)
  window.addEventListener('keydown', handleEditorKeyDown, true)
  window.addEventListener('keyup', handleEditorKeyUp, true)
  window.addEventListener('blur', handleEditorWindowBlur)

  interactionsAttached = true
}

function detachInteractions() {
  if (!interactionsAttached) return
  editorInteractions.cancelMarquee()
  const el = canvas.value

  if (el) {
    el.removeEventListener('wheel', handleEditorWheel)
    el.removeEventListener('mousedown', handleActionWandMouseDown, { capture: true })
    el.removeEventListener('mousedown', handleEditorMouseDown)
    el.removeEventListener('mousedown', activateEditor)
    el.removeEventListener('dblclick', handleEditorDoubleClick)
  }
  window.removeEventListener('mousemove', handleEditorMouseMove)
  window.removeEventListener('mouseup', handleEditorMouseUp)
  window.removeEventListener('mouseleave', handleEditorMouseLeave)
  window.removeEventListener('keydown', handleActionWandKeyDown, true)
  window.removeEventListener('keydown', handleEditorKeyDown, true)
  window.removeEventListener('keyup', handleEditorKeyUp, true)
  window.removeEventListener('blur', handleEditorWindowBlur)

  elementLabelsHeld.value = false

  interactionsAttached = false
}

function toScreenPoint(point: { x: number, y: number }): { x: number, y: number } | null {
  const imageSize = webglRenderer.imageSize.value
  if (!imageSize.width || !imageSize.height || !canvasDimensions.value.width || !canvasDimensions.value.height) {
    return null
  }

  const looksLikeWorldCoords = Math.abs(point.x) <= WORLD_COORD_THRESHOLD
    && Math.abs(point.y) <= WORLD_COORD_THRESHOLD
  const worldPoint = looksLikeWorldCoords ? point : imageToWorld(point, imageSize)
  const clipPoint = worldToClipCoords(worldPoint, view, aspectRatioScale.value)
  if (!Number.isFinite(clipPoint.x) || !Number.isFinite(clipPoint.y)) return null

  return {
    x: ((clipPoint.x + 1) / 2) * canvasDimensions.value.width,
    y: ((1 - clipPoint.y) / 2) * canvasDimensions.value.height
  }
}

function buildOverlayPath(points: { x: number, y: number }[], closed: boolean): { path: string, label: { x: number, y: number } } | null {
  const screenPoints = points
    .map(point => toScreenPoint(point))
    .filter((point): point is { x: number, y: number } => point !== null)

  if (screenPoints.length === 0) return null

  const path = screenPoints.map((point, index) => `${index === 0 ? 'M' : 'L'} ${point.x} ${point.y}`).join(' ')
  const closedPath = closed ? `${path} Z` : path
  const anchor = screenPoints[0] ?? { x: 0, y: 0 }

  return {
    path: closedPath,
    label: {
      x: anchor.x,
      y: anchor.y
    }
  }
}

const {
  activeGtIndex,
  activeRecognitionIndices,
  adjustCorrectionFontSize,
  applyDictionarySuggestionToGt,
  canCreateGtFromRecognition,
  canvasTextCorrectionSnapToLine,
  canvasTextCorrectionVisible,
  correctionFontSizePx,
  correctionInputValue,
  correctionOverlayContainerRef,
  correctionOverlayStyle,
  correctionTextareaMinHeightPx,
  correctionTextareaRef,
  createGtFromRecognition,
  flushPendingCorrectionCommit,
  getConfidenceClass,
  getConfidencePercent,
  getDictionarySuggestions,
  gtCodecUnknownCount,
  gtCodecUnknownSegments,
  gtUnknownDictionarySegments,
  gtUnknownDictionaryTokenCount,
  handleCorrectionOverlayKeydown,
  handleCorrectionOverlayPointerDown,
  handleCorrectionReadonlyKeydown,
  handleCorrectionTextareaBeforeInput,
  handleCorrectionTextareaBlur,
  handleCorrectionTextareaDrop,
  handleCorrectionTextareaInput,
  handleCorrectionTextareaKeydown,
  handleCorrectionTextareaPaste,
  handleUnknownDictionaryPopoverUpdate,
  hasProjectCodec,
  hasProjectDictionary,
  highlightUnknownCodecCharsModel,
  highlightUnknownDictionaryTokensModel,
  isDictionaryCheckLoadingForGt,
  isDictionarySuggestionLoading,
  navigateCanvasCorrectionTextline,
  queueCorrectionInputFocus,
  recognitionTextareaFontSizePx,
  recognitionTextareaLineHeightPx,
  recognitionTextareaMinHeightPx,
  resetCorrectionFontSize,
  selectedTextlineComment,
  selectedTextlinePolygon,
  selectedTextlineRecognitionVariants,
  showCommentsModel,
  showDiffModel,
  showRecognitionInCorrectionOverlay,
  toggleCorrectionOverlaySnapToLine,
  updateSelectedTextlineComment,
  zoomCorrectionOverlayToFit
} = useCanvasTextCorrection({
  session,
  canvasControls,
  polygons,
  selectedPolygonIds,
  selectedPolygonIndex,
  selectedPolylineIds,
  selectedPolylineIndex,
  selectedRegionId,
  pageId,
  view,
  aspectRatioScale,
  canvasDimensions,
  imageSize: webglRenderer.imageSize,
  setView: mouseInteraction.setView,
  isTextVisualMode,
  isCanvasWritable,
  canShowCanvasContent,
  toScreenPoint,
  getCommandContext
})

const activeGtLabel = computed(() => activeGtIndex.value === UNINDEXED_TEXT_INDEX ? 'GT (unindexed)' : `GT #${activeGtIndex.value}`)

canvasControls.createGtFromRecognition = createGtFromRecognition

function handleOpenKeyboardEditor(): void {
  const keyboardId = editorUiStore.selectedVirtualKeyboardId
  if (!keyboardId) {
    toast.add({ title: 'No virtual keyboard selected', color: 'warning' })
    return
  }
  navigateTo(`/virtual-keyboard/${keyboardId}`)
}

const remoteSelectionOverlays = computed(() => {
  const editorId = canvasEditor.value?.user.id
  if (!editorId) return []

  return remoteCollaborators.value.flatMap((member) => {
    if (member.user.id !== editorId) return []

    const selectionId = member.presence?.selectionId
    const selectionKind = member.presence?.selectionKind
    if (!selectionId || !selectionKind) return []

    const color = getCollaborationColor(member.user.id)
    const label = member.user.displayName

    if (selectionKind === 'region') {
      const polygon = polygons.find(item => item.id === selectionId)
      if (!polygon) return []

      const overlay = buildOverlayPath(polygon.points, true)
      if (!overlay) return []

      return [{
        key: `${member.user.id}:${selectionId}`,
        color,
        label,
        path: overlay.path,
        labelX: overlay.label.x,
        labelY: overlay.label.y
      }]
    }

    const polyline = polylines.find(item => item.id === selectionId)
    if (!polyline) return []

    const overlay = buildOverlayPath(polyline.points, false)
    if (!overlay) return []

    return [{
      key: `${member.user.id}:${selectionId}`,
      color,
      label,
      path: overlay.path,
      labelX: overlay.label.x,
      labelY: overlay.label.y
    }]
  })
})

function collaborationPointToScreen(point: unknown): { x: number, y: number } | null {
  if (!point || typeof point !== 'object') return null
  const candidate = point as { x?: unknown, y?: unknown }
  if (
    typeof candidate.x !== 'number'
    || typeof candidate.y !== 'number'
    || !Number.isFinite(candidate.x)
    || !Number.isFinite(candidate.y)
  ) {
    return null
  }

  const clipPoint = worldToClipCoords(
    { x: candidate.x, y: candidate.y },
    view,
    aspectRatioScale.value
  )
  const screenPoint = {
    x: ((clipPoint.x + 1) / 2) * canvasDimensions.value.width,
    y: ((1 - clipPoint.y) / 2) * canvasDimensions.value.height
  }
  if (
    !Number.isFinite(screenPoint.x)
    || !Number.isFinite(screenPoint.y)
    || screenPoint.x < 0
    || screenPoint.y < 0
    || screenPoint.x > canvasDimensions.value.width
    || screenPoint.y > canvasDimensions.value.height
  ) {
    return null
  }

  return screenPoint
}

const remoteCursorOverlays = computed(() => {
  const editor = canvasEditor.value
  const presence = canvasEditorPresence.value
  if (isCanvasEditable.value || !editor || !presence || presence.active !== true) return []

  const screenPoint = collaborationPointToScreen(presence.cursor)
  if (!screenPoint) return []

  return [{
    key: `${editor.user.id}:cursor`,
    color: getCollaborationColor(editor.user.id),
    label: editor.user.displayName,
    x: screenPoint.x,
    y: screenPoint.y
  }]
})

const remoteClickOverlays = computed(() => {
  const editor = canvasEditor.value
  const presence = canvasEditorPresence.value
  const click = presence?.click
  if (
    isCanvasEditable.value
    || !editor
    || !presence
    || presence.active !== true
    || !click
    || typeof click.id !== 'string'
  ) {
    return []
  }

  const screenPoint = collaborationPointToScreen(click)
  if (!screenPoint) return []

  return [{
    key: `${editor.user.id}:click:${click.id}`,
    color: getCollaborationColor(editor.user.id),
    x: screenPoint.x,
    y: screenPoint.y
  }]
})

async function handleRequestTakeover(force = false, handoffMode: 'save' | 'discard' = 'discard') {
  if (isTakeoverActionPending.value) return
  isTakeoverActionPending.value = true

  const outcome = await collaboration.requestTakeover(props.canvasId, force, handoffMode)
    .finally(() => {
      isTakeoverActionPending.value = false
    })

  if (!outcome) {
    toast.add({
      title: handoffMode === 'save' ? 'Save and takeover failed' : 'Request failed',
      description: handoffMode === 'save'
        ? 'The annotations could not be saved, so the edit lock was not transferred. Please try again.'
        : 'Could not send the edit transfer request.',
      color: 'error'
    })
    return
  }

  if (outcome === 'FORBIDDEN' || outcome === 'CONFLICT') {
    toast.add({
      title: outcome === 'FORBIDDEN' ? 'Request not permitted' : 'Edit request conflict',
      description: outcome === 'FORBIDDEN'
        ? 'You do not have permission to take over editing this page.'
        : 'Edit access changed or another request is pending. Review the current annotations and try again.',
      color: outcome === 'FORBIDDEN' ? 'error' : 'warning'
    })
    return
  }

  forceTakeoverModalOpen.value = false
  toast.add({
    title: outcome === 'GRANTED' ? 'Edit lock acquired' : 'Edit request sent',
    description: outcome === 'GRANTED'
      ? handoffMode === 'save' ? 'The current annotations were saved. You can now edit this page.' : 'You can now edit this page.'
      : 'The current editor has been notified.',
    color: outcome === 'GRANTED' ? 'success' : (force ? 'warning' : 'info')
  })
}

async function handleRespondToTakeover(decision: 'accept' | 'decline', handoffMode: 'save' | 'discard' = 'save') {
  if (isTakeoverActionPending.value) return
  const canvas = canvasState.value
  if (!canvas) return

  isTakeoverActionPending.value = true
  try {
    if (decision === 'accept') {
      if (handoffMode === 'save') {
        const saved = await editorStore.saveAnnotations(props.canvasId)
        if (!saved) {
          toast.add({
            title: 'Transfer cancelled',
            description: 'The annotations could not be saved, so the edit lock was not transferred.',
            color: 'error'
          })
          return
        }
      } else if (canvas.projectId && canvas.pageId) {
        const reloaded = await collaboration.reloadCanvasDocument(props.canvasId)
        if (!reloaded) {
          toast.add({
            title: 'Transfer cancelled',
            description: 'The persisted page could not be restored before transferring the edit lock.',
            color: 'error'
          })
          return
        }
      } else {
        toast.add({
          title: 'Transfer cancelled',
          description: 'The persisted page could not be identified before transferring the edit lock.',
          color: 'error'
        })
        return
      }
    }

    const outcome = await collaboration.respondToTakeover(props.canvasId, decision, handoffMode)
    if (!outcome || outcome === 'FORBIDDEN' || outcome === 'CONFLICT') {
      toast.add({
        title: 'Response failed',
        description: outcome === 'FORBIDDEN'
          ? 'Only the current editor can respond to this request.'
          : outcome === 'CONFLICT'
            ? 'The edit request is no longer pending.'
            : 'Could not respond to the edit request.',
        color: 'error'
      })
    }
  } finally {
    isTakeoverActionPending.value = false
  }
}

async function handleResyncRoom() {
  await collaboration.reloadCanvasDocument(props.canvasId)
  emitPresence()
}

async function handleReclaimEdit() {
  const reclaimed = await collaboration.reclaimCanvasEdit(props.canvasId)
  if (!reclaimed) {
    toast.add({
      title: 'Reclaim failed',
      description: 'Could not reclaim the edit lock for this page.',
      color: 'error'
    })
    return
  }

  toast.add({
    title: 'Edit lock reclaimed',
    description: 'You can edit this page again.',
    color: 'success'
  })
}

watch(
  () => isCollaborationHeavyInteraction.value,
  (busy) => {
    collaborationSyncSuspended.value = busy
    collaboration.setCanvasSyncSuspended(props.canvasId, busy)

    if (!busy) {
      emitPresence()
    }
  },
  { immediate: true }
)

watch(
  () => collaboration.isCollaborativeCanvas(props.canvasId),
  (ready) => {
    if (ready) {
      emitPresence()
    }
  },
  { immediate: true }
)

watch(
  () => isCanvasEditable.value
    ? [
        view.zoom,
        view.offsetX,
        view.offsetY,
        mouseInteraction.actionState.position.x,
        mouseInteraction.actionState.position.y,
        mouseInteraction.actionState.action,
        selectedRegionId.value,
        selectedBaselineId.value,
        canvasControls.viewMode.value,
        collaborationClick.value?.id ?? null,
        canvasState.value?.imageVariantId ?? null,
        editorStore.activeCanvasId === props.canvasId,
        effectiveUiMode.value
      ]
    : [
        canvasState.value?.imageVariantId ?? null,
        editorStore.activeCanvasId === props.canvasId,
        projectId.value,
        pageId.value,
        xmlFileId.value
      ],
  () => {
    emitPresence()
  }
)

onMounted(() => {
  editorStore.registerCanvas(props.canvasId)

  try {
    webglRenderer.initGL(triangulatePolygon)
  } catch (error) {
    if (!(error instanceof DisplayLimitError)) throw error
  }
  registerGeometryCacheManager(props.canvasId, {
    invalidate: webglRenderer.invalidateGeometry,
    invalidateMultiple: webglRenderer.invalidateMultipleGeometry,
    clear: webglRenderer.clearGeometryCache,
    prune: webglRenderer.pruneGeometryCache,
    getStats: webglRenderer.getGeometryCacheStats
  })

  void loadCanvasImage(currentImageSrc.value)

  if (canvas.value) {
    canvasDimensions.value = {
      width: canvas.value.clientWidth,
      height: canvas.value.clientHeight
    }
  }

  editorRenderer.setupRenderWatches()
  editorRenderer.setupCursorWatches()
  editorRenderer.setupReadingOrderAnimationWatch()

  stopUiModeWatch = watch(
    () => [effectiveUiMode.value, isTextCanvasMode.value, canReceiveCanvasInput.value] as const,
    ([mode, textCanvasMode, canReceiveInput]) => {
      if ((mode === 'text' && !textCanvasMode) || !canReceiveInput) {
        detachInteractions()
        webglRenderer.stopRenderLoop()
        stateActions.setHoveredPolygonId(null)
        editorUiStore.setTemporaryHoverPolygonId(null)
        editorUiStore.setTemporaryHoverPolylineId(null)
        return
      }

      attachInteractions()
      nextTick(() => editorRenderer.render())
    },
    { immediate: true }
  )

  if (renderEnabled.value) {
    nextTick(() => editorRenderer.render())
  }
})

onBeforeUnmount(() => {
  imageLoadRequestId.value += 1
  if (collaborationClickClearTimer) {
    clearTimeout(collaborationClickClearTimer)
    collaborationClickClearTimer = null
  }

  if (stopUiModeWatch) stopUiModeWatch()

  stopActionProcessingAnimation()
  mouseInteraction.cleanup()
  webglRenderer.cleanup()

  detachInteractions()
  collaboration.setCanvasSyncSuspended(props.canvasId, false)

  unregisterGeometryCacheManager(props.canvasId)

  session.controls.value = null
})

watch([() => props.src, () => canvasState.value?.originalImage], ([newSrc], [oldSrc]) => {
  if (!newSrc) return
  currentImageSrc.value = newSrc
  if (newSrc !== oldSrc && canvasState.value?.originalImage) {
    editorStore.setCanvasOriginalImage(props.canvasId, false)
    return
  }
  void loadCanvasImage(newSrc)
})
</script>

<template>
  <div class="relative w-full h-full flex flex-col min-h-0">
    <UModal
      v-model:open="forceTakeoverModalOpen"
      title="Force takeover"
      description="Choose what happens to the current annotations before taking edit access."
      :dismissible="!isTakeoverActionPending"
      :close="!isTakeoverActionPending"
    >
      <template #body>
        <p class="text-sm text-toned">
          Save the current live annotations before taking over, or discard unsaved changes and reload the last saved version.
        </p>
        <p v-if="!canSaveBeforeTakeover" class="mt-3 text-sm text-warning">
          Saving is unavailable until the current live annotations are synchronized. Close this dialog and resync the page if needed.
        </p>
      </template>
      <template #footer>
        <div class="flex w-full flex-wrap justify-end gap-2">
          <UiDialogAction
            shortcut="cancel"
            color="neutral"
            variant="ghost"
            :disabled="isTakeoverActionPending"
            @click="forceTakeoverModalOpen = false"
          >
            Cancel
          </UiDialogAction>
          <UiDialogAction
            shortcut="discard"
            color="error"
            variant="outline"
            :disabled="isTakeoverActionPending || !canForceTakeover"
            @click="handleRequestTakeover(true, 'discard')"
          >
            Discard and take over
          </UiDialogAction>
          <UiDialogAction
            shortcut="primary"
            icon="i-lucide-save"
            :loading="isTakeoverActionPending"
            :disabled="isTakeoverActionPending || !canSaveBeforeTakeover"
            @click="handleRequestTakeover(true, 'save')"
          >
            Save and take over
          </UiDialogAction>
        </div>
      </template>
    </UModal>
    <div
      class="pointer-events-none absolute left-1/2 top-3 z-[950] flex w-max max-w-[calc(100%-1.5rem)] -translate-x-1/2 flex-col items-center gap-2"
      role="status"
      aria-live="polite"
    >
      <Transition name="fade">
        <div
          v-if="pageLockActionName"
          class="editor-status-pill"
        >
          <div class="editor-status-badge">
            <Icon name="i-lucide-loader-2" class="h-3.5 w-3.5 animate-spin" />
            <span class="font-medium">Action running</span>
          </div>
          <span class="editor-status-message font-medium" :title="pageLockActionName">{{ pageLockActionName }}</span>
        </div>
      </Transition>

      <div
        v-if="!isActionResultTransitionVisible && !pageLockReason && !isCanvasEditable && hasCanvasLeaseExpiredLocally && canReclaimCanvasEdit"
        class="editor-status-pill"
      >
        <div class="editor-status-badge">
          <div class="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-amber-500/12 text-amber-400">
            <Icon name="i-lucide-rotate-ccw" class="h-3 w-3" />
          </div>
          <span class="font-medium">Edit lock expired</span>
        </div>
        <span class="editor-status-message">This page is free again.</span>

        <div class="editor-status-actions">
          <UButton
            size="xs"
            color="neutral"
            variant="outline"
            class="editor-status-button"
            label="Reclaim Edit"
            @click="handleReclaimEdit"
          />
        </div>
      </div>

      <div
        v-else-if="pageLockReason && !pageLockActionName"
        class="editor-status-pill"
      >
        <div class="editor-status-badge">
          <Icon name="i-lucide-lock" class="size-3.5 shrink-0" />
          <span>Read-only</span>
        </div>
        <span class="editor-status-message" :title="pageLockDescription ?? undefined">{{ pageLockDescription }}</span>
      </div>

      <div
        v-else-if="!isActionResultTransitionVisible && !pageLockReason && !isCanvasEditable && canvasEditor"
        class="editor-status-pill"
      >
        <div class="editor-status-badge">
          <Icon name="i-lucide-lock" class="size-3.5 shrink-0" />
          <span>Read-only</span>
        </div>
        <span class="editor-status-message">
          {{ canvasEditor.user.displayName }} currently holds the edit lock.
        </span>

        <UTabs
          :model-value="viewerNavigationMode"
          :items="viewerNavigationTabs"
          :content="false"
          color="neutral"
          variant="pill"
          size="xs"
          class="editor-read-only-tabs"
          :ui="{ leadingIcon: 'size-3.5 shrink-0' }"
          @update:model-value="handleViewerNavigationChange"
        />
        <div v-if="canRequestTakeover || canForceTakeover" class="editor-status-actions">
          <UButton
            v-if="canRequestTakeover"
            size="xs"
            color="neutral"
            variant="ghost"
            class="editor-status-button"
            :ui="{ leadingIcon: 'size-3.5 shrink-0' }"
            icon="i-lucide-pencil-line"
            label="Request edit"
            :loading="isTakeoverActionPending"
            :disabled="isTakeoverActionPending"
            @click="handleRequestTakeover(false)"
          />
          <UButton
            v-if="canForceTakeover"
            size="xs"
            color="neutral"
            variant="ghost"
            class="editor-status-button"
            :ui="{ leadingIcon: 'size-3.5 shrink-0 text-error' }"
            icon="i-lucide-octagon-alert"
            label="Force takeover"
            :loading="isTakeoverActionPending"
            :disabled="isTakeoverActionPending"
            @click="forceTakeoverModalOpen = true"
          />
        </div>
      </div>

      <div
        v-else-if="!isActionResultTransitionVisible && !pageLockReason && !isCanvasEditable"
        class="editor-status-pill"
      >
        <div class="editor-status-badge">
          <Icon name="i-lucide-lock" class="size-3.5 shrink-0" />
          <span>Read-only</span>
        </div>
        <span class="editor-status-message">Editing is disabled for this page.</span>
      </div>

      <div
        v-if="isCanvasEditable && isCanvasLeaseExpiringSoon"
        class="editor-status-pill"
      >
        <div class="editor-status-badge">
          <div class="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-amber-500/12 text-amber-400">
            <Icon name="i-lucide-clock-3" class="h-3 w-3" />
          </div>
          <span class="font-medium">Edit lock expiring</span>
        </div>
        <span class="editor-status-message">
          {{ canvasLeaseSecondsUntilExpiry ?? 0 }}s remaining unless the heartbeat resumes.
        </span>
      </div>

      <div
        v-if="isCanvasEditable && pendingTakeover"
        class="editor-status-pill"
      >
        <div class="editor-status-badge">
          <div class="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-amber-500/12 text-amber-400">
            <Icon name="i-lucide-arrow-right-left" class="h-3 w-3" />
          </div>
          <span class="font-medium">Edit requested</span>
        </div>
        <span class="editor-status-message">
          {{ pendingTakeover.requester.displayName }} requested access.
        </span>

        <div class="editor-status-actions">
          <UButton
            size="xs"
            color="neutral"
            variant="outline"
            class="editor-status-button"
            label="Decline"
            :disabled="isTakeoverActionPending"
            @click="handleRespondToTakeover('decline')"
          />
          <UButton
            size="xs"
            color="neutral"
            variant="outline"
            class="editor-status-button"
            label="Discard + Transfer"
            :disabled="isTakeoverActionPending"
            @click="handleRespondToTakeover('accept', 'discard')"
          />
          <UButton
            size="xs"
            color="neutral"
            variant="outline"
            class="editor-status-button"
            label="Save + Transfer"
            :loading="isTakeoverActionPending"
            :disabled="isTakeoverActionPending"
            @click="handleRespondToTakeover('accept', 'save')"
          />
        </div>
      </div>

      <div
        v-if="isCollaborationResyncRequired"
        class="editor-status-pill"
      >
        <div class="editor-status-badge">
          <div class="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-amber-500/12 text-amber-400">
            <Icon name="i-lucide-alert-triangle" class="h-3 w-3" />
          </div>
          <span class="font-medium">Out of sync</span>
        </div>
        <span class="editor-status-message">
          Another save or restore changed the persisted XML revision.
        </span>

        <div class="editor-status-actions">
          <UButton
            size="xs"
            color="neutral"
            variant="outline"
            class="editor-status-button"
            @click="handleResyncRoom"
          >
            Resync
          </UButton>
        </div>
      </div>

      <div
        v-if="regionLabelConflictCount > 0"
        class="editor-status-pill"
      >
        <div class="editor-status-badge editor-status-badge-error">
          <Icon name="i-lucide-tags" class="size-3.5 shrink-0" />
          <span class="font-medium">Label conflicts</span>
        </div>
        <span class="editor-status-message">
          {{ regionLabelConflictCount }} region{{ regionLabelConflictCount === 1 ? '' : 's' }} use
          {{ regionLabelConflictGroups.length }} mapping{{ regionLabelConflictGroups.length === 1 ? '' : 's' }}
          outside {{ canvasLabelSet?.name }}.
        </span>

        <UButton
          size="xs"
          color="neutral"
          variant="outline"
          icon="i-lucide-wand-sparkles"
          class="editor-status-button"
          label="Resolve labels"
          @click="openLabelConflictResolver"
        />
      </div>
    </div>

    <div ref="correctionOverlayContainerRef" class="relative isolate flex-1 min-h-0 overflow-hidden" :class="{ 'editor-checkerboard': showCheckerboard }">
      <div class="absolute inset-0 pointer-events-none" :style="{ backgroundColor: editorBackgroundColor }" />
      <UContextMenu
        v-model:open="contextMenuOpen"
        :items="contextMenuItems"
        :content="{ onCloseAutoFocus: handleContextMenuCloseAutoFocus }"
        :ui="{ content: 'min-w-48' }"
      >
        <template #default>
          <canvas
            ref="canvas"
            :data-render-average-ms="exposeRenderDiagnostics && renderStats ? renderStats.averageFrameTime.toFixed(3) : undefined"
            :data-render-max-ms="exposeRenderDiagnostics && renderStats ? renderStats.maxFrameTime.toFixed(3) : undefined"
            :data-render-total="exposeRenderDiagnostics && renderStats ? renderStats.totalRenders : undefined"
            :data-render-batched="exposeRenderDiagnostics && renderStats ? renderStats.batchedRenders : undefined"
            :data-render-reason="exposeRenderDiagnostics && renderStats ? renderStats.lastRenderReason ?? undefined : undefined"
            class="block w-full h-full bg-transparent relative z-10"
            :class="[
              canReceiveCanvasInput && canShowCanvasContent ? 'cursor-grab' : 'cursor-default pointer-events-none',
              canDisplayCanvasContent ? 'opacity-100' : 'opacity-0'
            ]"
            @contextmenu="handleEditorCanvasContextMenu"
          />
        </template>
        <template #item-leading="{ item }">
          <div class="mr-2 flex items-center gap-1 shrink-0">
            <span v-if="item.dotColor" class="h-2.5 w-2.5 rounded-sm border border-neutral-300" :style="{ backgroundColor: item.dotColor }" />
            <Icon v-if="item.icon" :name="item.icon" class="h-4 w-4" />
            <span v-else class="w-4" />
          </div>
        </template>
      </UContextMenu>

      <UPopover
        :open="elementCommentOpen"
        :reference="elementCommentReference ?? undefined"
        :content="{ side: 'right', align: 'start', sideOffset: 8 }"
        @update:open="(open: boolean) => { if (!open) closeElementComment() }"
      >
        <template #content>
          <div class="w-80 max-w-[calc(100vw-2rem)] space-y-3 p-3">
            <label for="element-comment-input" class="block text-sm font-medium text-highlighted">{{ elementCommentLabel }}</label>
            <UTextarea
              id="element-comment-input"
              v-model="elementCommentDraft"
              autofocus
              autoresize
              :rows="4"
              placeholder="Enter comment..."
              :disabled="!isCanvasWritable"
            />
            <div class="flex justify-end gap-2">
              <UButton
                type="button"
                color="neutral"
                variant="ghost"
                size="sm"
                @click="closeElementComment"
              >
                Cancel
              </UButton>
              <UButton
                type="button"
                color="primary"
                size="sm"
                :disabled="!isCanvasWritable"
                @click="saveElementComment"
              >
                Save
              </UButton>
            </div>
          </div>
        </template>
      </UPopover>

      <div
        v-if="isCanvasInteractionBlocked"
        class="absolute inset-0 z-[960] cursor-default"
        aria-hidden="true"
        @wheel.prevent.stop
        @mousedown.prevent.stop
        @mouseup.prevent.stop
        @mousemove.prevent.stop
        @dblclick.prevent.stop
        @contextmenu.prevent.stop
        @pointerdown.prevent.stop
        @pointermove.prevent.stop
        @pointerup.prevent.stop
        @pointercancel.prevent.stop
        @scroll.prevent.stop
      />

      <div
        v-if="canvasTextCorrectionVisible && correctionOverlayStyle"
        class="absolute z-[930] max-h-[72vh] overflow-y-auto rounded-md border border-default bg-default p-2.5 shadow-xl"
        :style="correctionOverlayStyle"
        @mousedown.stop
        @click.stop
        @keydown.capture="handleCorrectionOverlayKeydown"
      >
        <div class="mb-1.5 flex flex-wrap items-center justify-between gap-2 text-[11px]">
          <div class="flex min-w-0 flex-wrap items-center gap-2">
            <button
              type="button"
              class="inline-flex h-6 w-6 items-center justify-center rounded-sm text-muted transition hover:bg-muted/60 hover:text-default cursor-move"
              title="Drag overlay"
              @pointerdown.stop.prevent="handleCorrectionOverlayPointerDown"
            >
              <Icon name="i-lucide-grip-horizontal" class="h-3.5 w-3.5" />
            </button>
            <UButton
              size="xs"
              color="neutral"
              :variant="canvasTextCorrectionSnapToLine ? 'soft' : 'ghost'"
              :icon="canvasTextCorrectionSnapToLine ? 'i-lucide-link-2' : 'i-lucide-unlink-2'"
              :title="canvasTextCorrectionSnapToLine ? 'Snap to selected line is enabled' : 'Snap to selected line is disabled'"
              @click="toggleCorrectionOverlaySnapToLine"
            >
              Snap
            </UButton>
            <UButton
              size="xs"
              color="neutral"
              variant="ghost"
              icon="i-lucide-scan-search"
              title="Zoom to fit the selected line"
              @click="zoomCorrectionOverlayToFit"
            >
              Fit
            </UButton>
            <UTooltip v-if="canCreateGtFromRecognition" :delay-duration="0" text="Create GT from first recognition variant">
              <UButton
                size="xs"
                color="success"
                variant="soft"
                icon="i-lucide-copy-plus"
                :disabled="!isCanvasWritable"
                @click="createGtFromRecognition"
              >
                Copy to GT
                <template #trailing>
                  <EditorShortcutKbds command="createGtFromRecognition" />
                </template>
              </UButton>
            </UTooltip>
            <span class="font-medium text-muted">{{ activeGtLabel }}</span>
            <span class="text-muted">{{ correctionFontSizePx }}px</span>
            <div class="flex items-center gap-1">
              <UButton
                size="xs"
                variant="ghost"
                color="neutral"
                icon="i-lucide-minus"
                title="Decrease font size"
                :disabled="correctionFontSizePx <= CORRECTION_FONT_MIN"
                @click="adjustCorrectionFontSize(-2)"
              />
              <UButton
                size="xs"
                variant="ghost"
                color="neutral"
                icon="i-lucide-plus"
                title="Increase font size"
                :disabled="correctionFontSizePx >= CORRECTION_FONT_MAX"
                @click="adjustCorrectionFontSize(2)"
              />
              <UButton
                size="xs"
                variant="ghost"
                color="neutral"
                icon="i-lucide-rotate-ccw"
                title="Reset font size"
                @click="resetCorrectionFontSize"
              />
            </div>
          </div>
          <div class="flex items-center gap-2 min-w-0">
            <EditorTextSharedCommentPopover
              v-if="selectedTextlinePolygon"
              :key="selectedTextlinePolygon.id"
              :textline-id="selectedTextlinePolygon.id"
              :comment="selectedTextlinePolygon.comments"
              :read-only="!isCanvasWritable"
              icon-only
              @update:open="(open: boolean) => { if (open) flushPendingCorrectionCommit() }"
              @save="updateSelectedTextlineComment"
            />
            <UButton
              size="xs"
              variant="ghost"
              color="neutral"
              icon="i-lucide-keyboard"
              title="Open virtual keyboard editor"
              @click="handleOpenKeyboardEditor"
            />
            <span class="truncate text-muted max-w-56">{{ selectedTextlinePolygon?.id }}</span>
          </div>
        </div>
        <textarea
          ref="correctionTextareaRef"
          :value="correctionInputValue"
          rows="1"
          wrap="off"
          class="w-full min-h-10 resize-none overflow-x-auto whitespace-nowrap rounded-sm border border-emerald-300 bg-emerald-100/95 px-2.5 py-2 font-junicode text-default outline-none transition focus:border-primary/50 focus:ring-1 focus:ring-primary/20 dark:bg-emerald-900/90"
          :style="{ fontSize: `${correctionFontSizePx}px`, lineHeight: `${Math.round(correctionFontSizePx * 1.2)}px`, minHeight: `${correctionTextareaMinHeightPx}px` }"
          :readonly="!isCanvasWritable"
          :disabled="!isCanvasWritable"
          spellcheck="false"
          @keydown="handleCorrectionTextareaKeydown"
          @beforeinput="handleCorrectionTextareaBeforeInput"
          @paste="handleCorrectionTextareaPaste"
          @drop="handleCorrectionTextareaDrop"
          @input="handleCorrectionTextareaInput"
          @blur="handleCorrectionTextareaBlur"
        />

        <div
          v-if="highlightUnknownCodecCharsModel && hasProjectCodec"
          class="mt-2 rounded-sm border border-default bg-muted/20 p-2"
        >
          <div class="mb-1 flex items-center justify-between gap-2">
            <span class="text-xs text-muted">Codec check</span>
            <UBadge
              :color="gtCodecUnknownCount > 0 ? 'warning' : 'success'"
              variant="soft"
              size="xs"
            >
              {{ gtCodecUnknownCount }} unknown
            </UBadge>
          </div>
          <div
            class="break-all font-junicode text-sm"
            :style="{ fontSize: `${Math.max(14, Math.round(correctionFontSizePx * 0.68))}px`, lineHeight: `${Math.max(18, Math.round(correctionFontSizePx * 0.8))}px` }"
          >
            <template v-for="(segment, segmentIndex) in gtCodecUnknownSegments" :key="`gt_codec_${segmentIndex}`">
              <span
                v-if="segment.unknown"
                class="rounded-sm bg-warning/20 px-0.5 text-warning-700 dark:text-warning-300"
              >
                {{ segment.text }}
              </span>
              <span v-else>{{ segment.text }}</span>
            </template>
          </div>
        </div>

        <div
          v-if="highlightUnknownDictionaryTokensModel && hasProjectDictionary"
          class="mt-2 rounded-sm border border-default bg-muted/20 p-2"
        >
          <div class="mb-1 flex items-center justify-between gap-2">
            <span class="text-xs text-muted">Dictionary check</span>
            <USkeleton v-if="isDictionaryCheckLoadingForGt" class="h-5 w-16" />
            <UBadge
              v-else
              :color="gtUnknownDictionaryTokenCount > 0 ? 'warning' : 'success'"
              variant="soft"
              size="xs"
            >
              {{ gtUnknownDictionaryTokenCount }} unknown
            </UBadge>
          </div>
          <div
            class="break-words font-junicode text-sm"
            :style="{ fontSize: `${Math.max(14, Math.round(correctionFontSizePx * 0.68))}px`, lineHeight: `${Math.max(18, Math.round(correctionFontSizePx * 0.8))}px` }"
          >
            <template v-for="(segment, segmentIndex) in gtUnknownDictionarySegments" :key="`gt_dict_${segmentIndex}`">
              <UPopover
                v-if="segment.unknown"
                mode="hover"
                :content="{ side: 'top', align: 'start', sideOffset: 8 }"
                @update:open="(open: boolean) => handleUnknownDictionaryPopoverUpdate(open, segment.text)"
              >
                <span class="cursor-help text-warning-700 underline decoration-warning decoration-2 underline-offset-2 dark:text-warning-300">
                  {{ segment.text }}
                </span>
                <template #content>
                  <div class="min-w-56 max-w-96 space-y-2 p-2">
                    <div class="text-xs font-medium text-muted">
                      Dictionary suggestions
                    </div>
                    <div v-if="isDictionarySuggestionLoading(segment.text)" class="space-y-2">
                      <USkeleton class="h-6 w-full" />
                      <USkeleton class="h-6 w-2/3" />
                    </div>
                    <div v-else-if="getDictionarySuggestions(segment.text).length > 0" class="flex flex-wrap gap-1">
                      <UButton
                        v-for="suggestion in getDictionarySuggestions(segment.text)"
                        :key="`${segment.text}_${suggestion}`"
                        color="neutral"
                        variant="soft"
                        size="xs"
                        :disabled="!isCanvasWritable"
                        @click.stop="applyDictionarySuggestionToGt(segment.start, segment.end, suggestion)"
                      >
                        {{ suggestion }}
                      </UButton>
                    </div>
                    <div v-else class="text-xs text-muted">
                      No suggestions available.
                    </div>
                  </div>
                </template>
              </UPopover>
              <span v-else>{{ segment.text }}</span>
            </template>
          </div>
        </div>

        <div
          v-if="showCommentsModel && selectedTextlineComment.length > 0"
          class="mt-2 rounded-sm border border-amber-200/70 bg-amber-50/70 px-2 py-1.5 dark:border-amber-800/70 dark:bg-amber-950/25"
        >
          <p class="text-[11px] font-medium uppercase tracking-wide text-amber-800/90 dark:text-amber-200/90">
            Comment
          </p>
          <p class="mt-0.5 whitespace-pre-wrap break-words text-xs text-amber-900/90 dark:text-amber-100/90">
            {{ selectedTextlineComment }}
          </p>
        </div>

        <div v-if="showRecognitionInCorrectionOverlay" class="mt-2 space-y-2">
          <div
            v-for="recognition in selectedTextlineRecognitionVariants"
            :key="recognition.key"
            class="rounded-sm border border-default bg-elevated/60 p-2"
          >
            <div class="mb-1 flex items-center justify-between gap-2 text-[11px]">
              <span class="font-medium text-muted">{{ recognition.label }}</span>
              <UBadge
                v-if="getConfidencePercent(recognition.confidence) !== undefined"
                variant="outline"
                class="text-[10px] px-1.5 py-0"
                :class="getConfidenceClass(recognition.confidence)"
              >
                {{ getConfidencePercent(recognition.confidence) }}%
              </UBadge>
            </div>

            <textarea
              :value="recognition.unicode"
              rows="1"
              wrap="off"
              class="w-full min-h-9 resize-none overflow-x-auto whitespace-nowrap rounded-sm border border-default bg-default px-2 py-1.5 font-junicode text-default/95 outline-none"
              :style="{ fontSize: `${recognitionTextareaFontSizePx}px`, lineHeight: `${recognitionTextareaLineHeightPx}px`, minHeight: `${recognitionTextareaMinHeightPx}px` }"
              readonly
              spellcheck="false"
              @keydown="handleCorrectionReadonlyKeydown"
            />

            <div
              v-if="showDiffModel && recognition.diff.length > 0"
              class="mt-1 rounded-sm border border-default bg-muted/30 p-1.5 font-mono"
              :style="{ fontSize: `${recognitionTextareaFontSizePx}px`, lineHeight: `${recognitionTextareaLineHeightPx}px` }"
            >
              <template v-for="(segment, segmentIndex) in recognition.diff" :key="`${recognition.key}_${segment.type}_${segmentIndex}`">
                <span v-if="segment.type === 'equal'" class="text-default">{{ segment.text }}</span>
                <span v-else-if="segment.type === 'delete'" class="rounded bg-red-500/10 px-0.5 text-red-500 line-through">
                  {{ segment.text }}
                </span>
                <span v-else class="rounded-sm bg-green-500/10 px-0.5 font-semibold text-green-500">
                  +{{ segment.text }}
                </span>
              </template>
            </div>

            <div
              v-if="showCommentsModel && recognition.comments && recognition.comments.length > 0"
              class="mt-1 rounded-sm border border-amber-200/70 bg-amber-50/70 px-2 py-1 dark:border-amber-800/70 dark:bg-amber-950/25"
            >
              <p class="text-[11px] font-medium uppercase tracking-wide text-amber-800/90 dark:text-amber-200/90">
                Variant Comment
              </p>
              <p class="mt-0.5 whitespace-pre-wrap break-words text-xs text-amber-900/90 dark:text-amber-100/90">
                {{ recognition.comments }}
              </p>
            </div>
          </div>

          <div
            v-if="selectedTextlineRecognitionVariants.length === 0"
            class="rounded-sm border border-default bg-muted/20 px-2 py-1.5 text-xs text-muted"
          >
            No recognition variants found for indices {{ activeRecognitionIndices.join(', ') }}.
          </div>
        </div>
      </div>

      <Transition name="fade">
        <div
          v-if="showCanvasReadinessOverlay"
          class="absolute inset-0 z-40 flex items-center justify-center overflow-hidden bg-default/95"
          aria-live="polite"
          @wheel.prevent.stop
          @contextmenu.prevent.stop
        >
          <UEmpty
            v-if="canvasDisplayLimitCopy"
            variant="naked"
            :icon="canvasDisplayLimitCopy.icon"
            :title="canvasDisplayLimitCopy.title"
            :description="canvasDisplayLimitCopy.description"
            :actions="canvasDisplayLimitActions"
            :ui="{ description: 'text-toned' }"
            role="alert"
          />

          <template v-else-if="hasImageLoadError">
            <div class="flex max-w-sm flex-col items-center gap-3 rounded-md border border-error/30 bg-default px-5 py-4 text-center shadow-xl">
              <div class="flex h-10 w-10 items-center justify-center rounded-full bg-error/10 text-error">
                <Icon name="i-lucide-image-off" class="h-5 w-5" />
              </div>
              <div class="space-y-1">
                <p class="text-sm font-medium text-highlighted">
                  {{ canvasReadinessLabel }}
                </p>
                <p class="text-xs text-muted">
                  {{ canvasImageErrorDescription }}
                </p>
              </div>
              <UButton
                size="xs"
                color="neutral"
                variant="soft"
                icon="i-lucide-refresh-cw"
                @click.stop="retryCanvasImage"
              >
                Retry
              </UButton>
            </div>
          </template>

          <div v-else class="absolute inset-0">
            <USkeleton class="absolute inset-0 h-full w-full rounded-none" />
            <div class="absolute inset-0 flex items-center justify-center bg-default/10">
              <div
                class="mx-4 flex max-w-[calc(100%-2rem)] items-center gap-2 rounded-full border border-default bg-default px-3 py-1.5"
                role="status"
                aria-live="polite"
                aria-atomic="true"
              >
                <Icon name="i-lucide-loader-2" class="h-3.5 w-3.5 shrink-0 animate-spin text-muted" />
                <span class="truncate text-xs font-medium text-highlighted">
                  {{ canvasReadinessLabel }}
                </span>
              </div>
            </div>
          </div>
        </div>
      </Transition>

      <UPopover
        v-if="linkedImageHost && canDisplayCanvasContent"
        :content="{ side: 'top', align: 'start', sideOffset: 6 }"
      >
        <UButton
          icon="i-lucide-link"
          size="sm"
          square
          class="absolute bottom-2.5 left-2.5 z-[950] shadow-sm backdrop-blur-sm"
          :aria-label="`Linked image from ${linkedImageHost}`"
          @pointerdown.stop
        />

        <template #content>
          <div class="w-80 space-y-3 p-3">
            <div class="flex items-start gap-2">
              <UIcon name="i-lucide-link" class="mt-0.5 size-4 shrink-0 text-muted" />
              <div class="min-w-0">
                <p class="text-sm font-medium text-highlighted">
                  Linked image
                </p>
                <p class="text-xs text-muted">
                  LAREX loads this image from <span class="font-medium text-default">{{ linkedImageHost }}</span> instead of storing a copy.
                </p>
              </div>
            </div>
            <template v-if="linkedImageUrl">
              <p class="max-h-20 overflow-y-auto break-all rounded-sm bg-elevated px-2 py-1.5 font-mono text-xs text-muted select-all">
                {{ linkedImageUrl }}
              </p>
              <div class="flex justify-end gap-2">
                <UButton
                  size="xs"
                  color="neutral"
                  variant="ghost"
                  icon="i-lucide-copy"
                  @click="copyLinkedImageUrl"
                >
                  Copy link
                </UButton>
                <UButton
                  size="xs"
                  color="neutral"
                  variant="soft"
                  icon="i-lucide-external-link"
                  :to="linkedImageUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  external
                >
                  Open at source
                </UButton>
              </div>
            </template>
          </div>
        </template>
      </UPopover>

      <UPopover
        v-if="showCollaboratorsPopover"
        v-model:open="collaboratorsPopoverOpen"
        :content="{
          side: 'bottom',
          align: 'start',
          sideOffset: 8
        }"
      >
        <UButton
          color="neutral"
          variant="outline"
          class="absolute top-2.5 left-2.5 z-[950] h-auto rounded bg-default/90 px-2.5 py-1.5 text-default shadow-sm backdrop-blur-sm hover:bg-muted active:bg-accented"
        >
          <div class="flex items-center gap-2 min-w-0">
            <div class="flex items-center -space-x-1">
              <div
                v-for="participant in collaborationVisibleParticipants"
                :key="participant.key"
                class="relative"
              >
                <AppAvatar
                  :seed="participant.user.id"
                  :src="avatarSrc(participant.user)"
                  :alt="participant.user.displayName"
                  size="xs"
                  ring="0 0 0 2px var(--ui-bg)"
                  class="h-5 w-5 text-[9px] font-medium"
                  :style="collaborationAvatarStyle(participant.user.id)"
                />
                <span
                  class="absolute -bottom-0.5 -left-0.5 h-2 w-2 rounded-full border border-default"
                  :class="participant.role === 'editing' ? 'bg-info' : 'bg-success'"
                />
              </div>
            </div>

            <span class="text-[11px] font-medium text-default truncate">
              {{ collaborationSummaryLabel }}
            </span>

            <Icon
              :name="collaboratorsPopoverOpen ? 'i-lucide-chevron-up' : 'i-lucide-chevron-down'"
              class="h-3 w-3 shrink-0 text-toned"
            />
          </div>
        </UButton>

        <template #content>
          <div class="w-60 rounded border border-default bg-default/95 text-default shadow-lg backdrop-blur-sm">
            <div class="flex items-center gap-2 px-2.5 py-2">
              <Icon name="i-lucide-users" class="h-3.5 w-3.5 text-toned" />
              <span class="text-xs font-medium">Active collaborators</span>
            </div>

            <div class="border-t border-default" />

            <div class="space-y-3 p-2.5">
              <div v-if="editingParticipants.length > 0" class="space-y-2">
                <div class="text-[10px] font-medium uppercase tracking-[0.18em] text-toned">
                  Editing
                </div>

                <div
                  v-for="participant in editingParticipants"
                  :key="`${participant.key}:editing`"
                  class="flex items-center justify-between gap-2"
                >
                  <div class="flex items-center gap-2 min-w-0">
                    <div class="relative">
                      <AppAvatar
                        :seed="participant.user.id"
                        :src="avatarSrc(participant.user)"
                        :alt="participant.user.displayName"
                        size="xs"
                        class="h-6 w-6 border text-[9px] font-medium"
                        :style="collaborationAvatarStyle(participant.user.id)"
                      />
                      <span class="absolute -bottom-0.5 -right-0.5 h-2 w-2 rounded-full border border-default bg-info" />
                    </div>

                    <div class="min-w-0">
                      <div class="truncate text-xs font-medium text-default">
                        {{ participant.user.displayName }}
                      </div>
                      <div class="flex items-center gap-1 text-[11px] text-toned">
                        <Icon :name="participant.presence?.active ? 'i-lucide-pencil-line' : 'i-lucide-pause'" class="h-3 w-3" />
                        <span class="truncate">{{ collaboratorActivityLabel(participant) }}</span>
                      </div>
                    </div>
                  </div>

                  <UBadge
                    v-if="collaboratorStatus(participant)"
                    :color="collaboratorStatus(participant)!.color"
                    variant="subtle"
                    size="sm"
                    class="shrink-0"
                  >
                    {{ collaboratorStatus(participant)!.label }}
                  </UBadge>
                </div>
              </div>

              <div v-if="viewingParticipants.length > 0" class="space-y-2">
                <div class="text-[10px] font-medium uppercase tracking-[0.18em] text-toned">
                  Viewing
                </div>

                <div
                  v-for="participant in viewingParticipants"
                  :key="`${participant.key}:viewing`"
                  class="flex items-center gap-2"
                >
                  <div class="relative">
                    <AppAvatar
                      :seed="participant.user.id"
                      :src="avatarSrc(participant.user)"
                      :alt="participant.user.displayName"
                      size="xs"
                      class="h-6 w-6 border text-[9px] font-medium"
                      :style="collaborationAvatarStyle(participant.user.id)"
                    />
                    <span class="absolute -bottom-0.5 -right-0.5 h-2 w-2 rounded-full border border-default bg-success" />
                  </div>

                  <div class="min-w-0">
                    <div class="truncate text-xs font-medium text-default">
                      {{ participant.user.displayName }}
                    </div>
                    <div class="flex items-center gap-1 text-[11px] text-toned">
                      <Icon name="i-lucide-eye" class="h-3 w-3" />
                      <span class="truncate">{{ collaboratorActivityLabel(participant) }}</span>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </template>
      </UPopover>

      <ReadingOrderNumbersOverlay
        v-if="showReadingOrderOverlay && readingOrderOverlaySettings.showOrderNumbers"
        :order-numbers="readingOrderRenderData.orderNumbers"
        :group-bounds="readingOrderRenderData.groupBounds"
        :view="view"
        :aspect-ratio-scale="aspectRatioScale"
        :canvas-dimensions="canvasDimensions"
        :visible="true"
        :show-labels="readingOrderOverlaySettings.showLabels"
      />

      <ElementLabelsOverlay
        v-if="showElementLabelsOverlay"
        :labels="elementOverlayLabels"
        :view="view"
        :aspect-ratio-scale="aspectRatioScale"
        :canvas-dimensions="canvasDimensions"
        :visible="true"
      />

      <RelationsLabelsOverlay
        v-if="showRelationsOverlay"
        :labels="relationRenderData.labels"
        :view="view"
        :aspect-ratio-scale="aspectRatioScale"
        :canvas-dimensions="canvasDimensions"
        :visible="true"
        :show-labels="relationsOverlaySettings.showLabels"
      />

      <CommentsLabelsOverlay
        v-if="showCommentsOverlay"
        :labels="commentOverlayLabels"
        :view="view"
        :aspect-ratio-scale="aspectRatioScale"
        :canvas-dimensions="canvasDimensions"
        :visible="true"
      />

      <div
        v-if="editorInteractions?.isMarqueeSelecting?.value && editorInteractions?.marqueeRectPx?.value"
        class="editor-marquee absolute pointer-events-none z-[900]"
        :style="{
          left: editorInteractions?.marqueeRectPx?.value?.x + 'px',
          top: editorInteractions?.marqueeRectPx?.value?.y + 'px',
          width: editorInteractions?.marqueeRectPx?.value?.width + 'px',
          height: editorInteractions?.marqueeRectPx?.value?.height + 'px'
        }"
      />

      <svg
        v-if="
          (remoteSelectionOverlays?.length ?? 0) > 0
            || (remoteCursorOverlays?.length ?? 0) > 0
            || (remoteClickOverlays?.length ?? 0) > 0
        "
        class="absolute inset-0 z-[940] pointer-events-none"
        :width="canvasDimensions.width"
        :height="canvasDimensions.height"
      >
        <g v-for="overlay in remoteSelectionOverlays ?? []" :key="overlay.key">
          <path
            :d="overlay.path"
            fill="none"
            :stroke="overlay.color"
            stroke-width="2.5"
            stroke-linecap="round"
            stroke-linejoin="round"
            stroke-dasharray="8 5"
          />
          <rect
            :x="overlay.labelX"
            :y="overlay.labelY - 18"
            width="88"
            height="18"
            rx="4"
            :fill="overlay.color"
            fill-opacity="0.9"
          />
          <text
            :x="overlay.labelX + 6"
            :y="overlay.labelY - 5"
            fill="#ffffff"
            font-size="11"
            font-weight="600"
          >
            {{ overlay.label }}
          </text>
        </g>

        <g
          v-for="cursor in remoteCursorOverlays ?? []"
          :key="cursor.key"
          class="remote-cursor-overlay"
          :style="{ transform: `translate(${cursor.x}px, ${cursor.y}px)` }"
        >
          <circle
            cx="0"
            cy="0"
            r="5"
            :fill="cursor.color"
            fill-opacity="0.95"
          />
          <circle
            cx="0"
            cy="0"
            r="11"
            :stroke="cursor.color"
            stroke-width="1.5"
            stroke-opacity="0.45"
            fill="none"
          />
          <foreignObject
            x="10"
            y="-18"
            width="1"
            height="18"
            overflow="visible"
          >
            <div
              xmlns="http://www.w3.org/1999/xhtml"
              class="remote-cursor-label"
              :style="{ backgroundColor: `color-mix(in srgb, ${cursor.color} 90%, transparent)` }"
            >
              {{ cursor.label }}
            </div>
          </foreignObject>
        </g>

        <circle
          v-for="click in remoteClickOverlays ?? []"
          :key="click.key"
          class="remote-click-pulse"
          :cx="click.x"
          :cy="click.y"
          r="10"
          :stroke="click.color"
          stroke-width="3"
          fill="none"
        />
      </svg>

      <div v-if="showRenderStats && renderStats" class="absolute top-2.5 right-2.5 bg-black/80 text-green-500 p-3 rounded-sm font-mono text-xs leading-relaxed min-w-[200px] pointer-events-none z-[1000]">
        <div class="font-bold mb-2 text-white border-b border-green-500 pb-1">
          Render Performance (Ctrl+Shift+R)
        </div>
        <div class="flex justify-between mb-1">
          <span class="text-neutral-400">FPS:</span>
          <span class="font-bold">{{ renderStats.rendersPerSecond }}</span>
        </div>
        <div class="flex justify-between mb-1">
          <span class="text-neutral-400">Avg Frame:</span>
          <span class="font-bold">{{ renderStats.averageFrameTime.toFixed(2) }}ms</span>
        </div>
        <div class="flex justify-between mb-1">
          <span class="text-neutral-400">Max Frame:</span>
          <span class="font-bold">{{ renderStats.maxFrameTime.toFixed(2) }}ms</span>
        </div>
        <div class="flex justify-between mb-1">
          <span class="text-neutral-400">Total Renders:</span>
          <span class="font-bold">{{ renderStats.totalRenders }}</span>
        </div>
        <div class="flex justify-between mb-1">
          <span class="text-neutral-400">Batched:</span>
          <span class="font-bold">{{ renderStats.batchedRenders }}</span>
        </div>
        <div class="flex justify-between gap-3">
          <span class="text-neutral-400">Reason:</span>
          <span class="font-bold truncate">{{ renderStats.lastRenderReason ?? '—' }}</span>
        </div>
      </div>

      <LazyEditorSlideoverBufferPolygon
        v-if="editorCommands.pendingBufferPolygon.value"
        ref="bufferSlideoverRef"
        :polygon="editorCommands.pendingBufferPolygon.value"
        :image-size="webglRenderer.imageSize.value"
        :polygons="polygons"
        :constrain-to-image="constrainToImage"
        :constrain-to-parent="constrainToParent"
        @close="handleBufferClose"
      />

      <LazyEditorSlideoverTableGrid
        v-if="editorCommands.pendingTableGrid.value"
        :key="editorCommands.pendingTableGrid.value.polygon.id"
        ref="tableGridSlideoverRef"
        :polygon="editorCommands.pendingTableGrid.value.polygon"
        :text-line-count="editorCommands.pendingTableGrid.value.textLineCount"
        @close="handleTableGridClose"
      />

      <LazyEditorSlideoverProperties
        v-if="editorCommands.pendingPropertiesTarget.value"
        :target="editorCommands.pendingPropertiesTarget.value"
        :in-reading-order="propertiesInReadingOrder"
        @close="handlePropertiesClose"
        @delete="handlePropertiesDelete"
        @duplicate="handlePropertiesDuplicate"
        @toggle-reading-order="handlePropertiesToggleReadingOrder"
      />
    </div>
  </div>
</template>

<style scoped>
/* Shared sizing keeps badges and controls aligned as status pills wrap. */
.editor-status-pill {
  --pill-padding: 4px;
  --pill-gap: 4px;
  --pill-border: 1px;
  --pill-control-height: 32px;
  --pill-control-radius: calc(var(--pill-control-height) / 2);
  --pill-radius: calc(var(--pill-control-radius) + var(--pill-padding) + var(--pill-border));

  display: flex;
  flex-wrap: nowrap;
  align-items: center;
  justify-content: center;
  gap: var(--pill-gap);
  max-width: 100%;
  padding: var(--pill-padding);
  border: var(--pill-border) solid var(--ui-border-accented);
  border-radius: var(--pill-radius);
  background: var(--ui-bg-muted);
  color: var(--ui-text);
  box-shadow: 0 3px 12px rgb(0 0 0 / 10%);
  pointer-events: auto;
}

.editor-status-badge,
.editor-status-button {
  box-sizing: border-box;
  flex-shrink: 0;
  min-height: var(--pill-control-height);
  border: var(--pill-border) solid var(--ui-border-accented);
  border-radius: var(--pill-control-radius);
}

.editor-status-badge,
.editor-status-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: var(--pill-gap);
  padding: 0 10px;
  background: var(--ui-bg);
  color: var(--ui-text);
  font-size: 12px;
  font-weight: 500;
  line-height: 16px;
  white-space: nowrap;
}

.editor-status-badge {
  color: var(--ui-text-highlighted);
  font-weight: 600;
}

.editor-status-badge-error {
  border-color: transparent;
  background: var(--ui-color-error-600);
  color: white;
}

.editor-status-message {
  flex: 0 1 auto;
  min-width: 0;
  padding-inline: var(--pill-padding);
  overflow: hidden;
  color: var(--ui-text-muted);
  font-size: 12px;
  line-height: 16px;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.editor-status-actions {
  display: flex;
  flex-shrink: 0;
  gap: var(--pill-gap);
}

.editor-read-only-tabs {
  flex-shrink: 0;
  height: var(--pill-control-height);
  gap: 0;
}

.editor-read-only-tabs :deep([data-slot="list"]) {
  box-sizing: border-box;
  align-items: center;
  gap: var(--pill-gap);
  height: 100%;
  padding: var(--pill-padding);
  border: var(--pill-border) solid var(--ui-border-accented);
  border-radius: var(--pill-control-radius);
  background: var(--dv-tabs-and-actions-container-background-color, var(--ui-bg));
}

.editor-read-only-tabs :deep([data-slot="indicator"]) {
  inset-block: var(--pill-padding);
  border: var(--pill-border) solid var(--dv-selected-tab-border, var(--ui-border-accented));
  border-radius: calc(var(--pill-control-radius) - var(--pill-padding) - var(--pill-border));
  background: var(--dv-activegroup-visiblepanel-tab-background-color, var(--ui-bg-elevated));
  box-shadow: none;
  transition-duration: 140ms;
}

.editor-read-only-tabs :deep([data-slot="trigger"]) {
  flex: 0 0 auto;
  justify-content: center;
  gap: var(--pill-gap);
  height: 100%;
  padding: 0 10px;
  border-radius: calc(var(--pill-control-radius) - var(--pill-padding) - var(--pill-border));
  color: var(--dv-activegroup-hiddenpanel-tab-color, var(--ui-text-muted));
  font-size: 12px;
  font-weight: 500;
  line-height: 16px;
  white-space: nowrap;
  transition: background-color 140ms ease, color 140ms ease;
}

.editor-read-only-tabs :deep([data-slot="trigger"][data-state="active"]) {
  color: var(--dv-activegroup-visiblepanel-tab-color, var(--ui-text-highlighted));
}

.editor-status-button {
  box-shadow: none;
  transition: background-color 140ms ease, border-color 140ms ease, color 140ms ease, transform 140ms ease;
}

.editor-status-button:focus-visible,
.editor-read-only-tabs :deep([data-slot="trigger"]:focus-visible) {
  outline: 2px solid var(--ui-primary);
  outline-offset: 2px;
}

.editor-status-button:active:not(:disabled) {
  transform: scale(0.97);
}

@media (hover: hover) and (pointer: fine) {
  .editor-status-button:hover:not(:disabled) {
    border-color: var(--ui-text-dimmed);
    background: var(--ui-bg-elevated);
    color: var(--ui-text-highlighted);
  }

  .editor-read-only-tabs :deep([data-slot="trigger"][data-state="inactive"]:hover:not(:disabled)) {
    background: var(--dv-tab-hover-background, var(--ui-bg-elevated));
    color: var(--ui-text-highlighted);
  }

  .editor-read-only-tabs :deep([data-slot="trigger"][data-state="active"]:hover:not(:disabled)) {
    background: var(--dv-active-tab-hover-background, var(--ui-bg-accented));
  }
}

@media (prefers-reduced-motion: reduce) {
  .editor-status-button,
  .editor-read-only-tabs :deep([data-slot="trigger"]),
  .editor-read-only-tabs :deep([data-slot="indicator"]) {
    transition: none;
  }

  .editor-status-button:active:not(:disabled) {
    transform: none;
  }
}

.editor-checkerboard {
  background-image: linear-gradient(45deg, #808080 25%, transparent 25%),
    linear-gradient(-45deg, #808080 25%, transparent 25%),
    linear-gradient(45deg, transparent 75%, #808080 75%),
    linear-gradient(-45deg, transparent 75%, #808080 75%);
  background-size: 20px 20px;
  background-position: 0 0, 0 10px, 10px -10px, -10px 0px;
  background-color: #c0c0c0;
}

.editor-marquee {
  border: 2px solid #0284c7;
  background: rgb(14 165 233 / 16%);
  box-shadow:
    0 0 0 1px rgb(255 255 255 / 90%),
    inset 0 0 0 1px rgb(255 255 255 / 45%);
}

/* Fade transition for loading indicator */
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s ease;
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}

.remote-cursor-overlay {
  transition: transform 180ms linear;
  will-change: transform;
}

.remote-cursor-label {
  width: max-content;
  padding: 0 6px;
  border-radius: 4px;
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
  line-height: 18px;
  white-space: nowrap;
}

.remote-click-pulse {
  transform-box: fill-box;
  transform-origin: center;
  animation: remote-click-fade 0.8s ease-out forwards;
}

@keyframes remote-click-fade {
  from { opacity: 0.95; }
  to { opacity: 0; }
}

@media (prefers-reduced-motion: no-preference) {
  .remote-click-pulse {
    animation-name: remote-click-pulse;
  }
}

@keyframes remote-click-pulse {
  0% {
    opacity: 0.95;
    transform: scale(0.45);
  }

  100% {
    opacity: 0;
    transform: scale(2.2);
  }
}

@media (prefers-reduced-motion: reduce) {
  .remote-cursor-overlay {
    transition: none;
  }
}
</style>
