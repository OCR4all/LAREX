// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  findActiveDialogLayer,
  handleDialogActionShortcut,
  handleDialogCancelShortcut,
  matchDialogActionShortcut
} from '../dialog-actions'

function keydown(key: string, init: KeyboardEventInit = {}, target: EventTarget = document.body) {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...init })
  Object.defineProperty(event, 'target', { value: target })
  return event
}

function mountLayer(html: string, attributes: Record<string, string> = { role: 'dialog' }) {
  const layer = document.createElement('div')
  layer.setAttribute('data-dismissable-layer', '')
  for (const [name, value] of Object.entries(attributes)) layer.setAttribute(name, value)
  layer.innerHTML = html
  document.body.append(layer)
  return layer
}

function actionButton(layer: HTMLElement, shortcut: string) {
  const button = layer.querySelector<HTMLButtonElement>(`[data-dialog-action="${shortcut}"]`)!
  const onClick = vi.fn()
  button.addEventListener('click', onClick)
  return onClick
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('matchDialogActionShortcut', () => {
  it('maps keys to dialog action roles on any platform modifier', () => {
    expect(matchDialogActionShortcut(keydown('Escape'))).toBe('cancel')
    expect(matchDialogActionShortcut(keydown('Enter', { metaKey: true }))).toBe('primary')
    expect(matchDialogActionShortcut(keydown('Enter', { ctrlKey: true }))).toBe('primary')
    expect(matchDialogActionShortcut(keydown('Enter', { metaKey: true, shiftKey: true }))).toBe('secondary')
    expect(matchDialogActionShortcut(keydown('Backspace', { ctrlKey: true }))).toBe('discard')
  })

  it('ignores plain or alt-modified keys', () => {
    expect(matchDialogActionShortcut(keydown('Enter'))).toBeNull()
    expect(matchDialogActionShortcut(keydown('Enter', { metaKey: true, altKey: true }))).toBeNull()
    expect(matchDialogActionShortcut(keydown('Backspace'))).toBeNull()
    expect(matchDialogActionShortcut(keydown('Escape', { metaKey: true }))).toBeNull()
  })
})

describe('findActiveDialogLayer', () => {
  it('returns the topmost layer and skips tooltips', () => {
    mountLayer('<p>below</p>')
    const top = mountLayer('<p>top</p>')
    mountLayer('<span role="tooltip">hint</span>', {})
    expect(findActiveDialogLayer()).toBe(top)
  })
})

describe('dialog action shortcuts', () => {
  it('clicks the primary action of the topmost dialog and claims the event', () => {
    const below = mountLayer('<button data-dialog-action="primary">Below</button>')
    const top = mountLayer('<button data-dialog-action="cancel">Cancel</button><button data-dialog-action="primary">Save</button>')
    const belowClick = actionButton(below, 'primary')
    const topClick = actionButton(top, 'primary')

    const event = keydown('Enter', { metaKey: true })
    expect(handleDialogActionShortcut(event)).toBe(true)
    expect(event.defaultPrevented).toBe(true)
    expect(topClick).toHaveBeenCalledOnce()
    expect(belowClick).not.toHaveBeenCalled()
  })

  it('leaves the key alone when a popover without actions is on top', () => {
    const dialog = mountLayer('<button data-dialog-action="primary">Save</button>')
    mountLayer('<ul role="listbox"></ul>', {})
    const onClick = actionButton(dialog, 'primary')

    const event = keydown('Enter', { metaKey: true })
    expect(handleDialogActionShortcut(event)).toBe(false)
    expect(event.defaultPrevented).toBe(false)
    expect(onClick).not.toHaveBeenCalled()
  })

  it('swallows the shortcut without clicking when the action is disabled', () => {
    const dialog = mountLayer('<button data-dialog-action="cancel" disabled>Cancel</button>')
    const onClick = actionButton(dialog, 'cancel')

    const event = keydown('Escape')
    expect(handleDialogCancelShortcut(event)).toBe(true)
    expect(event.defaultPrevented).toBe(true)
    expect(onClick).not.toHaveBeenCalled()
  })

  it('prefers an enabled action when several share a role', () => {
    const dialog = mountLayer('<button data-dialog-action="primary" disabled>A</button><button data-dialog-action="primary">B</button>')
    const buttons = dialog.querySelectorAll('button')
    const onClick = vi.fn()
    buttons[1]!.addEventListener('click', onClick)

    handleDialogActionShortcut(keydown('Enter', { ctrlKey: true }))
    expect(onClick).toHaveBeenCalledOnce()
  })

  it('lets Escape through when an inner control already handled it', () => {
    const dialog = mountLayer('<button data-dialog-action="cancel">Cancel</button>')
    const onClick = actionButton(dialog, 'cancel')

    const event = keydown('Escape')
    event.preventDefault()
    expect(handleDialogCancelShortcut(event)).toBe(false)
    expect(onClick).not.toHaveBeenCalled()
  })

  it('does not run discard while typing in a field', () => {
    const dialog = mountLayer('<input><button data-dialog-action="discard">Discard</button>')
    const onClick = actionButton(dialog, 'discard')
    const input = dialog.querySelector('input')!

    expect(handleDialogActionShortcut(keydown('Backspace', { metaKey: true }, input))).toBe(false)
    expect(handleDialogActionShortcut(keydown('Backspace', { metaKey: true }))).toBe(true)
    expect(onClick).toHaveBeenCalledOnce()
  })

  it('ignores key repeats', () => {
    const dialog = mountLayer('<button data-dialog-action="primary">Save</button>')
    const onClick = actionButton(dialog, 'primary')

    expect(handleDialogActionShortcut(keydown('Enter', { metaKey: true, repeat: true }))).toBe(true)
    expect(onClick).not.toHaveBeenCalled()
  })

  it('does nothing without an open dialog', () => {
    expect(handleDialogActionShortcut(keydown('Enter', { metaKey: true }))).toBe(false)
    expect(handleDialogCancelShortcut(keydown('Escape'))).toBe(false)
  })
})
