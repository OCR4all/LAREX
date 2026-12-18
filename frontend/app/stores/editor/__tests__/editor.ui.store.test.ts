import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

const mocks = vi.hoisted(() => ({
  updatePreference: vi.fn(),
  fetchedVertexSize: null as string | null,
  fetchedToolbarCompact: null as boolean | null,
  fetchedPageFocusMode: null as boolean | null,
  fetchedFullResolutionImages: null as boolean | null,
  fetchedOpenRegionTypeMenuOnCreate: null as boolean | null,
  fetchedTextModeSubmode: null as 'visual' | 'expert' | 'full' | null,
  fetchedTextItemLayout: null as 'side-by-side' | 'vertical' | null,
  fetchedShowCommentsOverlay: null as boolean | null,
  fetchedIncludeWhitespaceInCodecHighlight: null as boolean | null,
  fetchedHighlightUnknownDictionaryTokens: null as boolean | null
}))

vi.mock('@/composables/use-editor-preferences', () => ({
  useEditorPreferences: () => ({
    fetchPreferences: vi.fn(async () => ({
      defaultVertexSize: mocks.fetchedVertexSize,
      toolbarCompact: mocks.fetchedToolbarCompact,
      pageFocusMode: mocks.fetchedPageFocusMode,
      fullResolutionImages: mocks.fetchedFullResolutionImages,
      openRegionTypeMenuOnCreate: mocks.fetchedOpenRegionTypeMenuOnCreate,
      textModeSubmode: mocks.fetchedTextModeSubmode,
      textItemLayout: mocks.fetchedTextItemLayout,
      showCommentsOverlay: mocks.fetchedShowCommentsOverlay,
      includeWhitespaceInCodecHighlight: mocks.fetchedIncludeWhitespaceInCodecHighlight,
      highlightUnknownDictionaryTokens: mocks.fetchedHighlightUnknownDictionaryTokens
    })),
    updatePreference: mocks.updatePreference,
    updatePreferences: vi.fn()
  })
}))

async function createStore() {
  setActivePinia(createPinia())
  const { useEditorUiStore } = await import('../editor.ui.store')
  return useEditorUiStore()
}

