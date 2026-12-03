import type { MaybeRefOrGetter, Ref } from 'vue'
import { resolveSelectionRange } from '@/utils/table-selection'

const CHECKBOX_CLASS = 'rounded-sm border-neutral-300 text-primary-600 focus:ring-primary-500'

export type TableSelectionOptions<T, K> = {
  rows: MaybeRefOrGetter<readonly T[] | null | undefined>
  selected: Ref<Set<K>>
  getId: (row: T) => K
  getLabel?: (row: T) => string
}

export function useTableSelection<T, K = string>(options: TableSelectionOptions<T, K>) {
  const rows = computed(() => toValue(options.rows) ?? [])
  let anchorId: K | null = null

  const selectedRowCount = computed(() =>
    rows.value.filter(row => options.selected.value.has(options.getId(row))).length
  )
  const allSelected = computed(() => rows.value.length > 0 && selectedRowCount.value === rows.value.length)
  const someSelected = computed(() => selectedRowCount.value > 0 && !allSelected.value)

  function setSelected(ids: readonly K[], selected: boolean) {
    const next = new Set(options.selected.value)
    for (const id of ids) {
      if (selected) next.add(id)
      else next.delete(id)
    }
    options.selected.value = next
  }

  function toggleAll() {
    setSelected(rows.value.map(options.getId), !allSelected.value)
    anchorId = null
  }

  function toggleRow(row: T, selected: boolean, extendRange: boolean) {
    const id = options.getId(row)
    const ids = extendRange
      ? resolveSelectionRange(rows.value.map(options.getId), anchorId, id)
      : [id]
    setSelected(ids.length > 0 ? ids : [id], selected)
    anchorId = id
  }

  const column = {
    id: 'select',
    header: () => h('input', {
      'type': 'checkbox',
      'checked': allSelected.value,
      'indeterminate': someSelected.value,
      'aria-label': allSelected.value ? 'Deselect all rows' : 'Select all rows',
      'onChange': toggleAll,
      'class': CHECKBOX_CLASS
    }),
    cell: ({ row }: { row: { original: T } }) => h('input', {
      'type': 'checkbox',
      'checked': options.selected.value.has(options.getId(row.original)),
      'aria-label': options.getLabel ? `Select ${options.getLabel(row.original)}` : 'Select row',
      'onClick': (event: MouseEvent) => {
        event.stopPropagation()
        const extendRange = event.shiftKey
        if (extendRange) window.getSelection()?.removeAllRanges()
        toggleRow(row.original, (event.target as HTMLInputElement).checked, extendRange)
      },
      'class': CHECKBOX_CLASS
    })
  }

  return { column }
}
