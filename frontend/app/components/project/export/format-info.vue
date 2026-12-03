<script setup lang="ts">
defineProps<{
  text: string
  label: string
}>()
</script>

<template>
  <UPopover :content="{ side: 'top', align: 'end' }">
    <UButton
      type="button"
      color="neutral"
      variant="ghost"
      size="xs"
      square
      icon="i-lucide-info"
      :aria-label="`About ${label} export`"
    />

    <template #content>
      <p class="max-w-72 p-3 text-xs text-muted">
        {{ text }}
      </p>
    </template>
  </UPopover>
</template>
