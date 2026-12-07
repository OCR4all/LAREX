<script setup lang="ts">
import * as z from 'zod'
import type { FormSubmitEvent } from '@nuxt/ui'
import { LazyProjectSlideoverExportTarget, LazyUiConfirmSlideover } from '#components'
import type {
  ProjectPackageCreateReleaseRequest,
  ProjectPackageEmbeddedOutputRequest,
  ProjectPackageRelease,
  ProjectReleaseDocxOptions,
  ProjectReleaseExportFormat,
  ProjectReleaseSpreadsheetProfile
} from '@/types/project-package-release'
import type { Page } from '@/types/project-page'
import { PAGE_XML_PRIMARY_VERSION } from '@/utils/project-export'

type ExportDialogResult = {
  targetPageXmlVersion: string
  includeXmlHistory: boolean
  embeddedOutputs: ProjectPackageEmbeddedOutputRequest[]
}

const props = withDefaults(defineProps<{
  projectId: string
  suggestedTag?: string
  imageVariantPages?: Page[]
}>(), {
  imageVariantPages: () => []
})

const emit = defineEmits<{ close: [string | null] }>()

const toast = useToast()
const overlay = useOverlay()
const backgroundDownloads = useBackgroundDownloads()
const exportTargetSlideover = overlay.create(LazyProjectSlideoverExportTarget)
const confirmSlideover = overlay.create(LazyUiConfirmSlideover)
const { selectedWorkspace } = await useWorkspaceBootstrap()

const schema = z.object({
  versionTag: z.string().max(128, { error: 'Release tag is too long' }).optional().or(z.literal('')),
  notes: z.string().max(4000, { error: 'Release notes are too long' }).optional().or(z.literal(''))
})

type Schema = z.output<typeof schema>

const state = reactive<Schema>({
  versionTag: props.suggestedTag || '',
  notes: ''
})

const formId = useId()
const creating = ref(false)
const options = ref<ExportDialogResult>({
  targetPageXmlVersion: PAGE_XML_PRIMARY_VERSION,
  includeXmlHistory: true,
  embeddedOutputs: []
})

const embeddedSummary = computed(() => {
  if (options.value.embeddedOutputs.length === 0) return 'No embedded outputs'
  return options.value.embeddedOutputs.map(output => formatLabel(output.format)).join(', ')
})

async function openPackageOptions() {
  const selector = exportTargetSlideover.open({
    mode: 'package',
    title: 'Release Package Options',
    description: 'Releases always freeze the full project. Choose the PAGE XML target and optional embedded outputs.',
    initialTargetVersion: options.value.targetPageXmlVersion,
    initialIncludeXmlHistory: options.value.includeXmlHistory,
    initialEmbeddedFormats: options.value.embeddedOutputs.map(output => output.format),
    initialEmbeddedTxtPageDelimiters: textOutput()?.includePageDelimiters ?? false,
    initialEmbeddedTxtTextLevel: textOutput()?.textLevel ?? 'PAGE',
    initialEmbeddedTxtTextVariantIndex: Number.isFinite(textOutput()?.textVariantIndex) ? Number(textOutput()?.textVariantIndex) : undefined,
    initialTextFallback: options.value.embeddedOutputs.every(output => output.textFallback !== false),
    initialPdfProfile: pdfOutput()?.pdfProfile ?? 'SEARCHABLE',
    initialImageVariantSelection: pdfOutput()?.imageVariantSelection ?? undefined,
    imageVariantPages: props.imageVariantPages,
    initialTeiProfile: teiOutput()?.teiProfile ?? 'STANDARD',
    initialSpreadsheetProfiles: spreadsheetOutput()?.spreadsheetProfiles ?? ['PAGE_METADATA'],
    initialDocxOptions: normalizeDocxOptions(docxOutput()?.docxOptions) ?? {
      preserveLineBreaks: true,
      forcePageBreaks: true,
      includeImageNames: false,
      markUnclearWords: false,
      unclearConfidenceThreshold: 0.75
    },
    confirmLabel: 'Use Options'
  })

  const result = await selector.result as {
    targetPageXmlVersion: string
    includeXmlHistory: boolean
    embeddedOutputs: ProjectPackageEmbeddedOutputRequest[]
  } | null

  if (!result) return
  options.value = {
    targetPageXmlVersion: result.targetPageXmlVersion || PAGE_XML_PRIMARY_VERSION,
    includeXmlHistory: result.includeXmlHistory,
    embeddedOutputs: normalizeEmbeddedOutputs(result.embeddedOutputs)
  }
}

