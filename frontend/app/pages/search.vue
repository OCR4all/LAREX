<script setup lang="ts">
import type { VNodeRef } from 'vue'
import { useVirtualizer, type VirtualItem } from '@tanstack/vue-virtual'
import { LazyUiConfirmModal } from '#components'
import type {
  SearchFacetItem,
  WorkspaceTextHitPages,
  WorkspaceTextSearchClusterGroup,
  WorkspaceTextSearchCommentFilter,
  WorkspaceTextSearchFacets,
  WorkspaceTextSearchFilters,
  WorkspaceTextSearchHit,
  WorkspaceTextSearchMatch,
  WorkspaceTextSearchResponse,
  WorkspaceTextSearchTarget
} from '@/types/search'
import type { PageFilterState } from '@/utils/page-filter'
import { activePageFilterCount, addPageFilterRow, labelTokenName } from '@/utils/page-filter'
import {
  activeTextSearchFilterCount,
  createDefaultTextSearchFilters,
  parseRegionToken,
  parseTextSearchFilters,
  regionTypeLabel,
  SEARCH_EXCLUDED_PAGE_FILTER_TYPES,
  textIndexLabel,
  textSearchFiltersToQuery,
  textSearchRequestBody
} from '@/utils/text-search'

type SearchListRow = WorkspaceTextSearchHit | WorkspaceTextSearchClusterGroup

const PAGE_SIZE = 20
const OVERSCAN = 8
const OPEN_HITS_CONFIRM_THRESHOLD = 200
const searchExcludedPageFilterTypes = [...SEARCH_EXCLUDED_PAGE_FILTER_TYPES]

const route = useRoute()
const router = useRouter()
const toast = useToast()
const overlay = useOverlay()
const { selectedWorkspace } = await useWorkspaceBootstrap()

const viewTabItems = [
  { label: 'Hits', value: 'hits', icon: 'i-lucide-search' },
  { label: 'Clustered', value: 'clustered', icon: 'i-lucide-folders' }
]

const targetItems = [
  { label: 'Transcriptions', value: 'text', icon: 'i-lucide-text' },
  { label: 'Comments', value: 'comments', icon: 'i-lucide-message-square' }
]

const commentFilterItems: Array<{ label: string, value: WorkspaceTextSearchCommentFilter }> = [
  { label: 'Any', value: 'any' },
  { label: 'With', value: 'with' },
  { label: 'Without', value: 'without' }
]

const matchItems = [
  { label: 'Auto match', value: 'auto', icon: 'i-lucide-wand-sparkles' },
  { label: 'Exact match', value: 'exact', icon: 'i-lucide-align-justify' },
  { label: 'Fuzzy match', value: 'fuzzy', icon: 'i-lucide-scan-search' }
]

function getStringQueryValue(value: unknown, fallback: string) {
  return typeof value === 'string' && value.trim().length > 0 ? value : fallback
}

function getHitKey(hit: WorkspaceTextSearchHit) {
  return `${hit.projectId}:${hit.pageId}:${hit.textLineId || hit.regionId || 'page'}`
}

function isClusterRow(row: SearchListRow): row is WorkspaceTextSearchClusterGroup {
  return 'pages' in row
}

const searchInput = ref(getStringQueryValue(route.query.q, ''))

watch(() => getStringQueryValue(route.query.q, ''), (value: string) => {
  if (value !== searchInput.value) {
    searchInput.value = value
  }
})

const viewMode = computed<'hits' | 'clustered'>(() => {
  const value = getStringQueryValue(route.query.view, 'hits')
  return value === 'clustered' || value === 'projects' ? 'clustered' : 'hits'
})

const matchMode = computed<WorkspaceTextSearchMatch>(() => {
  const value = getStringQueryValue(route.query.match, 'auto')
  return value === 'exact' || value === 'fuzzy' ? value : 'auto'
})

const filters = computed(() => parseTextSearchFilters(route.query))
const isTextTarget = computed(() => filters.value.target === 'text')
const activeFilterCount = computed(() => activeTextSearchFilterCount(filters.value))

