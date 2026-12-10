<script setup lang="ts">
import ActionStartButton from '@/components/action/start-button.vue'
import ActionModalSkippedPages from '@/components/action/modal/skipped-pages.vue'
import { actionRunStatusLabel, actionRunStatusColor, canRetryActionRun, actionRunCountsLabel } from '@/utils/action-run-status'
import { extractApiErrorDetails } from '@/utils/api-error'
import { annotationLevelLabels, retainedImpactPages, reviewedActionConfiguration } from '@/utils/action-impact'
import { actionImageSelectionValues, actionInputLevelForTarget, compatibleActionImages, actionImageVariantOptions, selectableActionImages, defaultActionImageVariants } from '@/utils/action-input-requirements'
import {
  actionParameterChoices,
  actionParameterDefaultValue,
  allowedActionParameterValue,
  applyDiscoveredActionParameterDefaults,
  coerceActionParameterInput,
  hasAllowedActionParameterValue
} from '@/utils/action-parameter-values'
import { useBlockEditorCanvasInteractions } from '@/composables/editor/use-canvas-interaction-blocker'
import type { ImageType } from '@/types/image'
import type {
  ActionRunImpact,
  ActionRunConfiguration,
  ActionParameterDefinition,
  ActionRun,
  ActionRunDetail,
  StartActionRunResponse,
  ExecutableActionProcessorResponse,
  ClearActionRunsResponse,
  ActionTargetSelection,
  ActionTarget,
  ActionInputLevel,
  ActionImageVariantSelection,
  ActionParameterChoice,
  ActionParameterValuesResponse,
  ActionParameterValue
} from '@/types/action'

const { formatDateTime } = useLocalDateTimeFormatter()

useBlockEditorCanvasInteractions()

type ActionRunPageImageVariantSummary = {
  imageType?: ImageType | null
  id: string
  fileName: string
  variant?: string | null
}

type ActionRunPageSummary = {
  id: string
  name: string
  imageCount: number
  xmlFileCount: number
  imageVariants?: ActionRunPageImageVariantSummary[]
}

type ActionRunProjectSummary = {
  id: string
  name: string
  pages: ActionRunPageSummary[]
}

const props = defineProps<{
  workspaceId: string
  projectId?: string
  projectName?: string | null
  pageIds?: string[]
  pages?: ActionRunPageSummary[]
  projects?: ActionRunProjectSummary[]
  targetSelection?: ActionTargetSelection | null
  targetSummary?: string | null
}>()

const emit = defineEmits<{
  close: [changed: boolean]
}>()

const toast = useToast()
const overlay = useOverlay()
const actionRunsStore = useActionRunsStore()

const targetProjects = computed<ActionRunProjectSummary[]>(() => props.projects?.length
  ? props.projects
  : [{ id: props.projectId ?? '', name: props.projectName || props.projectId || '', pages: props.pages ?? [] }])
const project = computed(() => targetProjects.value[0]!)
const multiProject = computed(() => targetProjects.value.length > 1)
const allPages = computed(() => targetProjects.value.flatMap(item => item.pages))
const projectByPageId = computed(() => new Map(targetProjects.value.flatMap(item => item.pages.map(page => [page.id, item]))))
function pageLabel(pageId: string, name: string) {
  return multiProject.value ? `${projectByPageId.value.get(pageId)?.name ?? ''} / ${name}` : name
}

const processors = ref<ExecutableActionProcessorResponse[]>([])
const runs = ref<ActionRun[]>([])
const selectedProcessorId = ref('')
type RunActionView = 'choose' | 'configure' | 'history' | 'workflow'
const workflowBusy = ref(false)
const selectedWorkflowId = ref('')
const view = ref<RunActionView>('choose')
const historyReturnView = ref<'choose' | 'configure' | 'workflow'>('choose')
const viewHeader = ref<HTMLElement | null>(null)
const configurationSectionUi = {
  root: 'shadow-xs divide-default/60',
  header: 'px-4 py-3 sm:px-5',
  body: 'p-4 sm:p-5'
}
const parameterValues = reactive<Record<string, ActionParameterValue | '' | undefined>>({})
const discoveredParameterValues = ref<Record<string, ActionParameterChoice[]>>({})
const parameterDiscoveryLoading = ref(false)
const parameterDiscoveryError = ref<string | null>(null)
const parameterFieldErrors = reactive<Record<string, string>>({})
const editedParameterKeys = new Set<string>()
let parameterDiscoveryRequest = 0
const scope = ref<'all' | 'selection'>(props.targetSelection || (props.pageIds?.length ?? 0) > 0 ? 'selection' : 'all')
const actionSearch = ref('')
const selectedActionTags = ref<string[]>([])
const selectedActionTypes = ref<Array<'ACTION' | 'WORKFLOW'>>([])
const actionTypeOptions = [
  { label: 'Action', value: 'ACTION', icon: 'i-lucide-circle-play' },
  { label: 'Workflow', value: 'WORKFLOW', icon: 'i-lucide-workflow' }
]
const actionTablePage = ref(1)
const actionNameDescending = ref(false)
const actionTableColumns = [
  { id: 'name', header: 'Action', enableHiding: false, meta: { class: { th: 'w-44' } } },
  { id: 'description', header: 'Description', enableHiding: false },
  { id: 'tags', header: 'Tags', enableHiding: false, meta: { class: { th: 'w-36' } } },
  { id: 'type', header: 'Type', enableHiding: false, meta: { class: { th: 'w-28' } } },
  { id: 'actions', header: '', enableHiding: false, meta: { class: { th: 'w-12', td: 'w-12' } } }
]
const imageVariantMode = ref<'global' | 'perPage'>('global')
const perPageImagesOpen = ref(false)
const selectedImageVariants = ref<string[]>([])
const fallbackImage = ref(false)
const pageImageVariants = reactive<Record<string, string[]>>({})
const loading = ref(false)
const starting = ref(false)
const cancellingRunId = ref<string | null>(null)
const retryingRunId = ref<string | null>(null)
const clearingHistory = ref(false)
const changed = ref(false)
const expandedRunIds = ref<string[]>([])
const loadingRunDetailIds = ref<string[]>([])
const runDetails = ref<Record<string, ActionRunDetail>>({})
const historyType = ref('actions')
const runHistoryPage = ref(1)
const runHistoryItemsPerPage = ref(5)

type ProjectRunConfiguration = { project: ActionRunProjectSummary, configuration: ActionRunConfiguration }
type ProjectReview = ProjectRunConfiguration & { impact: ActionRunImpact }
type ReviewedSubmission = ({ runs: ProjectRunConfiguration[] } | { retryRunId: string, excludedPageIds: string[] }) & {
  skippedPages: ActionRunImpact['skippedPages']
}
const impact = ref<ActionRunImpact | null>(null)
const impactLoading = ref(false)
const impactError = ref<string | null>(null)
const impactErrorReasons = ref<string[]>([])
const reviewSearch = ref('')
const reviewPanel = ref<HTMLElement | null>(null)
const excludedPageIds = ref<string[]>([])
const projectReviews = ref<ProjectReview[]>([])
const reviewRetryRunId = ref<string | null>(null)
let impactGeneration = 0
const integrationReview = computed(() => selectedProcessor.value?.processor.kind === 'INTEGRATION')
const affectedPages = computed(() => impact.value?.pages.filter(page => integrationReview.value || page.affected) ?? [])
const visibleAffectedPages = computed(() => affectedPages.value.filter(page =>
  (page.name || page.pageId).toLocaleLowerCase().includes(reviewSearch.value.toLocaleLowerCase())
))
const includedImpactPages = computed(() => impact.value ? retainedImpactPages(impact.value, excludedPageIds.value) : [])
const unaffectedPageCount = computed(() => impact.value?.pages.filter(page => !page.affected).length ?? 0)
const includedProjectCount = computed(() => new Set(includedImpactPages.value.map(page => projectByPageId.value.get(page.pageId)?.id)).size)

function resetReview() {
  impactGeneration++
  impact.value = null
  impactError.value = null
  impactErrorReasons.value = []
  impactLoading.value = false
  excludedPageIds.value = []
  reviewSearch.value = ''
  projectReviews.value = []
  reviewRetryRunId.value = null
}

function setPageIncluded(pageId: string, included: boolean) {
  excludedPageIds.value = included
    ? excludedPageIds.value.filter(id => id !== pageId)
    : [...new Set([...excludedPageIds.value, pageId])]
}

const selectedPageIds = computed(() => props.targetSelection?.pages.map(page => page.pageId) ?? props.pageIds ?? [])
const targetType = computed<ActionTarget>(() => props.targetSelection?.type ?? 'PAGE')
const targetCompatibleProcessors = computed(() => processors.value.filter(item => item.processor.targets?.includes(targetType.value)))
const executableProcessors = computed(() => targetCompatibleProcessors.value.filter(item => item.executable))
const selectedProcessor = computed(() => executableProcessors.value.find(item => item.processor.id === selectedProcessorId.value) ?? null)
const actionTagOptions = computed(() => [...new Set(targetCompatibleProcessors.value.flatMap(item => item.processor.tags))]
  .sort((left, right) => left.localeCompare(right)))
