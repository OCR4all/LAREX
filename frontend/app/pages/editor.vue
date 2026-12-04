<script setup lang="ts">
import 'dockview-vue/dist/styles/dockview.css'
import { defaultWindow } from '@vueuse/core'
import {
  LazyEditorModalOpenProjectPages,
  LazyEditorSlideoverMergeSettings,
  LazyEditorSlideoverUnsavedProgress,
  LazyEditorVersionHistorySlideover,
  LazyEditorModalPageVersionCompare,
  LazyProjectSlideoverXmlEditor,
  LazyCodecSlideoverAction,
  LazyActionSlideoverRun,
  LazyEditorSlideoverPageOrder,
  LazyPageSlideoverEdit,
  LazyProjectSlideoverAddToDataset,
  LazyProjectSlideoverExportTarget,
  LazyUiConfirmSlideover
} from '#components'

import { DockviewVue, type DockviewReadyEvent, type DockviewTheme } from 'dockview-vue'
import type { DockviewPanelApi } from 'dockview-core'

import type { DropdownMenuItem } from '@nuxt/ui'

import {
  EDITOR_WORKSPACE_FLOATING_ANCHOR_ID,
  getEditorSession,
  registerEditorFloatingAnchor,
  unregisterEditorFloatingAnchor
} from '@/session/editor/editor-session'
import { PolygonType, createPageXmlLabelSet } from '@/models/editor'
import type { Region, RegionKind } from '@/models/editor/region'
import type { TextLine } from '@/models/editor/text'
import { redoSessionCommand, undoSessionCommand } from '@/session/editor/canvas-commander'
import { MergeElementsCommand } from '@/commands/editor/merge-elements-command'
import type { Commander } from '@/commands/editor/commander'
import type { MergeSettings } from '@/components/editor/slideover/merge-settings.vue'
import { createSkeletonPageData, MAX_PAGES_BY_IDS, type PageResponse, type PageSummaryResponse } from '@/services/editor/project-loader'
import { useEditorSessionStore } from '@/stores/editor/editor.session.store'
import type { LabelSet as ApiLabelSet, LabelDefinition as ApiLabelDefinition } from '@/types/label-set'
import type { ValidateCodecAgainstSourcesResponse } from '@/types/codec'
import type { ActionPageResultEvent } from '@/stores/action-runs.store'
import type { ActionTargetSelection } from '@/types/action'
import type { Dictionary } from '@/types/dictionary'
import type { RenderablePolyline } from '@/types/editor/rendering'
import type { ImageVariant } from '@/stores/editor/types'
import type { PageDto } from '@/types/page-dto'
import type { PageXmlVersion } from '@/types/version'
import { getCanvasId, getCompareCanvasId, getPagePanelId, getProjectPanelId } from '@/stores/editor/editor.keys'
import { DEFAULT_PAGE_SORT_MODE, sortPagesForEditor, type PageSortMode } from '@/utils/editor/page-sort'
import { useProjectDockviewRegistry } from '@/composables/editor/use-project-dockview-registry'
import { useProjectTabCloseState } from '@/composables/editor/use-project-tab-close-state'
import { useEditorCommandCenter } from '@/composables/editor/use-editor-command-center'
import type { OpenProjectPagesSelection } from '@/components/editor/modal/open-project-pages.vue'
import type { Page, PageIndexingStatus, PageWorkflowAction, PageWorkflowState, ProjectData } from '@/types/project-page'

import { useEditorIndexStatusPolling } from '@/composables/editor/use-editor-index-status-polling'
import { useEditorMetadataApply } from '@/composables/editor/use-editor-metadata-apply'
import { useEditorSidebarState } from '@/composables/editor/use-editor-sidebar-state'
import { useEditorSessionRestore } from '@/composables/editor/use-editor-session-restore'
import { useFocusedWorkQueue } from '@/composables/editor/use-focused-work-queue'
import type { EditorQueuePage } from '@/types'
import { useEditorTaskState } from '@/composables/editor/use-editor-task-state'
import { useEditorCollaboration } from '@/composables/editor/use-editor-collaboration'
import { useActivePageCommands, type ActivePageCommand, type SaveBeforePrompt } from '@/composables/editor/use-active-page-commands'
import { useEditorActiveCanvasStatus } from '@/composables/editor/use-editor-active-canvas-status'
import { useEditorDeepLinks } from '@/composables/editor/use-editor-deep-links'
import { useEditorDockviewTabs } from '@/composables/editor/use-editor-dockview-tabs'
import { useEditorLayoutState } from '@/composables/editor/use-editor-layout-state'
import { UpdateReadingOrderCommand } from '@/commands'
import type { ReadingOrder } from '@/models/editor'
import { resolveAdjacentPageId } from '@/utils/editor/page-navigation'
import type { PageFrameKind } from '@/utils/editor/page-frame'
import { convertPageDtoToPcGts, convertPcGtsToPageDto } from '@/services/editor/page-conversion.service'

definePageMeta({ layout: 'editor' })

const route = useRoute()
const router = useRouter()
const colorMode = useColorMode()

const { maybeAutoStartContextTour } = useOnboarding()

const themeLarexLight: DockviewTheme = {
  name: 'larex-light',
  className: 'dockview-theme-larex-light',
  gap: 0
}

const themeLarexDark: DockviewTheme = {
  name: 'larex-dark',
  className: 'dockview-theme-larex-dark',
  gap: 0
}

const dockviewTheme = computed(() => colorMode.value === 'dark' ? themeLarexDark : themeLarexLight)

const dockviewApi = ref<DockviewReadyEvent['api'] | null>(null)

function getErrorMessage(error: unknown, fallback: string): string {
  if (typeof error !== 'object' || error === null) return fallback
  const data = 'data' in error ? (error.data as { message?: unknown } | undefined) : undefined
  if (typeof data?.message === 'string' && data.message.trim().length > 0) return data.message
  if (error instanceof Error && error.message.trim().length > 0) return error.message
  return fallback
}

const MIN_LEFT_WIDTH_PX = 250
const MAX_LEFT_WIDTH_PX = 500
const MIN_RIGHT_WIDTH_PX = 250
const MAX_RIGHT_WIDTH_PX = 800

type ResizeSide = 'left' | 'right'
const resizingSide = ref<ResizeSide | null>(null)
let resizeStartX = 0
let resizeStartWidth = 0
let rafLayoutId: number | null = null
const editorWorkspaceAnchorRef = ref<HTMLElement | null>(null)
let registeredEditorWorkspaceAnchorElement: HTMLElement | null = null

function syncEditorWorkspaceAnchorRegistration(): void {
  if (!import.meta.client) return

  const nextElement = editorWorkspaceAnchorRef.value
  if (registeredEditorWorkspaceAnchorElement === nextElement) return

  if (registeredEditorWorkspaceAnchorElement) {
    unregisterEditorFloatingAnchor(EDITOR_WORKSPACE_FLOATING_ANCHOR_ID, registeredEditorWorkspaceAnchorElement)
  }

  registeredEditorWorkspaceAnchorElement = nextElement

  if (registeredEditorWorkspaceAnchorElement) {
    registerEditorFloatingAnchor(EDITOR_WORKSPACE_FLOATING_ANCHOR_ID, registeredEditorWorkspaceAnchorElement)
  }
}

const logoMenuItems: DropdownMenuItem[][] = [[
  {
    label: 'Back to Dashboard',
    icon: 'i-lucide-arrow-left',
    onSelect: () => {
      void navigateTo('/')
    }
  }
]]

const pageNameFilter = ref('')
const pageSortMode = ref<PageSortMode>(DEFAULT_PAGE_SORT_MODE)

const editorStore = useEditorStore()
const actionRunsStore = useActionRunsStore()
const editorUiStore = useEditorUiStore()
const imageLoader = useEditorImageLoader()
onBeforeUnmount(() => imageLoader.cancelPrefetch())
const sessionStore = useEditorSessionStore()

const {
  rootLayoutClass,
  toolbarClass,
  contentClass,
  statusBarClass
} = useEditorLayoutState(computed(() => editorStore.toolbarLayout))

const collaboration = useEditorCollaboration()
const projectDockviewRegistry = useProjectDockviewRegistry()
const projectTabCloseState = useProjectTabCloseState()

const {
  getProjectTitle,
  ensureProjectPanelExists,
  ensurePagePanelExists,
  onReady
} = useEditorDockviewTabs({
  getDockviewApi: () => dockviewApi.value,
  setDockviewApi: (api) => {
    dockviewApi.value = api
  },
  projectDockviewRegistry,
  projectTabCloseState,
  clearProjectTabState,
  tryCreateInitialPanels: () => tryCreateInitialPanels()
})

const toast = useToast()
const backgroundDownloads = useBackgroundDownloads()
const { refreshTaskCaches } = useDataRefresh()
const { selectedWorkspace } = await useWorkspaceBootstrap()
const workspaceStore = useWorkspaceStore()
const { capabilities: workspaceCapabilities } = useWorkspaceCapabilities(selectedWorkspace)
const canEditPageName = computed(() => workspaceCapabilities.value.canEditPageName)
const canEditPageDescription = computed(() => workspaceCapabilities.value.canEditPageDescription)
const canEditPageTags = computed(() => workspaceCapabilities.value.canEditPageTags)
const canEditActivePageMetadata = computed(() =>
  canEditPageName.value || canEditPageDescription.value || canEditPageTags.value
)
const loadedPageIdsForCodecValidation = computed(() => {
  const projectId = currentProjectId.value
  if (!projectId) return []
  return [...new Set(Object.values(editorStore.canvases)
    .filter(canvas => canvas.projectId === projectId)
    .map(canvas => canvas.pageId)
    .filter((pageId): pageId is string => typeof pageId === 'string' && pageId.trim().length > 0))]
})
const canCheckCodecForLoadedPages = computed(() => {
  return Boolean(
    selectedWorkspace.value
    && currentProjectId.value
    && loadedPageIdsForCodecValidation.value.length > 0
  )
})

const currentProjectId = computed(() => editorStore.currentProjectId ?? sessionStore.activeProjectId)
watch([selectedWorkspace, () => sessionStore.focusedWork?.workspaceId], ([workspaceId, focusedWorkspaceId]) => {
  if (focusedWorkspaceId && workspaceId !== focusedWorkspaceId) {
    workspaceStore.selectWorkspace(focusedWorkspaceId)
  }
})
const currentProjectIdForFilter = computed<string | undefined>(() => currentProjectId.value ?? undefined)
useEditorIndexStatusPolling()

const {
  hasActiveFilters: hasAdvancedFilters,
  hasBackendFilters,
  isFiltering,
  filterState: pageFilterState,
  filteredPageIdsByProjectId: backendFilteredPageIdsByProjectId,
  applyFiltersForProjects,
  setFilterStateForProjects
} = usePageFilter(currentProjectIdForFilter)

const availableLabelsForFilter = computed<ApiLabelDefinition[]>(() => {
  const labelSet = editorStore.labelSet
  if (!labelSet || !Array.isArray(labelSet.labels)) return []
  return labelSet.labels.map(label => ({
    id: label.id,
    name: label.name,
    scope: label.scope as ApiLabelDefinition['scope'],
    color: label.color ?? '#6b7280',
    description: label.description,
    hasText: label.hasText,
    isContainer: label.isContainer,
    group: label.group ?? null,
    mapping: label.mapping as ApiLabelDefinition['mapping']
  }))
})

const availableTags = computed(() => {
  const tagCounts = new Map<string, number>()
  const tagLabels = new Map<string, string>()
  for (const page of editorStore.pages) {
    for (const tag of page.resolvedTags ?? []) {
      if (tag.label) tagLabels.set(tag.id, tag.label)
    }
    for (const tagId of page.tags ?? []) {
      tagCounts.set(tagId, (tagCounts.get(tagId) ?? 0) + 1)
    }
  }
  return Array.from(tagCounts, ([tagId, count]) => ({
    label: tagLabels.get(tagId) ?? tagId,
    value: tagId,
    count
  }))
})

watch(() => editorStore.currentPageId, (newPageId) => {
  if (!newPageId) return

  const pages = editorStore.pages
  if (pages.length === 0) return

  imageLoader.prefetchImagesBidirectional(newPageId, pages, 1, 0)
})

const overlay = useOverlay()
const mergeSettingsSlideover = overlay.create(LazyEditorSlideoverMergeSettings)
const unsavedProgressSlideover = overlay.create(LazyEditorSlideoverUnsavedProgress)
const versionHistorySlideover = overlay.create(LazyEditorVersionHistorySlideover)
const pageVersionCompareModal = overlay.create(LazyEditorModalPageVersionCompare)
const xmlEditorSlideover = overlay.create(LazyProjectSlideoverXmlEditor)
const codecActionSlideover = overlay.create(LazyCodecSlideoverAction)
const actionRunSlideover = overlay.create(LazyActionSlideoverRun)
const pageOrderSlideover = overlay.create(LazyEditorSlideoverPageOrder)
const pageEditSlideover = overlay.create(LazyPageSlideoverEdit)
const openProjectPagesModal = overlay.create(LazyEditorModalOpenProjectPages)
const addToDatasetSlideover = overlay.create(LazyProjectSlideoverAddToDataset)
const exportTargetSlideover = overlay.create(LazyProjectSlideoverExportTarget)
const confirmSlideover = overlay.create(LazyUiConfirmSlideover)
const { exportPageOutput } = usePageExport(exportTargetSlideover, confirmSlideover)
const handledActionPageResultEvents = ref<Set<number>>(new Set())
const pageFocusModeBusy = ref(false)
let editorActionIndexStatusTimers: Array<ReturnType<typeof setTimeout>> = []
let lastHandledActionTerminalSequence = 0

type SelectionOpenSource = 'modal' | 'project-search' | 'page-search' | 'search-handoff'

async function openSelectionsInEditor(
  selections: OpenProjectPagesSelection,
  source: SelectionOpenSource,
  focusPageId?: string
) {
  if (!selectedWorkspace.value || selections.length === 0) return

  sessionStore.initWorkspaceSession(selectedWorkspace.value)
  let selectedPageCount = 0
  let openablePageCount = 0

  for (const selection of selections) {
    const projectId = selection.projectId
    const projectName = selection.projectName
    sessionStore.addOpenedProject(projectId)

    let allPages: PageResponse[] = []

    try {
      // Fetch only the selected pages unless the whole project (or a very large selection) is opened.
      if (selection.pageIds?.length === 0) {
        allPages = []
      } else if (selection.pageIds && selection.pageIds.length <= MAX_PAGES_BY_IDS) {
        allPages = await $fetch<PageResponse[]>(`/api/projects/${projectId}/pages/by-ids`, {
          method: 'POST',
          body: { pageIds: selection.pageIds }
        })
      } else {
        allPages = await $fetch<PageResponse[]>(`/api/projects/${projectId}/pages`)
      }
    } catch (err: unknown) {
      toast.add({
        title: 'Failed to load project pages',
        description: getErrorMessage(err, 'Could not load pages for this project.'),
        color: 'error'
      })
      continue
    }

    const selectedPages = selection.pageIds
      ? allPages.filter(page => selection.pageIds?.includes(page.id))
      : allPages
    selectedPageCount += selectedPages.length

    const skeletonPages = createSkeletonPageData(selectedPages, {
      projectId,
      projectName
    })
    openablePageCount += skeletonPages.length
    editorStore.appendProjectPages(projectId, skeletonPages)
    await loadProjectLabelSet(projectId)

    const pageIdsToOpen = new Set<string>()
    if (source === 'search-handoff') {
      const firstPageId = selection === selections[0]
        ? (skeletonPages.find(page => page.id === focusPageId) ?? skeletonPages[0])?.id
        : undefined
      if (firstPageId) pageIdsToOpen.add(firstPageId)
    } else if (selection.pageIds && selection.pageIds.length > 0) {
      for (const pageId of selection.pageIds) {
        pageIdsToOpen.add(pageId)
      }
    }
    if (
      selection.pageIds === null
      && (
        source === 'project-search'
        || (source === 'modal' && editorUiStore.pageFocusMode)
      )
    ) {
      const firstPageId = skeletonPages[0]?.id
      if (firstPageId) {
        pageIdsToOpen.add(firstPageId)
      }
    }

    for (const pageId of pageIdsToOpen) {
      const page = editorStore.getPage(pageId, projectId)
      if (!page) continue
      const variant = editorStore.getDisplayedVariantForPage(page)
      await openEditorForPage(projectId, pageId, variant?.id ?? undefined)
    }
  }

  if (selectedPageCount > 0 && openablePageCount === 0) {
    toast.add({
      title: 'No pages with images',
      description: 'None of the selected pages contains an image.',
      color: 'warning',
      icon: 'i-lucide-triangle-alert'
    })
    return
  }

  if (source === 'modal' && !editorStore.activeCanvasId) {
    const firstSelection = selections[0]
    if (!firstSelection) return
    const projectId = firstSelection.projectId
    const firstPage = editorStore.getProjectPages(projectId)[0]
    if (!firstPage) return
    const variant = editorStore.getDisplayedVariantForPage(firstPage)
    await openEditorForPage(projectId, firstPage.id, variant?.id ?? undefined)
  }
}

