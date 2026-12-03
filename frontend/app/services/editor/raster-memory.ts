// GPU textures live outside the decoded-image LRU. Bound their aggregate size
// across preview canvases. Explicit full-resolution views opt out of this budget.
// Release reservations when a renderer is disposed.
const allocations = new Map<object, { bytes: number, bounded: boolean }>()
const BUDGET = 128 * 1024 * 1024
const MEGABYTE = 1024 * 1024
export const MAX_DISPLAY_CONTEXTS = 12
const contexts = new Set<object>()

export class DisplayLimitError extends Error {
  constructor(readonly limit: 'contexts' | 'memory', readonly inUse: number, readonly capacity: number) {
    super(limit === 'contexts'
      ? `Too many pages are open at once (${capacity} page views). Close a page tab you no longer need and retry.`
      : `Open pages reached the display memory limit (${inUse} of ${capacity} MB). Close a page tab you no longer need and retry.`)
    this.name = 'DisplayLimitError'
  }
}

export function acquireDisplayContext(owner: object): void {
  if (contexts.has(owner)) return
  if (contexts.size >= MAX_DISPLAY_CONTEXTS) throw new DisplayLimitError('contexts', contexts.size, MAX_DISPLAY_CONTEXTS)
  contexts.add(owner)
}
export function releaseDisplayContext(owner: object): void {
  contexts.delete(owner)
}

export function reserveRasterMemory(owner: object, width: number, height: number, bounded = true): () => void {
  const previous = allocations.get(owner)
  const bytes = width * height * 4
  const used = [...allocations.entries()].reduce((sum, [key, value]) => sum + (key === owner || !value.bounded ? 0 : value.bytes), 0)
  if (bounded && used + bytes > BUDGET) throw new DisplayLimitError('memory', Math.round(used / MEGABYTE), BUDGET / MEGABYTE)
  allocations.set(owner, { bytes, bounded })
  return () => {
    if (previous === undefined) allocations.delete(owner)
    else allocations.set(owner, previous)
  }
}
export function releaseRasterMemory(owner: object): void {
  allocations.delete(owner)
}
