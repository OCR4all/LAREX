export function resolveSelectionRange<K>(orderedIds: readonly K[], anchorId: K | null, targetId: K): K[] {
  const targetIndex = orderedIds.indexOf(targetId)
  if (targetIndex === -1) return []

  const anchorIndex = anchorId === null ? -1 : orderedIds.indexOf(anchorId)
  if (anchorIndex === -1) return [targetId]

  const start = Math.min(anchorIndex, targetIndex)
  const end = Math.max(anchorIndex, targetIndex)
  return orderedIds.slice(start, end + 1)
}
