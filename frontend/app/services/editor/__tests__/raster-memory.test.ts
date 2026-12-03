import { expect, it } from 'vitest'
import { acquireDisplayContext, DisplayLimitError, MAX_DISPLAY_CONTEXTS, releaseDisplayContext, releaseRasterMemory, reserveRasterMemory } from '../raster-memory'

it('bounds aggregate texture memory and restores reservations after a failed upload', () => {
  const a = {}, b = {}, c = {}
  try {
    reserveRasterMemory(a, 4096, 4096)
    reserveRasterMemory(b, 4096, 4096)
    expect(() => reserveRasterMemory(c, 1, 1)).toThrow('display memory limit')
    releaseRasterMemory(b)
    const rollback = reserveRasterMemory(a, 5000, 5000)
    rollback()
    reserveRasterMemory(b, 4096, 4096)
  } finally {
    releaseRasterMemory(a)
    releaseRasterMemory(b)
    releaseRasterMemory(c)
  }
})

it('allows explicit full-resolution textures beyond the automatic preview budget', () => {
  const original = {}, preview = {}
  try {
    expect(() => reserveRasterMemory(original, 19218, 12623, false)).not.toThrow()
    expect(() => reserveRasterMemory(preview, 3200, 2102)).not.toThrow()
  } finally {
    releaseRasterMemory(original)
    releaseRasterMemory(preview)
  }
})

it('reports the memory limit with the memory in use', () => {
  const a = {}
  try {
    reserveRasterMemory(a, 4096, 4096)
    let error: unknown
    try {
      reserveRasterMemory({}, 4096, 6000)
    } catch (caught) {
      error = caught
    }
    expect(error).toBeInstanceOf(DisplayLimitError)
    expect(error).toMatchObject({ limit: 'memory', inUse: 64, capacity: 128 })
  } finally {
    releaseRasterMemory(a)
  }
})

it('refuses new display contexts at the limit without touching open ones', () => {
  const open = Array.from({ length: MAX_DISPLAY_CONTEXTS }, () => ({}))
  const extra = {}
  try {
    for (const owner of open) acquireDisplayContext(owner)
    acquireDisplayContext(open[0]!)
    expect(() => acquireDisplayContext(extra)).toThrow(DisplayLimitError)

    releaseDisplayContext(open[0]!)
    expect(() => acquireDisplayContext(extra)).not.toThrow()
  } finally {
    for (const owner of open) releaseDisplayContext(owner)
    releaseDisplayContext(extra)
  }
})