const filteredActionProcessors = computed(() => {
  const needle = actionSearch.value.trim().toLocaleLowerCase()
  return targetCompatibleProcessors.value.filter(item =>
    (!needle || [item.processor.name, item.processor.description].some(value => value?.toLocaleLowerCase().includes(needle)))
    && (!selectedActionTags.value.length || selectedActionTags.value.some(tag => item.processor.tags.includes(tag)))
    && (!selectedActionTypes.value.length || selectedActionTypes.value.includes(item.processor.workflowId ? 'WORKFLOW' : 'ACTION'))
  ).toSorted((left, right) => (actionNameDescending.value ? -1 : 1) * left.processor.name.localeCompare(right.processor.name))
})
const { rows: visibleActionProcessors, infiniteScroll } = useTablePagination(filteredActionProcessors, actionTablePage, 10)
const hasActionFilters = computed(() => Boolean(actionSearch.value.trim() || selectedActionTags.value.length || selectedActionTypes.value.length))
const actionTableEmptyMessage = computed(() => {
  if (!processors.value.length) return multiProject.value ? 'No Action is assigned to every selected project.' : 'No Actions are assigned to this project or workspace.'
  if (!targetCompatibleProcessors.value.length) return 'No Actions support this target.'
  return 'No matching Actions. Adjust the current filters.'
})
function clearActionFilters() {
  actionSearch.value = ''
  selectedActionTags.value = []
  selectedActionTypes.value = []
}
// UTable makes rows focusable but only handles pointer selection.
function activateActionRow(event: KeyboardEvent) {
  if (!(event.target instanceof HTMLElement) || !event.target.matches('tr[role="button"]')) return
  event.preventDefault()
  event.target.click()
}
function selectAction(item: ExecutableActionProcessorResponse) {
  if (!item.executable || navigationBusy.value) return
  if (item.processor.workflowId) {
    selectedWorkflowId.value = item.processor.workflowId
    view.value = 'workflow'
    return
  }
  selectedProcessorId.value = item.processor.id
  view.value = 'configure'
}
watch([actionSearch, selectedActionTags, selectedActionTypes, actionNameDescending], () => {
  actionTablePage.value = 1
}, { deep: true })
watch(filteredActionProcessors, () => {
  actionTablePage.value = Math.min(actionTablePage.value, Math.max(1, Math.ceil(filteredActionProcessors.value.length / 10)))
})
const hasSelection = computed(() => selectedPageIds.value.length > 0)
const submittedPageIds = computed(() => {
  if (props.targetSelection) return props.targetSelection.pages.map(page => page.pageId)
  return scope.value === 'selection' ? selectedPageIds.value : []
})
const submittedTargetSelection = computed<ActionTargetSelection | null>(() => {
  if (props.targetSelection) return props.targetSelection
  if (scope.value === 'selection') {
    return {
      type: 'PAGE',
      pages: selectedPageIds.value.map(pageId => ({ pageId, regionIds: [], textLineIds: [] }))
    }
  }
  return null
})
const scopedPages = computed(() => {
  const pages = allPages.value
  if (scope.value === 'selection') {
    const selected = new Set(selectedPageIds.value)
    return pages.filter(page => selected.has(page.id))
  }
  return pages
})
function selectedInputLevel(type: 'images' | 'xml'): ActionInputLevel {
  const requirement = selectedProcessor.value?.processor.inputs?.[type]
  const legacyAccepted = type === 'images'
    ? selectedProcessor.value?.processor.acceptsImages
    : selectedProcessor.value?.processor.acceptsXml
  return actionInputLevelForTarget(requirement, targetType.value, legacyAccepted)
}

const selectedImageInputLevel = computed(() => selectedInputLevel('images'))
const selectedXmlInputLevel = computed(() => selectedInputLevel('xml'))
const selectedProcessorAcceptsImages = computed(() => selectedImageInputLevel.value !== 'NONE')
const multipleImages = computed(() => selectedProcessor.value?.processor?.inputs.images.multiple === true)
watch(multipleImages, (multiple) => {
  if (multiple) return
  selectedImageVariants.value = selectedImageVariants.value.slice(0, 1)
  for (const key of Object.keys(pageImageVariants)) {
    pageImageVariants[key] = pageImageVariants[key]?.slice(0, 1) ?? []
  }
}, { immediate: true })

const selectedProcessorRequiresImages = computed(() => selectedImageInputLevel.value === 'REQUIRED')
const selectedProcessorRequiresXml = computed(() => selectedXmlInputLevel.value === 'REQUIRED')
const compatibilityWarnings = computed(() => {
  if (!selectedProcessor.value || scopedPages.value.length === 0) return []

  const warnings: Array<{ input: 'images' | 'xml', title: string, description: string }> = []
  if (selectedProcessorAcceptsImages.value) {
    const missingImages = scopedPages.value.filter(page => compatibleImageCount(page) <= 0)
    if (missingImages.length > 0 && (selectedProcessorRequiresImages.value || (!automaticImages.value && imageVariantOptions.value.length > 0))) {
      warnings.push({
        input: 'images',
        title: `${missingImages.length} page${missingImages.length === 1 ? '' : 's'} ${missingImages.length === 1 ? 'has' : 'have'} no images${selectedProcessor.value?.processor.inputs?.images.imageTypes?.length ? ' of an accepted type' : ''}.`,
        description: selectedProcessorRequiresImages.value
          ? 'Those pages will be skipped because this Action requires image input.'
          : 'Those pages will be skipped because no image is available for the selected variant input.'
      })
    }
    if (pagesMissingSelectedVariant.value.length > 0) {
      warnings.push({
        input: 'images',
        title: fallbackImage.value
          ? `${pagesMissingSelectedVariant.value.length} page${pagesMissingSelectedVariant.value.length === 1 ? '' : 's'} will use a fallback image.`
          : `${pagesMissingSelectedVariant.value.length} page${pagesMissingSelectedVariant.value.length === 1 ? '' : 's'} will be skipped because none of the selected image variants are available.`,
        description: fallbackImage.value
          ? 'LAREX will use the first compatible image on those pages.'
          : 'Choose other variants or enable fallback to include those pages.'
      })
    }
  }
  if (selectedProcessorRequiresXml.value) {
    const missingXml = scopedPages.value.filter(page => page.xmlFileCount <= 0)
    if (missingXml.length > 0) {
      warnings.push({
        input: 'xml',
        title: `${missingXml.length} page${missingXml.length === 1 ? '' : 's'} ${missingXml.length === 1 ? 'has' : 'have'} no XML.`,
        description: 'Those pages will be skipped because this Action requires XML input.'
      })
    }
  }
  return warnings
})
const scopeSummary = computed(() => {
  if (multiProject.value) return `All pages in ${targetProjects.value.length} projects (${allPages.value.length})`
  return scope.value === 'selection' ? `${selectedPageIds.value.length} selected pages` : `All pages (${allPages.value.length})`
})
const targetSummary = computed(() => props.targetSelection
  ? props.targetSummary || `${targetType.value.replace('_', ' ').toLowerCase()} target`
  : scopeSummary.value)
const imageWarnings = computed(() => compatibilityWarnings.value.filter(warning => warning.input === 'images'))
const scopeWarnings = computed(() => compatibilityWarnings.value.filter(warning => warning.input === 'xml'))
const navigationBusy = computed(() => starting.value || impactLoading.value || workflowBusy.value)
const viewTitle = computed(() => impact.value ? 'Review affected pages' : view.value === 'history' ? 'Project run history' : view.value === 'workflow' ? 'Run workflow' : 'Run Action')
const viewDescription = computed(() => view.value === 'choose'
  ? `Choose an Action for ${targetSummary.value}.`
  : view.value === 'history' ? 'Previous Action and workflow runs for this project.' : view.value === 'workflow' ? 'Run a saved sequence of Actions.' : 'Configure this Action and start the run.')
const lockNote = computed(() => {
  if (selectedProcessor.value?.processor.lockMode === 'PROJECT') return multiProject.value ? 'Locks each project while its run is active.' : 'Locks the full project while running.'
  if (selectedProcessor.value?.processor.lockMode === 'PAGES') return 'Locks these pages while running.'
  return null
})
function changeAction() {
  if (navigationBusy.value) return
  resetReview()
  view.value = 'choose'
}
function openHistory() {
  if (navigationBusy.value || view.value === 'history') return
  historyReturnView.value = view.value
  historyType.value = view.value === 'workflow' ? 'workflows' : 'actions'
  resetReview()
  view.value = 'history'
}
function backFromHistory() {
  if (navigationBusy.value) return
  resetReview()
  view.value = historyReturnView.value
}
watch([view, () => Boolean(impact.value)], async () => {
  await nextTick()
  const heading = viewHeader.value?.querySelector('h2')
  heading?.setAttribute('tabindex', '-1')
  heading?.focus()
})
const automaticImages = ref(false)
// Page metadata only depends on the scope and Action, not on the current
// selections. Reuse it for validation, defaults, summaries, and visible rows.
const imageChoicesByPageId = computed(() => {
  const requirement = selectedProcessor.value?.processor.inputs?.images
  return new Map(scopedPages.value.map((page) => {
    const compatible = compatibleActionImages(page.imageVariants ?? [], requirement)
    const selectable = selectableActionImages(page.imageVariants ?? [], requirement, selectedProcessorRequiresImages.value)
    return [page.id, {
      compatible,
      selectable,
      options: actionImageVariantOptions(selectable, requirement?.preferredImageType),
      variants: new Set(compatible.map(image => image.variant?.trim()).filter((variant): variant is string => Boolean(variant)))
    }]
  }))
})
function compatiblePageImages(page: ActionRunPageSummary) {
  return imageChoicesByPageId.value.get(page.id)?.compatible ?? []
}
function selectablePageImages(page: ActionRunPageSummary) {
  return imageChoicesByPageId.value.get(page.id)?.selectable ?? []
}
function compatibleImageCount(page: ActionRunPageSummary) {
  return selectedProcessor.value?.processor.inputs?.images.imageTypes?.length
    ? compatiblePageImages(page).length
    : page.imageCount
}
const scopeItems = computed(() => [
  {
    label: `All pages (${allPages.value.length})`,
    description: 'Include every page in this project.',
    value: 'all'
  },
  {
    label: `Selected pages (${selectedPageIds.value.length})`,
    description: hasSelection.value ? 'Include only the current page selection.' : 'Select pages in the project first.',
    value: 'selection',
    disabled: !hasSelection.value
  }
])
const imageVariantOptions = computed(() => actionImageVariantOptions([...imageChoicesByPageId.value.values()].flatMap(choices => choices.selectable), selectedProcessor.value?.processor.inputs?.images.preferredImageType))
const perPageImageRows = computed(() => scopedPages.value.map(page => ({
  id: page.id,
  name: pageLabel(page.id, page.name),
  options: imageVariantOptionsForPage(page),
  hasCompatibleImages: compatiblePageImages(page).length > 0
})))
function pageImageVariantsDiffer(pageId: string) {
  if (imageVariantMode.value !== 'perPage') return false
  const variants = pageImageVariants[pageId] ?? []
  return variants.length !== selectedImageVariants.value.length
    || variants.some(variant => !selectedImageVariants.value.includes(variant))
}
const differingImageVariantPages = computed(() => imageVariantMode.value === 'global'
  ? []
  : scopedPages.value.filter(page => imageVariantOptionsForPage(page).length > 0 && pageImageVariantsDiffer(page.id)))