async function consumeEditorHandoff() {
  const handoffId = typeof route.query.handoff === 'string' ? route.query.handoff : null
  if (!handoffId) return
  const { handoff: _handoff, ...nextQuery } = route.query
  await router.replace({ path: route.path, query: nextQuery })
  const handoff = takeEditorHandoff(handoffId)
  if (!handoff) return
  setFilterStateForProjects(handoff.filterState, handoff.selections.map(selection => selection.projectId))
  const focusProjectId = handoff.focus?.projectId
  const selections = [
    ...handoff.selections.filter(selection => selection.projectId === focusProjectId),
    ...handoff.selections.filter(selection => selection.projectId !== focusProjectId)
  ]
  await openSelectionsInEditor(selections, 'search-handoff', handoff.focus?.pageId)
  editorStore.setUiMode('text')
  editorUiStore.setTextModeSubmode('expert')
  sessionStore.updateTextViewSettings(current => ({ ...current, mode: 'textline', searchQuery: handoff.textSearch, commentQuery: handoff.commentSearch }))
}

async function handleOpenProjectsModal() {
  if (!selectedWorkspace.value) {
    toast.add({
      title: 'No workspace selected',
      description: 'Select a workspace first.',
      color: 'warning'
    })
    return
  }

  const instance = openProjectPagesModal.open({
    workspaceId: selectedWorkspace.value,
    singlePagePerProject: editorUiStore.pageFocusMode
  })

  const result = await instance.result as OpenProjectPagesSelection | null
  if (!result || result.length === 0) return
  await openSelectionsInEditor(result, 'modal')
}

const {
  open: commandCenterOpen,
  searchTerm: commandCenterSearchTerm,
  isLoading: isCommandCenterLoading,
  groups: commandCenterGroups,
  openCommandCenter
} = useEditorCommandCenter({
  openProjectModal: async () => {
    await handleOpenProjectsModal()
  },
  openProjectSelection: async (selection, source) => {
    await openSelectionsInEditor([selection], source)
  },
  pageCommands: () => activePageCommands.value
})

const closeRequests = useEditorCloseRequests()

const unsavedCanvasEntries = computed(() => {
  return Object.entries(editorStore.canvases)
    .filter(([, canvas]) => !!canvas.pageId && canvas.hasUnsavedChanges)
    .map(([id, canvas]) => ({ id, canvas }))
})

const unsavedPageLabels = computed(() => {
  return unsavedCanvasEntries.value.map(({ canvas }) => {
    const pageId = canvas.pageId as string
    return editorStore.getPage(pageId, canvas.projectId ?? undefined)?.label ?? pageId
  })
})

async function handleCloseRequest(params: { panelApi: DockviewPanelApi, projectId?: string | null, pageId?: string | null }) {
  const projectId = params.projectId ?? null
  const pageId = params.pageId ?? null

  if (projectId && !pageId) {
    const projectEntries = unsavedCanvasEntries.value.filter(({ canvas }) => canvas.projectId === projectId)
    if (projectEntries.length === 0) {
      projectTabCloseState.markExplicitClose(projectId)
      params.panelApi.close()
      return
    }

    const pages = projectEntries.map(({ canvas }) => {
      const page = editorStore.getPage(canvas.pageId as string, canvas.projectId ?? undefined)
      return page?.label ?? canvas.pageId ?? 'Unknown page'
    })

    const instance = unsavedProgressSlideover.open({
      title: 'Unsaved changes',
      message: 'This project contains pages with unsaved changes. What would you like to do?',
      confirmLabel: 'Save all and close',
      discardLabel: 'Close anyway',
      cancelLabel: 'Cancel',
      confirmColor: 'primary',
      discardColor: 'warning',
      pages
    })
    const action = await instance.result
    if (action === 'save') {
      const results = await Promise.all(projectEntries.map(entry => editorStore.saveAnnotations(entry.id)))
      if (!results.every(Boolean)) {
        toast.add({
          title: 'Save failed',
          description: 'Some pages could not be saved. Please try again.',
          color: 'error',
          icon: 'i-lucide-alert-circle'
        })
        return
      }
      projectTabCloseState.markExplicitClose(projectId)
      params.panelApi.close()
      return
    }
    if (action === 'discard') {
      projectTabCloseState.markExplicitClose(projectId)
      params.panelApi.close()
    }
    return
  }

  if (!pageId || !projectId) {
    params.panelApi.close()
    return
  }

  const canvasId = getCanvasId(projectId, pageId)
  const canvas = editorStore.canvases[canvasId]
  const hasUnsaved = canvas?.hasUnsavedChanges === true
  if (!hasUnsaved) {
    params.panelApi.close()
    return
  }

  if (await confirmPageCanClose(projectId, pageId)) {
    params.panelApi.close()
  }
}

async function confirmPageCanClose(projectId: string, pageId: string): Promise<boolean> {
  const canvasId = getCanvasId(projectId, pageId)
  const canvas = editorStore.canvases[canvasId]
  if (canvas?.hasUnsavedChanges !== true) return true

  const pageLabel = editorStore.getPage(pageId, projectId)?.label ?? pageId
  const instance = unsavedProgressSlideover.open({
    title: 'Unsaved changes',
    message: `"${pageLabel}" has unsaved changes. What would you like to do?`,
    confirmLabel: 'Save and close',
    discardLabel: 'Close anyway',
    cancelLabel: 'Cancel',
    confirmColor: 'primary',
    discardColor: 'warning'
  })
  const action = await instance.result
  if (action === 'save') {
    const saved = await editorStore.saveAnnotations(canvasId)
    if (!saved) {
      toast.add({
        title: 'Save failed',
        description: 'Could not save annotations. Please try again.',
        color: 'error',
        icon: 'i-lucide-alert-circle'
      })
      return false
    }
    return true
  }
  return action === 'discard'
}

closeRequests.on((params) => {
  void handleCloseRequest(params)
})

if (import.meta.client) {
  const onBeforeUnload = (e: BeforeUnloadEvent) => {
    if (unsavedCanvasEntries.value.length > 0) {
      e.preventDefault()
    }
  }
  useEventListener('beforeunload', onBeforeUnload)
}

let shouldCleanupOnUnmount = false

onBeforeRouteLeave(async (to) => {
  if (to.path.startsWith('/editor')) {
    shouldCleanupOnUnmount = false
    return
  }

  shouldCleanupOnUnmount = true

  if (unsavedCanvasEntries.value.length === 0) {
    return
  }

  const instance = unsavedProgressSlideover.open({
    title: 'Unsaved changes',
    message: 'You have unsaved changes on multiple pages. What would you like to do?',
    confirmLabel: 'Save all',
    discardLabel: 'Discard all',
    cancelLabel: 'Cancel',
    confirmColor: 'primary',
    discardColor: 'warning',
    pages: unsavedPageLabels.value
  })

  const action = await instance.result
  if (action === 'save') {
    const results = await Promise.all(
      unsavedCanvasEntries.value.map(entry => editorStore.saveAnnotations(entry.id))
    )
    if (results.every(Boolean)) {
      return
    }

    toast.add({
      title: 'Save failed',
      description: 'Some pages could not be saved. Please try again.',
      color: 'error',
      icon: 'i-lucide-alert-circle'
    })
    shouldCleanupOnUnmount = false
    return false
  }

  if (action === 'discard') {
    return
  }

  shouldCleanupOnUnmount = false
  return false
})

async function openMergeSettingsSlideover(kinds: RegionKind[]): Promise<MergeSettings | null> {
  const instance = mergeSettingsSlideover.open({ availableKinds: kinds, defaultKind: kinds[0] })
  return await instance.result
}

async function handleMergeSelected() {
  const controls = activeControls.value
  if (!controls) return
  if (!controls.isCanvasEditable.value) return

  const selectedPolygonIds = controls.selectedPolygonIds?.value ?? []
  if (selectedPolygonIds.length < 2) return

  const polygons = controls.polygons ?? []
  const selectedPolygons = polygons.filter(p => selectedPolygonIds.includes(p.id))
  if (selectedPolygons.length < 2) return

  const types = new Set(selectedPolygons.map(p => p.type))
  if (types.size !== 1) return

  const type = selectedPolygons[0]?.type
  const elementType = type === PolygonType.REGION || type === PolygonType.TEXTLINE || type === PolygonType.WORD || type === PolygonType.GLYPH
    ? type
    : null
  if (!elementType) return

  let targetKind: RegionKind | undefined
  let mergeChildren = true

  if (elementType === 'region') {
    const kinds = [...new Set(
      selectedPolygons
        .map(p => p.regionKind)
        .filter((kind): kind is RegionKind => Boolean(kind))
    )]
    if (kinds.length > 1) {
      const settings = await openMergeSettingsSlideover(kinds)
      if (!settings) return
      targetKind = settings.targetKind
      mergeChildren = settings.mergeChildren
    } else {
      targetKind = kinds[0]
    }
  }

  const canvasId = activeCanvasId.value
  if (!canvasId) return

  const session = getEditorSession(canvasId)
  if (!session) return

  const command = new MergeElementsCommand({
    elementIds: selectedPolygonIds,
    elementType,
    targetKind,
    mergeChildren
  })

  const commander = controls.commander
  commander?.execute(command, { canvasId, session })

  if (controls.selectedPolygonIds) {
    controls.selectedPolygonIds.value = []
  }
}

async function handleSaveDocument(showSuccessToast = true) {
  if (isSavingActiveCanvas.value) {
    return false
  }

  const canvasId = editorStore.activeCanvasId
  if (!canvasId) {
    toast.add({
      title: 'No active canvas',
      description: 'Please open a page before saving.',
      color: 'warning'
    })
    return false
  }

  if (!collaboration.canEditCanvas(canvasId)) {
    toast.add({
      title: 'Page is locked',
      description: 'You are currently in read-only mode for this page.',
      color: 'warning'
    })
    return false
  }

  try {
    const success = await editorStore.saveAnnotations(canvasId)

    if (success) {
      if (sessionStore.focusedWork) {
        await focusedWorkQueue.refresh()
      }
      if (showSuccessToast) {
        toast.add({
          title: 'Saved',
          description: 'Annotations saved successfully.',
          color: 'success'
        })
      }
    } else {
      toast.add({
        title: 'Save failed',
        description: 'Could not save annotations. Check the console for details.',
        color: 'error'
      })
    }
    return success
  } catch (err: unknown) {
    toast.add({
      title: 'Save failed',
      description: getErrorMessage(err, 'An unexpected error occurred.'),
      color: 'error'
    })
    return false
  }
}

function resolveCanvasAnnotationContext(canvasId: string) {
  const canvas = editorStore.canvases[canvasId]
  if (!canvas?.projectId || !canvas.pageId) return null
  if (canvas.annotationContext?.basePath) return canvas.annotationContext
  const page = editorStore.getPage(canvas.pageId, canvas.projectId)
  if (page?.annotationContext?.basePath) return page.annotationContext
  return {
    mode: 'PROJECT' as const,
    basePath: `/api/projects/${canvas.projectId}/pages/${canvas.pageId}/annotations`,
    createAllowed: true
  }
}

async function openVersionHistory() {
  const canvasId = editorStore.activeCanvasId
  if (!canvasId) return
  const canvas = editorStore.canvases[canvasId]
  if (!canvas?.xmlFileId || !canvas?.pageId || !canvas?.projectId) return
  const annotationContext = resolveCanvasAnnotationContext(canvasId)
  if (!annotationContext) return

  const instance = versionHistorySlideover.open({
    projectId: canvas.projectId,
    pageId: canvas.pageId,
    xmlId: canvas.xmlFileId,
    annotationBasePath: annotationContext.basePath,
    canRestore: collaboration.canEditCanvas(canvasId),
    canCompare: true,
    hasUnsavedChanges: canvas.hasUnsavedChanges === true
  })
  const result = await instance.result
  if (result === 'restored') {
    await collaboration.reloadCanvasDocument(canvasId)
  } else if (result && typeof result === 'object' && result.action === 'compare') {
    await openVersionComparison(canvasId, result.version, annotationContext.basePath)
  }
}

async function openVersionComparison(canvasId: string, version: PageXmlVersion, annotationBasePath: string) {
  const canvas = editorStore.canvases[canvasId]
  const document = activeDocument.value
  if (!canvas?.xmlFileId || !canvas.pageId || !canvas.projectId || !document) {
    toast.add({
      title: 'Compare unavailable',
      description: 'Open a PAGE XML document before comparing versions.',
      color: 'warning'
    })
    return
  }

  try {
    const comparisonId = `version-${version.id}`
    const currentCanvasId = getCompareCanvasId(canvas.projectId, canvas.pageId, comparisonId, 'current')
    const versionCanvasId = getCompareCanvasId(canvas.projectId, canvas.pageId, comparisonId, 'version')
    const page = editorStore.getPage(canvas.pageId, canvas.projectId)
    const pageLabel = page?.label ?? canvas.pageId
    const imageSrc = canvas.imageSrc ?? ''
    const imageVariantId = canvas.imageVariantId ?? null
    const currentSnapshot = convertPcGtsToPageDto(document)
    const compared = await $fetch<PageDto>(`${annotationBasePath}/${canvas.xmlFileId}/versions/${version.id}/annotation`)

    if (!editorStore.canvases[currentCanvasId]) {
      editorStore.registerCanvas(currentCanvasId, {
        projectId: canvas.projectId,
        pageId: canvas.pageId,
        imageVariantId,
        imageSrc,
        xmlFileId: canvas.xmlFileId,
        annotationContext: canvas.annotationContext ?? { mode: 'PROJECT', basePath: annotationBasePath, createAllowed: false },
        isLoadingAnnotations: false,
        comparison: {
          id: comparisonId,
          source: 'version',
          side: 'current',
          readOnly: true,
          baseCanvasId: canvasId,
          pairedCanvasId: versionCanvasId,
          version
        }
      })
      editorStore.setCanvasDocument(currentCanvasId, convertPageDtoToPcGts(currentSnapshot))
    }

    if (!editorStore.canvases[versionCanvasId]) {
      editorStore.registerCanvas(versionCanvasId, {
        projectId: canvas.projectId,
        pageId: canvas.pageId,
        imageVariantId,
        imageSrc,
        xmlFileId: canvas.xmlFileId,
        annotationContext: canvas.annotationContext ?? { mode: 'PROJECT', basePath: annotationBasePath, createAllowed: false },
        isLoadingAnnotations: false,
        comparison: {
          id: comparisonId,
          source: 'version',
          side: 'version',
          readOnly: true,
          baseCanvasId: canvasId,
          pairedCanvasId: currentCanvasId,
          version
        }
      })
      editorStore.setCanvasDocument(versionCanvasId, convertPageDtoToPcGts(compared))
    }

    const instance = pageVersionCompareModal.open({
      pageLabel,
      annotationBasePath,
      xmlId: canvas.xmlFileId,
      currentCanvasId,
      versionCanvasId,
      currentPage: currentSnapshot,
      initialVersionPage: compared,
      initialVersion: version,
      canRestore: collaboration.canEditCanvas(canvasId),
      hasUnsavedChanges: canvas.hasUnsavedChanges === true,
      gtIndex: editorStore.projectTextDefaultGtIndex
    })
    const result = await instance.result
    editorStore.unregisterCanvas(currentCanvasId)
    editorStore.unregisterCanvas(versionCanvasId)
    editorStore.setActiveCanvas(canvasId)
    if (result === 'restored') {
      await collaboration.reloadCanvasDocument(canvasId)
    }
  } catch (error: unknown) {
    toast.add({
      title: 'Compare failed',
      description: getErrorMessage(error, 'Failed to load the selected version.'),
      color: 'error'
    })
  }
}

