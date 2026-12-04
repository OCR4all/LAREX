<script setup lang="ts">
import type { WorkspaceTextSearchHit } from '@/types/search'
import { PAGE_WORKFLOW_STATE_META } from '@/utils/page-workflow-state'
import { formatConfidence, regionTypeLabel, textIndexLabel, textIndexRole } from '@/utils/text-search'

const emit = defineEmits<{
  'layout-change': []
}>()

const props = withDefaults(defineProps<{
  hit: WorkspaceTextSearchHit
  compact?: boolean
  showProjectName?: boolean
  showPageName?: boolean
  textFilter?: string | null
}>(), {
  compact: false,
  showProjectName: true,
  showPageName: true,
  textFilter: null
})

const imageLoaded = ref(false)
const imageFailed = ref(false)

watch(() => props.hit.previewUrl, () => {
  imageLoaded.value = false
  imageFailed.value = false
}, { immediate: true })

function handleImageLoad() {
  imageLoaded.value = true
  emit('layout-change')
}

function handleImageError() {
  imageFailed.value = true
  emit('layout-change')
}

const isCommentHit = computed(() => props.hit.matchedIndices.length === 0 && props.hit.textIndex == null)
const editorLink = computed(() => {
  const params = new URLSearchParams({
    projectId: props.hit.projectId,
    pageId: props.hit.pageId,
    editorMode: 'text',
    textView: 'textline'
  })
  const query = props.textFilter?.trim()
  if (query) {
    params.set(isCommentHit.value ? 'commentSearch' : 'textSearch', query)
  }
  return `/editor?${params.toString()}`
})
const projectLink = computed(() => `/project/${props.hit.projectId}`)

const pageStateMeta = computed(() => props.hit.pageState ? PAGE_WORKFLOW_STATE_META[props.hit.pageState] : null)
const partialMatchLabel = computed(() => {
  if (isCommentHit.value) return null
  if (props.hit.elementKind === 'WORD') return 'Matched in a word'
  if (props.hit.elementKind === 'GLYPH') return 'Matched in a glyph'
  return null
})
const scopeLabel = computed(() => {
  if (props.hit.textLineId) return 'Line'
  if (props.hit.regionId) return 'Region'
  return 'Page'
})

function roleOf(textIndex: number) {
  return textIndexRole(textIndex, props.hit.gtIndex, props.hit.recognitionIndices)
}

const matchColor = computed(() => {
  switch (props.hit.matchKind) {
    case 'fuzzy':
      return 'warning'
    case 'phrase':
      return 'secondary'
    default:
      return 'primary'
  }
})
</script>