function textOutput() {
  return options.value.embeddedOutputs.find(output => output.format === 'TXT')
}

function pdfOutput() {
  return options.value.embeddedOutputs.find(output => output.format === 'PDF')
}

function teiOutput() {
  return options.value.embeddedOutputs.find(output => output.format === 'TEI')
}

function spreadsheetOutput() {
  return options.value.embeddedOutputs.find(output => output.format === 'CSV' || output.format === 'XLSX')
}

function docxOutput() {
  return options.value.embeddedOutputs.find(output => output.format === 'DOCX')
}

function formatLabel(format: ProjectReleaseExportFormat) {
  if (format === 'FINE_READER_XML') return 'FineReader XML'
  if (format === 'HOCR') return 'hOCR'
  return format.replaceAll('_', ' ')
}

function normalizeEmbeddedOutputs(outputs: ProjectPackageEmbeddedOutputRequest[]) {
  return outputs.map(output => ({
    format: output.format,
    includePageDelimiters: output.includePageDelimiters,
    textLevel: output.textLevel,
    textVariantIndex: Number.isFinite(output.textVariantIndex) ? Number(output.textVariantIndex) : undefined,
    textFallback: output.textFallback ?? undefined,
    pdfProfile: output.pdfProfile,
    teiProfile: output.teiProfile,
    spreadsheetProfiles: normalizeSpreadsheetProfiles(output.spreadsheetProfiles),
    docxOptions: normalizeDocxOptions(output.docxOptions),
    imageVariantSelection: output.imageVariantSelection ?? undefined
  }))
}

function normalizeSpreadsheetProfiles(profiles?: ProjectReleaseSpreadsheetProfile[] | null) {
  return Array.isArray(profiles) ? profiles : undefined
}

function normalizeDocxOptions(options?: ProjectReleaseDocxOptions | null) {
  if (!options) return undefined
  const unclearConfidenceThreshold = typeof options.unclearConfidenceThreshold === 'number'
    && Number.isFinite(options.unclearConfidenceThreshold)
    ? Math.min(1, Math.max(0, options.unclearConfidenceThreshold))
    : 0.75
  return {
    preserveLineBreaks: options.preserveLineBreaks ?? true,
    forcePageBreaks: options.forcePageBreaks ?? true,
    includeImageNames: options.includeImageNames ?? false,
    markUnclearWords: options.markUnclearWords ?? false,
    unclearConfidenceThreshold
  }
}

async function confirmLegacyPageXmlVersion(): Promise<boolean> {
  if (options.value.targetPageXmlVersion === PAGE_XML_PRIMARY_VERSION) {
    return true
  }

  const confirmation = confirmSlideover.open({
    title: 'Confirm Legacy PAGE XML Export',
    message: 'Releasing with an older PAGE XML schema may drop data that only PAGE 2024 can hold. Continue anyway?',
    confirmLabel: 'Release anyway',
    confirmColor: 'warning',
    confirmIcon: 'i-lucide-triangle-alert'
  })

  return await confirmation.result as boolean
}

