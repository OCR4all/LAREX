import type { ToolbarLayout, VirtualKeyboardMode, TextItemLayout } from '@/stores/editor/types'
import type { ShortcutPreferences } from '@/composables/editor/shortcut-registry'
import type { TextlineSortOrder } from '@/utils/editor/textline-navigation'

type TableColumnVisibilityPreferences = Record<string, Record<string, boolean>>
export type TableSortPreference = {
  column: string
  direction: 'asc' | 'desc'
}
type TableSortingPreferences = Record<string, TableSortPreference>

export interface EditorPreferences {
  autoOpenJobsPanel: boolean | null
  backgroundColor: string | null
  backgroundOpacity: number | null
  toolbarLayout: ToolbarLayout | null
  toolbarCompact: boolean | null
  pageFocusMode: boolean | null
  fullResolutionImages: boolean | null
  leftCollapsed: boolean | null
  rightCollapsed: boolean | null
  leftWidthPx: number | null
  rightWidthPx: number | null
  constrainToImage: boolean | null
  constrainToParent: boolean | null
  autoSelect: boolean | null
  showPolygonLabelFill: boolean | null
  showPageFramesInHierarchy: boolean | null
  preventOverlapOnCreate: boolean | null
  openRegionTypeMenuOnCreate: boolean | null
  moveWithChildren: boolean | null
  showCommentsOverlay: boolean | null
  cutMinAreaThreshold: number | null
  defaultLineWidth: string | null
  defaultVertexSize: string | null
  virtualKeyboardMode: VirtualKeyboardMode | null
  selectedVirtualKeyboardId: string | null
  textViewFontSize: number | null
  textViewPadding: number | null
  textViewCutoutHeight: number | null
  textItemLayout: TextItemLayout | null
  textViewAutoSelectFirstLine: boolean | null
  textViewHideNonAssignedIndices: boolean | null
  canvasTextCorrectionOverlaySnapToLine: boolean | null
  canvasTextCorrectionOverlayXRatio: number | null
  canvasTextCorrectionOverlayYRatio: number | null
  canvasTextCorrectionZoom: number | null
  textModeSubmode: 'visual' | 'expert' | 'full' | null
  textlineSortOrder: TextlineSortOrder | null
  highlightUnknownCodecChars: boolean | null
  includeWhitespaceInCodecHighlight: boolean | null
  highlightUnknownDictionaryTokens: boolean | null
  shortcutBindings: ShortcutPreferences | null
  onboardingDashboardTourVersion: number | null
  onboardingEditorTourVersion: number | null
  onboardingTourCompletion: Record<string, true> | null
  onboardingToursOptedOut: boolean | null
  tableColumnVisibility: TableColumnVisibilityPreferences | null
  tableSorting: TableSortingPreferences | null
  tablePageSizes: Record<string, number> | null
}

interface EditorPreferencesState {
  preferences: EditorPreferences
  initialized: boolean
  isLoading: boolean
}

const DEFAULT_PREFERENCES: EditorPreferences = {
  autoOpenJobsPanel: null,
  backgroundColor: null,
  backgroundOpacity: null,
  toolbarLayout: null,
  toolbarCompact: null,
  pageFocusMode: null,
  fullResolutionImages: null,
  leftCollapsed: null,
  rightCollapsed: null,
  leftWidthPx: null,
  rightWidthPx: null,
  constrainToImage: null,
  constrainToParent: null,
  autoSelect: null,
  showPolygonLabelFill: null,
  showPageFramesInHierarchy: null,
  preventOverlapOnCreate: null,
  openRegionTypeMenuOnCreate: null,
  moveWithChildren: null,
  showCommentsOverlay: null,
  cutMinAreaThreshold: null,
  defaultLineWidth: null,
  defaultVertexSize: null,
  virtualKeyboardMode: null,
  selectedVirtualKeyboardId: null,
  textViewFontSize: null,
  textViewPadding: null,
  textViewCutoutHeight: null,
  textItemLayout: null,
  textViewAutoSelectFirstLine: null,
  textViewHideNonAssignedIndices: null,
  canvasTextCorrectionOverlaySnapToLine: null,
  canvasTextCorrectionOverlayXRatio: null,
  canvasTextCorrectionOverlayYRatio: null,
  canvasTextCorrectionZoom: null,
  textModeSubmode: null,
  textlineSortOrder: null,
  highlightUnknownCodecChars: null,
  includeWhitespaceInCodecHighlight: null,
  highlightUnknownDictionaryTokens: null,
  shortcutBindings: null,
  onboardingDashboardTourVersion: null,
  onboardingEditorTourVersion: null,
  onboardingTourCompletion: null,
  onboardingToursOptedOut: null,
  tableColumnVisibility: null,
  tableSorting: null,
  tablePageSizes: null
}

const SAVE_DEBOUNCE_MS = 1200
const PREFERENCES_ENDPOINT = '/api/editor/preferences'