const imageVariantDescription = computed(() => {
  const count = differingImageVariantPages.value.length
  if (count === 1) return '1 page uses different variants from the global selection.'
  if (count > 1) return `${count} pages use different variants from the global selection.`
  return 'Applies to all pages where available. Choose variants per page to override it.'
})
const imageSelectionReady = computed(() => {
  if (automaticImages.value || !selectedProcessorRequiresImages.value || imageVariantOptions.value.length === 0) return true
  if (imageVariantMode.value === 'global') return selectedImageVariants.value.length > 0
  return scopedPages.value.every(page =>
    imageVariantOptionsForPage(page).length === 0 || (pageImageVariants[page.id]?.length ?? 0) > 0
  )
})
const pagesMissingSelectedVariant = computed(() => {
  if (automaticImages.value || !selectedProcessorAcceptsImages.value) return []
  return scopedPages.value.filter((page) => {
    if (compatibleImageCount(page) <= 0) return false
    const available = imageChoicesByPageId.value.get(page.id)?.variants
    const wanted = imageVariantMode.value === 'global' ? selectedImageVariants.value : pageImageVariants[page.id]
    return Boolean(wanted?.length) && !wanted?.some(variant => available?.has(variant))
  })
})
const submittedImageVariantSelection = computed<ActionImageVariantSelection | null>(() => {
  if (automaticImages.value || !selectedProcessorAcceptsImages.value || imageVariantOptions.value.length === 0) return null
  if (imageVariantMode.value === 'global') {
    if (!selectedImageVariants.value.length) return null
    return {
      mode: 'GLOBAL',
      variants: [...selectedImageVariants.value],
      fallbackImage: fallbackImage.value
    }
  }
  const pageVariantLists: Record<string, string[]> = {}
  for (const page of scopedPages.value) {
    const variant = pageImageVariants[page.id]
    if (variant?.length) {
      pageVariantLists[page.id] = [...variant]
    }
  }
  if (Object.keys(pageVariantLists).length === 0) return null
  return {
    mode: 'PER_PAGE',
    pageVariantLists,
    fallbackImage: fallbackImage.value
  }
})
const incompatibleScopedPages = computed(() => scopedPages.value.filter((page) => {
  if (selectedProcessorRequiresImages.value && compatibleImageCount(page) <= 0) return true
  if (selectedProcessorRequiresXml.value && page.xmlFileCount <= 0) return true
  if (automaticImages.value || !selectedProcessorAcceptsImages.value) return false

  const available = imageChoicesByPageId.value.get(page.id)?.variants
  const wanted = imageVariantMode.value === 'global' ? selectedImageVariants.value : pageImageVariants[page.id]
  if (!wanted?.length || wanted.some(variant => available?.has(variant))) return false
  return !fallbackImage.value || compatibleImageCount(page) <= 0
}))
const hasCompatiblePages = computed(() =>
  scopedPages.value.length === 0 || incompatibleScopedPages.value.length < scopedPages.value.length
)
const parameterEntries = computed(() => {
  const parameters = selectedProcessor.value?.processor.parameters ?? {}
  return Object.entries(parameters).map(([key, definition]) => ({ key, definition }))
})
const hasDynamicParameters = computed(() => parameterEntries.value.some(
  entry => Boolean(entry.definition.allowedValues?.provider)
))
const parameterValuesReady = computed(() =>
  !parameterDiscoveryLoading.value
  && !parameterDiscoveryError.value
  && parameterEntries.value.every(entry =>
    hasAllowedActionParameterValue(entry.definition, parameterValues[entry.key], discoveredParameterValues.value)
  )
)

const clearableHistoryRuns = computed(() => runs.value.filter(run => run.status === 'COMPLETED' || run.status === 'COMPLETED_WITH_ISSUES' || run.status === 'FAILED'))
const { rows: paginatedRuns, infiniteScroll: runHistoryInfiniteScroll } = useTablePagination(runs, runHistoryPage, runHistoryItemsPerPage)
const canStart = computed(() =>
  view.value === 'configure'
  && Boolean(selectedProcessor.value?.executable)
  && !starting.value
  && hasCompatiblePages.value
  && imageSelectionReady.value
  && parameterValuesReady.value
  && (props.targetSelection ? selectedPageIds.value.length > 0 : scope.value === 'all' || selectedPageIds.value.length > 0)
)

watch([
  // Watch the small configuration inputs, not the derived submission: rebuilding
  // every page's payload on each bulk assignment makes updates quadratic.
  selectedProcessorId, scope, parameterValues, selectedImageVariants,
  imageVariantMode, fallbackImage, automaticImages
], resetReview, { deep: true, flush: 'sync' })
watch([
  () => props.targetSelection, () => props.pageIds, targetProjects
], resetReview, { flush: 'sync' })

onMounted(async () => {
  await Promise.all([loadProcessors(), multiProject.value ? null : loadRuns()])
})

watch(() => actionRunsStore.runsArray, (trackedRuns) => {
  const projectRuns = trackedRuns.filter(run => run.projectId === project.value.id)
  if (projectRuns.length === 0 && runs.value.length > 0) return
  runs.value = projectRuns
  for (const run of projectRuns) {
    const detail = runDetails.value[run.id]
    if (detail) detail.run = run
  }
}, { deep: false })

watch(selectedProcessorId, () => {
  perPageImagesOpen.value = false
  const typed = Boolean(selectedProcessor.value?.processor.inputs?.images.imageTypes?.length)
  automaticImages.value = typed && (!selectedProcessorRequiresImages.value || !imageVariantOptions.value.length)
  if (typed && selectedProcessorRequiresImages.value) {
    selectedImageVariants.value = []
    Object.keys(pageImageVariants).forEach(key => Reflect.deleteProperty(pageImageVariants, key))
    const defaults = defaultActionImageVariants(scopedPages.value.map(selectablePageImages), multipleImages.value, selectedProcessor.value?.processor.inputs?.images.preferredImageType)
    imageVariantMode.value = defaults.length ? 'global' : 'perPage'
    selectedImageVariants.value = defaults
  }
  resetParameters()
  void refreshParameterValues()
  reconcileImageVariantSelection()
})

watch(executableProcessors, () => {
  reconcileSelectedProcessor()
})

watch([scopedPages, imageVariantOptions], () => {
  reconcileImageVariantSelection()
}, { immediate: true })

watch(() => runs.value.length, () => {
  const maxPage = Math.max(1, Math.ceil(runs.value.length / runHistoryItemsPerPage.value))
  if (runHistoryPage.value > maxPage) {
    runHistoryPage.value = maxPage
  }
})

function reconcileSelectedProcessor() {
  const stillExecutable = executableProcessors.value.some(item => item.processor.id === selectedProcessorId.value)
  if (!stillExecutable) {
    selectedProcessorId.value = executableProcessors.value[0]?.processor.id ?? ''
    if (view.value === 'configure') view.value = 'choose'
  }
  reconcileImageVariantSelection()
}

function reconcileImageVariantSelection() {
  const options = imageVariantOptions.value
  if (options.length === 0) {
    selectedImageVariants.value = []
    Object.keys(pageImageVariants).forEach(key => Reflect.deleteProperty(pageImageVariants, key))
    return
  }

  const retained = selectedImageVariants.value.filter(variant => options.some(item => item.value === variant))
  const defaults = multipleImages.value && selectedProcessor.value?.processor.inputs?.images.imageTypes?.length
    ? options.map(option => option.value)
    : [options[0]!.value]
  selectedImageVariants.value = retained.length ? retained : defaults

  const scopedPageIds = new Set(scopedPages.value.map(page => page.id))
  Object.keys(pageImageVariants).forEach((pageId) => {
    if (!scopedPageIds.has(pageId)) {
      Reflect.deleteProperty(pageImageVariants, pageId)
    }
  })

  for (const page of scopedPages.value) {
    const available = imageVariantOptionsForPage(page).map(option => option.value)
    if (available.length === 0) {
      Reflect.deleteProperty(pageImageVariants, page.id)
      continue
    }
    const current = (pageImageVariants[page.id] ?? []).filter(variant => available.includes(variant))
    const defaults = selectedImageVariants.value.filter(variant => available.includes(variant))
    const fallback = multipleImages.value && selectedProcessor.value?.processor.inputs?.images.imageTypes?.length ? available : [available[0]!]
    pageImageVariants[page.id] = current.length ? current : defaults.length ? defaults : fallback
  }
}