async function updateFilters(patch: Partial<WorkspaceTextSearchFilters>) {
  await router.replace({
    path: route.path,
    query: {
      ...route.query,
      ...textSearchFiltersToQuery({ ...filters.value, ...patch })
    }
  })
}

async function clearFilters() {
  await updateFilters({ ...createDefaultTextSearchFilters(), target: filters.value.target })
}

const pageFilterDraft = ref<PageFilterState>(filters.value.pageFilter)

watch(() => filters.value.pageFilter, (value) => {
  if (JSON.stringify(value) !== JSON.stringify(pageFilterDraft.value)) pageFilterDraft.value = value
})

const commitPageFilter = useDebounceFn(async (value: PageFilterState) => {
  if (JSON.stringify(value) === JSON.stringify(filters.value.pageFilter)) return
  await updateFilters({ pageFilter: value })
}, 300)

watch(pageFilterDraft, (value) => {
  void commitPageFilter(value)
})

async function setTarget(value: WorkspaceTextSearchTarget) {
  await updateFilters({ target: value })
}

function withSelected<T extends string | number>(
  items: SearchFacetItem<T>[],
  selected: T[],
  labelFor: (value: T) => string
): SearchFacetItem<T>[] {
  const present = new Set(items.map(item => item.value))
  return [
    ...items,
    ...selected.filter(value => !present.has(value)).map(value => ({ value, label: labelFor(value), count: 0 }))
  ]
}

const indexFacetItems = computed(() => withSelected(
  (facets.value?.indices ?? []).map(facet => ({ value: facet.textIndex, label: textIndexLabel(facet.textIndex), count: facet.count })),
  filters.value.indices,
  textIndexLabel
))

const projectFacetItems = computed(() => withSelected(
  (facets.value?.projects ?? []).map(facet => ({ value: facet.projectId, label: facet.projectName, count: facet.count })),
  filters.value.projectIds,
  () => 'Unknown project'
))

const regionTypeFacetItems = computed(() => withSelected(
  (facets.value?.regionTypes ?? []).map(facet => ({ value: facet.token, label: regionTypeLabel(facet.kind, facet.type), count: facet.count })),
  filters.value.regionTypes,
  (token) => {
    const { kind, type } = parseRegionToken(token)
    return regionTypeLabel(kind, type)
  }
))

const pageLabelItems = computed(() => {
  const tokens = new Set([
    ...(facets.value?.regionTypes ?? []).map(facet => facet.token),
    ...pageFilterDraft.value.labelIds
  ])
  return [...tokens]
    .map(token => ({ label: labelTokenName(token), value: token }))
    .sort((a, b) => a.label.localeCompare(b.label))
})

const confidenceRange = ref<number[]>([0, 100])

watch(filters, (value) => {
  confidenceRange.value = [
    Math.round((value.minConfidence ?? 0) * 100),
    Math.round((value.maxConfidence ?? 1) * 100)
  ]
}, { immediate: true })

const commitConfidenceRange = useDebounceFn(async (range: number[]) => {
  const [min = 0, max = 100] = range
  const minConfidence = min > 0 ? min / 100 : null
  const maxConfidence = max < 100 ? max / 100 : null
  if (minConfidence === filters.value.minConfidence && maxConfidence === filters.value.maxConfidence) return
  await updateFilters({ minConfidence, maxConfidence })
}, 300)

watch(confidenceRange, (range) => {
  void commitConfidenceRange(range)
})

const confidenceRangeLabel = computed(() => {
  const [min = 0, max = 100] = confidenceRange.value
  return min === 0 && max === 100 ? 'Any' : `${min}–${max}%`
})

const searchQuery = computed(() => searchInput.value.trim())
const workspaceId = computed(() => selectedWorkspace.value ?? null)
const canSearch = computed(() => Boolean(workspaceId.value) && searchQuery.value.length >= 2)

const loadedHits = ref<WorkspaceTextSearchHit[]>([])
const totalHits = ref(0)
const totalProjectCount = ref(0)
const fuzzyExpanded = ref(false)
const suggestedQuery = ref<string | null>(null)
const facets = ref<WorkspaceTextSearchFacets | null>(null)
const errorMessage = ref<string | null>(null)
const isLoadingMore = ref(false)
const hasReachedEnd = ref(false)

