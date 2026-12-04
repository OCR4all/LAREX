<script setup lang="ts" generic="T extends string | number">
import type { SearchFacetItem } from '@/types/search'

const props = defineProps<{
  title: string
  items: SearchFacetItem<T>[]
  selected: T[]
  emptyText?: string
}>()

const emit = defineEmits<{
  'update:selected': [value: T[]]
}>()

const selectedSet = computed(() => new Set<T>(props.selected))

function toggle(value: T, checked: boolean | 'indeterminate') {
  const next = props.selected.filter(entry => entry !== value)
  if (checked === true) next.push(value)
  emit('update:selected', next)
}
</script>

<template>
  <section class="space-y-2">
    <div class="flex items-center justify-between gap-2">
      <h3 class="text-xs font-semibold uppercase tracking-wide text-muted">
        {{ title }}
      </h3>
      <UButton
        v-if="selected.length"
        size="xs"
        color="neutral"
        variant="link"
        class="p-0"
        @click="emit('update:selected', [])"
      >
        Clear
      </UButton>
    </div>

    <p v-if="items.length === 0" class="text-xs text-muted">
      {{ emptyText ?? 'No values in these results.' }}
    </p>

    <ul v-else class="max-h-56 space-y-1 overflow-y-auto pr-1">
      <li
        v-for="item in items"
        :key="String(item.value)"
        class="flex items-center justify-between gap-2"
      >
        <UCheckbox
          :model-value="selectedSet.has(item.value)"
          class="min-w-0"
          :ui="{ label: 'truncate text-sm font-normal', wrapper: 'min-w-0' }"
          :label="item.label"
          @update:model-value="toggle(item.value, $event)"
        />
        <span class="shrink-0 text-xs tabular-nums text-muted">{{ item.count }}</span>
      </li>
    </ul>
  </section>
</template>