async function onSubmit(event: FormSubmitEvent<Schema>) {
  if (!selectedWorkspace.value) return
  if (!await confirmLegacyPageXmlVersion()) return

  const workspaceId = selectedWorkspace.value
  creating.value = true
  const payload: ProjectPackageCreateReleaseRequest = {
    versionTag: event.data.versionTag?.trim() || null,
    notes: event.data.notes?.trim() || null,
    targetPageXmlVersion: options.value.targetPageXmlVersion,
    includeXmlHistory: options.value.includeXmlHistory,
    embeddedOutputs: options.value.embeddedOutputs
  }

  const releaseJob = backgroundDownloads.runBackgroundJob({
    title: 'Creating project release',
    subtitle: payload.versionTag || 'Next release',
    statusLabel: 'Generating',
    completedLabel: 'Created',
    icon: 'i-lucide-package-plus',
    retryable: false,
    task: async () => await $fetch<ProjectPackageRelease>(`/api/workspaces/${workspaceId}/projects/${props.projectId}/releases`, {
      method: 'POST',
      body: payload
    })
  })

  emit('close', null)

  try {
    const release = await releaseJob

    toast.add({
      title: 'Release created',
      description: `${release.versionTag} is now frozen and downloadable.`,
      color: 'success'
    })

    await refreshNuxtData(wsKey(workspaceId, 'projects', props.projectId, 'releases'))
  } catch (error: unknown) {
    toast.add({
      title: 'Release failed',
      description: extractApiErrorMessage(error, 'Failed to create release'),
      color: 'error'
    })
  } finally {
    creating.value = false
  }
}
</script>

<template>
  <UiResponsiveSlideover
    header-accent
    :close="{ onClick: () => emit('close', null) }"
  >
    <template #header>
      <UiSlideoverHeader title="Create Release" icon="i-lucide-package" description="Package a frozen snapshot of this project." />
    </template>

    <template #body>
      <div class="space-y-5">
        <UAlert
          color="primary"
          variant="soft"
          icon="i-lucide-box"
          title="Full-project snapshot"
          description="Releases always freeze the full project. Current page selection is ignored."
        />

        <UForm
          :id="formId"
          :schema="schema"
          :state="state"
          class="space-y-5"
          @submit="onSubmit"
        >
          <UFormField
            label="Release tag"
            name="versionTag"
            hint="Leave blank to use the next version tag automatically."
          >
            <UInput
              v-model="state.versionTag"
              placeholder="e.g. v3 or training-baseline-2026-04"
            />
          </UFormField>

          <UFormField label="Release notes" name="notes">
            <UTextarea
              v-model="state.notes"
              :rows="6"
              placeholder="What changed in this release and what should downstream jobs know?"
            />
          </UFormField>
        </UForm>

        <section class="space-y-3 rounded-lg border border-default p-4">
          <div class="flex items-center justify-between gap-3">
            <div>
              <h3 class="font-medium text-highlighted">
                Package options
              </h3>
              <p class="text-sm text-muted">
                Target PAGE XML and optional embedded outputs for this frozen package.
              </p>
            </div>

            <UButton
              color="neutral"
              variant="outline"
              icon="i-lucide-sliders-horizontal"
              @click="openPackageOptions"
            >
              Configure
            </UButton>
          </div>

          <div class="grid gap-3 sm:grid-cols-3">
            <div class="rounded-lg border border-default p-3">
              <div class="text-xs uppercase tracking-wide text-muted">
                Target PAGE XML
              </div>
              <div class="mt-1 text-sm text-highlighted">
                {{ options.targetPageXmlVersion }}
              </div>
            </div>
            <div class="rounded-lg border border-default p-3">
              <div class="text-xs uppercase tracking-wide text-muted">
                XML history
              </div>
              <div class="mt-1 text-sm text-highlighted">
                {{ options.includeXmlHistory ? 'Included' : 'Not included' }}
              </div>
            </div>
            <div class="rounded-lg border border-default p-3">
              <div class="text-xs uppercase tracking-wide text-muted">
                Embedded outputs
              </div>
              <div class="mt-1 text-sm text-highlighted">
                {{ embeddedSummary }}
              </div>
            </div>
          </div>
        </section>
      </div>
    </template>

    <template #footer>
      <div class="flex justify-end gap-2">
        <UiDialogAction
          shortcut="cancel"
          color="neutral"
          variant="ghost"
          @click="emit('close', null)"
        >
          Cancel
        </UiDialogAction>
        <UiDialogAction
          shortcut="primary"
          type="submit"
          :form="formId"
          color="primary"
          icon="i-lucide-tag"
          :loading="creating"
        >
          Create Release
        </UiDialogAction>
      </div>
    </template>
  </UiResponsiveSlideover>
</template>