function imageVariantOptionsForPage(page: ActionRunPageSummary) {
  return imageChoicesByPageId.value.get(page.id)?.options ?? []
}

function selectGlobalImageVariants(value: unknown) {
  selectedImageVariants.value = actionImageSelectionValues(value, selectedImageVariants.value, selectedProcessorRequiresImages.value)
  resetPageImageVariantsToGlobal()
  imageVariantMode.value = perPageImagesOpen.value ? 'perPage' : 'global'
}

function resetPageImageVariantsToGlobal() {
  for (const page of scopedPages.value) {
    const available = imageVariantOptionsForPage(page).map(option => option.value)
    const matching = selectedImageVariants.value.filter(variant => available.includes(variant))
    if (matching.length || !selectedImageVariants.value.length) {
      pageImageVariants[page.id] = matching
    } else {
      const retained = (pageImageVariants[page.id] ?? []).filter(variant => available.includes(variant))
      pageImageVariants[page.id] = retained.length ? retained : available.slice(0, 1)
    }
  }
}

function setPerPageImagesOpen(open: boolean) {
  if (open && imageVariantMode.value === 'global') {
    resetPageImageVariantsToGlobal()
    imageVariantMode.value = 'perPage'
  }
  perPageImagesOpen.value = open
}

function selectPageImageVariants(pageId: string, value: unknown) {
  resetReview()
  pageImageVariants[pageId] = actionImageSelectionValues(value, pageImageVariants[pageId], selectedProcessorRequiresImages.value)
  imageVariantMode.value = 'perPage'
}

async function loadProcessors() {
  loading.value = true
  try {
    const lists = await Promise.all(targetProjects.value.map(item => $fetch<ExecutableActionProcessorResponse[]>(
      `/api/workspaces/${props.workspaceId}/actions/projects/${item.id}/processors`,
      { query: { target: targetType.value } }
    )))
    processors.value = multiProject.value ? sharedActionProcessors(lists) : lists[0] ?? []
    reconcileSelectedProcessor()
  } catch (error: unknown) {
    const message = error instanceof Error ? error.message : 'Could not load assigned Actions.'
    toast.add({ title: 'Failed to load Actions', description: message, color: 'error' })
  } finally {
    loading.value = false
  }
}

function sharedActionProcessors(lists: ExecutableActionProcessorResponse[][]) {
  const [first = [], ...rest] = lists
  return first.filter(item => !item.processor.workflowId).flatMap((item) => {
    const matches = rest.map(list => list.find(other => other.processor.id === item.processor.id))
    if (matches.some(match => !match)) return []
    const blocked = [item, ...matches].find(match => !match!.executable)
    return [{ ...item, executable: !blocked, blockedReason: blocked?.blockedReason ?? null }]
  })
}

async function loadRuns() {
  try {
    runs.value = await actionRunsStore.refreshProjectRuns(props.workspaceId, project.value.id, project.value.name)
    for (const run of runs.value) {
      const detail = runDetails.value[run.id]
      if (detail) {
        detail.run = run
      }
    }
  } catch {
    // Keep the current history visible if a polling request fails.
  }
}

async function clearRunHistory() {
  if (clearableHistoryRuns.value.length === 0 || clearingHistory.value) return
  clearingHistory.value = true
  try {
    const deletedRunIds = new Set(clearableHistoryRuns.value.map(run => run.id))
    const result = await $fetch<ClearActionRunsResponse>(
      `/api/workspaces/${props.workspaceId}/actions/projects/${project.value.id}/runs/history`,
      { method: 'DELETE' }
    )
    runs.value = runs.value.filter(run => !deletedRunIds.has(run.id))
    for (const runId of deletedRunIds) {
      actionRunsStore.removeRun(runId)
    }
    runDetails.value = Object.fromEntries(
      Object.entries(runDetails.value).filter(([runId]) => !deletedRunIds.has(runId))
    )
    expandedRunIds.value = expandedRunIds.value.filter(runId => !deletedRunIds.has(runId))
    await loadRuns()
    toast.add({
      title: 'Action history cleared',
      description: `${result.deletedCount} completed or failed run${result.deletedCount === 1 ? '' : 's'} removed.`,
      color: 'success',
      icon: 'i-lucide-trash-2'
    })
  } catch (error: unknown) {
    const message = error instanceof Error ? error.message : 'Could not clear completed and failed Action runs.'
    toast.add({ title: 'Clear failed', description: message, color: 'error' })
  } finally {
    clearingHistory.value = false
  }
}

function resetParameters() {
  editedParameterKeys.clear()
  Object.keys(parameterValues).forEach((key) => {
    Reflect.deleteProperty(parameterValues, key)
  })
  parameterEntries.value.forEach(({ key, definition }) => {
    parameterValues[key] = actionParameterDefaultValue(definition)
  })
  discoveredParameterValues.value = {}
  parameterDiscoveryError.value = null
  Object.keys(parameterFieldErrors).forEach(key => Reflect.deleteProperty(parameterFieldErrors, key))
}

function parameterInputValue(key: string): string {
  return String(parameterValues[key] ?? '')
}

function updateParameterInputValue(
  key: string,
  definition: ActionParameterDefinition,
  value: string | number | null | undefined
) {
  parameterValues[key] = coerceActionParameterInput(definition, value)
}

function updateBooleanParameterValue(key: string, value: boolean) {
  parameterValues[key] = value
}

function allowedChoices(definition: ActionParameterDefinition) {
  return actionParameterChoices(definition, discoveredParameterValues.value)
}

function updateAllowedParameterValue(
  key: string,
  definition: ActionParameterDefinition,
  value: unknown
) {
  const isScalar = (item: unknown) => typeof item === 'string' || typeof item === 'number' || typeof item === 'boolean'
  if (Array.isArray(value) ? !value.every(isScalar) : !isScalar(value)) return
  editedParameterKeys.add(key)
  parameterValues[key] = value as ActionParameterValue
  if (hasAllowedActionParameterValue(definition, value, discoveredParameterValues.value)) {
    Reflect.deleteProperty(parameterFieldErrors, key)
  }
}

async function refreshParameterValues() {
  const request = ++parameterDiscoveryRequest
  parameterDiscoveryError.value = null
  Object.keys(parameterFieldErrors).forEach(key => Reflect.deleteProperty(parameterFieldErrors, key))
  if (!selectedProcessor.value || !hasDynamicParameters.value) {
    discoveredParameterValues.value = {}
    parameterDiscoveryLoading.value = false
    return
  }
  parameterDiscoveryLoading.value = true
  try {
    const response = await $fetch<ActionParameterValuesResponse>(
      `/api/workspaces/${props.workspaceId}/actions/projects/${project.value.id}/processors/${selectedProcessor.value.processor.id}/parameter-values`
    )
    if (request !== parameterDiscoveryRequest) return
    discoveredParameterValues.value = response.values
    applyDiscoveredActionParameterDefaults(
      selectedProcessor.value.processor.parameters,
      parameterValues,
      discoveredParameterValues.value,
      key => !editedParameterKeys.has(key)
    )
    for (const entry of parameterEntries.value) {
      if (!entry.definition.allowedValues) continue
      const choices = allowedChoices(entry.definition)
      if (choices.length === 0) {
        parameterFieldErrors[entry.key] = 'No allowed values are currently available.'
      } else if (!hasAllowedActionParameterValue(
        entry.definition,
        parameterValues[entry.key],
        discoveredParameterValues.value
      )) {
        parameterValues[entry.key] = allowedActionParameterValue(
          entry.definition,
          parameterValues[entry.key],
          discoveredParameterValues.value
        )
        parameterFieldErrors[entry.key] = entry.definition.multiple
          ? 'Some selected values are no longer available.'
          : 'Select an allowed value.'
      }
    }
  } catch (error: unknown) {
    if (request !== parameterDiscoveryRequest) return
    parameterDiscoveryError.value = extractApiErrorDetails(
      error,
      'Could not discover allowed parameter values.'
    ).message
    discoveredParameterValues.value = {}
  } finally {
    if (request === parameterDiscoveryRequest) parameterDiscoveryLoading.value = false
  }
}

function concurrencyErrorDetails(error: unknown) {
  const details = extractApiErrorDetails(error, 'This Action has reached its concurrency limit.')
  const normalizedMessage = details.message.toLowerCase()
  const isConcurrencyError = details.code === 'ACTION_CONCURRENCY_LIMIT_REACHED'
    || (details.status === 409 && normalizedMessage.includes('concurrency limit'))
  return { details, isConcurrencyError }
}

function queuePositionText(run: Pick<ActionRun, 'queuePosition'>) {
  if (!run.queuePosition || run.queuePosition < 1) return null
  return `Queue position ${run.queuePosition}`
}

function runSummaryText(run: ActionRun) {
  const queueText = queuePositionText(run)
  if (queueText) {
    return `${run.pageIds.length} pages · ${queueText}`
  }
  return `${run.pageIds.length} pages · ${run.statusMessage || run.processorKey}`
}

function currentRunConfiguration(target: ActionRunProjectSummary): ActionRunConfiguration {
  const images = submittedImageVariantSelection.value
  const targetPageIds = new Set(target.pages.map(page => page.id))
  return JSON.parse(JSON.stringify({
    processorDefinitionId: selectedProcessor.value!.processor.id,
    pageIds: submittedPageIds.value,
    targetSelection: submittedTargetSelection.value,
    imageVariantSelection: multiProject.value && images?.pageVariantLists
      ? { ...images, pageVariantLists: Object.fromEntries(Object.entries(images.pageVariantLists).filter(([pageId]) => targetPageIds.has(pageId))) }
      : images,
    parameters: { ...parameterValues }
  }))
}

