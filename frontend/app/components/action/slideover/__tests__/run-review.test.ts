import { useTablePagination } from '@/composables/use-table-pagination'
import * as actionRunStatus from '@/utils/action-run-status'
import { readFileSync } from 'node:fs'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { compileScript, compileTemplate, parse } from 'vue/compiler-sfc'
import { ModuleKind, transpileModule } from 'typescript'
import * as Vue from 'vue'
import * as apiError from '@/utils/api-error'
import * as impactHelpers from '@/utils/action-impact'
import * as inputRequirements from '@/utils/action-input-requirements'
import * as parameterHelpers from '@/utils/action-parameter-values'
import type { ActionDefinition, ActionRun, ActionRunImpact, ExecutableActionProcessor } from '@/types/action'

// Compile the production setup script without mounting Nuxt or touching project data.
// Requests are mocked; these tests exercise the actual review/start/retry state machine.
const descriptor = parse(readFileSync(new URL('../run.vue', import.meta.url), 'utf8')).descriptor
const script = compileScript(descriptor, { id: 'run-review-test' })
const compiled = transpileModule(script.content, {
  compilerOptions: { module: ModuleKind.CommonJS }
}).outputText
// Render the production bulk selector with the real setup state. This also checks
// disabled bindings and update handlers, which setup-only tests cannot exercise.
const template = descriptor.template!.content
const bulkItemsOffset = template.indexOf(':items="imageVariantOptions"')
const bulkSelector = template.slice(template.lastIndexOf('<USelectMenu', bulkItemsOffset), template.indexOf('/>', bulkItemsOffset) + 2)
const pageListOffset = template.indexOf('<ActionImageVariantPageList')
const pageList = template.slice(pageListOffset, template.indexOf('/>', pageListOffset) + 2)
function compileControl(source: string) {
  const controlTemplate = compileTemplate({
    id: 'run-review-control-test', filename: 'run.vue', source,
    compilerOptions: { bindingMetadata: script.bindings }
  })
  const controlExports: { render?: (...args: unknown[]) => Vue.VNode } = {}
  new Function('require', 'exports', transpileModule(controlTemplate.code, {
    compilerOptions: { module: ModuleKind.CommonJS }
  }).outputText)(() => ({ ...Vue, resolveComponent: (name: string) => name }), controlExports)
  return (setup: ReviewSetup) => controlExports.render!({}, [], {}, Vue.proxyRefs(setup), {}, {})
}
const renderBulkSelector = compileControl(bulkSelector)
const renderPageImageList = compileControl(pageList)
const skippedPagesModal = {}
const dependencies: Record<string, unknown> = {
  'vue': Vue,
  '@/components/action/start-button.vue': { default: {} },
  '@/components/action/modal/skipped-pages.vue': { default: skippedPagesModal },
  '@/utils/action-run-status': actionRunStatus,
  '@/utils/api-error': apiError,
  '@/utils/action-impact': impactHelpers,
  '@/utils/action-input-requirements': inputRequirements,
  '@/utils/action-parameter-values': parameterHelpers,
  '@/composables/editor/use-canvas-interaction-blocker': { useBlockEditorCanvasInteractions: () => {} }
}
interface ReviewSetup {
  automaticImages: Vue.Ref<boolean>
  submittedImageVariantSelection: Vue.ComputedRef<unknown>
  imageVariantOptions: Vue.ComputedRef<Array<{ label: string, value: string }>>
  incompatibleScopedPages: Vue.ComputedRef<unknown[]>
  view: Vue.Ref<'choose' | 'configure' | 'history'>
  viewHeader: Vue.Ref<HTMLElement | null>
  canStart: Vue.ComputedRef<boolean>
  scope: Vue.Ref<'all' | 'selection'>
  targetSummary: Vue.ComputedRef<string>
  multipleImages: Vue.ComputedRef<boolean>
  selectedImageVariants: Vue.Ref<string[]>
  pageImageVariants: Record<string, string[]>
  imageVariantMode: Vue.Ref<'global' | 'perPage'>
  perPageImagesOpen: Vue.Ref<boolean>
  perPageImageRows: Vue.ComputedRef<unknown[]>
  imageVariantDescription: Vue.ComputedRef<string>
  differingImageVariantPages: Vue.ComputedRef<unknown[]>
  pageImageVariantsDiffer: (pageId: string) => boolean
  setPerPageImagesOpen: (open: boolean) => void
  selectPageImageVariants: (pageId: string, value: unknown) => void
  fallbackImage: Vue.Ref<boolean>
  scopeWarnings: Vue.ComputedRef<Array<{ title: string }>>
  imageWarnings: Vue.ComputedRef<Array<{ title: string }>>
  scopedPages: Vue.ComputedRef<unknown[]>
  lockNote: Vue.ComputedRef<string | null>
  changeAction: () => void
  openHistory: () => void
  backFromHistory: () => void
  actionSearch: Vue.Ref<string>
  selectedActionTags: Vue.Ref<string[]>
  selectedActionTypes: Vue.Ref<Array<'ACTION' | 'WORKFLOW'>>
  hasActionFilters: Vue.ComputedRef<boolean>
  actionTablePage: Vue.Ref<number>
  actionNameDescending: Vue.Ref<boolean>
  selectedProcessorId: Vue.Ref<string>
  selectedProcessor: Vue.ComputedRef<ExecutableActionProcessor | null>
  filteredActionProcessors: Vue.ComputedRef<ExecutableActionProcessor[]>
  visibleActionProcessors: Vue.ComputedRef<ExecutableActionProcessor[]>
  actionTagOptions: Vue.ComputedRef<string[]>
  selectAction: (item: ExecutableActionProcessor) => void
  clearActionFilters: () => void
  processors: Vue.Ref<ExecutableActionProcessor[]>
  loadProcessors: () => Promise<void>
  parameterValues: Record<string, string>
  impact: Vue.Ref<ActionRunImpact | null>
  impactLoading: Vue.Ref<boolean>
  impactError: Vue.Ref<string | null>
  impactErrorReasons: Vue.Ref<string[]>
  excludedPageIds: Vue.Ref<string[]>
  includedImpactPages: Vue.ComputedRef<unknown[]>
  startRun: () => Promise<void>
  retryRun: (run: ActionRun) => Promise<void>
  confirmReviewedRun: () => Promise<void>
  resetReview: () => void
  close: () => void
  workflowStarted: () => void
  setPageIncluded: (pageId: string, included: boolean) => void
}
const exportsObject: { default?: { setup: (props: unknown, context: unknown) => ReviewSetup } } = {}
new Function('require', 'exports', compiled)((id: string) => {
  if (!(id in dependencies)) throw new Error(`Unexpected dependency: ${id}`)
  return dependencies[id]
}, exportsObject)