let activeLoadToken = 0

async function setView(value: 'hits' | 'clustered') {
  await router.replace({
    path: route.path,
    query: {
      ...route.query,
      view: value === 'hits' ? undefined : value
    }
  })
}

async function setMatch(value: WorkspaceTextSearchMatch) {
  await router.replace({
    path: route.path,
    query: {
      ...route.query,
      match: value === 'auto' ? undefined : value
    }
  })
}

const syncQueryInput = useDebounceFn(async () => {
  await router.replace({
    path: route.path,
    query: {
      ...route.query,
      q: searchInput.value.trim() || undefined
    }
  })
}, 250)

watch(searchInput, () => {
  void syncQueryInput()
})

const requestFetch = useRequestFetch()
const searchUrl = computed(() => `/api/search/workspace/${workspaceId.value}/text`)

function searchRequestBody(offset: number) {
  return textSearchRequestBody(searchQuery.value, matchMode.value, filters.value, offset, PAGE_SIZE)
}

function searchErrorMessage(error: unknown) {
  const cause = error as { data?: { message?: string }, message?: string } | null
  return cause?.data?.message || cause?.message || 'Search failed.'
}

const searchKey = computed(() => canSearch.value && workspaceId.value
  ? wsKey(workspaceId.value, 'text-search', matchMode.value, searchQuery.value, JSON.stringify(textSearchFiltersToQuery(filters.value)))
  : globalKey('idle', 'text-search'))
const { data: firstPage, status: firstPageStatus, error: firstPageError } = await useAsyncData(
  searchKey,
  () => canSearch.value
    ? requestFetch<WorkspaceTextSearchResponse>(searchUrl.value, { method: 'POST', body: searchRequestBody(0) })
    : Promise.resolve(null),
  { default: () => null }
)
const isLoadingInitial = computed(() => firstPageStatus.value === 'pending')
const hasLoaded = computed(() => !canSearch.value || firstPageStatus.value === 'success' || firstPageStatus.value === 'error')

function showSearchResponse(response: WorkspaceTextSearchResponse | null, append: boolean) {
  const incomingHits = response?.hits ?? []
  if (append) {
    const existingKeys = new Set(loadedHits.value.map(getHitKey))
    const uniqueIncomingHits = incomingHits.filter(hit => !existingKeys.has(getHitKey(hit)))
    loadedHits.value = [...loadedHits.value, ...uniqueIncomingHits]
    hasReachedEnd.value = incomingHits.length < PAGE_SIZE || uniqueIncomingHits.length === 0
  } else {
    loadedHits.value = incomingHits
    hasReachedEnd.value = incomingHits.length < PAGE_SIZE
  }
  totalHits.value = response?.totalHits ?? loadedHits.value.length
  totalProjectCount.value = response?.totalProjectCount ?? 0
  fuzzyExpanded.value = response?.fuzzyExpanded ?? false
  suggestedQuery.value = response?.suggestedQuery ?? null
  if (!append) {
    facets.value = response?.facets ?? null
  }
  if (loadedHits.value.length >= totalHits.value) {
    hasReachedEnd.value = true
  }
}

watch([firstPage, firstPageError], ([response, error]) => {
  activeLoadToken += 1
  isLoadingMore.value = false
  errorMessage.value = error ? searchErrorMessage(error) : null
  showSearchResponse(error ? null : response, false)
}, { immediate: true })

async function fetchNextSearchPage() {
  if (!canSearch.value || isLoadingMore.value || isLoadingInitial.value) return
  if (loadedHits.value.length >= totalHits.value) return

  const token = activeLoadToken
  isLoadingMore.value = true
  try {
    const response = await $fetch<WorkspaceTextSearchResponse>(searchUrl.value, { method: 'POST', body: searchRequestBody(loadedHits.value.length) })
    if (token !== activeLoadToken) return
    showSearchResponse(response, true)
  } catch (error: unknown) {
    if (token !== activeLoadToken) return
    errorMessage.value = searchErrorMessage(error)
  } finally {
    if (token === activeLoadToken) isLoadingMore.value = false
  }
}

