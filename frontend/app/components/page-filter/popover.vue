<script setup lang="ts">
import type { PageFilterState, PageFilterType, XmlAttributeWithCount } from '@/utils/page-filter'
import { activePageFilterCount, hasPageFilterRows } from '@/utils/page-filter'

const props = defineProps<{
  summary?: string
  loading?: boolean
  error?: string | null
  labelItems?: Array<{ label: string, value: string }>
  tagItems?: Array<{ label: string, value: string, count?: number }>
  xmlAttributes?: XmlAttributeWithCount[]
  excludedTypes?: PageFilterType[]
}>()

const emit = defineEmits<{ clear: [] }>()

const state = defineModel<PageFilterState>({ required: true })
const isOpen = defineModel<boolean>('open', { default: false })

const activeCount = computed(() => activePageFilterCount(state.value))
const hasRows = computed(() => hasPageFilterRows(state.value))
</script>

<template>
  <UPopover v-model:open="isOpen" :content="{ side: 'bottom', align: 'start', sideOffset: 8 }">
    <UTooltip :text="activeCount ? `${activeCount} page ${activeCount === 1 ? 'filter' : 'filters'} active` : 'Filter pages'">
      <UChip
        :show="activeCount > 0"
        :text="activeCount"
        size="3xl"
        color="primary"
      >
        <UButton
          icon="i-lucide-funnel"
          :color="activeCount ? 'primary' : 'neutral'"
          :variant="activeCount ? 'outline' : 'ghost'"
          :aria-label="activeCount ? `Page filters, ${activeCount} active` : 'Filter pages'"
        />
      </UChip>
    </UTooltip>

    <template #content>
      <PageFilterBuilder
        v-model="state"
        class="max-h-[min(82vh,760px)] w-96 overflow-hidden"
        :label-items="props.labelItems"
        :tag-items="props.tagItems"
        :xml-attributes="props.xmlAttributes"
        :excluded-types="props.excludedTypes"
        empty-text="Add a filter to narrow the page list."
        :ui="{ controls: 'border-b border-default p-4', body: 'overflow-y-auto p-4' }"
      >
        <template #controls-start>
          <div class="flex items-center justify-between gap-3">
            <div>
              <h3 class="text-sm font-semibold">
                Page filters
              </h3>
              <p v-if="summary" class="text-xs text-muted">
                {{ summary }}
              </p>
            </div>
            <UButton
              v-if="hasRows"
              size="xs"
              variant="ghost"
              color="neutral"
              @click="emit('clear')"
            >
              Clear all
            </UButton>
          </div>
        </template>

        <template #controls-end>
          <div v-if="loading" class="flex items-center gap-2 text-xs text-muted" role="status">
            <UIcon name="i-lucide-loader-2" class="animate-spin" /> Updating results…
          </div>
          <UAlert
            v-if="error"
            color="warning"
            icon="i-lucide-triangle-alert"
            :description="error"
          />
        </template>
      </PageFilterBuilder>
    </template>
  </UPopover>
</template>