async function previewImpact(target: ActionRunProjectSummary, retryRunId: string | null, configuration?: ActionRunConfiguration) {
  try {
    return await $fetch<ActionRunImpact>(
      `/api/workspaces/${props.workspaceId}/actions/projects/${target.id}/runs${retryRunId ? `/${retryRunId}` : ''}/impact`,
      { method: 'POST', ...(configuration ? { body: configuration } : {}) }
    )
  } catch (error: unknown) {
    if (!multiProject.value) throw error
    throw new Error(`${target.name}: ${extractApiErrorDetails(error, 'Could not inspect its pages.').message}`, { cause: error })
  }
}

function mergedImpact(reviews: ProjectReview[]): ActionRunImpact {
  const labelled = <T extends { pageId: string, name: string }>(page: T) => ({ ...page, name: pageLabel(page.pageId, page.name) })
  return {
    target: reviews[0]?.impact.target ?? targetType.value,
    pages: reviews.flatMap(review => review.impact.pages.map(labelled)),
    skippedPages: reviews.flatMap(review => review.impact.skippedPages.map(labelled))
  }
}

async function reviewRun(retryRunId: string | null = null) {
  if (impactLoading.value || starting.value || (!retryRunId && !canStart.value)) return
  resetReview()
  reviewRetryRunId.value = retryRunId
  const generation = impactGeneration
  impactLoading.value = true
  try {
    const reviews = retryRunId
      ? []
      : await Promise.all(targetProjects.value.map(async (target) => {
          const configuration = currentRunConfiguration(target)
          return { project: target, configuration, impact: await previewImpact(target, null, configuration) }
        }))
    const preview = retryRunId ? await previewImpact(project.value, retryRunId) : mergedImpact(reviews)
    if (generation !== impactGeneration) return
    projectReviews.value = reviews
    if (!preview.pages.length) {
      impactErrorReasons.value = [...new Set(preview.skippedPages.map(page => page.reason))].slice(0, 3)
      impactError.value = impactErrorReasons.value.length
        ? 'No eligible pages remain for this Action.'
        : 'No pages satisfy this Action’s required inputs.'
      return
    }
    impact.value = preview
    if (!integrationReview.value && !preview.pages.some(page => page.affected)) {
      await confirmReviewedRun()
    } else {
      await nextTick()
      reviewPanel.value?.focus()
    }
  } catch (error: unknown) {
    if (generation === impactGeneration) {
      impactError.value = extractApiErrorDetails(error, 'Could not inspect the selected pages. Try again.').message
    }
  } finally {
    if (generation === impactGeneration) impactLoading.value = false
  }
}

async function confirmReviewedRun() {
  if (!impact.value || !includedImpactPages.value.length || starting.value) return
  const skippedPages = [...impact.value.skippedPages]
  const submission: ReviewedSubmission = reviewRetryRunId.value
    ? { retryRunId: reviewRetryRunId.value, excludedPageIds: [...excludedPageIds.value, ...skippedPages.map(page => page.pageId)], skippedPages }
    : {
        runs: projectReviews.value
          .filter(review => retainedImpactPages(review.impact, excludedPageIds.value).length > 0)
          .map(review => ({
            project: review.project,
            configuration: reviewedActionConfiguration(review.configuration, review.impact, excludedPageIds.value)
          })),
        skippedPages
      }
  await submitReviewedRun(submission)
}

function notifySkippedPages(skippedPages: ReviewedSubmission['skippedPages']) {
  if (!skippedPages.length) return
  toast.add({
    title: `${skippedPages.length} page${skippedPages.length === 1 ? '' : 's'} skipped`,
    orientation: 'horizontal',
    color: 'warning',
    icon: 'i-lucide-skip-forward',
    actions: [{
      label: 'View details',
      icon: 'i-lucide-info',
      color: 'neutral',
      variant: 'outline',
      onClick: () => overlay.create(ActionModalSkippedPages, { destroyOnClose: true }).open({ pages: skippedPages })
    }]
  })
}

async function submitReviewedRun(submission: ReviewedSubmission, enqueueIfBusy = false) {
  if (starting.value) return
  if ('runs' in submission && submission.runs.length > 1) {
    await submitProjectRuns(submission.runs, submission.skippedPages)
    return
  }
  starting.value = true
  const isRetry = 'retryRunId' in submission
  retryingRunId.value = isRetry ? submission.retryRunId : null
  const target = isRetry ? project.value : submission.runs[0]!.project
  try {
    const result = await $fetch<StartActionRunResponse>(
      `/api/workspaces/${props.workspaceId}/actions/projects/${target.id}/runs${isRetry ? `/${submission.retryRunId}/retry` : ''}`,
      {
        method: 'POST',
        ...(isRetry
          ? { query: { enqueueIfBusy }, body: { excludedPageIds: submission.excludedPageIds } }
          : { body: { ...submission.runs[0]!.configuration, enqueueIfBusy } })
      }
    )
    actionRunsStore.upsertRun(result.run, target.name)
    notifySkippedPages(submission.skippedPages)
    changed.value = true
    close()
  } catch (error: unknown) {
    const { details, isConcurrencyError } = concurrencyErrorDetails(error)
    if (details.code === 'ACTION_SCOPE_LOCKED' || details.status === 423) {
      impact.value = null
      impactError.value = details.message
      toast.add({ title: 'Action blocked by a lock', description: details.message, color: 'warning', icon: 'i-lucide-lock' })
      return
    }
    if (!enqueueIfBusy && isConcurrencyError) {
      toast.add({
        title: 'Action is already running', description: details.message, color: 'warning', icon: 'i-lucide-clock-3',
        actions: [
          { label: 'Schedule', color: 'warning', variant: 'solid', onClick: () => { void submitReviewedRun(submission, true) } },
          { label: 'Later', color: 'neutral', variant: 'outline', onClick: () => {} }
        ]
      })
      return
    }
    toast.add({ title: isRetry ? 'Retry failed' : 'Run failed', description: details.message, color: 'error' })
  } finally {
    starting.value = false
    retryingRunId.value = null
  }
}

async function submitProjectRuns(runsToStart: ProjectRunConfiguration[], skippedPages: ReviewedSubmission['skippedPages']) {
  starting.value = true
  const failures: string[] = []
  try {
    for (const { project: target, configuration } of runsToStart) {
      try {
        const result = await $fetch<StartActionRunResponse>(
          `/api/workspaces/${props.workspaceId}/actions/projects/${target.id}/runs`,
          { method: 'POST', body: { ...configuration, enqueueIfBusy: true } }
        )
        actionRunsStore.upsertRun(result.run, target.name)
        changed.value = true
      } catch (error: unknown) {
        failures.push(`${target.name}: ${extractApiErrorDetails(error, 'Could not start the Action.').message}`)
      }
    }
  } finally {
    starting.value = false
  }
  if (failures.length) {
    toast.add({
      title: `Action not started in ${failures.length} of ${runsToStart.length} projects`,
      description: failures.join('; '),
      color: failures.length < runsToStart.length ? 'warning' : 'error'
    })
  }
  if (failures.length === runsToStart.length) return
  notifySkippedPages(skippedPages)
  close()
}

async function startRun() {
  await reviewRun()
}

async function cancelRun(run: ActionRun) {
  cancellingRunId.value = run.id
  try {
    const updated = await $fetch<ActionRun>(
      `/api/workspaces/${props.workspaceId}/actions/projects/${project.value.id}/runs/${run.id}/cancel${run.status === 'CANCEL_REQUESTED' ? '?force=true' : ''}`,
      { method: 'POST' }
    )
    actionRunsStore.upsertRun(updated, project.value.name)
    changed.value = true
    await loadRuns()
    toast.add({ title: updated.status === 'CANCELLED' ? 'Action run cancelled' : 'Action cancellation requested', color: 'success' })
  } catch (error: unknown) {
    const message = error instanceof Error ? error.message : 'Could not cancel Action run.'
    toast.add({ title: 'Cancel failed', description: message, color: 'error' })
  } finally {
    cancellingRunId.value = null
  }
}

async function retryRun(run: ActionRun) {
  await reviewRun(run.id)
}

async function toggleRunExpanded(run: ActionRun) {
  expandedRunIds.value = expandedRunIds.value.includes(run.id)
    ? expandedRunIds.value.filter(id => id !== run.id)
    : [...expandedRunIds.value, run.id]
  if (expandedRunIds.value.includes(run.id) && !runDetails.value[run.id]) {
    await loadRunDetail(run.id)
  }
}

async function loadRunDetail(runId: string) {
  loadingRunDetailIds.value = [...loadingRunDetailIds.value, runId]
  try {
    const detail = await $fetch<ActionRunDetail>(
      `/api/workspaces/${props.workspaceId}/actions/projects/${project.value.id}/runs/${runId}`
    )
    runDetails.value = { ...runDetails.value, [runId]: detail }
  } catch (error: unknown) {
    const message = error instanceof Error ? error.message : 'Could not load Action run details.'
    toast.add({ title: 'Run detail failed', description: message, color: 'error' })
  } finally {
    loadingRunDetailIds.value = loadingRunDetailIds.value.filter(id => id !== runId)
  }
}

function statusColor(status: ActionRun['status']) {
  return actionRunStatusColor(status)
}

