import { effectScope } from 'vue'
import { extractApiErrorMessage } from '@/utils/api-error'
import {
  activePageFilterCount,
  addPageFilterRow,
  buildPageFilterRequestBody,
  createDefaultPageFilterState,
  normalizeConfidenceElementTypes,
  normalizeConfidenceRange,
  normalizeStoredPageFilterState,
  normalizeWorkflowStates,
  removePageFilterRow
} from '@/utils/page-filter'
import type { IndexStats, LabelWithCount, PageFilterResult, PageFilterState, PageFilterType, XmlAttributeWithCount } from '@/utils/page-filter'
import { normalizeLegacyLabelFilterValues } from '@/utils/editor/page-filter-tokens'

const globalFilterState = ref<PageFilterState>(createDefaultPageFilterState())
const globalFilteredPageIdsByProjectId = ref<Record<string, string[]>>({})
const globalIsFiltering = ref(false)
const globalFilterError = ref<string | null>(null)
const globalCurrentProjectId = ref<string | null>(null)
const globalIndexStatsCache = ref<Record<string, IndexStats>>({})
const globalAvailableLabelsCache = ref<Record<string, LabelWithCount[]>>({})
const globalAvailableXmlAttributesCache = ref<Record<string, XmlAttributeWithCount[]>>({})
let persistenceWatcherInitialized = false
let requestGeneration = 0

