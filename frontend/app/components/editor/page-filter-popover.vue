<script setup lang="ts">
import type { LabelDefinition } from '@/types/label-set'
import { createCanonicalLabelFilterOptions } from '@/utils/editor/page-filter-tokens'
import type { IndexStats, XmlAttributeWithCount } from '@/utils/page-filter'

const props = defineProps<{
  projectId: string
  availableLabels?: LabelDefinition[]
  availableTags?: { label: string, value: string, count?: number }[]
  openSubtaskPageIds?: Set<string>
  popoverSide?: 'bottom' | 'right' | 'left' | 'top'
}>()

const emit = defineEmits<{
  'rebuild-index': []
}>()

const isOpen = defineModel<boolean>('open', { default: false })

const projectIdRef = computed(() => props.projectId)
const {
  state,
  visibleFilters,
  xmlAttributeFilters,
  activeFilterCount,
  hasActiveFilters,
  isFiltering,
  filterError,
  filteredCount,
  filtersApplied,
  clearFilters,
  fetchIndexStats,
  fetchAvailableXmlAttributes,
  rebuildIndex
} = usePageFilter(projectIdRef)

const editorStore = useEditorStore()
const isLoadingStats = ref(false)
const isRebuilding = ref(false)
const indexStats = ref<IndexStats | null>(null)
const availableXmlAttributes = ref<XmlAttributeWithCount[]>([])

const labelItems = computed(() => createCanonicalLabelFilterOptions(props.availableLabels ?? []))
const matchingPageCount = computed(() => {
  if (!hasActiveFilters.value) return editorStore.getProjectPages(props.projectId).length
  return filtersApplied.value ? filteredCount.value : editorStore.getProjectPages(props.projectId).length
})

watch(isOpen, async (open) => {
  if (!open) return
  if (!indexStats.value) {
    isLoadingStats.value = true
    indexStats.value = await fetchIndexStats()
    isLoadingStats.value = false
  }
  availableXmlAttributes.value = await fetchAvailableXmlAttributes()
})

async function handleRebuildIndex() {
  isRebuilding.value = true
  const success = await rebuildIndex()
  isRebuilding.value = false
  if (!success) return
  emit('rebuild-index')
  indexStats.value = await fetchIndexStats()
  availableXmlAttributes.value = await fetchAvailableXmlAttributes()
}
</script>

<template>
  <UPopover v-model:open="isOpen" :content="{ side: popoverSide ?? 'bottom', align: 'start', sideOffset: 8 }">
    <UButton
      data-tour="editor-page-filter-button"
      icon="i-lucide-funnel"
      :color="hasActiveFilters ? 'primary' : 'neutral'"
      variant="ghost"
      size="sm"
      :aria-label="hasActiveFilters ? `Page filters active (${activeFilterCount})` : 'Filter pages'"
    >
      <template v-if="hasActiveFilters" #trailing>
        <UBadge size="xs" color="primary" variant="solid">
          {{ activeFilterCount }}
        </UBadge>
      </template>
    </UButton>

    <template #content>
      <PageFilterBuilder
        v-model="state"
        class="max-h-[min(82vh,760px)] w-96 overflow-hidden"
        :label-items="labelItems"
        :tag-items="availableTags"
        :xml-attributes="availableXmlAttributes"
        :open-subtask-count="openSubtaskPageIds?.size ?? 0"
        empty-text="Add a filter to narrow the page list."
        :ui="{ controls: 'border-b border-default p-4', body: 'overflow-y-auto p-4' }"
      >
        <template #controls-start>
          <div class="flex items-center justify-between gap-3">
            <div>
              <h3 class="text-sm font-semibold">
                Page filters
              </h3>
              <p class="text-xs text-muted">
                {{ matchingPageCount }} pages match in this project
              </p>
            </div>
            <UButton
              v-if="visibleFilters.length || xmlAttributeFilters.length"
              size="xs"
              variant="ghost"
              color="neutral"
              @click="clearFilters"
            >
              Clear all
            </UButton>
          </div>
        </template>

        <template #controls-end>
          <div v-if="isFiltering" class="flex items-center gap-2 text-xs text-muted" role="status">
            <UIcon name="i-lucide-loader-2" class="animate-spin" /> Updating results…
          </div>
          <UAlert
            v-if="filterError"
            color="warning"
            icon="i-lucide-triangle-alert"
            :description="filterError"
          />
        </template>

        <template #body-end>
          <UAccordion :items="[{ label: 'Index status', icon: 'i-lucide-database', slot: 'stats' }]" size="sm">
            <template #stats>
              <div class="space-y-2 py-2">
                <div v-if="isLoadingStats" class="flex items-center gap-2 text-xs text-muted">
                  <UIcon name="i-lucide-loader-2" class="animate-spin" /> Loading…
                </div>
                <template v-else-if="indexStats">
                  <div class="grid grid-cols-2 gap-2 text-xs">
                    <span class="text-muted">Total pages</span><span>{{ indexStats.totalPages }}</span>
                    <span class="text-muted">Indexed text</span><span>{{ indexStats.indexedTextContentPages }}</span>
                    <span class="text-muted">Indexed labels</span><span>{{ indexStats.indexedLabelPages }}</span>
                    <span class="text-muted">Indexed attributes</span><span>{{ indexStats.indexedXmlAttributePages }}</span>
                    <span class="text-muted">Needs indexing</span><span :class="{ 'text-warning': indexStats.pagesNeedingIndex > 0 }">{{ indexStats.pagesNeedingIndex }}</span>
                  </div>
                  <UButton
                    v-if="indexStats.pagesNeedingIndex > 0"
                    block
                    size="xs"
                    variant="outline"
                    color="warning"
                    :loading="isRebuilding"
                    @click="handleRebuildIndex"
                  >
                    Rebuild index
                  </UButton>
                </template>
              </div>
            </template>
          </UAccordion>
        </template>
      </PageFilterBuilder>
    </template>
  </UPopover>
</template>