async function openXmlEditor() {
  const canvasId = editorStore.activeCanvasId
  if (!canvasId) return

  const canvas = editorStore.canvases[canvasId]
  if (!canvas?.xmlFileId || !canvas?.pageId || !canvas?.projectId) {
    toast.add({
      title: 'XML unavailable',
      description: 'This page does not have a PAGE XML file yet.',
      color: 'warning'
    })
    return
  }
  const annotationContext = resolveCanvasAnnotationContext(canvasId)
  if (!annotationContext) return

  const room = collaboration.getRoomForCanvas(canvasId)
  const canEditXml = room?.identity.canEdit ?? activeCanvasCanEdit.value
  const pageName = editorStore.getPage(canvas.pageId, canvas.projectId)?.label ?? canvas.pageId

  const instance = xmlEditorSlideover.open({
    projectId: canvas.projectId,
    pageId: canvas.pageId,
    xmlId: canvas.xmlFileId,
    xmlBasePath: annotationContext.basePath.endsWith('/annotations')
      ? `${annotationContext.basePath.slice(0, -'/annotations'.length)}/xml`
      : annotationContext.basePath.replace(/\/annotations$/, '/xml'),
    pageName,
    readOnly: !canEditXml,
    readOnlyMessage: canEditXml
      ? undefined
      : 'You can view the XML, but only users with edit rights for this page can save changes.'
  })

  const result = await instance.result
  if (result === 'saved') {
    await collaboration.reloadCanvasDocument(canvasId)
  }
}

async function openCodecValidationForLoadedPages() {
  if (!selectedWorkspace.value || !currentProjectId.value) {
    toast.add({
      title: 'Codec check unavailable',
      description: 'Open a project in the editor first.',
      color: 'warning'
    })
    return
  }

  if (loadedPageIdsForCodecValidation.value.length === 0) {
    toast.add({
      title: 'No loaded pages',
      description: 'Load at least one page in the editor to run codec validation.',
      color: 'warning'
    })
    return
  }

  const instance = codecActionSlideover.open({
    mode: 'validate',
    workspaceId: selectedWorkspace.value,
    sources: [
      {
        projectId: currentProjectId.value,
        pageIds: loadedPageIdsForCodecValidation.value
      }
    ],
    defaultCodecId: editorStore.projectCodecId
  })

  await instance.result as ValidateCodecAgainstSourcesResponse | null
}

async function saveBeforeContinuing(canvasIds: string[], prompt: SaveBeforePrompt): Promise<boolean> {
  const unsavedCanvasIds = canvasIds.filter(canvasId => editorStore.canvases[canvasId]?.hasUnsavedChanges === true)
  if (unsavedCanvasIds.length === 0) return true

  const pageNames = unsavedCanvasIds
    .map((canvasId) => {
      const { pageId, projectId } = editorStore.canvases[canvasId] ?? {}
      return (pageId && editorStore.getPage(pageId, projectId ?? undefined)?.label) || pageId || canvasId
    })
    .join(', ')
  const confirmation = confirmSlideover.open({
    title: prompt.title,
    message: prompt.message(pageNames),
    confirmLabel: prompt.confirmLabel,
    cancelLabel: 'Cancel',
    confirmColor: 'primary',
    confirmIcon: 'i-lucide-save',
    showCancel: true
  })
  if (!await confirmation.result) return false

  const saved = await Promise.all(unsavedCanvasIds.map(canvasId => editorStore.saveAnnotations(canvasId)))
  if (saved.every(Boolean)) return true

  toast.add({
    title: 'Save failed',
    description: prompt.failureDescription,
    color: 'error',
    icon: 'i-lucide-alert-circle'
  })
  return false
}

async function openActionRunForEditorTarget(payload: { targetSelection: ActionTargetSelection, targetSummary: string }) {
  if (!selectedWorkspace.value || !currentProjectId.value) {
    toast.add({
      title: 'Action unavailable',
      description: 'Open a project in the editor first.',
      color: 'warning'
    })
    return
  }

  const pageIds = payload.targetSelection.pages.map(page => page.pageId)
  const pages = pageIds.map((pageId) => {
    const page = editorStore.getPage(pageId, currentProjectId.value ?? undefined)
    return {
      id: pageId,
      name: page?.label ?? pageId,
      imageCount: page?.imageCount ?? page?.imageVariants?.length ?? 0,
      xmlFileCount: page?.xmlFileCount ?? page?.xmlFiles?.length ?? 0,
      imageVariants: (page?.imageVariants ?? []).map(variant => ({
        id: variant.id,
        fileName: variant.fileName ?? variant.label,
        variant: variant.type ?? variant.label,
        imageType: variant.imageType
      }))
    }
  })

  const saved = await saveBeforeContinuing(
    pageIds.map(pageId => getCanvasId(currentProjectId.value as string, pageId)),
    {
      title: 'Save before running Action?',
      message: names => `Actions process the saved PAGE XML. Save changes for ${names} before continuing?`,
      confirmLabel: 'Save and Continue',
      failureDescription: 'Could not save all annotations. Please try again before running an Action.'
    }
  )
  if (!saved) return

  const instance = actionRunSlideover.open({
    workspaceId: selectedWorkspace.value,
    projectId: currentProjectId.value,
    projectName: getProjectTitle(currentProjectId.value),
    pageIds,
    pages,
    targetSelection: payload.targetSelection,
    targetSummary: payload.targetSummary
  })
  const changed = await instance.result
  if (changed) {
    await refreshActionRunPageSummaries(currentProjectId.value, pageIds)
  }
}

async function refreshActionRunPageSummaries(projectId: string, pageIds: string[]) {
  if (pageIds.length === 0) return

  try {
    const pages = await Promise.all(pageIds.map(pageId =>
      $fetch<PageResponse>(`/api/projects/${projectId}/pages/${pageId}`)
    ))
    editorStore.patchProjectPageSummaries(projectId, pages)
  } catch (error) {
    console.error(`Failed to refresh page summaries after Action run for project ${projectId}:`, error)
  }
}

async function reconcileActionRunTerminalLocks(projectId: string) {
  if (editorStore.getProjectPages(projectId).length === 0) return

  try {
    const pages = await $fetch<PageSummaryResponse[]>(`/api/projects/${projectId}/pages/summaries`)
    editorStore.patchProjectPageSummaries(projectId, pages)
    for (const page of pages) {
      const canvasId = getCanvasId(projectId, page.id)
      if (page.locked || !editorStore.canvases[canvasId] || collaboration.canEditCanvas(canvasId)) continue
      await collaboration.ensureCanvasRoom(canvasId)
      const session = getEditorSession(canvasId)
      if (session) collaboration.attachCanvasSession(canvasId, session)
    }
  } catch (error) {
    console.error(`Failed to reconcile page locks after Action run for project ${projectId}:`, error)
  }
}

async function refreshActionRunIndexStatuses(projectId: string, pageIds: string[]) {
  if (pageIds.length === 0) return

  try {
    const affectedPageIds = new Set(pageIds)
    const statuses = await $fetch<Record<string, PageIndexingStatus>>(`/api/projects/${projectId}/pages/index-statuses`)
    editorStore.patchPageIndexingStatuses(
      projectId,
      Object.fromEntries(Object.entries(statuses).filter(([pageId]) => affectedPageIds.has(pageId)))
    )
  } catch (error) {
    console.error(`Failed to refresh page index statuses after Action run for project ${projectId}:`, error)
  }
}

function scheduleActionRunIndexStatusRefresh(projectId: string, pageIds: string[]) {
  if (pageIds.length === 0) return

  for (const delayMs of [0, 1500, 5000]) {
    const timer = setTimeout(() => {
      editorActionIndexStatusTimers = editorActionIndexStatusTimers.filter(candidate => candidate !== timer)
      void refreshActionRunIndexStatuses(projectId, pageIds)
    }, delayMs)
    editorActionIndexStatusTimers.push(timer)
  }
}

async function reloadPageTouchedByActionResult(event: ActionPageResultEvent) {
  const canvasId = getCanvasId(event.projectId, event.pageId)
  const canvas = editorStore.canvases[canvasId]
  if (!canvas) return
  if (canvas.hasUnsavedChanges) {
    toast.add({
      title: 'Action result ready',
      description: 'This page changed in the background. Save or discard your editor changes before reloading it.',
      color: 'warning'
    })
    return
  }

  canvas.actionResultTransitionSequence = event.sequence
  canvas.actionResultTransitionRunId = event.runId
  try {
    await refreshActionRunPageSummaries(event.projectId, [event.pageId])
    if (!await collaboration.reloadCanvasDocument(canvasId, { refreshPageData: true })) return
    if (event.resultTypes.length === 0 || event.resultTypes.includes('xml')) {
      scheduleActionRunIndexStatusRefresh(event.projectId, [event.pageId])
    }
  } catch (error) {
    console.error(`Failed to reload Action result page ${event.pageId}:`, error)
    toast.add({
      title: 'Could not reload Action result',
      description: 'Reload the page to fetch the latest images and annotations.',
      color: 'error'
    })
  } finally {
    if (canvas.actionResultTransitionSequence === event.sequence) {
      canvas.actionResultTransitionSequence = null
      canvas.actionResultTransitionRunId = null
    }
  }
}

function handleEditorActionTargetEvent(event: Event) {
  const customEvent = event as CustomEvent<{ targetSelection: ActionTargetSelection, targetSummary: string }>
  if (!customEvent.detail?.targetSelection) return
  void openActionRunForEditorTarget(customEvent.detail)
}

if (import.meta.client) {
  useEventListener(defaultWindow, 'larex:editor-action-target', handleEditorActionTargetEvent)
  onBeforeUnmount(() => {
    for (const timer of editorActionIndexStatusTimers) {
      clearTimeout(timer)
    }
    editorActionIndexStatusTimers = []
  })
}

watch(() => actionRunsStore.pageResultEvents, (events) => {
  for (const event of events) {
    if (handledActionPageResultEvents.value.has(event.sequence)) continue
    handledActionPageResultEvents.value = new Set([...handledActionPageResultEvents.value, event.sequence].slice(-100))
    void reloadPageTouchedByActionResult(event)
    if (pageFilterState.value.hasTextMismatch && sessionStore.openedProjectIds.includes(event.projectId)
      && (event.resultTypes.length === 0 || event.resultTypes.includes('xml'))) {
      debouncedRefreshBackendFiltersForOpenedProjects()
    }
  }
}, { deep: false })

watch(() => actionRunsStore.terminalEvents.at(-1)?.sequence, () => {
  const events = actionRunsStore.terminalEvents.filter(event =>
    event.sequence > lastHandledActionTerminalSequence
  )
  if (events.length === 0) return

  lastHandledActionTerminalSequence = Math.max(...events.map(event => event.sequence))
  const affectedProjectIds = new Set(events.map(event => event.run.projectId).filter((id): id is string => Boolean(id)))
  for (const projectId of affectedProjectIds) {
    void reconcileActionRunTerminalLocks(projectId)
  }
}, { immediate: true })

async function downloadEditorImageVariant(variant: ImageVariant) {
  const fileName = variant.fileName || variant.label || 'image'
  const target = await backgroundDownloads.prepareDownload(fileName)
  if (!target) return

  try {
    await backgroundDownloads.runBackgroundJob({
      title: 'Downloading image variant',
      subtitle: variant.label,
      statusLabel: 'Preparing',
      completedLabel: 'Downloaded',
      icon: 'i-lucide-image-down',
      task: async (job) => {
        const response = await fetch(variant.url)
        if (!response.ok) throw new Error(`Download failed (${response.status})`)
        await backgroundDownloads.downloadBlobResponse(response, fileName, job, target)
      }
    })
  } catch (error: unknown) {
    toast.add({
      title: 'Download failed',
      description: getErrorMessage(error, 'Could not download the image variant.'),
      color: 'error'
    })
  }
}

async function downloadActiveAnnotation() {
  const canvasId = activeCanvasId.value
  const canvas = canvasId ? editorStore.canvases[canvasId] : undefined
  const page = canvas?.projectId && canvas.pageId
    ? editorStore.getPage(canvas.pageId, canvas.projectId)
    : undefined
  const xmlFile = page?.xmlFiles.find(xml => xml.id === canvas?.xmlFileId)
  const annotationContext = canvasId ? resolveCanvasAnnotationContext(canvasId) : null
  if (!canvas?.xmlFileId || !xmlFile || !annotationContext) return

  const fileName = xmlFile.fileName || `${page?.label ?? 'annotation'}.xml`
  const target = await backgroundDownloads.prepareDownload(fileName)
  if (!target) return

  try {
    await backgroundDownloads.runBackgroundJob({
      title: 'Downloading annotation',
      subtitle: fileName,
      statusLabel: 'Preparing',
      completedLabel: 'Downloaded',
      icon: 'i-lucide-file-code',
      task: async (job) => {
        const xmlBasePath = annotationContext.basePath.replace(/\/annotations$/, '/xml')
        const response = await $fetch<{ xml: string }>(`${xmlBasePath}/${canvas.xmlFileId}/text`)
        await backgroundDownloads.downloadBlob(
          new Blob([response.xml], { type: 'application/xml' }),
          fileName,
          job,
          target
        )
      }
    })
  } catch (error: unknown) {
    toast.add({
      title: 'Download failed',
      description: getErrorMessage(error, 'Could not download the annotation.'),
      color: 'error'
    })
  }
}

async function forceUnlockEditorPage(projectId: string, pageId: string) {
  const workspaceId = selectedWorkspace.value
  if (!workspaceId || !workspaceCapabilities.value.canManageProjects
    || !isActionLockedPage(editorStore.getPage(pageId, projectId))) return
  const confirmation = confirmSlideover.open({
    title: 'Force unlock page?',
    message: 'This cancels the owning Action run and unlocks its pages. Any processor still running will no longer be able to submit results.',
    confirmLabel: 'Force unlock',
    confirmColor: 'warning',
    confirmIcon: 'i-lucide-lock-keyhole-open'
  })
  if (!await confirmation.result) return
  try {
    await $fetch(`/api/workspaces/${workspaceId}/actions/projects/${projectId}/pages/${pageId}/force-unlock`, { method: 'POST' })
    await actionRunsStore.refreshProjectRuns(workspaceId, projectId, getProjectTitle(projectId))
    await reconcileActionRunTerminalLocks(projectId)
    const canvasId = getCanvasId(projectId, pageId)
    if (editorStore.canvases[canvasId] && !editorStore.canvases[canvasId].hasUnsavedChanges) {
      await collaboration.reloadCanvasDocument(canvasId, { refreshPageData: true })
    }
    toast.add({ title: 'Action pages unlocked', color: 'success' })
  } catch (error: unknown) {
    toast.add({ title: 'Force unlock failed', description: getErrorMessage(error, 'Could not unlock the page.'), color: 'error' })
  }
}