export function usePageFilter(projectId: Ref<string | undefined>) {
  const { reportIssue, resolveIssue } = useStatusIssues()
  const pageFilterIssueId = (suffix: string) => `page-filter:${projectId.value || 'unknown'}:${suffix}`
  const reportPageFilterIssue = (suffix: string, title: string, fallback: string, error: unknown, retry?: () => Promise<unknown>) => {
    reportIssue({ id: pageFilterIssueId(suffix), source: 'page-filter', severity: 'warning', title, message: extractApiErrorMessage(error, fallback), retryLabel: retry ? 'Retry' : undefined, retry })
  }

  if (!persistenceWatcherInitialized) {
    persistenceWatcherInitialized = true
    // The filter state is module-level, so its watcher must outlive the first
    // caller. Created in that component's scope, it would stop on unmount.
    effectScope(true).run(() => {
      watch(globalFilterState, (state) => {
        if (import.meta.client && globalCurrentProjectId.value) {
          sessionStorage.setItem(`page-filter-${globalCurrentProjectId.value}`, JSON.stringify(state))
        }
      }, { deep: true })
    })
  }

  watch(projectId, (newProjectId) => {
    if (newProjectId === globalCurrentProjectId.value) return
    globalCurrentProjectId.value = newProjectId ?? null
    if (!newProjectId || !import.meta.client) {
      globalFilterState.value = createDefaultPageFilterState()
      return
    }
    const stored = sessionStorage.getItem(`page-filter-${newProjectId}`)
    if (!stored) {
      globalFilterState.value = createDefaultPageFilterState()
      return
    }
    try {
      globalFilterState.value = normalizeStoredPageFilterState(JSON.parse(stored) as Record<string, unknown>)
    } catch {
      globalFilterState.value = createDefaultPageFilterState()
    }
  }, { immediate: true })

  const hasActiveFilters = computed(() => activePageFilterCount(globalFilterState.value) > 0)
  const hasBackendFilters = hasActiveFilters
  const filteredPageIds = computed(() => new Set(
    projectId.value ? (globalFilteredPageIdsByProjectId.value[projectId.value] ?? []) : []
  ))
  const filteredCount = computed(() => filteredPageIds.value.size)
  const filtersApplied = computed(() => Boolean(projectId.value && globalFilteredPageIdsByProjectId.value[projectId.value]))

  const model = <K extends keyof PageFilterState>(key: K) => computed({
    get: () => globalFilterState.value[key],
    set: (value: PageFilterState[K]) => { globalFilterState.value = { ...globalFilterState.value, [key]: value } }
  })
  const labelIds = computed({
    get: () => globalFilterState.value.labelIds,
    set: (value) => {
      globalFilterState.value = { ...globalFilterState.value, labelIds: normalizeLegacyLabelFilterValues(value) }
    }
  })
  const confidenceRange = computed({
    get: () => globalFilterState.value.confidenceRange,
    set: (value) => {
      globalFilterState.value = { ...globalFilterState.value, confidenceRange: normalizeConfidenceRange(value) }
    }
  })
  const confidenceElementTypes = computed({
    get: () => globalFilterState.value.confidenceElementTypes,
    set: (value) => {
      globalFilterState.value = { ...globalFilterState.value, confidenceElementTypes: normalizeConfidenceElementTypes(value) }
    }
  })
  const state = computed<PageFilterState>({
    get: () => globalFilterState.value,
    set: (value) => { globalFilterState.value = normalizeStoredPageFilterState({ ...value }) }
  })
  const workflowStates = computed({
    get: () => globalFilterState.value.workflowStates,
    set: (value) => {
      globalFilterState.value = { ...globalFilterState.value, workflowStates: normalizeWorkflowStates(value) }
    }
  })

  async function applyFiltersForProjects(projectIds: string[]): Promise<void> {
    const generation = ++requestGeneration
    const uniqueProjectIds = [...new Set(projectIds.filter(Boolean))]
    if (!hasActiveFilters.value || !uniqueProjectIds.length) {
      globalFilteredPageIdsByProjectId.value = {}
      globalFilterError.value = null
      globalIsFiltering.value = false
      return
    }

    globalIsFiltering.value = true
    globalFilterError.value = null
    const body = buildPageFilterRequestBody(globalFilterState.value)
    const results = await Promise.allSettled(uniqueProjectIds.map(async id => ({
      id,
      response: await $fetch<{ pageIds: string[], count: number }>(`/api/projects/${id}/pages/filter`, { method: 'POST', body })
    })))
    if (generation !== requestGeneration) return

    const next = { ...globalFilteredPageIdsByProjectId.value }
    let failed = 0
    for (const result of results) {
      if (result.status === 'fulfilled') next[result.value.id] = result.value.response.pageIds ?? []
      else failed += 1
    }
    for (const existingProjectId of Object.keys(next)) {
      if (!uniqueProjectIds.includes(existingProjectId)) delete next[existingProjectId]
    }
    globalFilteredPageIdsByProjectId.value = next
    globalFilterError.value = failed ? `Could not refresh filters for ${failed} project${failed === 1 ? '' : 's'}. Last successful results are still shown.` : null
    globalIsFiltering.value = false
  }

  async function applyFilters(): Promise<PageFilterResult> {
    if (!projectId.value) return { pageIds: new Set(), count: 0 }
    await applyFiltersForProjects([projectId.value])
    return { pageIds: filteredPageIds.value, count: filteredCount.value }
  }

  function setFilterStateForProjects(next: PageFilterState, projectIds: string[]) {
    if (!import.meta.client) return
    const serialized = JSON.stringify(next)
    for (const id of new Set(projectIds.filter(Boolean))) {
      sessionStorage.setItem(`page-filter-${id}`, serialized)
    }
    if (globalCurrentProjectId.value && projectIds.includes(globalCurrentProjectId.value)) {
      globalFilterState.value = normalizeStoredPageFilterState(JSON.parse(serialized) as Record<string, unknown>)
    }
  }

  function addFilter(type: PageFilterType) {
    globalFilterState.value = addPageFilterRow(globalFilterState.value, type)
  }

  function removeFilter(type: PageFilterType, rowId?: string) {
    globalFilterState.value = removePageFilterRow(globalFilterState.value, type, rowId)
  }

  function clearFilters() {
    requestGeneration += 1
    globalFilterState.value = createDefaultPageFilterState()
    globalFilteredPageIdsByProjectId.value = {}
    globalFilterError.value = null
    globalIsFiltering.value = false
  }

  const clearLabelFilter = () => {
    globalFilterState.value = { ...globalFilterState.value, labelIds: [] }
  }
  const clearTextContentFilter = () => {
    globalFilterState.value = { ...globalFilterState.value, textContent: '' }
  }
  const clearTagFilter = () => {
    globalFilterState.value = { ...globalFilterState.value, tags: [] }
  }
  const clearConfidenceFilter = () => {
    globalFilterState.value = { ...globalFilterState.value, confidenceRange: [0, 1], confidenceElementTypes: [] }
  }
  const clearWorkflowStateFilter = () => {
    globalFilterState.value = { ...globalFilterState.value, workflowStates: [] }
  }

  async function fetchIndexStats(): Promise<IndexStats | null> {
    if (!projectId.value) return null
    try {
      const stats = await $fetch<IndexStats>(`/api/projects/${projectId.value}/pages/index-stats`)
      globalIndexStatsCache.value = { ...globalIndexStatsCache.value, [projectId.value]: stats }
      resolveIssue(pageFilterIssueId('index-stats'))
      return stats
    } catch (error) {
      reportPageFilterIssue('index-stats', 'Page filter stats unavailable', 'Could not refresh page filter index statistics. Last known values are still shown when available.', error, fetchIndexStats)
      return globalIndexStatsCache.value[projectId.value] ?? null
    }
  }

  async function fetchAvailableLabels(): Promise<LabelWithCount[]> {
    if (!projectId.value) return []
    try {
      const labels = await $fetch<LabelWithCount[]>(`/api/projects/${projectId.value}/pages/available-labels`)
      globalAvailableLabelsCache.value = { ...globalAvailableLabelsCache.value, [projectId.value]: labels }
      resolveIssue(pageFilterIssueId('available-labels'))
      return labels
    } catch (error) {
      reportPageFilterIssue('available-labels', 'Available labels unavailable', 'Could not refresh available page filter labels.', error, fetchAvailableLabels)
      return globalAvailableLabelsCache.value[projectId.value] ?? []
    }
  }

  async function fetchAvailableXmlAttributes(): Promise<XmlAttributeWithCount[]> {
    if (!projectId.value) return []
    try {
      const attributes = await $fetch<XmlAttributeWithCount[]>(`/api/projects/${projectId.value}/pages/available-xml-attributes`)
      globalAvailableXmlAttributesCache.value = { ...globalAvailableXmlAttributesCache.value, [projectId.value]: attributes }
      resolveIssue(pageFilterIssueId('available-xml-attributes'))
      return attributes
    } catch (error) {
      reportPageFilterIssue('available-xml-attributes', 'XML attribute suggestions unavailable', 'Could not refresh PAGE XML attribute suggestions.', error, fetchAvailableXmlAttributes)
      return globalAvailableXmlAttributesCache.value[projectId.value] ?? []
    }
  }

  async function rebuildIndex(): Promise<boolean> {
    if (!projectId.value) return false
    try {
      await $fetch(`/api/projects/${projectId.value}/pages/rebuild-index`, { method: 'POST' })
      resolveIssue(pageFilterIssueId('rebuild-index'))
      return true
    } catch (error) {
      reportPageFilterIssue('rebuild-index', 'Page filter rebuild failed', 'Could not rebuild the page filter index.', error, rebuildIndex)
      return false
    }
  }

  async function getMatchingIds<T extends { textLineIds?: string[], regionIds?: string[] }>(pageId: string, endpoint: string): Promise<T> {
    return await $fetch<T>(`/api/projects/${projectId.value}/pages/${pageId}/${endpoint}`, { params: { textContent: globalFilterState.value.textContent } })
  }
  async function getMatchingTextLineIds(pageId: string): Promise<string[]> {
    if (!projectId.value || !globalFilterState.value.textContent.trim()) return []
    try {
      return (await getMatchingIds<{ textLineIds: string[] }>(pageId, 'matching-textlines')).textLineIds
    } catch {
      return []
    }
  }
  async function getMatchingTextRegionIds(pageId: string): Promise<string[]> {
    if (!projectId.value || !globalFilterState.value.textContent.trim()) return []
    try {
      return (await getMatchingIds<{ regionIds: string[] }>(pageId, 'matching-textregions')).regionIds
    } catch {
      return []
    }
  }

  return {
    filterState: readonly(globalFilterState),
    state,
    filteredPageIdsByProjectId: readonly(globalFilteredPageIdsByProjectId),
    isFiltering: readonly(globalIsFiltering),
    filterError: readonly(globalFilterError),
    filteredPageIds: readonly(filteredPageIds),
    filteredCount: readonly(filteredCount),
    filtersApplied: readonly(filtersApplied),
    hasActiveFilters,
    hasBackendFilters,
    activeFilterCount: computed(() => activePageFilterCount(globalFilterState.value)),
    labelIds,
    textContent: model('textContent'),
    textSearch: model('textSearch'),
    hasTextMismatch: model('hasTextMismatch'),
    tags: model('tags'),
    filterOperator: model('filterOperator'),
    confidenceRange,
    confidenceElementTypes,
    hasComments: model('hasComments'),
    commentText: model('commentText'),
    onlyWithOpenSubtasks: model('onlyWithOpenSubtasks'),
    changesRequested: model('changesRequested'),
    workflowStates,
    annotationPresence: model('annotationPresence'),
    xmlAttributeFilters: model('xmlAttributeFilters'),
    visibleFilters: model('visibleFilters'),
    negatedFilters: model('negatedFilters'),
    addFilter,
    removeFilter,
    setFilterStateForProjects,
    applyFilters,
    applyFiltersForProjects,
    clearFilters,
    clearLabelFilter,
    clearTextContentFilter,
    clearTagFilter,
    clearConfidenceFilter,
    clearWorkflowStateFilter,
    fetchIndexStats,
    fetchAvailableLabels,
    fetchAvailableXmlAttributes,
    rebuildIndex,
    getMatchingTextLineIds,
    getMatchingTextRegionIds
  }
}