type UpdatePreferenceOptions = {
  immediate?: boolean
}

// Shared by all callers so one debounced save covers every change, and so the page-hide
// handler below can find it. Only used on the client.
let saveTimer: ReturnType<typeof setTimeout> | null = null
let pendingSavePatch: Partial<EditorPreferences> = {}
let pageHideFlushRegistered = false

// A reload or tab close within the debounce window would drop the pending save. A keepalive
// request is allowed to finish after the page is gone.
const sendPendingSaveOnPageHide = () => {
  if (saveTimer) {
    clearTimeout(saveTimer)
    saveTimer = null
  }
  if (Object.keys(pendingSavePatch).length === 0) return

  const patch = pendingSavePatch
  pendingSavePatch = {}
  void fetch(PREFERENCES_ENDPOINT, {
    method: 'PUT',
    keepalive: true,
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(patch)
  }).catch((e) => {
    console.error('Failed to save editor preferences on page hide:', e)
  })
}

const registerPageHideFlush = () => {
  if (pageHideFlushRegistered || typeof window === 'undefined' || typeof document === 'undefined') return
  pageHideFlushRegistered = true
  window.addEventListener('pagehide', sendPendingSaveOnPageHide)
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') sendPendingSaveOnPageHide()
  })
}

export const useEditorPreferences = () => {
  const state = useState<EditorPreferencesState>('editor-preferences', () => ({
    preferences: { ...DEFAULT_PREFERENCES },
    initialized: false,
    isLoading: false
  }))

  if (import.meta.client) registerPageHideFlush()

  // The backend stores preferences as an opaque JSON object and only returns keys the user
  // has set, so a new preference only needs to be added to EditorPreferences and
  // DEFAULT_PREFERENCES. Saving a key as null resets it to the default.
  const savePreferences = async (prefs: Partial<EditorPreferences>) => {
    try {
      const data = await $fetch<Partial<EditorPreferences>>(PREFERENCES_ENDPOINT, {
        method: 'PUT',
        body: prefs
      })
      state.value.preferences = { ...state.value.preferences, ...data }
      return true
    } catch (e) {
      console.error('Failed to save editor preferences:', e)
      return false
    }
  }

  const flushPendingSave = async () => {
    if (import.meta.server) return true
    if (Object.keys(pendingSavePatch).length === 0) return true

    const patch = { ...pendingSavePatch }
    pendingSavePatch = {}
    return savePreferences(patch)
  }

  const scheduleSave = (prefs: Partial<EditorPreferences>) => {
    if (import.meta.server) return

    pendingSavePatch = { ...pendingSavePatch, ...prefs }

    if (saveTimer) {
      clearTimeout(saveTimer)
    }

    saveTimer = setTimeout(() => {
      saveTimer = null
      void flushPendingSave()
    }, SAVE_DEBOUNCE_MS)
  }

  const removePendingPatchKeys = (keys: Array<keyof EditorPreferences>) => {
    if (keys.length === 0) return

    const blockedKeys = new Set<keyof EditorPreferences>(keys)
    pendingSavePatch = Object.fromEntries(
      Object.entries(pendingSavePatch).filter(([key]) => !blockedKeys.has(key as keyof EditorPreferences))
    ) as Partial<EditorPreferences>

    if (saveTimer && Object.keys(pendingSavePatch).length === 0) {
      clearTimeout(saveTimer)
      saveTimer = null
    }
  }

  const fetchPreferences = async () => {
    if (state.value.initialized) return state.value.preferences
    state.value.isLoading = true
    try {
      const requestFetch = import.meta.server ? useRequestFetch() : $fetch
      const data = await requestFetch<Partial<EditorPreferences>>(PREFERENCES_ENDPOINT)
      state.value.preferences = { ...DEFAULT_PREFERENCES, ...data }
      state.value.initialized = true
      return state.value.preferences
    } catch (e) {
      console.error('Failed to fetch editor preferences:', e)
      return null
    } finally {
      state.value.isLoading = false
    }
  }

  const updatePreference = <K extends keyof EditorPreferences>(
    key: K,
    value: EditorPreferences[K],
    options: UpdatePreferenceOptions = {}
  ) => {
    state.value.preferences[key] = value
    if (options.immediate) {
      removePendingPatchKeys([key])
      void savePreferences({ [key]: value })
      return
    }
    scheduleSave({ [key]: value })
  }

  const updatePreferences = (prefs: Partial<EditorPreferences>) => {
    Object.assign(state.value.preferences, prefs)
    scheduleSave(prefs)
  }

  return {
    preferences: computed(() => state.value.preferences),
    isLoading: computed(() => state.value.isLoading),
    initialized: computed(() => state.value.initialized),
    fetchPreferences,
    updatePreference,
    updatePreferences,
    savePreferences
  }
}
