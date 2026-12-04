<script setup lang="ts">
import type { PageWorkflowState } from '@/types/project-page'
import type { PageFilterState, PageFilterType, SingletonPageFilterType, XmlAttributeFilterRow, XmlAttributeWithCount } from '@/utils/page-filter'
import {
  addPageFilterRow,
  activePageFilterCount,
  normalizeStoredPageFilterState,
  PAGE_CONFIDENCE_ELEMENT_TYPE_OPTIONS,
  PAGE_FILTER_DEFINITIONS,
  pageFilterLabel,
  removePageFilterRow,
  XML_ATTRIBUTE_OPERATOR_OPTIONS,
  xmlAttributeOperatorTakesValue
} from '@/utils/page-filter'

const props = defineProps<{
  labelItems?: Array<{ label: string, value: string }>
  tagItems?: Array<{ label: string, value: string, count?: number }>
  xmlAttributes?: XmlAttributeWithCount[]
  openSubtaskCount?: number
  excludedTypes?: PageFilterType[]
  emptyText?: string
  ui?: { controls?: string, body?: string }
}>()

const state = defineModel<PageFilterState>({ required: true })

const addMenuOpen = ref(false)
const addSearch = ref('')

const excluded = computed(() => new Set(props.excludedTypes ?? []))
const definitions = computed(() => PAGE_FILTER_DEFINITIONS.filter(definition => !excluded.value.has(definition.type)))
const filteredAddDefinitions = computed(() => {
  const query = addSearch.value.trim().toLowerCase()
  return definitions.value.filter(definition => !query || `${definition.label} ${definition.description}`.toLowerCase().includes(query))
})
const visibleFilters = computed(() => state.value.visibleFilters.filter(type => !excluded.value.has(type)))
const xmlRows = computed(() => excluded.value.has('xmlAttribute') ? [] : state.value.xmlAttributeFilters)
const visibleFilterSet = computed(() => new Set(visibleFilters.value))
const activeFilterCount = computed(() => activePageFilterCount(state.value))
const hasRows = computed(() => visibleFilters.value.length > 0 || xmlRows.value.length > 0)

const filterModes = [
  { label: 'Include', negated: false },
  { label: 'Exclude', negated: true }
]
const confidenceElementTypeOptions = PAGE_CONFIDENCE_ELEMENT_TYPE_OPTIONS.map(option => ({ ...option }))
const workflowStateOptions: Array<{ label: string, value: PageWorkflowState }> = PAGE_WORKFLOW_STATES.map(value => ({
  label: PAGE_WORKFLOW_STATE_META[value].label,
  value
}))
const annotationOptions = [
  { label: 'With annotation', value: 'with_xml' },
  { label: 'Without annotation', value: 'without_xml' }
]
const xmlOperatorOptions = XML_ATTRIBUTE_OPERATOR_OPTIONS.map(option => ({ ...option }))
const elementSuggestions = computed(() => [...new Set((props.xmlAttributes ?? []).map(item => item.elementName))].sort())
const attributeSuggestions = computed(() => [...new Set((props.xmlAttributes ?? []).map(item => item.attributeName))].sort())

function attributeSuggestionsFor(row: XmlAttributeFilterRow): string[] {
  const elementName = row.elementName.trim()
  if (!elementName) return attributeSuggestions.value
  return [...new Set((props.xmlAttributes ?? [])
    .filter(item => item.elementName === elementName)
    .map(item => item.attributeName))].sort()
}

function commit(next: PageFilterState) {
  state.value = normalizeStoredPageFilterState({ ...next })
}

function field<K extends keyof PageFilterState>(key: K) {
  return computed({
    get: () => state.value[key],
    set: (value: PageFilterState[K]) => commit({ ...state.value, [key]: value })
  })
}

const labelIds = field('labelIds')
const textContent = field('textContent')
const textSearch = field('textSearch')
const hasTextMismatch = field('hasTextMismatch')
const tags = field('tags')
const confidenceElementTypes = field('confidenceElementTypes')
const commentText = field('commentText')
const onlyWithOpenSubtasks = field('onlyWithOpenSubtasks')
const changesRequested = field('changesRequested')
const workflowStates = field('workflowStates')
const confidenceRange = computed<[number, number]>({
  get: () => state.value.confidenceRange,
  set: value => commit({ ...state.value, confidenceRange: [value[0] ?? 0, value[1] ?? 1] })
})

function setOperator(operator: 'and' | 'or') {
  commit({ ...state.value, filterOperator: operator })
}

function setAnnotationPresence(value: unknown) {
  commit({ ...state.value, annotationPresence: value === 'with_xml' || value === 'without_xml' ? value : null })
}

function selectFilter(type: PageFilterType) {
  commit(addPageFilterRow(state.value, type))
  addMenuOpen.value = false
  addSearch.value = ''
}

function removeFilter(type: PageFilterType, rowId?: string) {
  commit(removePageFilterRow(state.value, type, rowId))
}