function isActiveRun(run: ActionRun) {
  return ['QUEUED', 'PENDING', 'DISPATCHING', 'RUNNING', 'IMPORTING_RESULTS', 'CANCEL_REQUESTED'].includes(run.status)
}

function canCancelRun(run: ActionRun) {
  return run.canCancel && isActiveRun(run)
}

function canRetryRun(run: ActionRun) {
  return canRetryActionRun(run)
}

function isRunExpanded(run: ActionRun) {
  return expandedRunIds.value.includes(run.id)
}

function isRunDetailLoading(run: ActionRun) {
  return loadingRunDetailIds.value.includes(run.id)
}

function formatDate(value: string | null) {
  if (!value) return 'Never'
  return formatDateTime(value, {
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit'
  })
}

function formatDuration(seconds: number | null | undefined) {
  if (seconds === null || seconds === undefined) return 'Running'
  if (seconds < 60) return `${seconds}s`
  const minutes = Math.floor(seconds / 60)
  const remainder = seconds % 60
  return `${minutes}m ${remainder}s`
}

function formatResultSummary(value: unknown) {
  if (value === null || value === undefined) return 'No result summary.'
  if (typeof value === 'string') return value
  return JSON.stringify(value, null, 2)
}

function formatRunLogs(detail: ActionRunDetail) {
  if (detail.logEvents?.length) {
    return detail.logEvents
      .map(event => `[${formatDate(event.created)}] ${event.level}: ${event.message}`)
      .join('\n')
  }
  return detail.logText || 'No logs recorded.'
}

function runDetailFor(run: ActionRun) {
  return runDetails.value[run.id] ?? null
}

function formatRunDetailCreated(run: ActionRun) {
  return formatDate(runDetailFor(run)?.run.created ?? null)
}

function formatRunDetailUpdated(run: ActionRun) {
  return formatDate(runDetailFor(run)?.run.updated ?? null)
}

function formatRunDetailDuration(run: ActionRun) {
  return formatDuration(runDetailFor(run)?.durationSeconds)
}

function formatRunDetailResultSummary(run: ActionRun) {
  return formatResultSummary(runDetailFor(run)?.resultSummary)
}

function formatRunDetailLogs(run: ActionRun) {
  const detail = runDetailFor(run)
  return detail ? formatRunLogs(detail) : 'No logs recorded.'
}

function workflowStarted() {
  changed.value = true
  emit('close', true)
}

function close() {
  if (workflowBusy.value) return
  resetReview()
  emit('close', changed.value)
}
</script>