const clusteredGroups = computed<WorkspaceTextSearchClusterGroup[]>(() => {
  const projectMap = new Map<string, WorkspaceTextSearchClusterGroup>()

  for (const hit of loadedHits.value) {
    const projectKey = hit.projectId
    let projectGroup = projectMap.get(projectKey)
    if (!projectGroup) {
      projectGroup = {
        workspaceId: hit.workspaceId,
        projectId: hit.projectId,
        projectName: hit.projectName,
        hitCount: 0,
        topScore: hit.score,
        pages: []
      }
      projectMap.set(projectKey, projectGroup)
    }

    projectGroup.hitCount += 1
    projectGroup.topScore = Math.max(projectGroup.topScore, hit.score)

    let pageGroup = projectGroup.pages.find(page => page.pageId === hit.pageId)
    if (!pageGroup) {
      pageGroup = {
        pageId: hit.pageId,
        pageName: hit.pageName,
        hitCount: 0,
        topScore: hit.score,
        hits: []
      }
      projectGroup.pages.push(pageGroup)
    }

    pageGroup.hitCount += 1
    pageGroup.topScore = Math.max(pageGroup.topScore, hit.score)
    pageGroup.hits.push(hit)
  }

  return Array.from(projectMap.values()).map(project => ({
    ...project,
    pages: project.pages
      .map(page => ({
        ...page,
        hits: [...page.hits].sort((a, b) => b.score - a.score)
      }))
      .sort((a, b) => b.topScore - a.topScore || a.pageName.localeCompare(b.pageName))
  }))
})

const displayRows = computed<SearchListRow[]>(() => viewMode.value === 'hits' ? loadedHits.value : clusteredGroups.value)
const hasMore = computed(() => !hasReachedEnd.value && loadedHits.value.length < totalHits.value)
const resultSummary = computed(() => {
  if (!canSearch.value || isLoadingInitial.value) return null
  const hits = totalHits.value === 1 ? '1 hit' : `${totalHits.value} hits`
  const projects = totalProjectCount.value === 1 ? '1 project' : `${totalProjectCount.value} projects`
  return totalHits.value ? `${hits} in ${projects}` : 'No hits'
})

const isOpeningHits = ref(false)

function handoffFilterState(): PageFilterState {
  const base = filters.value.pageFilter
  if (base.filterOperator === 'or' && activePageFilterCount(base) > 0) return base
  const combined: PageFilterState = { ...base, filterOperator: 'and' }
  if (!isTextTarget.value) {
    return { ...addPageFilterRow(combined, 'comments'), hasComments: true, commentText: searchQuery.value }
  }
  if (fuzzyExpanded.value) return base
  return { ...addPageFilterRow(combined, 'textSearch'), textSearch: searchQuery.value }
}

function handoffTextlineSearch(): string {
  if (!isTextTarget.value) return ''
  return fuzzyExpanded.value ? (suggestedQuery.value ?? searchQuery.value) : searchQuery.value
}

async function confirmOpenManyPages(pageCount: number, projectCount: number) {
  const modal = overlay.create(LazyUiConfirmModal, {
    props: {
      title: `Open ${pageCount} pages?`,
      description: `The hits are on ${pageCount} pages in ${projectCount === 1 ? '1 project' : `${projectCount} projects`}. The editor adds them all to its page lists and opens the first one.`,
      confirmLabel: 'Open pages'
    }
  })
  return Boolean(await modal.open())
}