function isNegated(type: SingletonPageFilterType) {
  return state.value.negatedFilters.includes(type)
}

function setFilterMode(type: SingletonPageFilterType, negated: boolean) {
  if (isNegated(type) === negated) return
  commit({
    ...state.value,
    negatedFilters: negated
      ? [...state.value.negatedFilters, type]
      : state.value.negatedFilters.filter(value => value !== type)
  })
}

function updateXmlRow(rowId: string, update: Partial<Omit<XmlAttributeFilterRow, 'id'>>) {
  commit({
    ...state.value,
    xmlAttributeFilters: state.value.xmlAttributeFilters.map(row => row.id === rowId ? { ...row, ...update } : row)
  })
}
</script>

<template>
  <div class="flex min-h-0 flex-col">
    <div :class="['shrink-0 space-y-3', ui?.controls]">
      <slot name="controls-start" />

      <UPopover v-model:open="addMenuOpen" :content="{ side: 'bottom', align: 'start', sideOffset: 6 }">
        <UButton
          data-tour="editor-page-filter-add"
          block
          icon="i-lucide-plus"
          variant="outline"
          color="neutral"
        >
          Add filter
        </UButton>
        <template #content>
          <div class="w-80 space-y-2 p-2">
            <UInput
              v-model="addSearch"
              autofocus
              icon="i-lucide-search"
              placeholder="Search filters…"
              aria-label="Search filters"
            />
            <div class="max-h-72 space-y-1 overflow-y-auto">
              <UButton
                v-for="definition in filteredAddDefinitions"
                :key="definition.type"
                :icon="definition.icon"
                :disabled="definition.type !== 'xmlAttribute' && visibleFilterSet.has(definition.type as SingletonPageFilterType)"
                color="neutral"
                variant="ghost"
                class="h-auto w-full justify-start py-2 text-left"
                @click="selectFilter(definition.type)"
              >
                <span class="min-w-0">
                  <span class="block text-sm">{{ definition.label }}</span>
                  <span class="block truncate text-xs font-normal text-muted">{{ definition.description }}</span>
                </span>
              </UButton>
            </div>
          </div>
        </template>
      </UPopover>

      <div v-if="activeFilterCount > 1" class="flex items-center justify-between rounded-md bg-muted/30 p-2">
        <span class="text-xs font-medium text-muted">Combine with</span>
        <UFieldGroup size="xs">
          <UButton :color="state.filterOperator === 'and' ? 'primary' : 'neutral'" :variant="state.filterOperator === 'and' ? 'solid' : 'outline'" @click="setOperator('and')">
            AND
          </UButton>
          <UButton :color="state.filterOperator === 'or' ? 'primary' : 'neutral'" :variant="state.filterOperator === 'or' ? 'solid' : 'outline'" @click="setOperator('or')">
            OR
          </UButton>
        </UFieldGroup>
      </div>

      <slot name="controls-end" />
    </div>

    <div :class="['min-h-0 flex-1 space-y-3', ui?.body]">
      <div v-if="!hasRows && emptyText" class="py-8 text-center text-sm text-muted">
        {{ emptyText }}
      </div>

      <section
        v-for="type in visibleFilters"
        :key="type"
        class="space-y-3 rounded-lg border border-default p-3"
        :data-tour="type === 'labels' ? 'editor-page-filter-section-labels' : undefined"
      >
        <div class="flex items-center justify-between gap-2">
          <h4 class="text-xs font-semibold">
            {{ pageFilterLabel(type) }}
          </h4>
          <div class="flex items-center gap-1">
            <UFieldGroup size="xs" role="group" :aria-label="`${pageFilterLabel(type)} filter mode`">
              <UButton
                v-for="mode in filterModes"
                :key="mode.label"
                :label="mode.label"
                :color="isNegated(type) === mode.negated ? 'primary' : 'neutral'"
                :variant="isNegated(type) === mode.negated ? 'solid' : 'outline'"
                :aria-pressed="isNegated(type) === mode.negated"
                @click="setFilterMode(type, mode.negated)"
              />
            </UFieldGroup>
            <UButton
              icon="i-lucide-x"
              size="xs"
              variant="ghost"
              color="neutral"
              :aria-label="`Remove ${pageFilterLabel(type)} filter`"
              @click="removeFilter(type)"
            />
          </div>
        </div>

        <USelectMenu
          v-if="type === 'workflowStates'"
          v-model="workflowStates"
          :items="workflowStateOptions"
          multiple
          value-key="value"
          placeholder="Select page states…"
          class="w-full"
        />
        <USelect
          v-else-if="type === 'annotationPresence'"
          :model-value="state.annotationPresence ?? undefined"
          :items="annotationOptions"
          value-key="value"
          placeholder="Choose annotation presence…"
          class="w-full"
          @update:model-value="setAnnotationPresence"
        />
        <USelectMenu
          v-else-if="type === 'labels'"
          v-model="labelIds"
          :items="labelItems ?? []"
          multiple
          value-key="value"
          placeholder="Select labels…"
          class="w-full"
        />
        <template v-else-if="type === 'textSearch'">
          <UInput
            v-model="textSearch"
            icon="i-lucide-search"
            placeholder="Search words…"
            aria-label="Search words"
          />
          <p class="text-xs text-muted">
            Matches words in any text index, the same way workspace search does.
          </p>
        </template>
        <template v-else-if="type === 'textContent'">
          <UInput v-model="textContent" icon="i-lucide-search" placeholder="Search TextEquiv/Unicode…" />
          <p class="text-xs text-muted">
            Searches all indexed PAGE XML text content.
          </p>
        </template>
        <UCheckbox
          v-else-if="type === 'textMismatch'"
          v-model="hasTextMismatch"
          label="Only pages with a text-line mismatch"
        />
        <USelectMenu
          v-else-if="type === 'tags'"
          v-model="tags"
          :items="tagItems ?? []"
          multiple
          value-key="value"
          placeholder="Select tags…"
          class="w-full"
        />
        <template v-else-if="type === 'confidence'">
          <div class="flex justify-between text-xs text-muted">
            <span>Range</span><span>{{ confidenceRange[0].toFixed(2) }}–{{ confidenceRange[1].toFixed(2) }}</span>
          </div>
          <USlider
            v-model="confidenceRange"
            :min="0"
            :max="1"
            :step="0.01"
          />
          <USelectMenu
            v-model="confidenceElementTypes"
            :items="confidenceElementTypeOptions"
            multiple
            value-key="value"
            placeholder="All @conf element types"
            class="w-full"
          />
        </template>
        <template v-else-if="type === 'comments'">
          <UInput
            v-model="commentText"
            icon="i-lucide-search"
            placeholder="Search comments…"
            aria-label="Search comments"
          />
          <p class="text-xs text-muted">
            Leave empty to match any metadata or PAGE XML comment.
          </p>
        </template>
        <div v-else-if="type === 'changesRequested'" class="flex items-center justify-between gap-2">
          <UCheckbox v-model="changesRequested" label="Only pages with requested changes" />
        </div>
        <div v-else-if="type === 'openSubtasks'" class="flex items-center justify-between gap-2">
          <UCheckbox v-model="onlyWithOpenSubtasks" label="Only pages with my open tasks" />
          <UBadge
            v-if="openSubtaskCount !== undefined"
            color="warning"
            variant="subtle"
            size="xs"
          >
            {{ openSubtaskCount }}
          </UBadge>
        </div>
      </section>

      <section v-for="(row, index) in xmlRows" :key="row.id" class="space-y-3 rounded-lg border border-default p-3">
        <div class="flex items-center justify-between gap-2">
          <h4 class="text-xs font-semibold">
            PAGE XML attribute {{ index + 1 }}
          </h4>
          <div class="flex items-center gap-1">
            <UFieldGroup size="xs" role="group" :aria-label="`PAGE XML attribute ${index + 1} filter mode`">
              <UButton
                v-for="mode in filterModes"
                :key="mode.label"
                :label="mode.label"
                :color="Boolean(row.negated) === mode.negated ? 'primary' : 'neutral'"
                :variant="Boolean(row.negated) === mode.negated ? 'solid' : 'outline'"
                :aria-pressed="Boolean(row.negated) === mode.negated"
                @click="updateXmlRow(row.id, { negated: mode.negated })"
              />
            </UFieldGroup>
            <UButton
              icon="i-lucide-x"
              size="xs"
              variant="ghost"
              color="neutral"
              aria-label="Remove PAGE XML attribute filter"
              @click="removeFilter('xmlAttribute', row.id)"
            />
          </div>
        </div>
        <div class="grid grid-cols-2 gap-2">
          <UInputMenu
            :model-value="row.elementName"
            :items="elementSuggestions"
            mode="autocomplete"
            open-on-focus
            placeholder="Any element"
            aria-label="PAGE XML element name"
            @update:model-value="updateXmlRow(row.id, { elementName: String($event) })"
          />
          <UInputMenu
            :model-value="row.attributeName"
            :items="attributeSuggestionsFor(row)"
            mode="autocomplete"
            open-on-focus
            placeholder="Attribute name"
            aria-label="PAGE XML attribute name"
            @update:model-value="updateXmlRow(row.id, { attributeName: String($event) })"
          />
        </div>
        <USelect
          :model-value="row.operator"
          :items="xmlOperatorOptions"
          value-key="value"
          class="w-full"
          @update:model-value="updateXmlRow(row.id, { operator: $event })"
        />
        <UInput
          v-if="xmlAttributeOperatorTakesValue(row.operator)"
          :model-value="row.value"
          placeholder="Attribute value (case-sensitive)"
          @update:model-value="updateXmlRow(row.id, { value: String($event) })"
        />
        <p v-if="!row.attributeName.trim()" class="text-xs text-muted">
          Enter an attribute name to activate this filter.
        </p>
      </section>

      <slot name="body-end" />
    </div>
  </div>
</template>