const canForceUnlockActivePage = computed(() => Boolean(
  workspaceCapabilities.value.canManageProjects && activeAnnotationMode.value === 'PROJECT'
  && currentProjectId.value && activePageId.value
  && isActionLockedPage(editorStore.getPage(activePageId.value, currentProjectId.value))
))

function forceUnlockActivePage() {
  if (currentProjectId.value && activePageId.value) {
    void forceUnlockEditorPage(currentProjectId.value, activePageId.value)
  }
}

function toDropdownItem({ label, icon, disabled, onSelect }: ActivePageCommand): DropdownMenuItem {
  return { label, icon, disabled, onSelect }
}

const rightSidebarActionItems = computed<DropdownMenuItem[][]>(() => {
  const canvas = activeCanvasId.value ? editorStore.canvases[activeCanvasId.value] : undefined
  const page = canvas?.projectId && canvas.pageId
    ? editorStore.getPage(canvas.pageId, canvas.projectId)
    : undefined
  const activeXml = page?.xmlFiles.find(xml => xml.id === canvas?.xmlFileId)
  const downloadItems: DropdownMenuItem[] = [
    ...(activeXml
      ? [{
          label: `Annotation · ${activeXml.variant || activeXml.fileName}`,
          icon: 'i-lucide-file-code',
          onSelect: () => { void downloadActiveAnnotation() }
        }]
      : []),
    ...(page?.imageVariants ?? []).map(variant => ({
      label: `Image · ${variant.label}`,
      icon: 'i-lucide-image',
      onSelect: () => { void downloadEditorImageVariant(variant) }
    }))
  ]

  const annotationItems: DropdownMenuItem[] = [
    {
      label: 'Version History',
      icon: 'i-lucide-history',
      onSelect: () => {
        void openVersionHistory()
      }
    },
    {
      label: 'View/Edit XML',
      icon: 'i-lucide-file-pen-line',
      disabled: !canOpenActiveCanvasXmlEditor.value,
      onSelect: () => {
        void openXmlEditor()
      }
    }
  ]

  const pageItems: DropdownMenuItem[] = [
    {
      label: 'Edit Page Metadata',
      icon: 'i-lucide-tags',
      disabled: !activePageId.value || !currentProjectId.value || !canEditActivePageMetadata.value,
      onSelect: () => {
        void openPageMetadataSlideover()
      }
    },
    {
      label: `Page state: ${PAGE_WORKFLOW_STATE_META[activeWorkflowState.value].label}`,
      icon: 'i-lucide-list-checks',
      disabled: activeWorkflowActions.value.length === 0,
      children: activeWorkflowActions.value.map(action => ({
        label: PAGE_WORKFLOW_ACTION_META[action].label,
        icon: PAGE_WORKFLOW_ACTION_META[action].icon,
        disabled: activeWorkflowStateUpdating.value,
        onSelect: () => {
          void runActiveWorkflowAction(action)
        }
      }))
    },
    {
      label: 'Review history',
      icon: 'i-lucide-history',
      disabled: !activePageId.value || !currentProjectId.value,
      onSelect: openActivePageHistory
    }
  ]

  const outputItems: DropdownMenuItem[] = [
    toDropdownItem(activePageExportCommand.value),
    {
      label: 'Download',
      icon: 'i-lucide-download',
      disabled: downloadItems.length === 0,
      children: downloadItems
    },
    {
      label: 'Copy',
      icon: 'i-lucide-copy',
      disabled: activePageCopyCommands.value.every(command => command.disabled),
      children: activePageCopyCommands.value.map(toDropdownItem)
    }
  ]

  const groups = [annotationItems, pageItems, activePageProcessCommands.value.map(toDropdownItem), outputItems]

  if (activeUiMode.value === 'layout') {
    if (canCompleteActivePageSubtasks.value) {
      groups.push([{
        label: completeActionLabel.value ?? 'Save + Complete',
        icon: 'i-lucide-check-square',
        disabled: isSavingActiveCanvas.value || isCompletingOpenSubtasks.value || isActivePageLocked.value || !activeCanvasCanEdit.value,
        onSelect: () => {
          void handleSaveAndCompleteOpenSubtasks()
        }
      }])
    }
  }

  return groups
})

const backendFilterSignature = computed(() => JSON.stringify({
  enabled: hasBackendFilters.value,
  request: buildPageFilterRequestBody(pageFilterState.value),
  textIndexDefaults: pageFilterState.value.hasTextMismatch
    ? [editorStore.projectTextDefaultGtIndex, editorStore.projectTextDefaultRecognitionIndices]
    : null,
  projectIds: [...sessionStore.openedProjectIds]
}))

async function refreshBackendFiltersForOpenedProjects() {
  await applyFiltersForProjects([...sessionStore.openedProjectIds])
}

const debouncedRefreshBackendFiltersForOpenedProjects = useDebounceFn(() => {
  void refreshBackendFiltersForOpenedProjects()
}, 300)

watch(backendFilterSignature, () => {
  debouncedRefreshBackendFiltersForOpenedProjects()
}, { immediate: true })

editorStore.$onAction(({ name, after }) => {
  if (name !== 'saveAnnotations') return
  after((saved) => {
    if (saved && pageFilterState.value.hasTextMismatch) debouncedRefreshBackendFiltersForOpenedProjects()
  })
})

function getProjectDeepLink(projectId: string): string {
  const href = router.resolve({
    path: '/editor',
    query: {
      projectId,
      scope: 'project'
    }
  }).href

  if (typeof window === 'undefined') return href
  return new URL(href, window.location.origin).toString()
}

async function copyToClipboard(text: string, successTitle: string) {
  await copyTextToClipboard(text, {
    successTitle,
    failureTitle: 'Copy failed',
    failureDescription: 'Your browser blocked clipboard access.'
  })
}

async function handleCopyProjectLink(projectId: string) {
  await copyToClipboard(getProjectDeepLink(projectId), 'Project link copied')
}

async function handleCopyProjectId(projectId: string) {
  await copyToClipboard(projectId, 'Project ID copied')
}

function mergeOrderedPageSummaries(projectId: string, responses: PageResponse[]) {
  const existingById = new Map(editorStore.getProjectPages(projectId).map(page => [page.id, page]))
  const projectName = getProjectTitle(projectId)
  return createSkeletonPageData(responses, { projectId, projectName }).map((summary) => {
    const existing = existingById.get(summary.id)
    if (!existing) return summary

    return {
      ...existing,
      ...summary,
      imageVariants: existing.imageVariants.length > 0 ? existing.imageVariants : summary.imageVariants,
      xmlFiles: existing.xmlFiles.length > 0 ? existing.xmlFiles : summary.xmlFiles,
      annotationContext: existing.annotationContext ?? summary.annotationContext
    }
  })
}

async function openPageOrderSlideover(projectId: string) {
  const pages = editorStore.getProjectPages(projectId)
  if (pages.length === 0) return

  const instance = pageOrderSlideover.open({
    projectId,
    projectName: getProjectTitle(projectId),
    pages
  })
  const updatedPages = await instance.result as PageResponse[] | null
  if (!updatedPages) return

  editorStore.setProjectPages(projectId, mergeOrderedPageSummaries(projectId, updatedPages), {
    replaceProject: true,
    preserveLoaded: true
  })
  pageSortMode.value = DEFAULT_PAGE_SORT_MODE
}

async function openPageMetadataSlideover() {
  const projectId = currentProjectId.value
  const pageId = activePageId.value
  if (!projectId || !pageId || !canEditActivePageMetadata.value) return

  let page: Page | null = null
  try {
    page = await $fetch<Page>(`/api/projects/${projectId}/pages/${pageId}`)
  } catch (error: unknown) {
    toast.add({
      title: 'Failed to load page metadata',
      description: getErrorMessage(error, 'Could not load the page metadata.'),
      color: 'error'
    })
    return
  }

  const instance = pageEditSlideover.open({
    projectId,
    page: {
      id: page.id,
      name: page.name,
      description: page.description ?? null,
      tags: page.tags ?? []
    },
    editable: {
      name: canEditPageName.value,
      description: canEditPageDescription.value,
      tags: canEditPageTags.value
    }
  })
  const saved = await instance.result
  if (!saved) return

  try {
    const updated = await $fetch<PageResponse>(`/api/projects/${projectId}/pages/${pageId}`)
    editorStore.patchProjectPageSummaries(projectId, [updated])
  } catch {
    // The slideover already reported success; a failed summary refresh is non-fatal.
  }
}

function getProjectContextMenuItems(projectId: string): DropdownMenuItem[][] {
  const hasProject = Boolean(openedProjectById.value[projectId])
  return [[
    {
      label: 'Edit Page Order',
      icon: 'i-lucide-list-ordered',
      disabled: !hasProject || editorStore.getProjectPages(projectId).length === 0,
      onSelect: () => { void openPageOrderSlideover(projectId) }
    },
    {
      label: 'Copy Project Link',
      icon: 'i-lucide-link',
      disabled: !hasProject,
      onSelect: () => { void handleCopyProjectLink(projectId) }
    },
    {
      label: 'Copy Project ID',
      icon: 'i-lucide-copy',
      onSelect: () => { void handleCopyProjectId(projectId) }
    }
  ], [
    {
      label: 'Unload Project',
      icon: 'i-lucide-folder-x',
      color: 'error',
      disabled: !hasProject,
      onSelect: () => { void confirmAndUnloadProject(projectId) }
    }
  ]]
}

const globalVariantItems = computed(() => {
  const map = new Map<string, string>()
  for (const page of editorStore.pages) {
    for (const v of page.imageVariants ?? []) {
      const key = v.type ?? v.label
      if (!key) continue
      if (!map.has(key)) {
        map.set(key, v.type ? v.type : v.label)
      }
    }
  }

  return Array.from(map.entries())
    .map(([value, label]) => ({ label, value }))
    .sort((a, b) => a.label.localeCompare(b.label))
})

const {
  editorFilterPopoverOpen,
  projectAccordionPanels,
  accordionPanels
} = useEditorSidebarState({
  openedProjectIds: computed(() => [...sessionStore.openedProjectIds]),
  isLeftCollapsed: computed(() => editorUiStore.leftCollapsed),
  isRightCollapsed: computed(() => editorUiStore.rightCollapsed),
  expandLeftSidebar: () => editorUiStore.toggleLeftCollapsed(),
  expandRightSidebar: () => editorUiStore.toggleRightCollapsed()
})

onMounted(() => {
  syncEditorWorkspaceAnchorRegistration()
})

onBeforeUnmount(() => {
  for (const projectId of previousPrefetchScopeProjectIds) {
    editorStore.setAdjacentPrefetchPageScope(projectId, null)
  }
  previousPrefetchScopeProjectIds = []

  if (registeredEditorWorkspaceAnchorElement) {
    unregisterEditorFloatingAnchor(EDITOR_WORKSPACE_FLOATING_ANCHOR_ID, registeredEditorWorkspaceAnchorElement)
    registeredEditorWorkspaceAnchorElement = null
  }
})

watch(() => editorWorkspaceAnchorRef.value, () => {
  if (!import.meta.client) return
  syncEditorWorkspaceAnchorRegistration()
})

function navigateImage(direction: 'next' | 'prev') {
  const projectId = currentProjectId.value
  if (!projectId) return
  const allPages = editorStore.getProjectPages(projectId)
  if (allPages.length === 0) return

  const availablePages = getFilteredPagesForProject(projectId)
  const nextPageId = resolveAdjacentPageId({
    allPages,
    availablePages,
    currentPageId: editorStore.currentPageId,
    direction
  })

  if (nextPageId) {
    void openEditorForPage(projectId, nextPageId)
  }
}

function resolveAdjacentPageForCurrentTab(direction: 'next' | 'prev'): { projectId: string, pageId: string } | null {
  const projectId = currentProjectId.value
  const currentPageId = editorStore.currentPageId
  if (!projectId || !currentPageId) return null

  const allPages = editorStore.getProjectPages(projectId)
  if (allPages.length === 0) return null

  const availablePages = getFilteredPagesForProject(projectId)
  const pageId = resolveAdjacentPageId({
    allPages,
    availablePages,
    currentPageId,
    direction
  })

  return pageId ? { projectId, pageId } : null
}

async function closeCurrentTab(): Promise<boolean> {
  const canvasId = activeCanvasId.value
  if (!canvasId) return false

  const canvas = editorStore.canvases[canvasId]
  const projectId = canvas?.projectId ?? null
  const pageId = canvas?.pageId ?? null
  if (!projectId || !pageId) return false

  const innerApi = projectDockviewRegistry.get(projectId)
  if (!innerApi) return false

  const panelId = getPagePanelId(projectId, pageId)
  const panel = innerApi.getPanel(panelId)
  if (!panel) return false

  await handleCloseRequest({ panelApi: panel.api, projectId, pageId })
  return waitForCondition(() =>
    !projectDockviewRegistry.get(projectId)?.getPanel(panelId)
    && !editorStore.canvases[canvasId]
    && !sessionStore.getOpenedPageIds(projectId).includes(pageId)
  )
}

async function closeCurrentTabAndOpenAdjacentPage(direction: 'next' | 'prev') {
  const adjacent = resolveAdjacentPageForCurrentTab(direction)
  const closed = await closeCurrentTab()
  if (!closed || !adjacent) return
  await openEditorForPage(adjacent.projectId, adjacent.pageId)
}

const {
  activeCanvasId,
  isSavingActiveCanvas,
  activeUiMode,
  useFloatingCollapsedSidebars,
  activeControls,
  activeSelectedPolygonId,
  activeSelectedPolylineId,
  activePolygons,
  activePolylines,
  activePolygonsForSidebar,
  activePolylinesForSidebar,
  activeHoveredEntity,
  activeSelectedEntity,
  activePageSummary,
  activeCollaborators,
  activeCanvasEditor,
  activePendingTakeover,
  activeCanvasCanEdit,
  activePageLockReason,
  activeAnnotationMode,
  canOpenActiveCanvasXmlEditor,
  activeSelectedPolygonIds,
  activeSelectedPolylineIds,
  activeHiddenPolygonIds,
  activeHiddenPolylineIds,
  activePageId,
  activeDocument,
  activePage,
  isActivePageLocked
} = useEditorActiveCanvasStatus({
  resolveCanvasAnnotationContext
})
const activeCanvasIsComparison = computed(() => {
  const canvasId = activeCanvasId.value
  return canvasId ? Boolean(editorStore.canvases[canvasId]?.comparison) : false
})
const {
  commands: activePageCommands,
  copyCommands: activePageCopyCommands,
  exportCommand: activePageExportCommand,
  processCommands: activePageProcessCommands
} = useActivePageCommands({
  activeCanvasId,
  activePage,
  activeAnnotationMode,
  activeCanvasCanEdit,
  activeCanvasIsComparison,
  isActivePageLocked,
  canManageDatasets: computed(() => workspaceCapabilities.value.canManageProjects),
  getProjectTitle,
  saveBeforeContinuing,
  exportPage: exportPageOutput,
  runAction: openActionRunForEditorTarget,
  openAddToDataset: props => addToDatasetSlideover.open(props)
})
const activePageMetadata = computed(() => {
  const canvas = activeCanvasId.value ? editorStore.canvases[activeCanvasId.value] : undefined
  return canvas?.pageId && canvas.projectId ? editorStore.getPage(canvas.pageId, canvas.projectId) : undefined
})