async function openHitsInEditor() {
  if (!canSearch.value || isOpeningHits.value) return
  isOpeningHits.value = true
  try {
    const result = await $fetch<WorkspaceTextHitPages>(`${searchUrl.value}/pages`, { method: 'POST', body: searchRequestBody(0) })
    if (!result.totalPages) {
      toast.add({ title: 'No pages to open', description: 'None of the hits is on a page that can be opened.', color: 'warning', icon: 'i-lucide-triangle-alert' })
      return
    }
    if (result.totalPages > OPEN_HITS_CONFIRM_THRESHOLD && !await confirmOpenManyPages(result.totalPages, result.projects.length)) return
    const topHit = loadedHits.value[0]
    const handoffId = storeEditorHandoff({
      selections: result.projects.map(project => ({ projectId: project.projectId, projectName: project.projectName, pageIds: project.pageIds })),
      filterState: handoffFilterState(),
      focus: topHit ? { projectId: topHit.projectId, pageId: topHit.pageId } : null,
      textSearch: handoffTextlineSearch(),
      commentSearch: isTextTarget.value ? '' : searchQuery.value
    })
    const editorUrl = `/editor?handoff=${handoffId}`
    if (!window.open(editorUrl, '_blank')) await navigateTo(editorUrl)
  } catch (error: unknown) {
    toast.add({ title: 'Could not open hits', description: searchErrorMessage(error), color: 'error', icon: 'i-lucide-alert-circle' })
  } finally {
    isOpeningHits.value = false
  }
}

const scrollerRef = ref<HTMLElement | null>(null)

const rowVirtualizer = useVirtualizer<HTMLElement, HTMLElement>(computed(() => ({
  count: displayRows.value.length,
  getScrollElement: () => scrollerRef.value,
  estimateSize: () => viewMode.value === 'hits' ? 280 : 420,
  overscan: OVERSCAN,
  getItemKey: (index: number) => {
    const row = displayRows.value[index]
    if (!row) return `loader-${index}`
    return isClusterRow(row)
      ? `cluster-${row.projectId}`
      : `hit-${getHitKey(row)}`
  }
})))

const virtualRows = computed<Array<{ item: VirtualItem, row?: SearchListRow }>>(() =>
  rowVirtualizer.value.getVirtualItems().map(item => ({
    item,
    row: displayRows.value[item.index]
  }))
)

const totalVirtualSize = computed(() => rowVirtualizer.value.getTotalSize())

function measureElement(el: Element | null) {
  if (el instanceof HTMLElement) {
    rowVirtualizer.value.measureElement(el)
  }
}

const measureVirtualRow: VNodeRef = (el) => {
  measureElement(el instanceof Element ? el : null)
}

let measureFrame: number | null = null
function scheduleMeasure() {
  if (measureFrame !== null) {
    cancelAnimationFrame(measureFrame)
  }
  measureFrame = requestAnimationFrame(() => {
    measureFrame = null
    rowVirtualizer.value.measure()
  })
}

watch([displayRows, viewMode], async () => {
  await nextTick()
  scheduleMeasure()
})

function handleScroll() {
  const scroller = scrollerRef.value
  if (!scroller || !hasMore.value || isLoadingInitial.value || isLoadingMore.value) return

  const remaining = scroller.scrollHeight - (scroller.scrollTop + scroller.clientHeight)
  if (remaining <= 600) {
    void fetchNextSearchPage()
  }
}
</script>