<template>
  <UiResponsiveSlideover
    side="right"
    :header-accent="view !== 'history' || !!impact"
    :ui="{ content: 'max-w-none xl:max-w-6xl' }"
    :close="{ onClick: close }"
  >
    <template #header>
      <div ref="viewHeader" class="flex w-full min-w-0 flex-wrap items-start justify-between gap-3 pr-8 [&_h2]:outline-none">
        <UiSlideoverHeader
          class="basis-full pr-0 sm:basis-auto"
          :title="viewTitle"
          :description="impact ? 'Review pages before starting the Action.' : viewDescription"
          :icon="view === 'history' && !impact ? 'i-lucide-history' : 'i-lucide-play'"
        />
        <UButton
          v-if="!impact && view !== 'history' && !multiProject"
          color="neutral"
          variant="ghost"
          size="sm"
          class="ml-13 sm:ml-0"
          icon="i-lucide-history"
          :disabled="navigationBusy"
          @click="openHistory"
        >
          History
        </UButton>
      </div>
    </template>

    <template #body>
      <div
        v-if="impact"
        ref="reviewPanel"
        tabindex="-1"
        role="region"
        aria-label="Review affected pages"
        class="space-y-4"
      >
        <UAlert
          :color="integrationReview ? 'info' : 'warning'"
          variant="subtle"
          :icon="integrationReview ? 'i-lucide-plug' : 'i-lucide-triangle-alert'"
          :title="integrationReview ? 'Freeze inputs for external work' : 'Existing annotations may be replaced'"
          :description="integrationReview ? 'Selected saved files will be frozen when you start. Editing remains available. The Action returns status feedback.' : 'Review the pages below. Uncheck a page to remove it from this Action run. Listed levels describe potential replacement or deletion.'"
        />
        <p role="status" class="text-sm text-muted">
          {{ includedImpactPages.length }} included · {{ excludedPageIds.length }} excluded<span v-if="!integrationReview"> · {{ unaffectedPageCount }} unaffected pages included automatically</span>
        </p>
        <UInput
          v-model="reviewSearch"
          icon="i-lucide-search"
          placeholder="Find affected pages…"
          aria-label="Find affected pages"
          class="w-full"
        />
        <div class="flex flex-wrap gap-2">
          <UButton color="neutral" variant="outline" @click="excludedPageIds = affectedPages.map(page => page.pageId)">
            {{ integrationReview ? 'Exclude all pages' : 'Exclude all affected pages' }}
          </UButton>
          <UButton color="neutral" variant="outline" @click="excludedPageIds = []">
            {{ integrationReview ? 'Include all pages' : 'Include all affected pages' }}
          </UButton>
        </div>
        <ul class="divide-y divide-default rounded-sm border border-default">
          <li v-for="page in visibleAffectedPages" :key="page.pageId" class="space-y-2 p-3">
            <UCheckbox
              :model-value="!excludedPageIds.includes(page.pageId)"
              :label="page.name || page.pageId"
              :aria-label="`Include ${page.name || page.pageId} in Action processing`"
              @update:model-value="setPageIncluded(page.pageId, $event === true)"
            />
            <p v-if="page.warningPrecision === 'UNKNOWN'" class="pl-6 text-sm text-muted">
              Existing annotations may be replaced.
            </p>
            <div v-else class="flex flex-wrap gap-1 pl-6">
              <UBadge
                v-for="level in page.affectedLevels"
                :key="level"
                color="warning"
                variant="soft"
              >
                {{ annotationLevelLabels[level] }}
              </UBadge>
            </div>
          </li>
        </ul>
        <p v-if="!visibleAffectedPages.length" class="text-sm text-muted">
          {{ integrationReview ? 'No pages match your search.' : 'No affected pages match your search.' }}
        </p>
        <div v-if="impact.skippedPages.length" class="space-y-1 text-sm text-muted">
          <p>{{ impact.skippedPages.length }} pages will be skipped:</p>
          <p v-for="page in impact.skippedPages" :key="page.pageId">
            {{ page.name || page.pageId }}: <strong class="font-semibold">{{ page.reason }}</strong>
          </p>
        </div>
      </div>
      <div v-else class="space-y-6">
        <UAlert
          v-if="impactError"
          color="error"
          title="Page review failed"
        >
          <template #description>
            <p>{{ impactError }}</p>
            <ul v-if="impactErrorReasons.length" class="mt-2 list-disc space-y-1 pl-5">
              <li v-for="reason in impactErrorReasons" :key="reason">
                <strong class="font-semibold">{{ reason }}</strong>
              </li>
            </ul>
          </template>
          <template #actions>
            <UButton
              color="neutral"
              variant="outline"
              :loading="impactLoading"
              @click="reviewRun(reviewRetryRunId)"
            >
              Try again
            </UButton>
          </template>
        </UAlert>
        <template v-if="view === 'workflow'">
          <div class="flex w-full items-center justify-between gap-3">
            <UButton
              label="Back to Actions"
              icon="i-lucide-arrow-left"
              color="neutral"
              variant="ghost"
              :disabled="workflowBusy"
              @click="view = 'choose'"
            />
            <UPopover
              :content="{ align: 'end', side: 'bottom', sideOffset: 8 }"
              :ui="{ content: 'z-[70]' }"
            >
              <UButton
                icon="i-lucide-info"
                aria-label="How workflows run"
                color="neutral"
                variant="ghost"
              />
              <template #content>
                <div class="w-80 max-w-[calc(100vw-2rem)] space-y-2 p-4">
                  <p class="text-sm font-semibold text-highlighted">
                    Runs one step at a time
                  </p>
                  <p class="text-sm text-muted">
                    Each step starts after the previous step’s results have been imported. Workflows stop on failure, cancellation, or completion with issues. Page locks apply to each individual step.
                  </p>
                </div>
              </template>
            </UPopover>
          </div>
          <ActionWorkflowRunner
            :workspace-id="workspaceId"
            :project-id="project.id"
            :project-name="project.name"
            :page-ids="selectedPageIds"
            :processors="processors"
            :project-images="allPages.flatMap(page => page.imageVariants ?? [])"
            :initial-workflow-id="selectedWorkflowId"
            @busy="workflowBusy = $event"
            @started="workflowStarted"
          />
        </template>
        <template v-else-if="view === 'choose'">
          <div class="space-y-3">
            <div class="flex flex-wrap gap-2">
              <UInput
                v-model="actionSearch"
                icon="i-lucide-search"
                placeholder="Search name or description…"
                aria-label="Search Actions"
                class="w-full sm:flex-1"
              />
              <USelectMenu
                v-model="selectedActionTags"
                :items="actionTagOptions"
                multiple
                placeholder="Filter by tags"
                aria-label="Filter Actions by tags"
                class="w-full sm:w-48"
              />
              <USelectMenu
                v-model="selectedActionTypes"
                :items="actionTypeOptions"
                value-key="value"
                multiple
                placeholder="Filter by type"
                aria-label="Filter Actions by type"
                class="w-full sm:w-48"
              />
              <AppTableClearFiltersButton :active="hasActionFilters" @clear="clearActionFilters" />
            </div>
            <AppTable
              v-if="loading || filteredActionProcessors.length"
              table-id="run-action-processors"
              :columns="actionTableColumns"
              :data="visibleActionProcessors"
              :infinite-scroll="infiniteScroll"
              :loading="loading"
              :get-row-id="(item: ExecutableActionProcessorResponse) => item.processor.id"
              :ui="{ base: 'w-full min-w-[44rem] table-fixed border-separate border-spacing-0', td: 'border-b border-default whitespace-normal align-top' }"
              :meta="{ class: { tr: (row: { original: ExecutableActionProcessorResponse }) => row.original.executable ? 'cursor-pointer focus-visible:bg-accented/50' : 'cursor-not-allowed opacity-60' } }"
              @select="(_event: Event, row: { original: ExecutableActionProcessorResponse }) => selectAction(row.original)"
              @keydown.enter="activateActionRow"
              @keydown.space="activateActionRow"
            >
              <template #name-header>
                <UButton
                  color="neutral"
                  variant="ghost"
                  :icon="actionNameDescending ? 'i-lucide-arrow-down-a-z' : 'i-lucide-arrow-up-a-z'"
                  aria-label="Toggle Action name sort order"
                  @click="actionNameDescending = !actionNameDescending"
                >
                  Action
                </UButton>
              </template>
              <template #actions-cell="{ row }">
                <UButton
                  color="neutral"
                  variant="ghost"
                  size="xs"
                  icon="i-lucide-chevron-right"
                  :disabled="!row.original.executable || navigationBusy"
                  :aria-label="`Configure ${row.original.processor.name}`"
                  @click="selectAction(row.original)"
                />
              </template>
              <template #name-cell="{ row }">
                <p class="font-medium text-highlighted">
                  {{ row.original.processor.name }}
                </p>
                <p v-if="!row.original.executable" class="mt-1 text-xs text-muted">
                  {{ row.original.blockedReason || 'Unavailable' }}
                </p>
              </template>
              <template #description-cell="{ row }">
                <p class="text-muted">
                  {{ row.original.processor.description || 'No description provided.' }}
                </p>
              </template>
              <template #tags-cell="{ row }">
                <div v-if="row.original.processor.tags.length" class="flex flex-wrap gap-1">
                  <UBadge
                    v-for="tag in row.original.processor.tags"
                    :key="tag"
                    color="neutral"
                    variant="subtle"
                  >
                    {{ tag }}
                  </UBadge>
                </div>
                <span v-else>—</span>
              </template>
              <template #type-cell="{ row }">
                <UBadge
                  :color="row.original.processor.workflowId ? 'neutral' : 'info'"
                  :icon="row.original.processor.workflowId ? 'i-lucide-workflow' : 'i-lucide-circle-play'"
                  variant="subtle"
                >
                  {{ row.original.processor.workflowId ? 'Workflow' : 'Action' }}
                </UBadge>
              </template>
              <template #loading>
                <p role="status" class="py-6 text-left text-muted">
                  Loading Actions…
                </p>
              </template>
            </AppTable>
            <p v-else role="status" class="py-6 text-center text-sm text-muted">
              {{ actionTableEmptyMessage }}
            </p>
            <UPagination
              v-if="filteredActionProcessors.length > 10"
              v-model:page="actionTablePage"
              class="hidden sm:flex"
              :total="filteredActionProcessors.length"
              :items-per-page="10"
            />
            <UAlert
              v-if="!loading && targetCompatibleProcessors.length && !executableProcessors.length"
              color="warning"
              variant="subtle"
              icon="i-lucide-lock"
              title="No Actions are available for your role right now."
            />
          </div>
        </template>
        <template v-else-if="view === 'configure' && selectedProcessor">
          <UAlert
            v-if="selectedProcessor.processor.info?.trim()"
            color="info"
            variant="subtle"
            icon="i-lucide-info"
            :description="selectedProcessor.processor.info ?? undefined"
            :ui="{ description: 'whitespace-pre-wrap' }"
          />
          <UAlert
            v-if="integrationReview"
            icon="i-lucide-plug"
            color="info"
            title="Integration Action"
            description="Runs on frozen copies of saved files and returns status feedback. Editing remains available while it runs."
          />
          <div class="flex flex-col items-start justify-between gap-3 sm:flex-row">
            <div class="min-w-0 space-y-1">
              <p class="text-xs font-medium text-muted">
                Selected Action
              </p>
              <h3 class="text-lg font-semibold tracking-tight text-highlighted">
                {{ selectedProcessor.processor.name }}
              </h3>
              <p v-if="selectedProcessor.processor.description" class="text-sm text-muted">
                {{ selectedProcessor.processor.description }}
              </p>
            </div>
            <UButton
              color="neutral"
              variant="outline"
              icon="i-lucide-arrow-left"
              :disabled="navigationBusy"
              class="shrink-0"
              @click="changeAction"
            >
              Change Action
            </UButton>
          </div>
          <UiSlideoverSection
            :title="props.targetSelection ? 'Target' : 'Pages'"
            icon="i-lucide-files"
            variant="outline"
            :ui="configurationSectionUi"
          >
            <div class="space-y-3">
              <p v-if="props.targetSelection" class="text-sm">
                {{ targetSummary }}
              </p>
              <template v-else-if="multiProject">
                <p class="text-sm">
                  {{ targetSummary }}
                </p>
                <p class="text-sm text-muted">
                  Starts one run per project. Runs beyond the Action’s concurrency limit wait in the queue.
                </p>
              </template>
              <URadioGroup
                v-else
                v-model="scope"
                :items="scopeItems"
                variant="card"
                orientation="horizontal"
                :ui="{ fieldset: 'grid gap-2 sm:grid-cols-2' }"
                :disabled="navigationBusy"
                aria-label="Pages to include"
              />
              <UAlert
                v-for="warning in scopeWarnings"
                :key="warning.title"
                color="warning"
                variant="subtle"
                icon="i-lucide-triangle-alert"
                :title="warning.title"
                :description="warning.description"
              />
            </div>
          </UiSlideoverSection>
          <template v-if="selectedProcessorAcceptsImages">
            <UiSlideoverSection
              title="Images"
              icon="i-lucide-image"
              variant="outline"
              :ui="configurationSectionUi"
            >
              <div class="space-y-4">
                <p v-if="selectedProcessor?.processor.inputs?.images.imageTypes?.length" class="text-sm text-muted">
                  Accepted image types: {{ selectedProcessor.processor.inputs.images.imageTypes.join(', ').toLowerCase() }}
                </p>
                <USwitch
                  v-if="selectedProcessor?.processor.inputs?.images.imageTypes?.length"
                  v-model="automaticImages"
                  label="Select compatible images automatically"
                  :disabled="navigationBusy"
                />
                <p v-if="imageVariantOptions.length === 0" class="text-sm text-muted">
                  {{ selectedProcessor?.processor.inputs?.images.imageTypes?.length ? scopedPages.some(page => compatiblePageImages(page).length > 0) ? 'Compatible images will be selected during review; pending types will be checked.' : 'No images match the accepted types.' : 'Image inputs will be used as currently stored.' }}
                </p>
                <template v-else>
                  <UFormField
                    label="Image variants"
                    :required="selectedProcessorRequiresImages"
                    :description="imageVariantDescription"
                    :error="!imageSelectionReady && imageVariantMode === 'global' ? 'Select at least one image variant.' : undefined"
                  >
                    <USelectMenu
                      :model-value="multipleImages ? selectedImageVariants : selectedImageVariants[0]"
                      :multiple="multipleImages"
                      :items="imageVariantOptions"
                      value-key="value"
                      :placeholder="multipleImages ? 'Choose variants for all pages' : 'Choose a variant for all pages'"
                      :disabled="navigationBusy || automaticImages"
                      class="w-full"
                      @update:model-value="selectGlobalImageVariants"
                    />
                  </UFormField>
                  <USwitch v-model="fallbackImage" label="Use another compatible image if unavailable" :disabled="navigationBusy || automaticImages" />
                  <UCollapsible
                    v-if="!automaticImages"
                    :open="perPageImagesOpen"
                    :disabled="navigationBusy"
                    @update:open="setPerPageImagesOpen"
                  >
                    <UButton
                      color="primary"
                      variant="link"
                      :icon="perPageImagesOpen ? 'i-lucide-chevron-up' : 'i-lucide-chevron-down'"
                      class="px-0"
                    >
                      Choose variants per page
                    </UButton>
                    <template #content>
                      <ActionImageVariantPageList
                        v-if="perPageImagesOpen"
                        :rows="perPageImageRows"
                        :selected-variants="pageImageVariants"
                        :global-variants="selectedImageVariants"
                        :multiple="multipleImages"
                        :required="selectedProcessorRequiresImages"
                        :disabled="navigationBusy"
                        @select="selectPageImageVariants"
                      />
                    </template>
                  </UCollapsible>
                </template>
                <UAlert
                  v-for="warning in imageWarnings"
                  :key="warning.title"
                  color="warning"
                  variant="subtle"
                  icon="i-lucide-triangle-alert"
                  :title="warning.title"
                  :description="warning.description"
                />
              </div>
            </UiSlideoverSection>
          </template>
          <template v-if="parameterEntries.length">
            <UiSlideoverSection
              title="Parameters"
              icon="i-lucide-sliders-horizontal"
              variant="outline"
              :ui="configurationSectionUi"
            >
              <div class="space-y-3">
                <div v-if="hasDynamicParameters" class="flex justify-end">
                  <UButton
                    label="Refresh values"
                    icon="i-lucide-refresh-cw"
                    color="neutral"
                    variant="ghost"
                    size="sm"
                    :loading="parameterDiscoveryLoading"
                    :disabled="navigationBusy"
                    @click="refreshParameterValues"
                  />
                </div>
                <UAlert
                  v-if="parameterDiscoveryError"
                  color="error"
                  variant="subtle"
                  icon="i-lucide-triangle-alert"
                  title="Allowed values unavailable"
                  :description="parameterDiscoveryError"
                />

                <div class="grid gap-3">
                  <UFormField
                    v-for="entry in parameterEntries"
                    :key="entry.key"
                    :label="entry.key"
                    :description="entry.definition.description"
                    :required="entry.definition.required"
                    :error="parameterFieldErrors[entry.key]"
                  >
                    <USelectMenu
                      v-if="entry.definition.allowedValues"
                      :model-value="parameterValues[entry.key]"
                      :items="allowedChoices(entry.definition)"
                      value-key="value"
                      :multiple="Boolean(entry.definition.multiple)"
                      searchable
                      searchable-placeholder="Filter allowed values..."
                      :loading="parameterDiscoveryLoading && Boolean(entry.definition.allowedValues.provider)"
                      :disabled="navigationBusy || parameterDiscoveryLoading"
                      placeholder="Select an allowed value"
                      class="w-full"
                      @update:model-value="updateAllowedParameterValue(entry.key, entry.definition, $event)"
                    />
                    <USwitch
                      v-else-if="entry.definition.type === 'boolean'"
                      :model-value="Boolean(parameterValues[entry.key])"
                      :disabled="navigationBusy"
                      @update:model-value="updateBooleanParameterValue(entry.key, $event)"
                    />
                    <ActionParameterInput
                      v-else
                      :model-value="parameterInputValue(entry.key)"
                      :definition="entry.definition"
                      :disabled="navigationBusy"
                      @update:model-value="updateParameterInputValue(entry.key, entry.definition, $event)"
                    />
                  </UFormField>
                </div>
              </div>
            </UiSlideoverSection>
          </template>
        </template>
        <template v-else-if="view === 'history'">
          <UButton
            color="neutral"
            variant="link"
            icon="i-lucide-arrow-left"
            :disabled="navigationBusy"
            class="px-0"
            @click="backFromHistory"
          >
            Back
          </UButton>
          <UTabs
            v-model="historyType"
            :items="[{ label: 'Actions', value: 'actions' }, { label: 'Workflows', value: 'workflows' }]"
            :content="false"
            color="neutral"
          />
          <ActionWorkflowRunHistory
            v-if="historyType === 'workflows'"
            :workspace-id="workspaceId"
            :project-id="project.id"
            :project-name="project.name"
          />
          <div v-else class="space-y-3">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <p class="text-xs text-muted">
                {{ runs.length }} run{{ runs.length === 1 ? '' : 's' }}
              </p>
              <div class="flex items-center gap-2">
                <UButton
                  icon="i-lucide-trash-2"
                  color="neutral"
                  variant="ghost"
                  size="sm"
                  :disabled="clearableHistoryRuns.length === 0 || navigationBusy"
                  :loading="clearingHistory"
                  @click="clearRunHistory"
                >
                  Clear completed/failed
                </UButton>
                <UButton
                  icon="i-lucide-refresh-cw"
                  color="neutral"
                  variant="ghost"
                  size="sm"
                  @click="loadRuns"
                >
                  Refresh
                </UButton>
              </div>
            </div>

            <p v-if="runs.length === 0" class="text-sm text-muted">
              No Action runs for this project yet.
            </p>

            <div v-else class="divide-y divide-default">
              <div
                v-for="run in paginatedRuns"
                :key="run.id"
                class="space-y-2 py-3 first:pt-0 last:pb-0"
              >
                <div class="flex items-center justify-between gap-3">
                  <button type="button" class="min-w-0 text-left" @click="toggleRunExpanded(run)">
                    <p class="flex items-center gap-1 truncate text-sm font-medium">
                      <UIcon v-if="run.kind === 'INTEGRATION'" name="i-lucide-plug" aria-label="Integration" />
                      {{ run.processorName }}
                    </p>
                    <p class="truncate text-xs text-muted">
                      {{ runSummaryText(run) }}
                    </p>
                  </button>
                  <div class="flex items-center gap-2">
                    <UBadge size="sm" variant="soft" :color="statusColor(run.status)">
                      {{ actionRunStatusLabel(run.status) }}
                    </UBadge>
                    <UButton
                      v-if="canRetryRun(run)"
                      color="neutral"
                      variant="ghost"
                      icon="i-lucide-rotate-cw"
                      size="sm"
                      :loading="retryingRunId === run.id"
                      :disabled="navigationBusy"
                      aria-label="Retry Action run"
                      @click="retryRun(run)"
                    />
                    <UButton
                      v-if="canCancelRun(run)"
                      color="warning"
                      variant="ghost"
                      icon="i-lucide-ban"
                      size="sm"
                      :loading="cancellingRunId === run.id"
                      :disabled="navigationBusy"
                      :aria-label="run.status === 'CANCEL_REQUESTED' ? 'Force cancel Action run' : 'Cancel Action run'"
                      :title="run.status === 'CANCEL_REQUESTED' ? 'Force cancel Action run' : 'Cancel Action run'"
                      @click="cancelRun(run)"
                    />
                    <UButton
                      color="neutral"
                      variant="ghost"
                      :icon="isRunExpanded(run) ? 'i-lucide-chevron-up' : 'i-lucide-chevron-down'"
                      size="sm"
                      aria-label="Show Action run details"
                      @click="toggleRunExpanded(run)"
                    />
                  </div>
                </div>
                <p v-if="run.reportCounts" class="text-xs text-muted">
                  {{ actionRunCountsLabel(run.reportCounts) }}
                </p>
                <UProgress :model-value="run.progressPercent" />
                <p v-if="run.errorMessage" class="text-xs text-error">
                  {{ run.errorMessage }}
                </p>
                <div v-if="isRunExpanded(run)" class="space-y-3 border-t border-default pt-3">
                  <div v-if="isRunDetailLoading(run)" class="space-y-2">
                    <USkeleton class="h-5 w-1/2" />
                    <USkeleton class="h-24 w-full" />
                  </div>
                  <template v-else-if="runDetails[run.id]">
                    <dl class="grid grid-cols-[auto_minmax(0,1fr)] gap-x-3 gap-y-1 text-xs">
                      <dt class="text-muted">
                        Created
                      </dt>
                      <dd>
                        {{ formatRunDetailCreated(run) }}
                      </dd>
                      <dt class="text-muted">
                        Updated
                      </dt>
                      <dd>
                        {{ formatRunDetailUpdated(run) }}
                      </dd>
                      <dt class="text-muted">
                        Duration
                      </dt>
                      <dd>
                        {{ formatRunDetailDuration(run) }}
                      </dd>
                    </dl>
                    <ActionRunReport v-if="runDetails[run.id]?.runReport" :report="runDetails[run.id]!.runReport!" :run-id="run.id" />
                    <div>
                      <p class="mb-1 text-xs font-medium text-muted">
                        Result Summary
                      </p>
                      <pre class="max-h-40 overflow-auto rounded-sm bg-elevated p-2 text-xs">{{ formatRunDetailResultSummary(run) }}</pre>
                    </div>
                    <div>
                      <p class="mb-1 text-xs font-medium text-muted">
                        Logs
                      </p>
                      <pre class="max-h-56 overflow-auto rounded-sm bg-elevated p-2 text-xs">{{ formatRunDetailLogs(run) }}</pre>
                    </div>
                  </template>
                </div>
              </div>
            </div>

            <AppTableLoadMore :state="runHistoryInfiniteScroll" />
            <div v-if="runs.length > runHistoryItemsPerPage" class="hidden justify-end pt-1 sm:flex">
              <UPagination
                v-model:page="runHistoryPage"
                :total="runs.length"
                :items-per-page="runHistoryItemsPerPage"
                show-edges
                :sibling-count="1"
                size="sm"
              />
            </div>
          </div>
        </template>
      </div>
    </template>

    <template #footer>
      <div class="flex w-full flex-wrap items-center justify-end gap-3">
        <p v-if="view === 'configure' && !impact && lockNote" class="mr-auto flex w-full items-center gap-1.5 text-xs text-muted sm:w-auto">
          <UIcon name="i-lucide-lock-keyhole" class="size-4 shrink-0" />
          {{ lockNote }}
        </p>
        <UiDialogAction
          :shortcut="impact ? null : 'cancel'"
          color="neutral"
          variant="ghost"
          :disabled="navigationBusy"
          @click="close"
        >
          Close
        </UiDialogAction>
        <UiDialogAction
          v-if="impact"
          shortcut="cancel"
          color="neutral"
          variant="outline"
          :disabled="starting"
          @click="resetReview"
        >
          Back
        </UiDialogAction>
        <ActionStartButton
          v-if="impact"
          shortcut="primary"
          :loading="starting"
          :disabled="includedImpactPages.length === 0 || starting"
          @click="confirmReviewedRun"
        >
          {{ reviewRetryRunId ? 'Retry' : 'Start' }} Action on {{ includedImpactPages.length }} pages<template v-if="multiProject">
            in {{ includedProjectCount }} projects
          </template>
        </ActionStartButton>
        <ActionStartButton
          v-else-if="view === 'configure'"
          shortcut="primary"
          :loading="starting || impactLoading"
          :loading-label="impactLoading ? 'Reviewing pages…' : 'Starting Action…'"
          :disabled="!canStart || impactLoading"
          @click="startRun"
        >
          Start Action
        </ActionStartButton>
      </div>
    </template>
  </UiResponsiveSlideover>
</template>