function onPageTagsSaved(projectId: string, page: Page) {
  editorStore.patchProjectPageSummaries(projectId, [{ ...page, thumbnailUrl: page.thumbnailUrl ?? undefined }])
}

type ProjectWorkflowAccess = { canChange: boolean, canReview: boolean, reviewRequired: boolean }
const NO_WORKFLOW_ACCESS: ProjectWorkflowAccess = { canChange: false, canReview: false, reviewRequired: false }

const pageWorkflow = usePageWorkflow()
const { user: sessionUser } = useUserSession()
const projectWorkflowAccessById = ref<Record<string, ProjectWorkflowAccess>>({})
const updatingWorkflowPageIds = ref<Set<string>>(new Set())
const activeWorkflowStateUpdating = computed(() => !!activePageId.value && updatingWorkflowPageIds.value.has(activePageId.value))
const activeWorkflowAccess = computed(() => (currentProjectId.value && projectWorkflowAccessById.value[currentProjectId.value]) || NO_WORKFLOW_ACCESS)
const activeWorkflowPage = computed(() => activePageId.value && currentProjectId.value
  ? editorStore.getPage(activePageId.value, currentProjectId.value)
  : undefined)
const activeWorkflowState = computed<PageWorkflowState>(() => activeWorkflowPage.value?.workflowState ?? 'OPEN')
const canChangeActiveWorkflowState = computed(() => {
  if (!activePageId.value || !currentProjectId.value || activeCanvasIsComparison.value || !activeWorkflowAccess.value.canChange) return false
  const page = activeWorkflowPage.value
  return Boolean(selectedWorkspace.value && activeAnnotationMode.value === 'PROJECT' && (!page?.locked || activeWorkflowState.value !== 'OPEN'))
})
const activeWorkflowActions = computed<PageWorkflowAction[]>(() => canChangeActiveWorkflowState.value
  ? availablePageTransitions({
      workflowState: activeWorkflowState.value,
      canReviewPages: activeWorkflowAccess.value.canReview,
      reviewRequired: activeWorkflowAccess.value.reviewRequired,
      isSubmitter: Boolean(sessionUser.value?.id) && activeWorkflowPage.value?.reviewSubmittedByUserId === sessionUser.value?.id
    })
  : [])
const showReviewFeedback = computed(() => Boolean(
  currentProjectId.value && activePageId.value && activeWorkflowPage.value?.changesRequested && !activeCanvasIsComparison.value
))
const completeActionLabel = computed(() => activeWorkflowAccess.value.reviewRequired ? 'Save + Submit for review' : undefined)

function openActivePageHistory() {
  const page = activeWorkflowPage.value
  if (activePageId.value && currentProjectId.value) {
    pageWorkflow.openHistory(currentProjectId.value, activePageId.value, page?.label ?? activePageId.value)
  }
}

async function syncCanvasLease(canvasId: string, pageLocked: boolean) {
  if (pageLocked) {
    await collaboration.releaseCanvasLease(canvasId)
    return
  }
  await collaboration.ensureCanvasRoom(canvasId)
  const session = getEditorSession(canvasId)
  if (session) collaboration.attachCanvasSession(canvasId, session)
}

async function runActiveWorkflowAction(action: PageWorkflowAction): Promise<boolean> {
  const projectId = currentProjectId.value
  const pageId = activePageId.value
  const canvasId = activeCanvasId.value
  const workspaceId = selectedWorkspace.value
  if (!projectId || !pageId || !workspaceId || !activeWorkflowActions.value.includes(action) || updatingWorkflowPageIds.value.has(pageId)) return false

  let comment: string | undefined
  if (action === 'REQUEST_CHANGES') {
    const result = await pageWorkflow.promptForChanges()
    if (!result) return false
    comment = result.comment
  }

  updatingWorkflowPageIds.value = new Set([...updatingWorkflowPageIds.value, pageId])
  try {
    if (action !== 'WITHDRAW' && action !== 'REOPEN') {
      const saved = await handleSaveDocument()
      if (!saved) return false
    }

    const [updated] = await transitionPages<PageResponse>(projectId, [pageId], action, comment)
    if (!updated) return false
    editorStore.patchProjectPageSummaries(projectId, [updated])
    clearNuxtData(wsKey(workspaceId, 'projects', projectId, 'pages'))

    if (canvasId) await syncCanvasLease(canvasId, updated.locked === true)

    await Promise.all([
      refreshNuxtData(wsKey(workspaceId, 'projects', projectId)),
      refreshNuxtData(wsKey(workspaceId, 'projects', 'list'))
    ])
    return true
  } catch (error) {
    toast.add({
      title: 'Failed to update page state',
      description: extractApiErrorMessage(error, 'Could not update the page workflow state.'),
      color: 'error'
    })
    return false
  } finally {
    updatingWorkflowPageIds.value = new Set([...updatingWorkflowPageIds.value].filter(id => id !== pageId))
  }
}

usePageWorkflowRealtime(async ({ projectId, pageIds }) => {
  if (!sessionStore.openedProjectIds.includes(projectId)) return
  void fetchOpenSubtasks(projectId)
  try {
    const pageId = activePageId.value
    const canvasId = activeCanvasId.value
    const wasLocked = activeWorkflowPage.value?.locked
    const changedPages = new Set(pageIds)
    const summaries = await $fetch<PageSummaryResponse[]>(`/api/projects/${projectId}/pages/summaries`)
    editorStore.patchProjectPageSummaries(projectId, summaries.filter(summary => changedPages.has(summary.id)))

    const isActiveChange = projectId === currentProjectId.value && pageId === activePageId.value && !!pageId && changedPages.has(pageId)
    const isLocked = activeWorkflowPage.value?.locked
    if (canvasId && isActiveChange && wasLocked !== isLocked && !updatingWorkflowPageIds.value.has(pageId)) {
      await syncCanvasLease(canvasId, isLocked === true)
    }
  } catch (error) {
    console.warn('Failed to refresh page states:', error)
  }
})

const collapsedImagePopoverDismissKey = ref(0)

watch(activeUiMode, (mode) => {
  if (mode !== 'text') return
  void maybeAutoStartContextTour('/editor', { editorMode: 'text' })
})

const {
  findRegionById,
  findTextLineById,
  handleApplyMetadata
} = useEditorMetadataApply({
  activeCanvasId,
  activeDocument,
  activePage,
  onReadingOrderUpdated: () => editorUiStore.bumpReadingOrderVersion()
})

function handleApplyMetadataIfWritable(payload: Parameters<typeof handleApplyMetadata>[0]): void {
  if (isActivePageLocked.value) return
  handleApplyMetadata(payload)
}

const textSidebarSelectedElement = computed<Region | TextLine | RenderablePolyline | null>(() => {
  const page = activePage.value
  if (!page?.regions) return null

  const selectedPolylineId = activeSelectedPolylineId.value ?? editorStore.activeSelectedBaselineId
  if (selectedPolylineId) {
    const selectedPolyline = activePolylines.value.find(polyline => polyline.id === selectedPolylineId)
    if (selectedPolyline) return selectedPolyline
  }

  const selectedPolygonId = activeSelectedPolygonId.value ?? editorStore.activeSelectedRegionId
  if (!selectedPolygonId) return null

  const selectedPolygon = activePolygons.value.find(polygon => polygon.id === selectedPolygonId)
  if (selectedPolygon?.type === PolygonType.TEXTLINE) {
    return findTextLineById(page.regions, selectedPolygonId)
  }
  if (selectedPolygon?.type === PolygonType.REGION) {
    return findRegionById(page.regions, selectedPolygonId)
  }

  return findTextLineById(page.regions, selectedPolygonId) ?? findRegionById(page.regions, selectedPolygonId)
})

let focusedWorkCompletionHandler: ((subtaskIds: string[]) => Promise<void>) | null = null

const {
  openSubtaskPageIds,
  getOpenSubtaskCountByPage,
  activeOpenSubtasks,
  fetchOpenSubtasks,
  canCompleteActivePageSubtasks,
  isCompletingOpenSubtasks,
  completingSubtaskId,
  completeSubtask,
  handleSaveAndCompleteOpenSubtasks
} = useEditorTaskState({
  currentProjectId,
  activePageId,
  isActivePageLocked,
  selectedWorkspace,
  openedProjectIds: computed(() => [...sessionStore.openedProjectIds]),
  refreshTaskCaches,
  saveDocument: handleSaveDocument,
  onSubtasksCompleted: async (ids) => {
    if (sessionStore.focusedWork) {
      await focusedWorkCompletionHandler?.(ids)
      return
    }
    const projectId = currentProjectId.value
    const pageId = activePageId.value
    if (projectId && pageId) {
      try {
        await editorStore.refreshPageData(projectId, pageId)
      } catch (error) {
        console.warn('Failed to refresh page workflow state after completing Task:', error)
      }
    }
  }
})

function getFilteredPagesForProject(projectId: string) {
  const q = pageNameFilter.value.trim().toLowerCase()
  let result = editorStore.getProjectPages(projectId)

  if (sessionStore.focusedWork) {
    const focusedPageId = sessionStore.getActivePageId(projectId)
    result = focusedPageId ? result.filter(page => page.id === focusedPageId) : []
  }

  if (q) {
    result = result.filter(p => (p.label ?? '').toLowerCase().includes(q))
  }

  if (hasBackendFilters.value) {
    const filteredIds = backendFilteredPageIdsByProjectId.value[projectId]
    if (filteredIds) {
      const filteredIdSet = new Set(filteredIds)
      result = result.filter(p => filteredIdSet.has(p.id))
    }
  }

  return sortPagesForEditor(result, pageSortMode.value)
}

const openedProjectsForSidebar = computed(() => {
  return sessionStore.openedProjectIds.map(projectId => ({
    id: projectId,
    name: getProjectTitle(projectId),
    pages: getFilteredPagesForProject(projectId),
    openSubtaskCountByPage: getOpenSubtaskCountByPage(projectId)
  }))
})

const totalFilteredPagesAcrossProjects = computed(() => {
  return openedProjectsForSidebar.value.reduce((count, project) => count + project.pages.length, 0)
})

const openedProjectById = computed(() => {
  return Object.fromEntries(openedProjectsForSidebar.value.map(project => [project.id, project]))
})

const isPageListFilteringActive = computed(() => {
  return pageNameFilter.value.trim().length > 0
    || hasBackendFilters.value
})

const prefetchScopeSignature = computed(() => {
  const mode = isPageListFilteringActive.value ? 'filtered' : 'all'
  const scopes = sessionStore.openedProjectIds.map((projectId) => {
    const visiblePageIds = openedProjectById.value[projectId]?.pages.map(page => page.id) ?? []
    return `${projectId}:${visiblePageIds.join(',')}`
  })
  return `${mode}|${scopes.join('|')}`
})

let previousPrefetchScopeProjectIds: string[] = []

function syncAdjacentPrefetchScopes() {
  const openedProjectIds = [...sessionStore.openedProjectIds]
  const openedProjectIdSet = new Set(openedProjectIds)

  for (const previousProjectId of previousPrefetchScopeProjectIds) {
    if (!openedProjectIdSet.has(previousProjectId)) {
      editorStore.setAdjacentPrefetchPageScope(previousProjectId, null)
    }
  }

  if (!isPageListFilteringActive.value) {
    for (const projectId of openedProjectIds) {
      editorStore.setAdjacentPrefetchPageScope(projectId, null)
    }
    previousPrefetchScopeProjectIds = openedProjectIds
    return
  }

  for (const projectId of openedProjectIds) {
    const visiblePageIds = openedProjectById.value[projectId]?.pages.map(page => page.id) ?? []
    editorStore.setAdjacentPrefetchPageScope(projectId, visiblePageIds)
  }

  previousPrefetchScopeProjectIds = openedProjectIds
}

watch(prefetchScopeSignature, () => {
  syncAdjacentPrefetchScopes()
}, { immediate: true })

const projectAccordionItems = computed(() => {
  return openedProjectsForSidebar.value.map((project) => {
    const unsavedCount = Object.values(editorStore.canvases)
      .filter(canvas => canvas.projectId === project.id && canvas.hasUnsavedChanges)
      .length

    return {
      label: unsavedCount > 0
        ? `${project.name} (${project.pages.length}) *`
        : `${project.name} (${project.pages.length})`,
      value: project.id,
      slot: `project-${project.id}`
    }
  })
})

const commanderForSidebar = computed<Commander | null>(() => {
  return activeControls.value?.commander ?? null
})

function handleApplyReadingOrder(readingOrder: ReadingOrder): void {
  const canvasId = activeCanvasId.value
  const commander = commanderForSidebar.value
  if (!canvasId || !commander || isActivePageLocked.value) return

  const session = getEditorSession(canvasId)
  if (!session) return

  commander.execute(
    new UpdateReadingOrderCommand({ readingOrder }),
    { canvasId, session }
  )
}

const activeDrawingMode = computed<DrawingMode>(() => {
  const controls = activeControls.value
  return controls?.drawingMode?.value ?? DRAWING_MODES.SELECT
})

const activeViewMode = computed<ViewMode>(() => {
  const controls = activeControls.value
  return controls?.viewMode?.value ?? VIEW_MODES.DEFAULT
})

const activeSelectedPolygonIndex = computed(() => activeControls.value?.selectedPolygonIndex?.value ?? -1)
const activeSelectedPolylineIndex = computed(() => activeControls.value?.selectedPolylineIndex?.value ?? -1)