<template>
  <UDashboardPanel id="workspace-search" :ui="{ body: 'p-0 sm:p-0' }">
    <template #header>
      <UDashboardNavbar title="Workspace Search">
        <template #right>
          <UButton
            icon="i-lucide-square-arrow-out-up-right"
            :loading="isOpeningHits"
            :disabled="!canSearch || isLoadingInitial || totalHits === 0"
            @click="openHitsInEditor"
          >
            Open hits in editor
          </UButton>
        </template>
      </UDashboardNavbar>

      <UDashboardToolbar>
        <template #left>
          <UInput
            v-model="searchInput"
            icon="i-lucide-search"
            :loading="isLoadingInitial || isLoadingMore"
            :placeholder="isTextTarget ? 'Search transcriptions…' : 'Search comments…'"
            class="w-full sm:w-96"
          />
          <USelect
            :model-value="filters.target"
            :items="targetItems"
            :icon="isTextTarget ? 'i-lucide-text' : 'i-lucide-message-square'"
            aria-label="Search in"
            class="w-44"
            @update:model-value="setTarget($event as WorkspaceTextSearchTarget)"
          />
          <USelect
            v-if="isTextTarget"
            :model-value="matchMode"
            :items="matchItems"
            :icon="matchItems.find(item => item.value === matchMode)?.icon"
            aria-label="Match mode"
            class="w-40"
            @update:model-value="setMatch($event as WorkspaceTextSearchMatch)"
          />
        </template>
        <template #right>
          <UTabs
            :model-value="viewMode"
            :items="viewTabItems"
            :content="false"
            size="xs"
            color="neutral"
            @update:model-value="setView($event as 'hits' | 'clustered')"
          />
        </template>
      </UDashboardToolbar>
    </template>

    <template #body>
      <div class="flex h-full overflow-hidden">
        <aside class="flex w-80 shrink-0 flex-col border-r border-default bg-muted/20">
          <div class="flex items-center justify-between gap-2 border-b border-default p-3">
            <div class="min-w-0">
              <div class="text-sm font-semibold text-highlighted">
                Filters
              </div>
              <div v-if="resultSummary" class="text-xs text-muted">
                {{ resultSummary }}
              </div>
            </div>
            <UButton
              v-if="activeFilterCount"
              size="xs"
              color="neutral"
              variant="ghost"
              icon="i-lucide-x"
              aria-label="Clear all filters"
              @click="clearFilters()"
            >
              Clear
              <template #trailing>
                <UBadge size="sm" color="neutral" variant="subtle">
                  {{ activeFilterCount }}
                </UBadge>
              </template>
            </UButton>
          </div>

          <div class="min-h-0 flex-1 space-y-5 overflow-y-auto p-3">
            <SearchFacetList
              v-if="isTextTarget"
              title="Text index"
              :items="indexFacetItems"
              :selected="filters.indices"
              @update:selected="updateFilters({ indices: $event })"
            />

            <section v-if="isTextTarget" class="space-y-2">
              <h3 class="text-xs font-semibold uppercase tracking-wide text-muted">
                Comments
              </h3>
              <UFieldGroup size="xs" class="w-full">
                <UButton
                  v-for="item in commentFilterItems"
                  :key="item.value"
                  class="flex-1 justify-center"
                  :color="filters.comments === item.value ? 'primary' : 'neutral'"
                  :variant="filters.comments === item.value ? 'solid' : 'outline'"
                  :aria-pressed="filters.comments === item.value"
                  @click="updateFilters({ comments: item.value })"
                >
                  {{ item.label }}
                </UButton>
              </UFieldGroup>
            </section>

            <SearchFacetList
              title="Project"
              :items="projectFacetItems"
              :selected="filters.projectIds"
              @update:selected="updateFilters({ projectIds: $event })"
            />

            <SearchFacetList
              title="Region type"
              :items="regionTypeFacetItems"
              :selected="filters.regionTypes"
              empty-text="No typed regions in these results."
              @update:selected="updateFilters({ regionTypes: $event })"
            />

            <section v-if="isTextTarget" class="space-y-3">
              <div class="flex items-center justify-between gap-2">
                <h3 class="text-xs font-semibold uppercase tracking-wide text-muted">
                  Confidence
                </h3>
                <span class="text-xs tabular-nums text-muted">{{ confidenceRangeLabel }}</span>
              </div>
              <USlider
                v-model="confidenceRange"
                :min="0"
                :max="100"
                :step="5"
                size="sm"
                aria-label="Confidence range of the matching text"
              />
              <p class="text-xs text-muted">
                A set range hides text without a confidence value.
              </p>
            </section>

            <section class="space-y-3 border-t border-default pt-5">
              <div>
                <h3 class="text-xs font-semibold uppercase tracking-wide text-muted">
                  Pages
                </h3>
                <p class="mt-1 text-xs text-muted">
                  Only search pages that match these filters. Opening hits in the editor keeps them.
                </p>
              </div>
              <PageFilterBuilder
                v-model="pageFilterDraft"
                :label-items="pageLabelItems"
                :excluded-types="searchExcludedPageFilterTypes"
              />
            </section>
          </div>
        </aside>

        <section class="relative flex min-h-0 min-w-0 flex-1 flex-col bg-neutral-50/70 dark:bg-neutral-900">
          <div v-if="fuzzyExpanded || errorMessage" class="space-y-3 px-4 pt-4">
            <UAlert
              v-if="fuzzyExpanded"
              color="warning"
              variant="subtle"
              icon="i-lucide-wand-sparkles"
              :title="suggestedQuery ? `Fuzzy fallback used: ${suggestedQuery}` : 'Fuzzy fallback used'"
              description="The query was expanded with similar terms from indexed workspace text."
            />

            <UAlert
              v-if="errorMessage"
              color="error"
              variant="subtle"
              icon="i-lucide-alert-circle"
              :title="errorMessage"
            />
          </div>

          <UEmpty
            v-if="!workspaceId"
            variant="naked"
            class="flex-1"
            icon="i-lucide-layers"
            title="No workspace selected"
            description="Select a workspace to search its transcription text."
          />

          <UEmpty
            v-else-if="searchQuery.length < 2"
            variant="naked"
            class="flex-1"
            icon="i-lucide-search"
            title="Enter at least two characters"
            :description="isTextTarget ? 'Workspace text hits will appear here once the query is long enough.' : 'Workspace comment hits will appear here once the query is long enough.'"
          />

          <template v-else>
            <div
              ref="scrollerRef"
              class="min-h-0 flex-1 overflow-y-auto pt-4"
              @scroll.passive="handleScroll"
            >
              <div
                v-if="isLoadingInitial && displayRows.length === 0"
                class="space-y-4 px-4"
              >
                <div
                  v-for="index in 6"
                  :key="index"
                  class="grid gap-5 xl:grid-cols-[460px_minmax(0,1fr)]"
                >
                  <USkeleton class="h-60 w-full rounded-xl" />
                  <div class="space-y-3">
                    <div class="flex gap-2">
                      <USkeleton class="h-5 w-20" />
                      <USkeleton class="h-5 w-40" />
                    </div>
                    <USkeleton class="h-4 w-full" />
                    <USkeleton class="h-4 w-11/12" />
                    <USkeleton class="h-4 w-8/12" />
                    <div class="flex gap-2">
                      <USkeleton class="h-9 w-32" />
                      <USkeleton class="h-9 w-28" />
                    </div>
                  </div>
                </div>
              </div>

              <UEmpty
                v-else-if="hasLoaded && displayRows.length === 0"
                variant="naked"
                class="h-full"
                icon="i-lucide-search-x"
                title="No matches found"
                :description="activeFilterCount ? 'Try a broader query or remove some filters.' : isTextTarget ? 'Try a broader query or switch to fuzzy search.' : 'Try a broader query.'"
              />

              <div
                v-else
                class="relative w-full"
                :style="{ height: `${totalVirtualSize}px` }"
              >
                <div
                  v-for="{ item, row } in virtualRows"
                  :key="String(item.key)"
                  :ref="measureVirtualRow"
                  class="absolute left-0 top-0 w-full px-4 pb-4"
                  :style="{ transform: `translateY(${item.start}px)` }"
                >
                  <SearchTextClusterCard
                    v-if="row && isClusterRow(row)"
                    :group="row"
                    :text-filter="searchQuery"
                    @layout-change="scheduleMeasure"
                  />

                  <SearchTextHitCard
                    v-else-if="row"
                    :hit="row"
                    :text-filter="searchQuery"
                    @layout-change="scheduleMeasure"
                  />
                </div>
              </div>
            </div>

            <div
              v-if="hasMore || isLoadingMore"
              class="border-t border-default px-4 py-3"
            >
              <div v-if="isLoadingMore" class="flex items-center justify-center gap-2 text-sm text-muted">
                <UIcon name="i-lucide-loader-circle" class="size-4 animate-spin" />
                <span>Loading more results…</span>
              </div>

              <div v-else class="flex justify-center">
                <UButton
                  color="neutral"
                  variant="outline"
                  icon="i-lucide-chevron-down"
                  @click="fetchNextSearchPage()"
                >
                  Load more results
                </UButton>
              </div>
            </div>
          </template>
        </section>
      </div>
    </template>
  </UDashboardPanel>
</template>
