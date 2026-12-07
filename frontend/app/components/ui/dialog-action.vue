<script setup lang="ts">
import type { ButtonProps, ButtonSlots } from '@nuxt/ui'
import { DIALOG_ACTION_SHORTCUTS, type DialogActionShortcut } from '@/utils/dialog-actions'

interface DialogActionProps extends /* @vue-ignore */ ButtonProps {
  shortcut?: DialogActionShortcut | null
}

const props = defineProps<DialogActionProps>()
defineSlots<ButtonSlots>()

const slots = useSlots()
const definition = computed(() => props.shortcut ? DIALOG_ACTION_SHORTCUTS[props.shortcut] : null)
const forwardedSlots = computed(() => Object.keys(slots).filter(name => name !== 'trailing' || !definition.value) as Array<keyof ButtonSlots>)
</script>

<template>
  <UButton
    :data-dialog-action="props.shortcut || undefined"
    :aria-keyshortcuts="definition?.ariaKeyShortcuts"
  >
    <template v-for="name in forwardedSlots" #[name]="slotProps">
      <slot :name="name" v-bind="slotProps ?? {}" />
    </template>
    <template v-if="definition" #trailing>
      <span class="ms-0.5 inline-flex items-center gap-0.5 pointer-coarse:hidden" aria-hidden="true">
        <UKbd
          v-for="kbd in definition.kbds"
          :key="kbd"
          :value="kbd"
          size="sm"
          variant="outline"
          class="bg-transparent text-current opacity-80 ring-current/30"
        />
      </span>
    </template>
  </UButton>
</template>