if (import.meta.client) {
  useKeyboardShortcuts({
    canvasId: activeCanvasId,
    isDrawingMode: computed(() => activeDrawingMode.value !== DRAWING_MODES.SELECT),
    drawingMode: activeDrawingMode,
    viewMode: activeViewMode,
    selectedPolygonIds: computed(() => activeSelectedPolygonIds.value),
    selectedPolylineIds: computed(() => activeSelectedPolylineIds.value),
    polygons: activePolygons,
    polylines: activePolylines,
    selectedPolygonIndex: computed(() => activeSelectedPolygonIndex.value),
    selectedPolylineIndex: computed(() => activeSelectedPolylineIndex.value),
    callbacks: {
      handleUndo: () => {
        const controls = activeControls.value
        if (controls?.handleUndo) {
          controls.handleUndo()
          return
        }

        const canvasId = activeCanvasId.value
        if (!canvasId) return
        undoSessionCommand(canvasId)
      },
      handleRedo: () => {
        const controls = activeControls.value
        if (controls?.handleRedo) {
          controls.handleRedo()
          return
        }

        const canvasId = activeCanvasId.value
        if (!canvasId) return
        redoSessionCommand(canvasId)
      },
      setDrawingMode: (mode: DrawingMode) => {
        const controls = activeControls.value
        editorUiStore.setActionWandActive(false)
        if (mode !== DRAWING_MODES.SELECT && controls?.isCanvasEditable.value === false) return
        if (controls?.drawingMode) {
          controls.drawingMode.value = mode
        }
      },
      setViewMode: (mode: ViewMode) => {
        const controls = activeControls.value
        if (controls?.setViewMode) {
          controls.setViewMode(mode)
        } else if (controls?.viewMode) {
          controls.viewMode.value = mode
        }
      },
      selectPolygonByIndex: (index: number) => {
        const controls = activeControls.value
        if (controls?.selectedPolygonIndex) {
          controls.selectedPolygonIndex.value = index
          const polygon = controls.polygons?.[index]
          if (polygon && controls.selectedPolygonIds) {
            controls.selectedPolygonIds.value = [polygon.id]
          }
        }
      },
      selectPolylineByIndex: (index: number) => {
        const controls = activeControls.value
        if (controls?.selectedPolylineIndex) {
          controls.selectedPolylineIndex.value = index
          const polyline = controls.polylines?.[index]
          if (polyline && controls.selectedPolylineIds) {
            controls.selectedPolylineIds.value = [polyline.id]
          }
        }
      },
      clearSelection: () => {
        activeControls.value?.selectPolygonById?.(null)
        activeControls.value?.selectPolylineById?.(null)
        if (activeControls.value?.selectedPolygonIds) {
          activeControls.value.selectedPolygonIds.value = []
        }
        if (activeControls.value?.selectedPolylineIds) {
          activeControls.value.selectedPolylineIds.value = []
        }
      },
      selectAll: () => {
        activeControls.value?.selectAllInteractable?.()
      },
      zoomIn: () => {
      },
      zoomOut: () => {
      },
      fitToContent: () => {
      },
      resetView: () => {
        activeControls.value?.resetView?.()
      },
      centerOnSelection: () => {
      },
      addHoveredToReadingOrder: () => activeControls.value?.addHoveredElementToReadingOrder?.() ?? false,
      toggleLeftSidebar: () => {
        editorUiStore.toggleLeftCollapsed()
      },
      toggleRightSidebar: () => {
        editorUiStore.toggleRightCollapsed()
      },
      mergeSelected: handleMergeSelected,
      setRegionType: (type: 'region' | 'textline' | 'word' | 'glyph' | 'baseline' | PageFrameKind) => {
        const controls = activeControls.value
        if (!controls?.regionType) return
        controls.regionType.value = type
      },
      setCutMode: (mode: 'line' | 'polygon' | 'rectangle') => {
        const controls = activeControls.value
        if (!controls || !controls.isCanvasEditable.value) return
        editorUiStore.setActionWandActive(false)
        if (mode === 'line') controls.toggleCutLineMode?.()
        else if (mode === 'polygon') controls.toggleCutPolygonMode?.()
        else controls.toggleCutRectangleMode?.()
      },
      setUiMode: (mode: 'layout' | 'text') => {
        editorStore.setUiMode(mode)
      },
      setLayoutViewMode: (mode: ViewMode) => {
        editorStore.setUiMode('layout')
        const controls = activeControls.value
        if (controls?.setViewMode) {
          controls.setViewMode(mode)
        } else if (controls?.viewMode) {
          controls.viewMode.value = mode
          editorUiStore.setLastLayoutViewMode(mode)
        }
      },
      setTextViewMode: (mode) => {
        editorUiStore.setTextModeSubmode(mode)
        editorStore.setUiMode('text')
      },
      toggleVirtualKeyboard: () => {
        const current = editorUiStore.virtualKeyboardMode
        editorUiStore.setVirtualKeyboardMode(current === 'off' ? 'floating' : 'off')
      },
      saveDocument: handleSaveDocument,
      createGtFromRecognition: () => activeControls.value?.createGtFromRecognition?.() ?? false,
      reviewApprove: () => { void reviewActivePage('APPROVE') },
      reviewRequestChanges: () => { void reviewActivePage('REQUEST_CHANGES') },
      nextImage: () => navigateImage('next'),
      prevImage: () => navigateImage('prev'),
      toggleShortcutsHelp: () => editorUiStore.toggleShortcutsHelp(),
      closeActiveTab: () => { void closeCurrentTab() },
      closeActiveTabAndNextPage: () => { void closeCurrentTabAndOpenAdjacentPage('next') },
      closeActiveTabAndPrevPage: () => { void closeCurrentTabAndOpenAdjacentPage('prev') }
    }
  })
}

const loadedProjectMetadata = ref<Set<string>>(new Set())

async function ensureProjectPagesLoaded(projectId: string, pageId: string): Promise<boolean> {
  if (editorStore.getPage(pageId, projectId)) return true

  try {
    const projectPromise = selectedWorkspace.value
      ? $fetch<{ id: string, name: string }>(`/api/workspaces/${selectedWorkspace.value}/projects/${projectId}`).catch(() => null)
      : Promise.resolve(null)
    const [project, targetPage] = await Promise.all([
      projectPromise,
      $fetch<PageResponse>(`/api/projects/${projectId}/pages/${pageId}`).catch(() => null)
    ])
    if (!targetPage) return false

    const skeletonPages = createSkeletonPageData([targetPage], {
      projectId,
      projectName: project?.name
    })
    editorStore.setProjectPages(projectId, skeletonPages, { replaceProject: true })

    const variants = sessionStore.getSelectedVariantIdByPageId(projectId)
    for (const [pageId, variantId] of Object.entries(variants)) {
      editorStore.setSelectedVariantOverride(pageId, variantId ?? null, projectId)
    }

    return true
  } catch (error) {
    console.error(`Failed to load pages for project ${projectId}:`, error)
    return false
  }
}

async function ensureFullProjectPagesLoaded(projectId: string): Promise<boolean> {
  if (editorStore.getProjectPages(projectId).length > 0) return true

  try {
    const projectPromise = selectedWorkspace.value
      ? $fetch<{ id: string, name: string }>(`/api/workspaces/${selectedWorkspace.value}/projects/${projectId}`).catch(() => null)
      : Promise.resolve(null)
    const [project, allPagesResponse] = await Promise.all([
      projectPromise,
      $fetch<PageResponse[]>(`/api/projects/${projectId}/pages`)
    ])

    const skeletonPages = createSkeletonPageData(allPagesResponse, {
      projectId,
      projectName: project?.name
    })
    editorStore.setProjectPages(projectId, skeletonPages, { replaceProject: true })

    const variants = sessionStore.getSelectedVariantIdByPageId(projectId)
    for (const [pageId, variantId] of Object.entries(variants)) {
      editorStore.setSelectedVariantOverride(pageId, variantId ?? null, projectId)
    }

    return true
  } catch (error) {
    console.error(`Failed to load full project pages for project ${projectId}:`, error)
    return false
  }
}

const loadProjectLabelSet = async (projectId?: string | null, force = false) => {
  if (!projectId || !selectedWorkspace.value) {
    editorStore.setLabelSet(createPageXmlLabelSet())
    editorStore.clearProjectCodec()
    editorStore.clearProjectDictionary()
    editorStore.clearProjectVirtualKeyboard()
    editorStore.setProjectToolkitSettings({})
    return
  }
  if (!force && loadedProjectMetadata.value.has(projectId)) {
    return
  }

  try {
    const project = await $fetch<{
      labelSetId?: string | null
      codecId?: string | null
      dictionaryId?: string | null
      tagSetId?: string | null
      normalizationProfileId?: string | null
      validationRulesetId?: string | null
      virtualKeyboardId?: string | null
      allowCodecOverride?: boolean
      allowDictionaryOverride?: boolean
      allowVirtualKeyboardOverride?: boolean
      allowLabelSetOverride?: boolean
      allowTagSetOverride?: boolean
      allowNormalizationProfileOverride?: boolean
      allowValidationRulesetOverride?: boolean
      defaultGtIndex?: number | null
      defaultRecognitionIndices?: number[] | null
      capabilities?: ProjectData['capabilities']
      locked?: boolean
      reviewRequired?: boolean
    }>(`/api/workspaces/${selectedWorkspace.value}/projects/${projectId}`)
    projectWorkflowAccessById.value[projectId] = {
      canChange: project.capabilities?.canChangePageState === true && !project.locked,
      canReview: project.capabilities?.canReviewPages === true,
      reviewRequired: project.reviewRequired === true
    }
    editorStore.setProjectToolkitSettings({
      codecId: project.codecId ?? null,
      labelSetId: project.labelSetId ?? null,
      dictionaryId: project.dictionaryId ?? null,
      tagSetId: project.tagSetId ?? null,
      normalizationProfileId: project.normalizationProfileId ?? null,
      validationRulesetId: project.validationRulesetId ?? null,
      virtualKeyboardId: project.virtualKeyboardId ?? null,
      allowCodecOverride: project.allowCodecOverride !== false,
      allowDictionaryOverride: project.allowDictionaryOverride !== false,
      allowVirtualKeyboardOverride: project.allowVirtualKeyboardOverride !== false,
      allowLabelSetOverride: project.allowLabelSetOverride !== false,
      allowTagSetOverride: project.allowTagSetOverride !== false,
      allowNormalizationProfileOverride: project.allowNormalizationProfileOverride !== false,
      allowValidationRulesetOverride: project.allowValidationRulesetOverride !== false
    }, projectId)
    if (project.labelSetId) {
      const labelSet = await $fetch<ApiLabelSet>(`/api/workspaces/${selectedWorkspace.value}/label-sets/${project.labelSetId}`)
      editorStore.setLabelSetFromApi(labelSet, projectId)
    } else {
      editorStore.setLabelSet(createPageXmlLabelSet(), projectId)
    }

    if (project.codecId) {
      try {
        const codec = await $fetch<{ id: string, codec: string[] }>(`/api/workspaces/${selectedWorkspace.value}/codecs/${project.codecId}`)
        editorStore.setProjectCodec(codec.id, codec.codec ?? [], projectId)
      } catch {
        editorStore.clearProjectCodec(projectId)
      }
    } else {
      editorStore.clearProjectCodec(projectId)
    }

    if (project.dictionaryId) {
      try {
        const dictionary = await $fetch<Dictionary>(`/api/workspaces/${selectedWorkspace.value}/dictionaries/${project.dictionaryId}`)
        editorStore.setProjectDictionary({
          id: dictionary.id,
          forms: [],
          caseSensitive: dictionary.caseSensitive,
          unicodeNormalization: dictionary.unicodeNormalization,
          canEdit: Boolean(dictionary.capabilities?.canEdit),
          locked: Boolean(dictionary.locked)
        }, projectId)
      } catch {
        editorStore.clearProjectDictionary(projectId)
      }
    } else {
      editorStore.clearProjectDictionary(projectId)
    }

    editorStore.setProjectVirtualKeyboard(project.virtualKeyboardId ?? null, projectId)

    editorStore.setProjectTextIndexDefaults({
      gtIndex: normalizeGtTextIndex(project.defaultGtIndex ?? 0),
      recognitionIndices: Array.isArray(project.defaultRecognitionIndices) ? project.defaultRecognitionIndices : [1]
    }, projectId)

    loadedProjectMetadata.value = new Set([...loadedProjectMetadata.value, projectId])
  } catch {
    editorStore.setLabelSet(createPageXmlLabelSet(), projectId)
    editorStore.clearProjectCodec(projectId)
    editorStore.clearProjectDictionary(projectId)
    editorStore.clearProjectTextIndexDefaults(projectId)
  }
}

async function restorePersistedProject(projectId: string) {
  const project = selectedWorkspace.value
    ? await $fetch<{ id: string, name: string }>(`/api/workspaces/${selectedWorkspace.value}/projects/${projectId}`).catch(() => null)
    : null

  const allPagesResponse = await $fetch<PageResponse[]>(`/api/projects/${projectId}/pages`)

  const skeletonPages = createSkeletonPageData(allPagesResponse, {
    projectId,
    projectName: project?.name
  })
  editorStore.setProjectPages(projectId, skeletonPages, { replaceProject: true })

  const variants = sessionStore.getSelectedVariantIdByPageId(projectId)
  for (const [pageId, variantId] of Object.entries(variants)) {
    editorStore.setSelectedVariantOverride(pageId, variantId ?? null, projectId)
  }
}

type PageOpenResult = 'opened' | 'cancelled' | 'unavailable'

const pageOpenQueuesByProjectId = new Map<string, Promise<PageOpenResult>>()
let pageFocusModeTransitionPromise: Promise<void> | null = null
let completePageFocusModeTransition: (() => void) | null = null

function beginPageFocusModeTransition() {
  pageFocusModeTransitionPromise = new Promise<void>((resolve) => {
    completePageFocusModeTransition = resolve
  })
}

function endPageFocusModeTransition() {
  completePageFocusModeTransition?.()
  completePageFocusModeTransition = null
  pageFocusModeTransitionPromise = null
}

function getOpenPageIdsForProject(projectId: string): string[] {
  const pageIds = new Set(sessionStore.getOpenedPageIds(projectId))
  for (const canvas of Object.values(editorStore.canvases)) {
    if (canvas.projectId === projectId && canvas.pageId && !canvas.comparison) {
      pageIds.add(canvas.pageId)
    }
  }
  return [...pageIds]
}

async function closePageForFocusReplacement(projectId: string, pageId: string): Promise<boolean> {
  const canvasId = getCanvasId(projectId, pageId)
  const panelId = getPagePanelId(projectId, pageId)
  const panel = projectDockviewRegistry.get(projectId)?.getPanel(panelId)

  if (panel) {
    panel.api.close()
    return waitForCondition(() =>
      !projectDockviewRegistry.get(projectId)?.getPanel(panelId)
      && !editorStore.canvases[canvasId]
      && !sessionStore.getOpenedPageIds(projectId).includes(pageId)
    )
  }

  editorStore.unregisterCanvas(canvasId)
  sessionStore.removeOpenedPage(projectId, pageId)
  return true
}

async function performOpenEditorForPage(
  projectId: string,
  pageId: string,
  variantId?: string
): Promise<PageOpenResult> {
  let page = editorStore.getPage(pageId, projectId)
  if (!page) {
    const loaded = await ensureProjectPagesLoaded(projectId, pageId)
    if (!loaded) return 'unavailable'
    page = editorStore.getPage(pageId, projectId)
  }
  if (!page) return 'unavailable'

  const pageIdsToReplace = editorUiStore.pageFocusMode
    ? getOpenPageIdsForProject(projectId).filter(openPageId => openPageId !== pageId)
    : []

  if (pageIdsToReplace.length > 0) {
    projectTabCloseState.beginPageReplacement(projectId)
  }

  try {
    for (const openPageId of pageIdsToReplace) {
      const confirmed = await confirmPageCanClose(projectId, openPageId)
      if (!confirmed) return 'cancelled'
    }

    const canvasId = getCanvasId(projectId, pageId)
    const existingCanvas = editorStore.canvases[canvasId]
    const isAlreadyLoaded = existingCanvas?.pageId === pageId && existingCanvas?.projectId === projectId
    const requestedVariant = variantId
      ? page.imageVariants.find(variant => variant.id === variantId) ?? null
      : editorStore.getDisplayedVariantForPage(page)
    const previewSrc = editorStore.getPreviewUrlForPage(page)

    if (!existingCanvas) {
      editorStore.registerCanvas(canvasId, {
        projectId,
        pageId,
        imageVariantId: requestedVariant?.id ?? variantId ?? null,
        imageSrc: previewSrc,
        isLoadingAnnotations: true
      })
    } else if (variantId && existingCanvas.imageVariantId !== variantId) {
      editorStore.switchImageVariantForCanvas(canvasId, variantId)
    }

    sessionStore.addOpenedProject(projectId)
    sessionStore.addOpenedPage(projectId, pageId)

    const api = dockviewApi.value
    if (api) {
      ensureProjectPanelExists(api, projectId)
      await projectDockviewRegistry.waitFor(projectId)
      await nextTick()
      ensurePagePanelExists(projectId, pageId, { inactive: false })
    }

    void loadProjectLabelSet(projectId)

    // Activate the new tab before waiting for the full image and annotation payload.
    editorStore.setActiveCanvas(canvasId)
    sessionStore.setActiveProject(projectId)
    sessionStore.setActivePage(projectId, pageId)

    if (api) {
      api.getPanel(getProjectPanelId(projectId))?.api.setActive()
      await nextTick()
      projectDockviewRegistry.get(projectId)?.getPanel(getPagePanelId(projectId, pageId))?.api.setActive()
    }

    let loadedImageSrc: string | null = existingCanvas?.imageSrc ?? null
    if (!isAlreadyLoaded) {
      const pageLoadPromise = editorStore.loadPageIntoCanvas(
        canvasId,
        projectId,
        pageId,
        variantId,
        { awaitAnnotations: pageIdsToReplace.length > 0 }
      )

      if (pageIdsToReplace.length > 0) {
        const imagePrefetchPromise = requestedVariant
          ? imageLoader.prefetchImage(requestedVariant.id, requestedVariant.url)
          : Promise.resolve()
        const [resolvedImageSrc] = await Promise.all([pageLoadPromise, imagePrefetchPromise])
        loadedImageSrc = resolvedImageSrc
      } else {
        void pageLoadPromise
      }
    }

    const stagedPanel = projectDockviewRegistry.get(projectId)?.getPanel(getPagePanelId(projectId, pageId))
    const targetCanvasIsStaged = editorStore.canvases[canvasId]?.pageId === pageId
      && (!api || !!stagedPanel)

    if (pageIdsToReplace.length > 0 && (!loadedImageSrc || !targetCanvasIsStaged)) {
      if (stagedPanel) {
        stagedPanel.api.close()
        await waitForCondition(() =>
          !projectDockviewRegistry.get(projectId)?.getPanel(getPagePanelId(projectId, pageId))
          && !editorStore.canvases[canvasId]
          && !sessionStore.getOpenedPageIds(projectId).includes(pageId)
        )
      } else {
        editorStore.unregisterCanvas(canvasId)
        sessionStore.removeOpenedPage(projectId, pageId)
      }
      return loadedImageSrc ? 'cancelled' : 'unavailable'
    }

    editorStore.setActiveCanvas(canvasId)
    sessionStore.setActiveProject(projectId)
    sessionStore.setActivePage(projectId, pageId)

    if (api) {
      api.getPanel(getProjectPanelId(projectId))?.api.setActive()
      await nextTick()
      projectDockviewRegistry.get(projectId)?.getPanel(getPagePanelId(projectId, pageId))?.api.setActive()
    }

    for (const openPageId of pageIdsToReplace) {
      const closed = await closePageForFocusReplacement(projectId, openPageId)
      if (!closed) return 'cancelled'
    }

    return 'opened'
  } finally {
    if (pageIdsToReplace.length > 0) {
      projectTabCloseState.endPageReplacement(projectId)
    }
  }
}

