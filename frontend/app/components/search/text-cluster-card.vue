<script setup lang="ts">
import type { WorkspaceTextSearchClusterGroup } from '@/types/search'

const emit = defineEmits<{
  'layout-change': []
}>()

defineProps<{
  group: WorkspaceTextSearchClusterGroup
  textFilter?: string | null
}>()

const openPages = ref<string[]>([])

function countLabel(count: number, noun: string) {
  return `${count} ${noun}${count === 1 ? '' : 's'}`
}

watch(() => [...openPages.value], async () => {
  await nextTick()
  emit('layout-change')
})
</script>

<template>
  <section class="space-y-3">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div class="min-w-0">
        <div class="truncate text-sm font-semibold text-highlighted">
          {{ group.projectName }}
        </div>
        <div class="text-xs text-muted">
          {{ countLabel(group.hitCount, 'hit') }} on {{ countLabel(group.pages.length, 'page') }}
        </div>
      </div>

      <UButton
        size="xs"
        color="neutral"
        variant="ghost"
        icon="i-lucide-folder-open"
        :to="`/project/${group.projectId}`"
        target="_blank"
      >
        Open project
      </UButton>
    </div>

    <UAccordion
      v-model="openPages"
      type="multiple"
      :items="group.pages.map(page => ({
        value: page.pageId,
        label: page.pageName,
        icon: 'i-lucide-file-text',
        hitCount: page.hitCount
      }))"
      :ui="{
        root: 'divide-y divide-default overflow-hidden rounded-md border border-default bg-default',
        item: 'border-b-0',
        trigger: 'px-3 py-2.5 hover:bg-elevated/50',
        leadingIcon: 'size-4 text-muted',
        trailingIcon: 'size-4 text-muted',
        content: 'border-t border-default bg-neutral-50/70 dark:bg-neutral-900',
        body: 'space-y-3 p-3'
      }"
    >
      <template #default="{ item }">
        <span class="flex min-w-0 flex-1 items-baseline gap-2">
          <span class="truncate text-sm font-medium text-highlighted">{{ item.label }}</span>
          <span class="shrink-0 text-xs text-muted">{{ countLabel(item.hitCount, 'hit') }}</span>
        </span>
      </template>

      <template #body="{ item }">
        <SearchTextHitCard
          v-for="hit in group.pages.find(page => page.pageId === item.value)?.hits ?? []"
          :key="`${group.projectId}-${hit.pageId}-${hit.textLineId || hit.regionId || hit.pageId}-${hit.score}`"
          :hit="hit"
          :text-filter="textFilter"
          compact
          :show-project-name="false"
          :show-page-name="false"
          @layout-change="emit('layout-change')"
        />
      </template>
    </UAccordion>
  </section>
</template>