const preview: ActionRunImpact = {
  target: 'PAGE', skippedPages: [], pages: [
    { pageId: 'affected', name: 'Affected', affected: true, affectedLevels: ['TEXT'], warningPrecision: 'DECLARED',
      targetSelection: { pageId: 'affected', regionIds: [], textLineIds: [] } },
    { pageId: 'safe', name: 'Safe', affected: false, affectedLevels: [], warningPrecision: 'DECLARED',
      targetSelection: { pageId: 'safe', regionIds: [], textLineIds: [] } }
  ]
}
const processor: ActionDefinition = {
  id: 'processor', processorKey: 'processor', name: 'Processor', description: null, yaml: '', endpointUrl: '',
  endpointTimeoutSeconds: 30, kind: 'PROCESSING', executeRole: 'CURATOR', lockMode: 'PAGES', tags: [], targets: ['PAGE'],
  inputs: { images: { level: 'NONE', requiredForTargets: [] }, xml: { level: 'OPTIONAL', requiredForTargets: [] } },
  acceptsImages: false, acceptsXml: true, outputsImages: false, outputsXml: true, outputsFiles: false, overwrites: {},
  enabled: true, global: true, created: '', updated: '', trainingSplits: null, parameters: {}
}

describe('Action run review flow', () => {
  const fetch = vi.fn()
  const addToast = vi.fn()
  const openDetails = vi.fn()
  const createOverlay = vi.fn(() => ({ open: openDetails }))
  const emit = vi.fn()
  let scope: Vue.EffectScope
  let setup: ReviewSetup

  beforeEach(() => {
    vi.clearAllMocks()
    vi.stubGlobal('useTablePagination', useTablePagination)
    vi.stubGlobal('$fetch', fetch)
    vi.stubGlobal('useToast', () => ({ add: addToast }))
    vi.stubGlobal('useOverlay', () => ({ create: createOverlay }))
    vi.stubGlobal('useActionRunsStore', () => ({ runsArray: [], upsertRun: vi.fn() }))
    vi.stubGlobal('onMounted', () => {})
    scope = Vue.effectScope()
    setup = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project', pageIds: ['affected', 'safe'],
      pages: preview.pages.map(page => ({ id: page.pageId, name: page.name, xmlFileCount: 1, imageCount: 1 }))
    }, { expose: () => {}, emit }))!
    expect(setup.view.value).toBe('choose')
    setup.processors.value = [{ assignmentId: null, processor, executable: true, blockedReason: null }]
    setup.selectAction(setup.processors.value[0]!)
  })

  afterEach(() => {
    scope.stop()
    vi.unstubAllGlobals()
  })

  it('automatically selects compatible types across differently named variants and omits optional missing images', async () => {
    const typedSetup = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project',
      pages: [
        { id: 'one', name: 'One', imageCount: 2, xmlFileCount: 1, imageVariants: [
          { id: 'color', fileName: 'color.png', variant: 'original', imageType: 'COLOR' },
          { id: 'binary-one', fileName: 'binary.png', variant: 'processed', imageType: 'BINARY' }
        ] },
        { id: 'two', name: 'Two', imageCount: 1, xmlFileCount: 1, imageVariants: [
          { id: 'binary-two', fileName: 'binary.png', variant: 'thresholded', imageType: 'BINARY' }
        ] },
        { id: 'three', name: 'Three', imageCount: 1, xmlFileCount: 1, imageVariants: [
          { id: 'gray', fileName: 'gray.png', variant: 'original', imageType: 'GRAYSCALE' }
        ] }
      ]
    }, { expose: () => {}, emit }))!
    const typedProcessor = { ...processor, id: 'typed', acceptsImages: true, inputs: {
      images: { level: 'OPTIONAL' as const, requiredForTargets: [], imageTypes: ['BINARY' as const] },
      xml: { level: 'OPTIONAL' as const, requiredForTargets: [] }
    } }
    typedSetup.processors.value = [{ assignmentId: null, processor: typedProcessor, executable: true, blockedReason: null }]
    typedSetup.selectAction(typedSetup.processors.value[0]!)
    await Vue.nextTick()
    expect(typedSetup.automaticImages.value).toBe(true)
    expect(typedSetup.submittedImageVariantSelection.value).toBeNull()
    expect(typedSetup.imageVariantOptions.value.map(option => option.value)).toEqual(['processed', 'thresholded'])
    expect(typedSetup.incompatibleScopedPages.value).toHaveLength(0)
    expect(typedSetup.imageWarnings.value).toHaveLength(0)
    typedSetup.processors.value = [{ assignmentId: null, processor: { ...typedProcessor, inputs: {
      ...typedProcessor.inputs, images: { ...typedProcessor.inputs.images, level: 'REQUIRED' }
    } }, executable: true, blockedReason: null }]
    await Vue.nextTick()
    expect(typedSetup.incompatibleScopedPages.value).toHaveLength(1)
    expect(typedSetup.imageWarnings.value[0]?.title).toContain('accepted type')
  })

  it.each([false, true])('lets a bulk color selection replace per-page variants for multiple pages (multiple images: %s)', async (multiple) => {
    const images = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project', pageIds: ['one', 'two'],
      pages: ['one', 'two'].map(id => ({
        id, name: id, imageCount: 2, xmlFileCount: 0, imageVariants: [
          { id: `${id}-color`, fileName: `${id}_iiif.jpg`, variant: 'iiif.jpg', imageType: 'COLOR' },
          { id: `${id}-binary`, fileName: `${id}_sbb.bin.png`, variant: 'sbb-bin', imageType: 'BINARY' }
        ]
      }))
    }, { expose: () => {}, emit }))!
    images.processors.value = [{ assignmentId: null, executable: true, blockedReason: null,
      processor: { ...processor, acceptsImages: true, inputs: {
        images: { level: 'REQUIRED', requiredForTargets: [], multiple },
        xml: { level: 'NONE', requiredForTargets: [] }
      } } }]
    images.selectAction(images.processors.value[0]!)
    await Vue.nextTick()
    expect(images.perPageImagesOpen.value).toBe(false)
    expect(renderPageImageList(images).type).toBe(Vue.Comment)
    images.selectedImageVariants.value = ['sbb-bin']
    images.imageVariantMode.value = 'perPage'
    images.pageImageVariants.one = ['sbb-bin']
    images.pageImageVariants.two = ['sbb-bin']

    const selector = renderBulkSelector(images)
    expect(selector.props!.items).toEqual([
      { value: 'iiif.jpg', label: 'iiif.jpg · color' },
      { value: 'sbb-bin', label: 'sbb-bin · binary' }
    ])
    expect(selector.props!.disabled).toBe(false)
    expect(selector.props!['model-value']).toEqual(multiple ? ['sbb-bin'] : 'sbb-bin')
    selector.props!['onUpdate:modelValue'](multiple ? ['iiif.jpg'] : 'iiif.jpg')
    await Vue.nextTick()
    expect(images.imageVariantMode.value).toBe('global')
    expect(images.submittedImageVariantSelection.value).toEqual({
      mode: 'GLOBAL', variants: ['iiif.jpg'], fallbackImage: false
    })
    expect(images.canStart.value).toBe(true)
    expect(renderBulkSelector(images).props!['model-value']).toEqual(multiple ? ['iiif.jpg'] : 'iiif.jpg')
    fetch.mockResolvedValueOnce(preview)
    await images.startRun()
    expect(fetch.mock.calls[0]![1].body.imageVariantSelection).toEqual({
      mode: 'GLOBAL', variants: ['iiif.jpg'], fallbackImage: false
    })

    // Opening per-page settings inherits the latest global choice, even if the
    // cached per-page choices previously used another variant.
    images.pageImageVariants.one = ['sbb-bin']
    images.setPerPageImagesOpen(true)
    expect(images.perPageImagesOpen.value).toBe(true)
    expect(renderPageImageList(images).props!.rows).toBe(images.perPageImageRows.value)
    expect(images.pageImageVariants).toEqual({ one: ['iiif.jpg'], two: ['iiif.jpg'] })
    expect(images.differingImageVariantPages.value).toHaveLength(0)
    expect(renderBulkSelector(images).props!['model-value']).toEqual(multiple ? ['iiif.jpg'] : 'iiif.jpg')

    images.selectPageImageVariants('two', multiple ? ['sbb-bin'] : 'sbb-bin')
    expect(images.selectedImageVariants.value).toEqual(['iiif.jpg'])
    expect(images.pageImageVariantsDiffer('one')).toBe(false)
    expect(images.pageImageVariantsDiffer('two')).toBe(true)
    expect(images.imageVariantDescription.value).toBe('1 page uses different variants from the global selection.')
    expect(renderBulkSelector(images).props!['model-value']).toEqual(multiple ? ['iiif.jpg'] : 'iiif.jpg')
    const overrides = { mode: 'PER_PAGE', pageVariantLists: { one: ['iiif.jpg'], two: ['sbb-bin'] }, fallbackImage: false }
    expect(images.submittedImageVariantSelection.value).toEqual(overrides)

    images.setPerPageImagesOpen(false)
    expect(images.perPageImagesOpen.value).toBe(false)
    expect(images.submittedImageVariantSelection.value).toEqual(overrides)
    images.setPerPageImagesOpen(true)
    expect(images.pageImageVariants.two).toEqual(['sbb-bin'])
    fetch.mockResolvedValueOnce(preview)
    await images.startRun()
    expect(fetch.mock.calls[1]![1].body.imageVariantSelection).toEqual(overrides)
    expect(images.impact.value).not.toBeNull()
    images.selectPageImageVariants('two', multiple ? ['iiif.jpg'] : 'iiif.jpg')
    expect(images.impact.value).toBeNull()
    images.selectPageImageVariants('two', multiple ? ['sbb-bin'] : 'sbb-bin')

    // A new global choice updates the visible rows and clears the differences.
    renderBulkSelector(images).props!['onUpdate:modelValue'](multiple ? ['sbb-bin'] : 'sbb-bin')
    expect(images.perPageImagesOpen.value).toBe(true)
    expect(images.pageImageVariants).toEqual({ one: ['sbb-bin'], two: ['sbb-bin'] })
    expect(images.differingImageVariantPages.value).toHaveLength(0)
    expect(images.imageVariantDescription.value).toContain('Applies to all pages where available.')

    if (multiple) {
      renderBulkSelector(images).props!['onUpdate:modelValue'](['sbb-bin', 'iiif.jpg'])
      images.selectPageImageVariants('one', ['iiif.jpg', 'sbb-bin'])
      expect(images.pageImageVariantsDiffer('one')).toBe(false)
    }
    images.impactLoading.value = true
    expect(renderBulkSelector(images).props!.disabled).toBe(true)
    images.impactLoading.value = false
    images.automaticImages.value = true
    expect(renderBulkSelector(images).props!.disabled).toBe(true)
  })

  it('inherits available global variants and marks pages that need a different variant', async () => {
    const images = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project',
      pages: [
        { id: 'color', name: 'Color', imageCount: 1, xmlFileCount: 0,
          imageVariants: [{ id: 'color-image', fileName: 'color.jpg', variant: 'original', imageType: 'COLOR' }] },
        { id: 'binary', name: 'Binary', imageCount: 1, xmlFileCount: 0,
          imageVariants: [{ id: 'binary-image', fileName: 'binary.png', variant: 'sbb-bin', imageType: 'BINARY' }] }
      ]
    }, { expose: () => {}, emit }))!
    images.processors.value = [{ assignmentId: null, executable: true, blockedReason: null,
      processor: { ...processor, acceptsImages: true, inputs: {
        images: { level: 'REQUIRED', requiredForTargets: [] }, xml: { level: 'NONE', requiredForTargets: [] }
      } } }]
    images.selectAction(images.processors.value[0]!)
    await Vue.nextTick()
    renderBulkSelector(images).props!['onUpdate:modelValue']('original')
    images.setPerPageImagesOpen(true)
    expect(images.selectedImageVariants.value).toEqual(['original'])
    expect(images.pageImageVariants).toEqual({ color: ['original'], binary: ['sbb-bin'] })
    expect(images.pageImageVariantsDiffer('color')).toBe(false)
    expect(images.pageImageVariantsDiffer('binary')).toBe(true)
    expect(images.canStart.value).toBe(true)
    expect(images.submittedImageVariantSelection.value).toEqual({
      mode: 'PER_PAGE', pageVariantLists: { color: ['original'], binary: ['sbb-bin'] }, fallbackImage: false
    })
  })

  it.each([300, 10000])('updates %i per-page selections without rescanning every page for each assignment', async (count) => {
    let pageReads = 0
    const images = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project',
      pages: Array.from({ length: count }, (_, index) => ({
        get id() {
          pageReads++
          return `page-${index}`
        },
        name: `Page ${index}`, imageCount: 2, xmlFileCount: 0,
        imageVariants: ['original', 'binary'].map(variant => ({
          id: `${index}-${variant}`, fileName: `${index}-${variant}.png`, variant
        }))
      }))
    }, { expose: () => {}, emit }))!
    images.processors.value = [{ assignmentId: null, executable: true, blockedReason: null,
      processor: { ...processor, acceptsImages: true, inputs: {
        images: { level: 'REQUIRED', requiredForTargets: [] }, xml: { level: 'NONE', requiredForTargets: [] }
      } } }]
    images.selectAction(images.processors.value[0]!)
    await Vue.nextTick()
    images.setPerPageImagesOpen(true)
    await Vue.nextTick()
    const rows = images.perPageImageRows.value
    pageReads = 0
    renderBulkSelector(images).props!['onUpdate:modelValue']('original')
    await Vue.nextTick()
    expect(images.pageImageVariants[`page-${count - 1}`]).toEqual(['original'])
    expect(pageReads).toBeLessThan(count * 30)
    expect(images.perPageImageRows.value).toBe(rows)
    images.selectPageImageVariants(`page-${count - 1}`, 'binary')
    expect(images.perPageImageRows.value).toBe(rows)
  })

  it('selects a confirmed required type by default and switches defaults when the Action changes', async () => {
    const typedSetup = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project', pages: [
        { id: 'one', name: 'One', imageCount: 3, xmlFileCount: 1, imageVariants: [
          { id: 'pending', fileName: 'scan.png', variant: 'a-pending', imageType: null },
          { id: 'color', fileName: 'color.png', variant: 'original', imageType: 'COLOR' },
          { id: 'binary', fileName: 'binary.png', variant: 'processed', imageType: 'BINARY' }
        ] }
      ]
    }, { expose: () => {}, emit }))!
    const typed = (id: string, type: 'BINARY' | 'COLOR') => ({ assignmentId: null, executable: true, blockedReason: null,
      processor: { ...processor, id, acceptsImages: true, inputs: {
        ...processor.inputs, images: { level: 'REQUIRED' as const, requiredForTargets: [], imageTypes: [type] }
      } } })
    typedSetup.processors.value = [typed('binary', 'BINARY'), typed('color', 'COLOR')]
    typedSetup.selectAction(typedSetup.processors.value[0]!)
    await Vue.nextTick()
    expect(typedSetup.automaticImages.value).toBe(false)
    expect(typedSetup.imageVariantOptions.value).toEqual([{ value: 'processed', label: 'processed · binary' }])
    expect(typedSetup.selectedImageVariants.value).toEqual(['processed'])
    expect(typedSetup.submittedImageVariantSelection.value).toEqual({ mode: 'GLOBAL', variants: ['processed'], fallbackImage: false })
    typedSetup.selectAction(typedSetup.processors.value[1]!)
    await Vue.nextTick()
    expect(typedSetup.selectedImageVariants.value).toEqual(['original'])
    expect(typedSetup.imageVariantOptions.value).toEqual([{ value: 'original', label: 'original · color' }])
  })

  it('defaults required types per page when matching images have different variant names', async () => {
    const typedSetup = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project', pages: [
        { id: 'one', name: 'One', imageCount: 1, xmlFileCount: 1, imageVariants: [
          { id: 'first', fileName: 'first.png', variant: 'ocropus', imageType: 'BINARY' }
        ] },
        { id: 'two', name: 'Two', imageCount: 1, xmlFileCount: 1, imageVariants: [
          { id: 'second', fileName: 'second.png', variant: 'sbb', imageType: 'BINARY' }
        ] },
        { id: 'pending', name: 'Pending', imageCount: 1, xmlFileCount: 1, imageVariants: [
          { id: 'third', fileName: 'third.png', variant: 'scan', imageType: null }
        ] }
      ]
    }, { expose: () => {}, emit }))!
    typedSetup.processors.value = [{ assignmentId: null, executable: true, blockedReason: null,
      processor: { ...processor, id: 'binary', acceptsImages: true, inputs: {
        ...processor.inputs, images: { level: 'REQUIRED', requiredForTargets: [], imageTypes: ['BINARY'] }
      } } }]
    typedSetup.selectAction(typedSetup.processors.value[0]!)
    await Vue.nextTick()
    expect(typedSetup.imageVariantMode.value).toBe('perPage')
    expect(typedSetup.perPageImagesOpen.value).toBe(false)
    expect(typedSetup.pageImageVariants).toEqual({ one: ['ocropus'], two: ['sbb'] })
    expect(typedSetup.incompatibleScopedPages.value).toHaveLength(0)
    expect(typedSetup.canStart.value).toBe(true)
    expect(typedSetup.submittedImageVariantSelection.value).toEqual({ mode: 'PER_PAGE', pageVariantLists: { one: ['ocropus'], two: ['sbb'] }, fallbackImage: false })
  })

  it('allows pending image metadata to reach authoritative server review', async () => {
    const pendingSetup = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project',
      pages: [{ id: 'pending', name: 'Pending', imageCount: 1, xmlFileCount: 1, imageVariants: [
        { id: 'image', fileName: 'image.png', variant: 'scan', imageType: null }
      ] }]
    }, { expose: () => {}, emit }))!
    pendingSetup.processors.value = [{ assignmentId: null, executable: true, blockedReason: null,
      processor: { ...processor, id: 'binary', acceptsImages: true, inputs: {
        ...processor.inputs, images: { level: 'REQUIRED', requiredForTargets: [], imageTypes: ['BINARY'] }
      } } }]
    pendingSetup.selectAction(pendingSetup.processors.value[0]!)
    await Vue.nextTick()
    expect(pendingSetup.canStart.value).toBe(true)
    expect(pendingSetup.imageVariantOptions.value).toEqual([])
    expect(pendingSetup.automaticImages.value).toBe(true)
    fetch.mockResolvedValueOnce({ ...preview, pages: [], skippedPages: [{ pageId: 'pending', name: 'Pending', reason: 'Required BINARY image is missing' }] })
    await pendingSetup.startRun()
    expect(fetch).toHaveBeenCalledTimes(1)
    expect(String(fetch.mock.calls[0]?.[0])).toContain('/impact')
  })

  it('reviews Integration inputs without overwrite warnings and starts only after review', async () => {
    setup.processors.value = [{ assignmentId: null, executable: true, blockedReason: null,
      processor: { ...processor, kind: 'INTEGRATION', lockMode: 'NONE', outputsXml: false } }]
    await Vue.nextTick()
    fetch.mockResolvedValueOnce({ ...preview, pages: preview.pages.map(page => ({ ...page, affected: false, affectedLevels: [] })) })
    await setup.startRun()
    expect(setup.impact.value?.pages).toHaveLength(2)
    expect(fetch).toHaveBeenCalledTimes(1)
    fetch.mockResolvedValueOnce({ run: { id: 'integration-run', kind: 'INTEGRATION' } })
    await setup.confirmReviewedRun()
    expect(fetch).toHaveBeenCalledTimes(2)
  })

  it('closes the slideover and signals project changes after a workflow starts', () => {
    setup.workflowStarted()
    expect(emit).toHaveBeenCalledWith('close', true)
  })

  it('always keeps the chooser open until an executable Action is explicitly chosen', async () => {
    setup.changeAction()
    setup.processors.value = [{ assignmentId: null, processor, executable: true, blockedReason: null }]
    await Vue.nextTick()
    expect(setup.view.value).toBe('choose')
    expect(setup.canStart.value).toBe(false)
    await setup.startRun()
    expect(fetch).not.toHaveBeenCalled()
    setup.selectAction({ assignmentId: null, processor, executable: false, blockedReason: 'Unavailable' })
    expect(setup.view.value).toBe('choose')
    setup.selectAction(setup.processors.value[0]!)
    expect(setup.view.value).toBe('configure')
    expect(setup.canStart.value).toBe(true)
  })

  it('preserves configuration and chooser filters when changing Action or viewing history', async () => {
    await Vue.nextTick()
    setup.parameterValues.model = 'configured'
    setup.fallbackImage.value = true
    setup.imageVariantMode.value = 'perPage'
    setup.actionSearch.value = 'processor'
    setup.selectedActionTags.value = ['layout']
    await Vue.nextTick()
    setup.actionTablePage.value = 2
    setup.openHistory()
    expect(setup.view.value).toBe('history')
    expect(setup.canStart.value).toBe(false)
    setup.backFromHistory()
    expect(setup.view.value).toBe('configure')
    setup.changeAction()
    expect(setup.view.value).toBe('choose')
    setup.openHistory()
    setup.backFromHistory()
    expect(setup.view.value).toBe('choose')
    setup.selectAction(setup.processors.value[0]!)
    await Vue.nextTick()
    expect(setup.parameterValues.model).toBe('configured')
    expect(setup.fallbackImage.value).toBe(true)
    expect(setup.imageVariantMode.value).toBe('perPage')
    expect(setup.actionSearch.value).toBe('processor')
    expect(setup.selectedActionTags.value).toEqual(['layout'])
    expect(setup.actionTablePage.value).toBe(2)
  })

  it('initializes parameters when choosing a different Action', async () => {
    await Vue.nextTick()
    setup.parameterValues.model = 'old'
    const another = { assignmentId: null, processor: { ...processor, id: 'other', parameters: { count: { type: 'integer' as const, default: 3 } } }, executable: true, blockedReason: null }
    setup.processors.value = [...setup.processors.value, another]
    setup.changeAction()
    setup.selectAction(another)
    await Vue.nextTick()
    expect(setup.view.value).toBe('configure')
    expect(setup.parameterValues).toEqual({ count: 3 })
  })

  it('updates page scope, available variants and correctly placed input warnings', async () => {
    const scopedSetup = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project', pageIds: ['affected', 'safe'],
      pages: [
        { id: 'affected', name: 'Affected', imageCount: 1, xmlFileCount: 1, imageVariants: [{ id: 'image', fileName: 'image.png', variant: 'original' }] },
        { id: 'safe', name: 'Safe', imageCount: 0, xmlFileCount: 0 },
        { id: 'other', name: 'Other', imageCount: 1, xmlFileCount: 1, imageVariants: [{ id: 'scan', fileName: 'scan.png', variant: 'scan' }] }
      ]
    }, { expose: () => {}, emit }))!
    scopedSetup.processors.value = [{ assignmentId: null, executable: true, blockedReason: null, processor: {
      ...processor, inputs: { images: { level: 'REQUIRED', requiredForTargets: [] }, xml: { level: 'REQUIRED', requiredForTargets: [] } }
    } }]
    scopedSetup.selectAction(scopedSetup.processors.value[0]!)
    await Vue.nextTick()
    expect(scopedSetup.targetSummary.value).toBe('2 selected pages')
    expect(scopedSetup.scopedPages.value).toHaveLength(2)
    expect(scopedSetup.scopeWarnings.value[0]?.title).toContain('no XML')
    expect(scopedSetup.imageWarnings.value[0]?.title).toContain('no images')
    scopedSetup.scope.value = 'all'
    await Vue.nextTick()
    expect(scopedSetup.targetSummary.value).toBe('All pages (3)')
    expect(scopedSetup.scopedPages.value).toHaveLength(3)
    expect(scopedSetup.imageWarnings.value).toHaveLength(2)
    expect(scopedSetup.imageWarnings.value[1]?.title).toContain('none of the selected image variants')
    scopedSetup.fallbackImage.value = true
    expect(scopedSetup.imageWarnings.value[1]?.title).toContain('fallback image')
  })

  it('submits multiple variants globally and per page and accepts any matching selected variant', async () => {
    const variants = ['original', 'scan', 'unused'].map(variant => ({ id: variant, variant, fileName: `${variant}.png` }))
    const multi = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project', pageIds: ['page'],
      pages: [{ id: 'page', name: 'Page', imageCount: 3, xmlFileCount: 1, imageVariants: variants }]
    }, { expose: () => {}, emit }))!
    multi.processors.value = [{ assignmentId: null, executable: true, blockedReason: null, processor: {
      ...processor, inputs: { images: { level: 'REQUIRED', requiredForTargets: [], multiple: true }, xml: { level: 'NONE', requiredForTargets: [] } }
    } }]
    multi.selectAction(multi.processors.value[0]!)
    await Vue.nextTick()
    expect(multi.multipleImages.value).toBe(true)
    multi.selectedImageVariants.value = ['original', 'scan', 'missing']
    expect(multi.imageWarnings.value).toEqual([])
    fetch.mockResolvedValueOnce(preview)
    await multi.startRun()
    expect(fetch.mock.calls[0]![1].body.imageVariantSelection).toEqual({
      mode: 'GLOBAL', variants: ['original', 'scan', 'missing'], fallbackImage: false
    })
    multi.imageVariantMode.value = 'perPage'
    multi.pageImageVariants.page = ['original', 'scan']
    fetch.mockResolvedValueOnce(preview)
    await multi.startRun()
    expect(fetch.mock.calls[1]![1].body.imageVariantSelection).toEqual({
      mode: 'PER_PAGE', pageVariantLists: { page: ['original', 'scan'] }, fallbackImage: false
    })
    multi.processors.value = [{ ...multi.processors.value[0]!, processor: {
      ...multi.processors.value[0]!.processor,
      inputs: { images: { level: 'REQUIRED', requiredForTargets: [] }, xml: { level: 'NONE', requiredForTargets: [] } }
    } }]
    await Vue.nextTick()
    expect(multi.multipleImages.value).toBe(false)
    expect(multi.selectedImageVariants.value).toEqual(['original'])
    expect(multi.pageImageVariants.page).toEqual(['original'])
  })

  it('blocks empty required variants globally or on any page, including with fallback enabled', async () => {
    const required = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project',
      pages: ['first', 'second'].map(id => ({
        id, name: id, imageCount: 1, xmlFileCount: 1,
        imageVariants: [{ id: `${id}-image`, variant: 'original', fileName: `${id}.png` }]
      }))
    }, { expose: () => {}, emit }))!
    required.processors.value = [{ assignmentId: null, executable: true, blockedReason: null, processor: {
      ...processor, inputs: { images: { level: 'REQUIRED', requiredForTargets: [], multiple: true }, xml: { level: 'NONE', requiredForTargets: [] } }
    } }]
    required.selectAction(required.processors.value[0]!)
    await Vue.nextTick()
    expect(required.canStart.value).toBe(true)
    required.selectedImageVariants.value = []
    required.fallbackImage.value = true
    expect(required.canStart.value).toBe(false)
    await required.startRun()
    expect(fetch).not.toHaveBeenCalled()
    required.selectedImageVariants.value = ['original']
    expect(required.canStart.value).toBe(true)
    required.imageVariantMode.value = 'perPage'
    required.pageImageVariants.first = []
    expect(required.canStart.value).toBe(false)
    await required.startRun()
    expect(fetch).not.toHaveBeenCalled()
    required.pageImageVariants.first = ['original']
    expect(required.canStart.value).toBe(true)
    required.imageVariantMode.value = 'global'
    required.processors.value = [{ ...required.processors.value[0]!, processor: {
      ...required.processors.value[0]!.processor,
      inputs: { images: { level: 'OPTIONAL', requiredForTargets: [], multiple: true }, xml: { level: 'NONE', requiredForTargets: [] } }
    } }]
    await Vue.nextTick()
    required.selectedImageVariants.value = []
    expect(required.canStart.value).toBe(true)
  })

  it('preserves the fixed editor target without relying on separate pageIds', async () => {
    const editorSetup = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace', projectId: 'project',
      targetSummary: 'Current page',
      targetSelection: { type: 'PAGE', pages: [{ pageId: 'safe', regionIds: [], textLineIds: [] }] },
      pages: preview.pages.map(page => ({ id: page.pageId, name: page.name, xmlFileCount: 1, imageCount: 1 }))
    }, { expose: () => {}, emit }))!
    editorSetup.processors.value = [{ assignmentId: null, processor, executable: true, blockedReason: null }]
    editorSetup.selectAction(editorSetup.processors.value[0]!)
    await Vue.nextTick()
    expect(editorSetup.targetSummary.value).toBe('Current page')
    expect(editorSetup.scopedPages.value).toHaveLength(1)
    expect(editorSetup.canStart.value).toBe(true)
  })

  it('returns to the chooser when the configured Action becomes unavailable', async () => {
    await Vue.nextTick()
    setup.processors.value = []
    await Vue.nextTick()
    expect(setup.view.value).toBe('choose')
    expect(setup.canStart.value).toBe(false)
  })

  it('focuses the view heading and omits the lock note for unlocked Actions', async () => {
    const heading = { setAttribute: vi.fn(), focus: vi.fn() }
    setup.viewHeader.value = { querySelector: () => heading } as unknown as HTMLElement
    setup.openHistory()
    await Vue.nextTick()
    await Vue.nextTick()
    expect(heading.setAttribute).toHaveBeenCalledWith('tabindex', '-1')
    expect(heading.focus).toHaveBeenCalled()
    setup.processors.value = [{ assignmentId: null, processor: { ...processor, lockMode: 'NONE' }, executable: true, blockedReason: null }]
    expect(setup.lockNote.value).toBeNull()
  })

  it('blocks navigation and duplicate previews while checking an Action run', async () => {
    let complete!: (value: ActionRunImpact) => void
    fetch.mockReturnValueOnce(new Promise<ActionRunImpact>((resolve) => {
      complete = resolve
    }))
    const pending = setup.startRun()
    setup.changeAction()
    setup.openHistory()
    expect(setup.view.value).toBe('configure')
    await setup.startRun()
    expect(fetch).toHaveBeenCalledTimes(1)
    complete(preview)
    await pending
  })

  it('filters by any tag and searches name or description without losing selection or configuration', async () => {
    const tagged = { ...processor, tags: ['layout', 'segmentation'] }
    const another = { ...processor, id: 'other', name: 'Export', description: 'Named entities', tags: ['export'] }
    setup.processors.value = [
      { assignmentId: null, processor: tagged, executable: true, blockedReason: null },
      { assignmentId: null, processor: another, executable: true, blockedReason: null }
    ]
    await Vue.nextTick()
    setup.selectedProcessorId.value = processor.id
    await Vue.nextTick()
    setup.parameterValues.quality = 'configured'
    setup.selectedActionTags.value = ['export', 'missing']
    await Vue.nextTick()
    expect(setup.filteredActionProcessors.value.map(item => item.processor.id)).toEqual(['other'])
    expect(setup.selectedProcessor.value?.processor.id).toBe(processor.id)
    expect(setup.parameterValues.quality).toBe('configured')
    setup.actionSearch.value = 'ENTITIES'
    await Vue.nextTick()
    expect(setup.filteredActionProcessors.value).toHaveLength(1)
    setup.actionSearch.value = 'absent'
    await Vue.nextTick()
    expect(setup.filteredActionProcessors.value).toHaveLength(0)
    expect(setup.selectedProcessor.value?.processor.id).toBe(processor.id)
    setup.clearActionFilters()
    await Vue.nextTick()
    expect(setup.filteredActionProcessors.value).toHaveLength(2)
    expect(setup.actionTagOptions.value).toEqual(['export', 'layout', 'segmentation'])
  })

  it('combines type, tag, and search filters, resets pagination, and clears all filters', async () => {
    setup.processors.value = Array.from({ length: 12 }, (_, index) => ({
      assignmentId: null, executable: true, blockedReason: null,
      processor: { ...processor, id: `p${index}`, name: `Action ${index}`, tags: ['layout'], workflowId: index % 2 ? 'workflow' : null }
    }))
    await Vue.nextTick()
    setup.actionTablePage.value = 2
    setup.selectedActionTypes.value = ['WORKFLOW']
    await Vue.nextTick()
    expect(setup.actionTablePage.value).toBe(1)
    expect(setup.hasActionFilters.value).toBe(true)
    expect(setup.filteredActionProcessors.value).toHaveLength(6)
    expect(setup.filteredActionProcessors.value.every(item => item.processor.workflowId)).toBe(true)
    setup.selectedActionTags.value = ['layout']
    setup.actionSearch.value = 'Action 1'
    await Vue.nextTick()
    expect(setup.filteredActionProcessors.value.map(item => item.processor.id)).toEqual(['p1', 'p11'])
    setup.selectedActionTypes.value = ['ACTION']
    await Vue.nextTick()
    expect(setup.filteredActionProcessors.value.map(item => item.processor.id)).toEqual(['p10'])
    setup.selectedActionTypes.value = ['ACTION', 'WORKFLOW']
    await Vue.nextTick()
    expect(setup.filteredActionProcessors.value).toHaveLength(3)
    setup.clearActionFilters()
    await Vue.nextTick()
    expect(setup.selectedActionTypes.value).toEqual([])
    expect(setup.hasActionFilters.value).toBe(false)
    expect(setup.filteredActionProcessors.value).toHaveLength(12)
  })

  it('shows blocked Actions but prevents selection and excludes incompatible targets', async () => {
    const blocked = { assignmentId: null, processor: { ...processor, id: 'blocked', tags: ['restricted'] }, executable: false, blockedReason: 'Curator required' }
    setup.processors.value = [
      { assignmentId: null, processor, executable: true, blockedReason: null }, blocked,
      { assignmentId: null, processor: { ...processor, id: 'region', tags: ['region'], targets: ['REGION'] }, executable: true, blockedReason: null }
    ]
    await Vue.nextTick()
    const selected = setup.selectedProcessorId.value
    setup.selectAction(blocked)
    expect(setup.selectedProcessorId.value).toBe(selected)
    expect(setup.filteredActionProcessors.value).toHaveLength(2)
    expect(setup.actionTagOptions.value).toEqual(['restricted'])
  })

  it('sorts and paginates Actions and resets the page when filtering', async () => {
    setup.processors.value = Array.from({ length: 12 }, (_, index) => ({
      assignmentId: null, processor: { ...processor, id: `p${index}`, name: `Action ${String(index).padStart(2, '0')}` }, executable: true, blockedReason: null
    }))
    await Vue.nextTick()
    expect(setup.visibleActionProcessors.value).toHaveLength(10)
    setup.actionTablePage.value = 2
    await Vue.nextTick()
    expect(setup.visibleActionProcessors.value).toHaveLength(2)
    const selected = setup.selectedProcessorId.value
    setup.actionNameDescending.value = true
    await Vue.nextTick()
    expect(setup.actionTablePage.value).toBe(1)
    expect(setup.visibleActionProcessors.value[0]?.processor.id).toBe('p11')
    setup.actionTablePage.value = 2
    setup.actionSearch.value = 'Action 01'
    await Vue.nextTick()
    expect(setup.actionTablePage.value).toBe(1)
    expect(setup.visibleActionProcessors.value).toHaveLength(1)
    expect(setup.selectedProcessorId.value).toBe(selected)
  })

  it('reviews risk before submitting and excludes unchecked pages', async () => {
    fetch.mockResolvedValueOnce(preview).mockResolvedValueOnce({ run: { id: 'run' } })
    await setup.startRun()
    expect(fetch).toHaveBeenCalledTimes(1)
    expect(setup.impact.value).toEqual(preview)
    setup.setPageIncluded('affected', false)
    await setup.confirmReviewedRun()
    expect(fetch.mock.calls[1]![1].body.pageIds).toEqual(['safe'])
    expect(fetch.mock.calls[1]![1].body.targetSelection.pages.map((page: { pageId: string }) => page.pageId)).toEqual(['safe'])
    expect(emit).toHaveBeenCalledWith('close', true)
  })

  it('starts immediately with explicit scope when there is no overwrite risk', async () => {
    fetch.mockResolvedValueOnce({ ...preview, pages: preview.pages.map(page => ({ ...page, affected: false })) })
      .mockResolvedValueOnce({ run: { id: 'run' } })
    await setup.startRun()
    expect(fetch.mock.calls[1]![1].body.pageIds).toEqual(['affected', 'safe'])
  })

  it('blocks failed previews and an empty remaining selection', async () => {
    fetch.mockRejectedValueOnce(new Error('Inspection failed'))
    await setup.startRun()
    expect(setup.impactError.value).toContain('Inspection failed')
    expect(fetch).toHaveBeenCalledTimes(1)
    fetch.mockResolvedValueOnce(preview)
    await setup.startRun()
    setup.setPageIncluded('affected', false)
    setup.setPageIncluded('safe', false)
    await setup.confirmReviewedRun()
    expect(setup.includedImpactPages.value).toHaveLength(0)
    expect(fetch).toHaveBeenCalledTimes(2)
  })

  it('skips locked pages when starting without overwrite risk', async () => {
    fetch.mockResolvedValueOnce({
      ...preview,
      pages: [preview.pages[1]],
      skippedPages: [{ pageId: 'affected', name: 'Affected', reason: 'Page is locked: Under review' }]
    }).mockResolvedValueOnce({ run: { id: 'run' } })

    await setup.startRun()

    expect(fetch.mock.calls[1]![1].body.pageIds).toEqual(['safe'])
    expect(fetch.mock.calls[1]![1].body.targetSelection.pages.map((page: { pageId: string }) => page.pageId)).toEqual(['safe'])
    expect(addToast).toHaveBeenCalledWith(expect.objectContaining({ title: '1 page skipped' }))
    addToast.mock.calls[0]![0].actions[0].onClick()
    expect(openDetails).toHaveBeenCalledWith({ pages: [{ pageId: 'affected', name: 'Affected', reason: 'Page is locked: Under review' }] })
  })

  it('explains when every selected page is locked and does not submit a run', async () => {
    fetch.mockResolvedValueOnce({
      ...preview,
      pages: [],
      skippedPages: preview.pages.map(page => ({ pageId: page.pageId, name: page.name, reason: 'Page is locked: Under review' }))
    })

    await setup.startRun()

    expect(setup.impactError.value).toBe('No eligible pages remain for this Action.')
    expect(setup.impactErrorReasons.value).toEqual(['Page is locked: Under review'])
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it.each(['API', 'Nuxt proxy'])('explains a lock acquired after review through the %s and requires a fresh review', async (transport) => {
    const message = 'Cannot start this Action on "Affected": Page is locked: Under review. Review the pages again to skip locked pages.'
    const payload = { status: 423, code: 'ACTION_SCOPE_LOCKED', message }
    const error = transport === 'API'
      ? { data: payload }
      : { statusCode: 423, data: { statusCode: 423, statusMessage: message, message, data: payload } }
    fetch.mockResolvedValueOnce(preview).mockRejectedValueOnce(error)

    await setup.startRun()
    await setup.confirmReviewedRun()

    expect(addToast).toHaveBeenCalledWith(expect.objectContaining({ title: 'Action blocked by a lock', description: message }))
    expect(setup.impact.value).toBeNull()
    expect(setup.impactError.value).toBe(message)
    expect(emit).not.toHaveBeenCalledWith('close', true)
    await setup.confirmReviewedRun()
    expect(fetch).toHaveBeenCalledTimes(2)
  })

  it('Back clears review without creating a run', async () => {
    fetch.mockResolvedValueOnce(preview)
    await setup.startRun()
    setup.setPageIncluded('affected', false)
    setup.resetReview()
    expect(setup.impact.value).toBeNull()
    expect(setup.excludedPageIds.value).toEqual([])
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('ignores a preview that finishes after the panel closes', async () => {
    let complete!: (value: ActionRunImpact) => void
    fetch.mockReturnValueOnce(new Promise<ActionRunImpact>((resolve) => {
      complete = resolve
    }))
    const pending = setup.startRun()
    setup.close()
    complete({ ...preview, pages: preview.pages.map(page => ({ ...page, affected: false })) })
    await pending
    expect(setup.impact.value).toBeNull()
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('invalidates review when configuration changes', async () => {
    fetch.mockResolvedValueOnce(preview)
    await setup.startRun()
    setup.parameterValues.model = 'different'
    expect(setup.impact.value).toBeNull()
    await setup.confirmReviewedRun()
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('preserves the reviewed scope when scheduling after a concurrency conflict', async () => {
    fetch.mockResolvedValueOnce(preview)
      .mockRejectedValueOnce({ data: { code: 'ACTION_CONCURRENCY_LIMIT_REACHED', message: 'Busy' } })
      .mockResolvedValueOnce({ run: { id: 'queued' } })
    await setup.startRun()
    setup.setPageIncluded('affected', false)
    await setup.confirmReviewedRun()
    const schedule = addToast.mock.calls[0]![0].actions[0].onClick
    setup.parameterValues.model = 'different'
    schedule()
    await Vue.nextTick()
    expect(fetch.mock.calls[2]![1].body).toMatchObject({ pageIds: ['safe'], enqueueIfBusy: true, parameters: {} })
  })

  it('keeps the skipped-pages toast compact and opens every reason after the run panel closes', async () => {
    const skippedPages = Array.from({ length: 24 }, (_, index) => ({
      pageId: `skipped-${index}`, name: `a_1509-ShipOfFools-Barclay_kalli_gt4histocr_${index}`,
      reason: 'Required image input or selected image variant is missing; accepted types: [COLOR, GRAYSCALE]'
    }))
    fetch.mockResolvedValueOnce({ ...preview, skippedPages })
      .mockResolvedValueOnce({ run: { id: 'started' } })
    await setup.startRun()
    await setup.confirmReviewedRun()

    const toast = addToast.mock.calls[0]![0]
    expect(toast).toMatchObject({ title: '24 pages skipped', orientation: 'horizontal', color: 'warning' })
    expect(toast.description).toBeUndefined()
    expect(emit).toHaveBeenCalledWith('close', true)
    expect(createOverlay).not.toHaveBeenCalled()

    setup.resetReview()
    toast.actions[0].onClick()
    expect(toast.actions[0].label).toBe('View details')
    expect(createOverlay).toHaveBeenCalledWith(dependencies['@/components/action/modal/skipped-pages.vue'], { destroyOnClose: true })
    expect(openDetails).toHaveBeenCalledWith({ pages: skippedPages })
  })

  it('reviews every selected project and starts one queued run per project', async () => {
    const multi = scope.run(() => exportsObject.default!.setup({
      workspaceId: 'workspace',
      projects: [
        { id: 'first', name: 'First', pages: [{ id: 'a', name: 'A', imageCount: 1, xmlFileCount: 1 }] },
        { id: 'second', name: 'Second', pages: [{ id: 'b', name: 'B', imageCount: 1, xmlFileCount: 1 }] }
      ]
    }, { expose: () => {}, emit }))!
    const executable = (definition: ActionDefinition, runnable = true) =>
      ({ assignmentId: null, processor: definition, executable: runnable, blockedReason: runnable ? null : 'Curator access required' })
    const workflow = { ...processor, id: 'workflow', workflowId: 'workflow' }
    const blocked = { ...processor, id: 'blocked' }
    fetch.mockResolvedValueOnce([executable(processor), executable(workflow), executable(blocked), executable({ ...processor, id: 'first-only' })])
      .mockResolvedValueOnce([executable(processor), executable(workflow), executable(blocked, false)])
    await multi.loadProcessors()
    expect(fetch.mock.calls.map(call => call[0])).toEqual([
      '/api/workspaces/workspace/actions/projects/first/processors',
      '/api/workspaces/workspace/actions/projects/second/processors'
    ])
    expect(multi.processors.value.map(item => [item.processor.id, item.executable, item.blockedReason])).toEqual([
      ['processor', true, null],
      ['blocked', false, 'Curator access required']
    ])
    multi.selectAction(multi.processors.value[0]!)
    expect(multi.targetSummary.value).toBe('All pages in 2 projects (2)')
    expect(multi.canStart.value).toBe(true)

    const impactPage = (pageId: string, affected: boolean) => ({
      pageId, name: pageId.toUpperCase(), affected, affectedLevels: affected ? ['TEXT' as const] : [], warningPrecision: 'DECLARED' as const,
      targetSelection: { pageId, regionIds: [], textLineIds: [] }
    })
    fetch.mockResolvedValueOnce({ target: 'PAGE', skippedPages: [], pages: [impactPage('a', true)] })
      .mockResolvedValueOnce({ target: 'PAGE', skippedPages: [{ pageId: 'locked', name: 'Locked', reason: 'Page is locked' }], pages: [impactPage('b', false)] })
    await multi.startRun()
    expect(fetch.mock.calls.slice(2).map(call => [call[0], call[1].body.pageIds])).toEqual([
      ['/api/workspaces/workspace/actions/projects/first/runs/impact', []],
      ['/api/workspaces/workspace/actions/projects/second/runs/impact', []]
    ])
    expect(multi.impact.value!.pages.map(page => page.name)).toEqual(['First / A', 'Second / B'])

    fetch.mockResolvedValueOnce({ run: { id: 'first-run' } })
      .mockRejectedValueOnce({ data: { message: 'Project is locked' } })
    await multi.confirmReviewedRun()
    expect(fetch.mock.calls.slice(4).map(call => [call[0], call[1].body.pageIds, call[1].body.enqueueIfBusy])).toEqual([
      ['/api/workspaces/workspace/actions/projects/first/runs', ['a'], true],
      ['/api/workspaces/workspace/actions/projects/second/runs', ['b'], true]
    ])
    expect(addToast).toHaveBeenCalledWith(expect.objectContaining({
      title: 'Action not started in 1 of 2 projects', description: 'Second: Project is locked', color: 'warning'
    }))
    expect(addToast).toHaveBeenCalledWith(expect.objectContaining({ title: '1 page skipped' }))
    expect(emit).toHaveBeenCalledWith('close', true)
  })

  it('reviews retries and excludes skipped as well as unchecked pages', async () => {
    fetch.mockResolvedValueOnce({ ...preview, skippedPages: [{ pageId: 'skipped', name: 'Skipped', reason: 'Missing input' }] })
      .mockResolvedValueOnce({ run: { id: 'retry' } })
    await setup.retryRun({ id: 'source' } as ActionRun)
    expect(fetch.mock.calls[0]![0]).toContain('/source/impact')
    setup.setPageIncluded('affected', false)
    await setup.confirmReviewedRun()
    expect(fetch.mock.calls[1]![0]).toContain('/source/retry')
    expect(fetch.mock.calls[1]![1].body.excludedPageIds).toEqual(['affected', 'skipped'])
  })
})