function openEditorForPage(projectId: string, pageId: string, variantId?: string): Promise<PageOpenResult> {
  const previous = pageOpenQueuesByProjectId.get(projectId)
  const focusModeTransition = pageFocusModeTransitionPromise
  const queued = (async () => {
    if (previous) {
      await previous.catch(() => 'unavailable' as const)
    }
    if (focusModeTransition) {
      await focusModeTransition
    }
    return performOpenEditorForPage(projectId, pageId, variantId)
  })()

  pageOpenQueuesByProjectId.set(projectId, queued)
  void queued.then(
    () => {
      if (pageOpenQueuesByProjectId.get(projectId) === queued) {
        pageOpenQueuesByProjectId.delete(projectId)
      }
    },
    () => {
      if (pageOpenQueuesByProjectId.get(projectId) === queued) {
        pageOpenQueuesByProjectId.delete(projectId)
      }
    }
  )

  return queued
}

const { applyEditorDeepLinkFromQuery } = useEditorDeepLinks({
  route,
  router,
  ensureFullProjectPagesLoaded,
  openEditorForPage,
  getErrorMessage
})

function handleSelectPage(pageId: string, variantId?: string, projectId?: string) {
  collapsedImagePopoverDismissKey.value++
  const targetProjectId = projectId ?? currentProjectId.value
  if (!targetProjectId) return
  void openEditorForPage(targetProjectId, pageId, variantId)
}

function removeProjectFromLoadedState(projectId: string) {
  const canvasesToRemove = Object.entries(editorStore.canvases)
    .filter(([, canvas]) => canvas.projectId === projectId)
    .map(([canvasId]) => canvasId)

  for (const canvasId of canvasesToRemove) {
    editorStore.unregisterCanvas(canvasId)
  }

  sessionStore.removeOpenedProject(projectId)
  editorStore.removeProject(projectId)

  loadedProjectMetadata.value = new Set(
    [...loadedProjectMetadata.value].filter(id => id !== projectId)
  )
}

function clearProjectTabState(projectId: string) {
  const openedPageIds = [...sessionStore.getOpenedPageIds(projectId)]
  for (const pageId of openedPageIds) {
    sessionStore.removeOpenedPage(projectId, pageId)
  }

  const canvasesToRemove = Object.entries(editorStore.canvases)
    .filter(([, canvas]) => canvas.projectId === projectId)
    .map(([canvasId]) => canvasId)

  for (const canvasId of canvasesToRemove) {
    editorStore.unregisterCanvas(canvasId)
  }
}

function removePageFromLoadedState(projectId: string, pageId: string) {
  const nextPages = editorStore.getProjectPages(projectId).filter(page => page.id !== pageId)
  sessionStore.removeOpenedPage(projectId, pageId)

  if (nextPages.length === 0) {
    removeProjectFromLoadedState(projectId)
    return
  }

  editorStore.setProjectPages(projectId, nextPages, { replaceProject: true })
}

async function closePagesForFocusedWork(target: EditorQueuePage): Promise<boolean> {
  const pagesToClose = sessionStore.openedProjectIds.flatMap(projectId =>
    getOpenPageIdsForProject(projectId)
      .filter(pageId => projectId !== target.projectId || pageId !== target.pageId)
      .map(pageId => ({ projectId, pageId }))
  )

  for (const page of pagesToClose) {
    if (!(await confirmPageCanClose(page.projectId, page.pageId))) return false
  }
  for (const page of pagesToClose) {
    if (!(await closePageForFocusReplacement(page.projectId, page.pageId))) return false
  }
  for (const projectId of [...sessionStore.openedProjectIds]) {
    if (projectId !== target.projectId) removeProjectFromLoadedState(projectId)
  }
  return true
}

async function openFocusedQueuePage(page: EditorQueuePage): Promise<boolean> {
  if (page.blocked) return false
  const focusedWorkspaceId = sessionStore.focusedWork?.workspaceId
  if (!focusedWorkspaceId) return false
  if (selectedWorkspace.value !== focusedWorkspaceId) {
    workspaceStore.selectWorkspace(focusedWorkspaceId)
    await nextTick()
  }
  if (!(await closePagesForFocusedWork(page))) return false
  await loadProjectLabelSet(page.projectId)
  const result = await openEditorForPage(page.projectId, page.pageId)
  return result === 'opened'
}

const focusedWorkQueue = useFocusedWorkQueue({
  workspaceId: computed(() => sessionStore.focusedWork?.workspaceId ?? selectedWorkspace.value ?? null),
  currentPageId: activePageId,
  focusedWork: computed(() => sessionStore.focusedWork),
  openPage: openFocusedQueuePage,
  canLeaveCurrentPage: async () => {
    const projectId = currentProjectId.value
    const pageId = activePageId.value
    return projectId && pageId ? confirmPageCanClose(projectId, pageId) : true
  },
  closeCurrentPage: async () => {
    const projectId = currentProjectId.value
    const pageId = activePageId.value
    return projectId && pageId ? closePageForFocusReplacement(projectId, pageId) : true
  }
})
focusedWorkCompletionHandler = focusedWorkQueue.markCompleted

const focusedPreviousPageAvailable = computed(() => {
  const index = focusedWorkQueue.actionablePages.value.findIndex(page => page.pageId === activePageId.value)
  return index > 0
})
const focusedNextPageAvailable = computed(() => {
  const index = focusedWorkQueue.actionablePages.value.findIndex(page => page.pageId === activePageId.value)
  return index >= 0 && index < focusedWorkQueue.actionablePages.value.length - 1
})

async function exitFocusedWork() {
  const destination = isReviewSession.value ? '/tasks?view=review' : '/tasks'
  sessionStore.clearFocusedWork()
  await navigateTo(destination)
}

const isReviewSession = computed(() => sessionStore.focusedWork?.kind === 'review')

watch(focusedWorkQueue.queue, () => {
  if (!isReviewSession.value && currentProjectId.value) void fetchOpenSubtasks(currentProjectId.value)
})

async function reviewActivePage(action: 'APPROVE' | 'REQUEST_CHANGES') {
  const pageId = activePageId.value
  if (!isReviewSession.value || !pageId) return
  if (await runActiveWorkflowAction(action)) await focusedWorkQueue.markReviewed(pageId)
}

async function waitForCondition(condition: () => boolean, timeoutMs = 900, intervalMs = 30): Promise<boolean> {
  const start = Date.now()
  while (Date.now() - start < timeoutMs) {
    if (condition()) return true
    await new Promise(resolve => setTimeout(resolve, intervalMs))
  }
  return condition()
}

type PageFocusClosureTarget = {
  projectId: string
  pageId: string
  canvasId: string
}

function collectPageFocusClosureTargets(): PageFocusClosureTarget[] {
  const targets: PageFocusClosureTarget[] = []

  for (const projectId of sessionStore.openedProjectIds) {
    const openPageIds = getOpenPageIdsForProject(projectId)
    const activePageId = sessionStore.getActivePageId(projectId)
    const retainedPageId = activePageId && openPageIds.includes(activePageId)
      ? activePageId
      : openPageIds[0] ?? null

    for (const pageId of openPageIds) {
      if (pageId === retainedPageId) continue
      targets.push({
        projectId,
        pageId,
        canvasId: getCanvasId(projectId, pageId)
      })
    }
  }

  return targets
}

async function confirmPageFocusClosures(targets: PageFocusClosureTarget[]): Promise<boolean> {
  const dirtyTargets = targets.filter(target =>
    editorStore.canvases[target.canvasId]?.hasUnsavedChanges === true
  )
  if (dirtyTargets.length === 0) return true

  const pages = dirtyTargets.map(({ projectId, pageId }) => {
    const projectLabel = getProjectTitle(projectId)
    const pageLabel = editorStore.getPage(pageId, projectId)?.label ?? pageId
    return `${projectLabel} / ${pageLabel}`
  })

  const instance = unsavedProgressSlideover.open({
    title: 'Unsaved changes',
    message: 'Focus mode keeps one page open per session. What would you like to do with the other open pages?',
    confirmLabel: 'Save all and enable',
    discardLabel: 'Close anyway',
    cancelLabel: 'Cancel',
    confirmColor: 'primary',
    discardColor: 'warning',
    pages
  })
  const action = await instance.result

  if (action === 'save') {
    const results = await Promise.all(
      dirtyTargets.map(target => editorStore.saveAnnotations(target.canvasId))
    )
    if (!results.every(Boolean)) {
      toast.add({
        title: 'Save failed',
        description: 'Some pages could not be saved. Focus mode was not enabled.',
        color: 'error',
        icon: 'i-lucide-alert-circle'
      })
      return false
    }
    return true
  }

  return action === 'discard'
}

async function closePageFocusTarget(target: PageFocusClosureTarget): Promise<boolean> {
  const panelId = getPagePanelId(target.projectId, target.pageId)
  const panel = projectDockviewRegistry.get(target.projectId)?.getPanel(panelId)

  if (!panel) {
    editorStore.unregisterCanvas(target.canvasId)
    sessionStore.removeOpenedPage(target.projectId, target.pageId)
    return true
  }

  panel.api.close()
  return waitForCondition(() =>
    !projectDockviewRegistry.get(target.projectId)?.getPanel(panelId)
    && !editorStore.canvases[target.canvasId]
    && !sessionStore.getOpenedPageIds(target.projectId).includes(target.pageId)
  )
}

async function handlePageFocusModeRequest(enabled: boolean) {
  if (pageFocusModeBusy.value || editorUiStore.pageFocusMode === enabled) return

  if (!enabled) {
    editorUiStore.setPageFocusMode(false)
    return
  }

  pageFocusModeBusy.value = true
  beginPageFocusModeTransition()
  try {
    const pendingPageOpens = [...pageOpenQueuesByProjectId.values()]
    await Promise.allSettled(pendingPageOpens)

    const targets = collectPageFocusClosureTargets()
    const confirmed = await confirmPageFocusClosures(targets)
    if (!confirmed) return

    const closeResults = await Promise.all(targets.map(closePageFocusTarget))
    if (!closeResults.every(Boolean)) {
      toast.add({
        title: 'Could not enable Focus mode',
        description: 'Some page tabs could not be closed. Please try again.',
        color: 'error',
        icon: 'i-lucide-alert-circle'
      })
      return
    }

    editorUiStore.setPageFocusMode(true)
  } catch (error) {
    console.error('Failed to enable page Focus mode:', error)
    toast.add({
      title: 'Could not enable Focus mode',
      description: 'An unexpected error occurred while closing page tabs.',
      color: 'error',
      icon: 'i-lucide-alert-circle'
    })
  } finally {
    endPageFocusModeTransition()
    pageFocusModeBusy.value = false
  }
}

async function confirmAndUnloadProject(projectId: string) {
  const projectLabel = getProjectTitle(projectId)
  const instance = confirmSlideover.open({
    title: 'Unload Project?',
    message: `Unload "${projectLabel}" from the editor?`,
    confirmLabel: 'Unload Project',
    confirmColor: 'warning',
    confirmIcon: 'i-lucide-folder-x'
  })

  const confirmed = await instance.result
  if (!confirmed) return

  await handleUnloadProject(projectId)
}

async function handleUnloadProject(projectId: string) {
  const panelId = getProjectPanelId(projectId)
  const panel = dockviewApi.value?.getPanel(panelId)
  if (panel) {
    await handleCloseRequest({ panelApi: panel.api, projectId })
    const closed = await waitForCondition(() => !dockviewApi.value?.getPanel(panelId))
    if (!closed) return
  }

  if (
    sessionStore.openedProjectIds.includes(projectId)
    || editorStore.getProjectPages(projectId).length > 0
  ) {
    removeProjectFromLoadedState(projectId)
  }
}

async function handleUnloadPage(pageId: string, projectId?: string) {
  const targetProjectId = projectId ?? currentProjectId.value
  if (!targetProjectId) return

  const panelId = getPagePanelId(targetProjectId, pageId)
  const innerApi = projectDockviewRegistry.get(targetProjectId)
  const pagePanel = innerApi?.getPanel(panelId)
  if (pagePanel) {
    await handleCloseRequest({ panelApi: pagePanel.api, projectId: targetProjectId, pageId })
    const closed = await waitForCondition(() => !projectDockviewRegistry.get(targetProjectId)?.getPanel(panelId))
    if (!closed) return
  }

  if (editorStore.getPage(pageId, targetProjectId)) {
    removePageFromLoadedState(targetProjectId, pageId)
  }
}

function clamp(value: number, min: number, max: number) {
  return Math.min(max, Math.max(min, value))
}

function scheduleDockviewLayout() {
  if (rafLayoutId != null) return
  rafLayoutId = window.requestAnimationFrame(() => {
    rafLayoutId = null
    const api = dockviewApi.value
    if (!api) return
    api.layout(api.width, api.height)
  })
}

function onResizePointerMove(event: PointerEvent) {
  if (!resizingSide.value) return

  const delta = event.clientX - resizeStartX
  if (resizingSide.value === 'left') {
    editorUiStore.setLeftWidth(clamp(resizeStartWidth + delta, MIN_LEFT_WIDTH_PX, MAX_LEFT_WIDTH_PX))
  } else {
    editorUiStore.setRightWidth(clamp(resizeStartWidth - delta, MIN_RIGHT_WIDTH_PX, MAX_RIGHT_WIDTH_PX))
  }

  scheduleDockviewLayout()
}

function stopResize() {
  resizingSide.value = null
  window.removeEventListener('pointermove', onResizePointerMove)
  window.removeEventListener('pointerup', stopResize)
  document.body.style.cursor = ''
  document.body.style.userSelect = ''
  scheduleDockviewLayout()
}