<template>
  <article
    :class="compact
      ? 'rounded-xl bg-muted/10 p-3'
      : 'rounded-2xl bg-muted/10 p-5'"
  >
    <div :class="compact ? 'grid gap-3 md:grid-cols-[320px_minmax(0,1fr)]' : 'grid gap-5 lg:grid-cols-[minmax(0,520px)_minmax(0,1fr)]'">
      <div :class="compact ? 'relative overflow-hidden rounded-xl bg-elevated ring-1 ring-inset ring-default/60 min-h-44' : 'relative overflow-hidden rounded-xl bg-elevated ring-1 ring-inset ring-default/60 min-h-60'">
        <div v-if="hit.previewUrl && !imageFailed" :class="compact ? 'relative h-full min-h-40' : 'relative h-full min-h-52'">
          <USkeleton
            v-if="!imageLoaded"
            class="absolute inset-0 h-full w-full rounded-none"
          />
          <img
            :src="hit.previewUrl"
            alt=""
            class="h-full w-full object-contain bg-default/80 p-3"
            :class="imageLoaded ? 'opacity-100' : 'opacity-0'"
            @load="handleImageLoad"
            @error="handleImageError"
          >
        </div>
        <div v-else class="flex h-full min-h-32 items-center justify-center text-sm text-muted">
          No preview
        </div>
      </div>

      <div :class="compact ? 'min-w-0 space-y-2.5' : 'min-w-0 space-y-3.5'">
        <div class="flex flex-wrap items-center gap-2">
          <UBadge :color="matchColor" variant="subtle">
            {{ hit.matchKind }}
          </UBadge>
          <span v-if="showPageName" class="text-sm font-medium text-highlighted truncate">{{ hit.pageName }}</span>
          <span v-if="showPageName && showProjectName" class="text-sm text-muted">/</span>
          <span v-if="showProjectName" class="text-sm text-muted truncate">{{ hit.projectName }}</span>
        </div>

        <div class="flex flex-wrap items-center gap-1.5 font-sans">
          <UBadge
            v-if="pageStateMeta"
            :color="pageStateMeta.color"
            :icon="pageStateMeta.icon"
            variant="outline"
            size="sm"
          >
            {{ pageStateMeta.label }}
          </UBadge>
          <UBadge
            v-for="regionType in hit.regionTypes"
            :key="regionType.token"
            color="neutral"
            variant="outline"
            size="sm"
            icon="i-lucide-square-dashed"
          >
            {{ regionTypeLabel(regionType.kind, regionType.type) }}
          </UBadge>
          <UBadge
            v-for="textIndex in hit.matchedIndices"
            :key="`matched-${textIndex}`"
            color="primary"
            variant="subtle"
            size="sm"
          >
            {{ textIndexLabel(textIndex) }}<template v-if="roleOf(textIndex)">
              · {{ roleOf(textIndex) }}
            </template>
          </UBadge>
          <UBadge
            v-if="hit.comments.length"
            color="info"
            variant="subtle"
            size="sm"
            icon="i-lucide-message-square"
          >
            {{ hit.comments.length === 1 ? '1 comment' : `${hit.comments.length} comments` }}
          </UBadge>
          <span v-if="hit.variants.length <= 1 && formatConfidence(hit.confidence)" class="text-xs tabular-nums text-muted">
            Confidence {{ formatConfidence(hit.confidence) }}
          </span>
          <span v-if="partialMatchLabel" class="text-xs text-muted">{{ partialMatchLabel }}</span>
        </div>

        <!-- SearchService escapes source text before adding the supported <mark> tags. -->
        <!-- eslint-disable vue/no-v-html -->
        <figure
          v-if="isCommentHit"
          class="rounded-lg border-l-4 border-info bg-info/5 px-4 py-3"
        >
          <figcaption class="mb-1.5 flex items-center gap-1.5 text-xs font-medium text-info font-sans">
            <UIcon name="i-lucide-message-square-quote" class="size-4" />
            Comment on this {{ scopeLabel.toLowerCase() }}
          </figcaption>
          <blockquote
            :class="compact ? 'text-base leading-6 text-highlighted break-words font-sans' : 'text-lg leading-7 text-highlighted break-words font-sans'"
            v-html="hit.snippetHtml"
          />
        </figure>
        <div
          v-else
          :class="compact ? 'text-base leading-6 text-highlighted break-words font-junicode' : 'text-lg leading-7 text-highlighted break-words font-junicode'"
          v-html="hit.snippetHtml"
        />

        <div
          v-if="hit.variants.length > (isCommentHit ? 0 : 1)"
          class="overflow-hidden rounded-lg ring-1 ring-inset ring-default/60"
        >
          <div class="border-b border-default/60 bg-elevated/60 px-3 py-1.5 text-xs font-medium text-muted font-sans">
            {{ isCommentHit ? `${scopeLabel} text` : 'All text variants' }}
          </div>
          <div
            v-for="(variant, variantIndex) in hit.variants"
            :key="`${variant.textIndex}-${variantIndex}`"
            class="grid grid-cols-[7.5rem_minmax(0,1fr)_auto] items-baseline gap-3 px-3 py-1.5 text-base"
            :class="variant.matched ? 'bg-primary/5' : ''"
          >
            <span class="flex items-center gap-1 text-xs font-sans" :class="variant.matched ? 'text-highlighted font-medium' : 'text-muted'">
              {{ textIndexLabel(variant.textIndex) }}
              <UBadge
                v-if="roleOf(variant.textIndex)"
                size="xs"
                color="neutral"
                variant="subtle"
              >
                {{ roleOf(variant.textIndex) }}
              </UBadge>
            </span>
            <span
              class="break-words font-junicode"
              :class="variant.matched ? 'text-toned' : 'text-muted'"
              v-html="variant.html"
            />
            <span class="text-xs tabular-nums text-muted font-sans">{{ formatConfidence(variant.confidence) }}</span>
          </div>
        </div>
        <!-- eslint-enable vue/no-v-html -->

        <div
          v-if="hit.comments.length"
          class="space-y-1 rounded-lg bg-info/5 px-3 py-2 ring-1 ring-inset ring-info/20"
        >
          <div
            v-for="(comment, commentIndex) in hit.comments"
            :key="commentIndex"
            class="flex gap-2 text-sm text-toned font-sans"
          >
            <UIcon name="i-lucide-message-square" class="mt-0.5 size-4 shrink-0 text-info" />
            <span class="break-words">{{ comment }}</span>
          </div>
        </div>

        <div class="flex flex-wrap gap-2">
          <UButton
            size="sm"
            icon="i-lucide-square-arrow-out-up-right"
            :to="editorLink"
            target="_blank"
            class="font-sans"
          >
            Open in Editor
          </UButton>
          <UButton
            size="sm"
            color="neutral"
            variant="outline"
            icon="i-lucide-folder-open"
            :to="projectLink"
            target="_blank"
            class="font-sans"
          >
            Open Project
          </UButton>
        </div>
      </div>
    </div>
  </article>
</template>
