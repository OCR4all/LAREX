import { isTypingTarget } from '@/utils/editor/keyboard-shortcut-target'

export type DialogActionShortcut = 'cancel' | 'primary' | 'secondary' | 'discard'

interface DialogActionShortcutDefinition {
  key: string
  mod: boolean
  shift: boolean
  allowWhileTyping: boolean
  kbds: string[]
  ariaKeyShortcuts: string
}

export const DIALOG_ACTION_ATTRIBUTE = 'data-dialog-action'

export const DIALOG_ACTION_SHORTCUTS: Record<DialogActionShortcut, DialogActionShortcutDefinition> = {
  cancel: {
    key: 'Escape',
    mod: false,
    shift: false,
    allowWhileTyping: true,
    kbds: ['escape'],
    ariaKeyShortcuts: 'Escape'
  },
  primary: {
    key: 'Enter',
    mod: true,
    shift: false,
    allowWhileTyping: true,
    kbds: ['meta', 'enter'],
    ariaKeyShortcuts: 'Meta+Enter Control+Enter'
  },
  secondary: {
    key: 'Enter',
    mod: true,
    shift: true,
    allowWhileTyping: true,
    kbds: ['meta', 'shift', 'enter'],
    ariaKeyShortcuts: 'Meta+Shift+Enter Control+Shift+Enter'
  },
  discard: {
    key: 'Backspace',
    mod: true,
    shift: false,
    allowWhileTyping: false,
    kbds: ['meta', 'backspace'],
    ariaKeyShortcuts: 'Meta+Backspace Control+Backspace'
  }
}

type ShortcutKeyEvent = Pick<KeyboardEvent, 'key' | 'metaKey' | 'ctrlKey' | 'altKey' | 'shiftKey'>

export function matchDialogActionShortcut(event: ShortcutKeyEvent): DialogActionShortcut | null {
  if (event.altKey) return null
  const mod = event.metaKey || event.ctrlKey

  for (const [shortcut, definition] of Object.entries(DIALOG_ACTION_SHORTCUTS) as Array<[DialogActionShortcut, DialogActionShortcutDefinition]>) {
    if (event.key !== definition.key) continue
    if (mod !== definition.mod || event.shiftKey !== definition.shift) continue
    return shortcut
  }
  return null
}

function isTooltipLayer(layer: Element): boolean {
  return layer.getAttribute('role') === 'tooltip' || layer.querySelector('[role="tooltip"]') !== null
}

export function findActiveDialogLayer(root: ParentNode = document): HTMLElement | null {
  const layers = Array.from(root.querySelectorAll<HTMLElement>('[data-dismissable-layer]'))
  for (let index = layers.length - 1; index >= 0; index -= 1) {
    const layer = layers[index]!
    if (!isTooltipLayer(layer)) return layer
  }
  return null
}

function isRendered(element: HTMLElement): boolean {
  return typeof element.checkVisibility === 'function' ? element.checkVisibility() : true
}

function isEnabled(element: HTMLElement): boolean {
  return !element.matches(':disabled') && element.getAttribute('aria-disabled') !== 'true'
}

export function findDialogAction(layer: ParentNode, shortcut: DialogActionShortcut): HTMLElement | null {
  const candidates = Array.from(layer.querySelectorAll<HTMLElement>(`[${DIALOG_ACTION_ATTRIBUTE}="${shortcut}"]`))
    .filter(isRendered)
  return candidates.find(isEnabled) ?? candidates[0] ?? null
}

function claimEvent(event: KeyboardEvent) {
  event.preventDefault()
  event.stopImmediatePropagation()
}

function runDialogAction(event: KeyboardEvent, shortcut: DialogActionShortcut): boolean {
  if (!DIALOG_ACTION_SHORTCUTS[shortcut].allowWhileTyping && isTypingTarget(event.target)) return false

  const layer = findActiveDialogLayer()
  if (!layer) return false

  const action = findDialogAction(layer, shortcut)
  if (!action) return false

  claimEvent(event)
  if (!event.repeat && isEnabled(action)) action.click()
  return true
}

export function handleDialogActionShortcut(event: KeyboardEvent): boolean {
  if (event.defaultPrevented || event.isComposing) return false
  const shortcut = matchDialogActionShortcut(event)
  if (!shortcut || shortcut === 'cancel') return false
  return runDialogAction(event, shortcut)
}

export function handleDialogCancelShortcut(event: KeyboardEvent): boolean {
  if (event.defaultPrevented || event.isComposing) return false
  if (matchDialogActionShortcut(event) !== 'cancel') return false
  return runDialogAction(event, 'cancel')
}