function startResize(side: ResizeSide, event: PointerEvent) {
  resizingSide.value = side
  resizeStartX = event.clientX
  resizeStartWidth = side === 'left' ? editorUiStore.leftWidthPx : editorUiStore.rightWidthPx
  window.addEventListener('pointermove', onResizePointerMove)
  window.addEventListener('pointerup', stopResize)
  document.body.style.cursor = 'col-resize'
  document.body.style.userSelect = 'none'
}

onBeforeUnmount(() => {
  stopResize()
  if (rafLayoutId != null) {
    window.cancelAnimationFrame(rafLayoutId)
    rafLayoutId = null
  }

  if (shouldCleanupOnUnmount) {
    useEditorSessionStore().clearSession({ preserveTextViewSettings: true })
    editorStore.resetEditorState()
  }
})

const {
  isLoading,
  tryCreateInitialPanels
} = useEditorSessionRestore({
  route,
  selectedWorkspace,
  dockviewApi: dockviewApi as unknown as Ref<DockviewReadyEvent['api'] | null>,
  loadPreferences: () => editorUiStore.loadPreferences(),
  clearSession: () => sessionStore.clearSession({ preserveTextViewSettings: true }),
  resetEditorState: () => editorStore.resetEditorState(),
  shouldRestorePersistedSession: () => editorStore.allPages.length === 0,
  loadPersistedSession: () => sessionStore.loadPersistedSession(),
  isFocusedWorkActive: () => Boolean(sessionStore.focusedWork),
  loadFocusedWorkQueue: async () => { await focusedWorkQueue.refresh() },
  openFocusedWorkFirstPage: async () => { await focusedWorkQueue.openFirstPage() },
  isPageFocusModeEnabled: () => editorUiStore.pageFocusMode,
  normalizeSessionForPageFocusMode: () => sessionStore.retainSingleOpenedPagePerProject(),
  hasSession: () => sessionStore.hasSession(),
  workspaceId: computed(() => sessionStore.workspaceId),
  initWorkspaceSession: workspaceId => sessionStore.initWorkspaceSession(workspaceId),
  openedProjectIds: computed(() => [...sessionStore.openedProjectIds]),
  getOpenedPageIds: projectId => sessionStore.getOpenedPageIds(projectId),
  getSelectedVariantIdByPageId: projectId => sessionStore.getSelectedVariantIdByPageId(projectId),
  ensureProjectPanelExists,
  openEditorForPage,
  restorePersistedProject,
  loadProjectMetadata: projectId => loadProjectLabelSet(projectId),
  applyEditorDeepLink: async () => {
    await applyEditorDeepLinkFromQuery()
    await consumeEditorHandoff()
  },
  maybeAutoStartContextTour: async (path, context) => {
    await maybeAutoStartContextTour(path, {
      editorMode: context.editorMode === 'text' ? 'text' : 'layout'
    })
  },
  getEditorMode: () => editorStore.effectiveUiMode(editorStore.activeCanvasId)
})
</script>

<template>
  <AppSplashScreen v-if="isLoading" />
  <UDashboardSearch
    v-model:open="commandCenterOpen"
    v-model:search-term="commandCenterSearchTerm"
    :groups="commandCenterGroups"
    :loading="isCommandCenterLoading"
    shortcut=""
  />
  <div v-show="!isLoading" class="w-screen h-screen flex overflow-hidden bg-default text-default">
    <EditorLeftSidebar
      v-model:page-name-filter="pageNameFilter"
      v-model:filter-popover-open="editorFilterPopoverOpen"
      v-model:page-sort-mode="pageSortMode"
      :left-rail-width-px="64"
      :use-floating-collapsed="useFloatingCollapsedSidebars"
      :image-popover-dismiss-key="collapsedImagePopoverDismissKey"
      :logo-menu-items="logoMenuItems"
      :current-project-id="currentProjectId"
      :available-labels="availableLabelsForFilter"
      :available-tags="availableTags"
      :open-subtask-page-ids="openSubtaskPageIds"
      :has-advanced-filters="hasAdvancedFilters"
      :is-filtering="isFiltering"
      :total-filtered-pages-across-projects="totalFilteredPagesAcrossProjects"
      :global-variant-items="globalVariantItems"
      @open-command-center="openCommandCenter"
    >
      <template #default>
        <EditorProjectListShell
          v-model:project-accordion-panels="projectAccordionPanels"
          :projects="openedProjectsForSidebar"
          :project-accordion-items="projectAccordionItems"
          :page-name-filter="pageNameFilter"
          :only-with-open-subtasks="false"
          :has-backend-filters="false"
          :backend-filtered-page-ids-by-project-id="backendFilteredPageIdsByProjectId"
          :visible="true"
          :get-project-context-menu-items="getProjectContextMenuItems"
          @select-page="handleSelectPage"
          @unload-page="handleUnloadPage"
        />
      </template>

      <template #image-popover="{ visible }">
        <EditorProjectListShell
          v-model:project-accordion-panels="projectAccordionPanels"
          :projects="openedProjectsForSidebar"
          :project-accordion-items="projectAccordionItems"
          :page-name-filter="pageNameFilter"
          :only-with-open-subtasks="false"
          :has-backend-filters="false"
          :backend-filtered-page-ids-by-project-id="backendFilteredPageIdsByProjectId"
          :visible="visible"
          :get-project-context-menu-items="getProjectContextMenuItems"
          @select-page="handleSelectPage"
          @unload-page="handleUnloadPage"
        />
      </template>
    </EditorLeftSidebar>

    <div
      v-show="!editorUiStore.leftCollapsed"
      class="group h-full w-0 shrink-0 cursor-col-resize touch-none relative overflow-visible"
      @pointerdown="(e: PointerEvent) => startResize('left', e)"
    >
      <span class="absolute inset-y-0 left-1/2 w-2 -translate-x-1/2" />
      <span
        :class="[
          'pointer-events-none absolute inset-y-0 left-1/2 w-px -translate-x-1/2 transition-colors',
          resizingSide === 'left' ? 'bg-accented' : 'bg-transparent group-hover:bg-accented/70'
        ]"
      />
    </div>

    <main
      ref="editorWorkspaceAnchorRef"
      class="flex-1 min-w-0 min-h-0 overflow-hidden relative"
      :class="rootLayoutClass"
    >
      <EditorToolbar
        v-if="activeCanvasId && !activeCanvasIsComparison"
        :class="toolbarClass"
        :page-focus-mode-busy="pageFocusModeBusy"
        @merge="handleMergeSelected"
        @request-page-focus-mode="handlePageFocusModeRequest"
      />
      <DockviewVue
        :class="['min-h-0 min-w-0 h-full w-full', contentClass]"
        :theme="dockviewTheme"
        scrollbars="native"
        right-header-actions-component="EditorDockviewTabGroupMaximizeButton"
        default-tab-component="EditorDockviewProjectTab"
        @ready="onReady"
      />
      <EditorEntityStatusBar
        v-if="activeCanvasId"
        :class="statusBarClass"
        :hovered-entity="activeHoveredEntity"
        :selected-entity="activeSelectedEntity"
        :page-summary="activePageSummary"
        :collaborators="activeCollaborators"
        :editor="activeCanvasEditor"
        :pending-takeover="activePendingTakeover"
        :can-edit="activeCanvasCanEdit"
        :page-lock-reason="activePageLockReason"
        :can-force-unlock="canForceUnlockActivePage"
        :annotation-mode="activeAnnotationMode"
        @force-unlock="forceUnlockActivePage"
      >
        <template #page-metadata>
          <EditorTableProblems
            :canvas-id="activeCanvasId"
            :read-only="isActivePageLocked || !activeCanvasCanEdit || activeCanvasIsComparison"
          />
          <EditorPageTags
            v-if="activePageMetadata && selectedWorkspace"
            :key="`${activePageMetadata.projectId}:${activePageMetadata.id}`"
            :page="activePageMetadata"
            :workspace-id="selectedWorkspace"
            :tag-set-id="editorStore.projectToolkitSettings.tagSetId"
            :can-edit="canEditPageTags && !isActivePageLocked && !activeCanvasIsComparison"
            @saved="onPageTagsSaved"
          />
          <PageWorkflowStateDropdown
            v-if="activePageMetadata"
            :state="activeWorkflowState"
            :actions="activeWorkflowActions"
            :updating="activeWorkflowStateUpdating"
            side="top"
            @action="runActiveWorkflowAction"
          />
        </template>
      </EditorEntityStatusBar>

      <EditorReviewTracker
        v-if="isReviewSession"
        :pages="focusedWorkQueue.pages.value"
        :current-page-id="activePageId"
        :remaining-page-count="focusedWorkQueue.remainingPageCount.value"
        :blocked-page-count="focusedWorkQueue.blockedPageCount.value"
        :reviewed-page-count="focusedWorkQueue.completedTaskCount.value"
        :is-complete="focusedWorkQueue.isComplete.value"
        :can-go-previous="focusedPreviousPageAvailable"
        :can-go-next="focusedNextPageAvailable"
        :actions="activeWorkflowActions"
        :updating="activeWorkflowStateUpdating"
        @previous="focusedWorkQueue.openPreviousPage"
        @next="focusedWorkQueue.openNextPage"
        @select="openFocusedQueuePage"
        @exit="exitFocusedWork"
        @approve="reviewActivePage('APPROVE')"
        @request-changes="reviewActivePage('REQUEST_CHANGES')"
      />

      <EditorFocusedWorkTracker
        v-else-if="sessionStore.focusedWork"
        :pages="focusedWorkQueue.pages.value"
        :current-page-id="activePageId"
        :remaining-task-count="focusedWorkQueue.remainingTaskCount.value"
        :remaining-page-count="focusedWorkQueue.remainingPageCount.value"
        :blocked-page-count="focusedWorkQueue.blockedPageCount.value"
        :completed-task-count="focusedWorkQueue.completedTaskCount.value"
        :is-complete="focusedWorkQueue.isComplete.value"
        :can-go-previous="focusedPreviousPageAvailable"
        :can-go-next="focusedNextPageAvailable"
        :open-subtasks="activeOpenSubtasks"
        :completing-subtask-id="completingSubtaskId"
        :can-complete-active-page-subtasks="canCompleteActivePageSubtasks"
        :is-completing-open-subtasks="isCompletingOpenSubtasks"
        :is-saving-active-canvas="isSavingActiveCanvas"
        :can-edit-active-canvas="activeCanvasCanEdit"
        :is-active-page-locked="isActivePageLocked"
        :complete-label="completeActionLabel"
        @previous="focusedWorkQueue.openPreviousPage"
        @next="focusedWorkQueue.openNextPage"
        @select="openFocusedQueuePage"
        @exit="exitFocusedWork"
        @complete-subtask="completeSubtask"
        @save-and-continue="handleSaveAndCompleteOpenSubtasks"
      >
        <template v-if="showReviewFeedback" #feedback>
          <EditorReviewFeedback
            :project-id="currentProjectId!"
            :page-id="activePageId!"
            @history="openActivePageHistory"
          />
        </template>
      </EditorFocusedWorkTracker>

      <EditorMinimalTaskOverlay
        v-if="!sessionStore.focusedWork && activeCanvasId && !activeCanvasIsComparison && (activeOpenSubtasks.length > 0 || showReviewFeedback)"
        :open-subtasks="activeOpenSubtasks"
        :completing-subtask-id="completingSubtaskId"
        :can-complete-active-page-subtasks="canCompleteActivePageSubtasks"
        :is-completing-open-subtasks="isCompletingOpenSubtasks"
        :is-saving-active-canvas="isSavingActiveCanvas"
        :can-edit-active-canvas="activeCanvasCanEdit"
        :is-active-page-locked="isActivePageLocked"
        :complete-label="completeActionLabel"
        @complete-subtask="completeSubtask"
        @save-and-continue="handleSaveAndCompleteOpenSubtasks"
      >
        <template v-if="showReviewFeedback" #feedback>
          <EditorReviewFeedback
            :project-id="currentProjectId!"
            :page-id="activePageId!"
            @history="openActivePageHistory"
          />
        </template>
      </EditorMinimalTaskOverlay>

      <EditorEmpty v-if="!activeCanvasId && !sessionStore.focusedWork" class="absolute inset-0 z-10" />

      <EditorKeyboardShortcutsHelp
        v-model:open="editorUiStore.shortcutsHelpOpen"
      />
    </main>

    <div
      v-show="!editorUiStore.rightCollapsed && !activeCanvasIsComparison"
      class="group h-full w-0 shrink-0 cursor-col-resize touch-none relative overflow-visible"
      @pointerdown="(e: PointerEvent) => startResize('right', e)"
    >
      <span class="absolute inset-y-0 left-1/2 w-2 -translate-x-1/2" />
      <span
        :class="[
          'pointer-events-none absolute inset-y-0 left-1/2 w-px -translate-x-1/2 transition-colors',
          resizingSide === 'right' ? 'bg-accented' : 'bg-transparent group-hover:bg-accented/70'
        ]"
      />
    </div>

    <EditorRightSidebar
      v-if="!activeCanvasIsComparison"
      :right-rail-width-px="48"
      :use-floating-collapsed="useFloatingCollapsedSidebars"
      :is-saving-active-canvas="isSavingActiveCanvas"
      :can-edit-active-canvas="activeCanvasCanEdit"
      :can-open-active-canvas-xml-editor="canOpenActiveCanvasXmlEditor"
      :action-items="rightSidebarActionItems"
      @save="handleSaveDocument"
      @open-history="openVersionHistory"
      @open-xml-editor="openXmlEditor"
    >
      <EditorSidebarPolygon
        v-if="activeUiMode === 'layout'"
        v-model:accordion-panels="accordionPanels"
        :collapsed="editorUiStore.rightCollapsed"
        :page-id="activePageId ?? undefined"
        :polygons="activePolygonsForSidebar"
        :polylines="activePolylinesForSidebar"
        :selected-polygon-ids="activeSelectedPolygonIds"
        :selected-polyline-ids="activeSelectedPolylineIds"
        :selected-polygon-id="activeSelectedPolygonId ?? undefined"
        :selected-polyline-id="activeSelectedPolylineId ?? undefined"
        :hidden-polygon-ids="activeHiddenPolygonIds"
        :hidden-polyline-ids="activeHiddenPolylineIds"
        :commander="commanderForSidebar"
        :document="activeDocument"
        :page="activePage"
        :is-page-locked="isActivePageLocked"
        @apply-reading-order="handleApplyReadingOrder"
        @apply-metadata="handleApplyMetadataIfWritable"
        @select-polygon="(id, options) => activeControls?.selectPolygonById?.(id, options)"
        @select-polyline="(id, options) => activeControls?.selectPolylineById?.(id, options)"
        @hover-polygon="(id) => activeControls?.hoverPolygonById?.(id)"
        @hover-polyline="(id) => activeControls?.hoverPolylineById?.(id)"
        @unhover-polygon="() => { activeControls?.unhoverPolygon?.(); activeControls?.unhoverPolyline?.() }"
        @clear-selection="() => {
          activeControls?.selectPolygonById?.(null)
          activeControls?.selectPolylineById?.(null)
          if (activeControls?.selectedPolygonIds) activeControls.selectedPolygonIds.value = []
          if (activeControls?.selectedPolylineIds) activeControls.selectedPolylineIds.value = []
        }"
      />
      <EditorSidebarText
        v-else-if="activeUiMode === 'text'"
        :collapsed="editorUiStore.rightCollapsed"
        :canvas-id="activeCanvasId"
        :document="activeDocument"
        :page="activePage"
        :selected-element="textSidebarSelectedElement"
        :is-page-locked="isActivePageLocked"
        :can-check-codec="canCheckCodecForLoadedPages"
        @apply-metadata="handleApplyMetadataIfWritable"
        @check-codec="openCodecValidationForLoadedPages"
      />
    </EditorRightSidebar>
    <UiSharedTooltip />
  </div>
</template>