describe('editor.ui.store preferences', () => {
  beforeEach(() => {
    mocks.fetchedVertexSize = null
    mocks.fetchedToolbarCompact = null
    mocks.fetchedPageFocusMode = null
    mocks.fetchedFullResolutionImages = null
    mocks.fetchedOpenRegionTypeMenuOnCreate = null
    mocks.fetchedTextModeSubmode = null
    mocks.fetchedTextItemLayout = null
    mocks.fetchedShowCommentsOverlay = null
    mocks.fetchedIncludeWhitespaceInCodecHighlight = null
    mocks.fetchedHighlightUnknownDictionaryTokens = null
    mocks.updatePreference.mockReset()
  })

  it('loads all preference defaults when saved values are missing', async () => {
    const store = await createStore()

    await store.loadPreferences()

    const defaults = [
      ['defaultVertexSize', store.globalSettings.defaultVertexSize, 'normal'],
      ['toolbarCompact', store.toolbarCompact, true],
      ['pageFocusMode', store.pageFocusMode, true],
      ['fullResolutionImages', store.fullResolutionImages, false],
      ['openRegionTypeMenuOnCreate', store.globalSettings.openRegionTypeMenuOnCreate, true],
      ['textItemLayout', store.textItemLayout, 'vertical']
    ] as const
    for (const [name, actual, expected] of defaults) {
      expect(actual, name).toBe(expected)
    }
  })

  it('loads and persists the vertex size independently of line width', async () => {
    mocks.fetchedVertexSize = 'small'
    const store = await createStore()
    await store.loadPreferences()
    expect(store.globalSettings.defaultVertexSize).toBe('small')

    store.setDefaultVertexSize('large')
    expect(store.globalSettings.defaultVertexSize).toBe('large')
    expect(store.globalSettings.defaultLineWidth).toBe('normal')
    expect(mocks.updatePreference).toHaveBeenCalledWith('defaultVertexSize', 'large')
  })

  it('keeps the original vertex size for an unknown saved preset', async () => {
    mocks.fetchedVertexSize = 'unknown'
    const store = await createStore()
    await store.loadPreferences()
    expect(store.globalSettings.defaultVertexSize).toBe('normal')
  })

  it('loads all explicit preference values', async () => {
    mocks.fetchedToolbarCompact = false
    mocks.fetchedPageFocusMode = false
    mocks.fetchedFullResolutionImages = true
    mocks.fetchedOpenRegionTypeMenuOnCreate = false
    mocks.fetchedTextModeSubmode = 'full'
    mocks.fetchedTextItemLayout = 'side-by-side'
    const store = await createStore()

    await store.loadPreferences()

    const loadedValues = [
      ['toolbarCompact', store.toolbarCompact, false],
      ['pageFocusMode', store.pageFocusMode, false],
      ['fullResolutionImages', store.fullResolutionImages, true],
      ['openRegionTypeMenuOnCreate', store.globalSettings.openRegionTypeMenuOnCreate, false],
      ['textModeSubmode', store.textModeSubmode, 'full'],
      ['textItemLayout', store.textItemLayout, 'side-by-side']
    ] as const
    for (const [name, actual, expected] of loadedValues) {
      expect(actual, name).toBe(expected)
    }
  })

  it('loads and immediately persists an explicit user choice', async () => {
    mocks.fetchedPageFocusMode = false
    const store = await createStore()

    await store.loadPreferences()
    expect(store.pageFocusMode).toBe(false)

    store.setPageFocusMode(true)

    expect(store.pageFocusMode).toBe(true)
    expect(mocks.updatePreference).toHaveBeenCalledWith('pageFocusMode', true, { immediate: true })
  })

  it('persists the full resolution images choice', async () => {
    const store = await createStore()
    await store.loadPreferences()

    store.setFullResolutionImages(true)

    expect(store.fullResolutionImages).toBe(true)
    expect(mocks.updatePreference).toHaveBeenCalledWith('fullResolutionImages', true)
  })

  it('loads and persists the region type menu preference', async () => {
    mocks.fetchedOpenRegionTypeMenuOnCreate = false
    const store = await createStore()

    await store.loadPreferences()
    expect(store.globalSettings.openRegionTypeMenuOnCreate).toBe(false)

    store.toggleOpenRegionTypeMenuOnCreate()

    expect(store.globalSettings.openRegionTypeMenuOnCreate).toBe(true)
    expect(mocks.updatePreference).toHaveBeenCalledWith('openRegionTypeMenuOnCreate', true)
  })

  it('loads and persists the Full text submode', async () => {
    mocks.fetchedTextModeSubmode = 'full'
    const store = await createStore()

    await store.loadPreferences()
    expect(store.textModeSubmode).toBe('full')

    store.setTextModeSubmode('visual')

    expect(store.textModeSubmode).toBe('visual')
    expect(mocks.updatePreference).toHaveBeenCalledWith('textModeSubmode', 'visual')
  })

  it('loads and persists the canvas comments and text check toggles', async () => {
    mocks.fetchedShowCommentsOverlay = true
    mocks.fetchedIncludeWhitespaceInCodecHighlight = true
    mocks.fetchedHighlightUnknownDictionaryTokens = true
    const store = await createStore()

    await store.loadPreferences()
    expect(store.commentsOverlay.visible).toBe(true)
    expect(store.includeWhitespaceInCodecHighlight).toBe(true)
    expect(store.highlightUnknownDictionaryTokens).toBe(true)

    store.toggleCommentsOverlay()
    store.setIncludeWhitespaceInCodecHighlight(false)
    store.setHighlightUnknownDictionaryTokens(false)

    expect(store.commentsOverlay.visible).toBe(false)
    expect(mocks.updatePreference).toHaveBeenCalledWith('showCommentsOverlay', false)
    expect(mocks.updatePreference).toHaveBeenCalledWith('includeWhitespaceInCodecHighlight', false)
    expect(mocks.updatePreference).toHaveBeenCalledWith('highlightUnknownDictionaryTokens', false)
  })
})
