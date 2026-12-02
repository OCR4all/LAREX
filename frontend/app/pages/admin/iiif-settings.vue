<script setup lang="ts">
const { formatDateTime } = useLocalDateTimeFormatter()

definePageMeta({ layout: 'admin', middleware: 'admin' })

interface IiifSettings {
  deploymentDefaultDownloadMinIntervalMs: number
  overrideDownloadMinIntervalMs: number | null
  effectiveDownloadMinIntervalMs: number
  linkedImagesEnabled: boolean
  linkedImagesAllowedHosts: string[]
  updatedAt: string | null
  updatedByUserId: string | null
}

const intervalInput = ref(100)
const isSaving = ref(false)
const isResetting = ref(false)
const linkedEnabledInput = ref(false)
const allowedHostsInput = ref('')
const isSavingLinked = ref(false)

const {
  data: settings,
  pending,
  error,
  refresh
} = await useFetch<IiifSettings>('/api/admin/settings/iiif', {
  key: 'admin-iiif-settings'
})

watch(settings, (value) => {
  if (value) {
    intervalInput.value = value.overrideDownloadMinIntervalMs ?? value.effectiveDownloadMinIntervalMs
    linkedEnabledInput.value = value.linkedImagesEnabled
    allowedHostsInput.value = (value.linkedImagesAllowedHosts ?? []).join('\n')
  }
}, { immediate: true })

const allowedHosts = computed(() => allowedHostsInput.value
  .split(/[\s,]+/)
  .map(host => host.trim())
  .filter(Boolean))

const hasLinkedChanges = computed(() =>
  !!settings.value
  && (linkedEnabledInput.value !== settings.value.linkedImagesEnabled
    || allowedHosts.value.join('\n') !== (settings.value.linkedImagesAllowedHosts ?? []).join('\n'))
)

async function saveLinkedImages() {
  isSavingLinked.value = true
  try {
    settings.value = await $fetch<IiifSettings>('/api/admin/settings/iiif/linked-images', {
      method: 'PUT',
      body: { enabled: linkedEnabledInput.value, allowedHosts: allowedHosts.value }
    })
  } catch (requestError: unknown) {
    showApiErrorToast({
      title: 'Failed to save linked image settings',
      error: requestError,
      fallback: 'The linked image settings could not be updated.'
    })
  } finally {
    isSavingLinked.value = false
  }
}

const validationError = computed(() => {
  if (!Number.isInteger(intervalInput.value)) {
    return 'Enter a whole number of milliseconds.'
  }
  if (intervalInput.value < 0 || intervalInput.value > 60_000) {
    return 'The interval must be between 0 and 60,000 milliseconds.'
  }
  return undefined
})

const hasOverride = computed(() => settings.value?.overrideDownloadMinIntervalMs != null)
const hasChanges = computed(() =>
  !!settings.value
  && !validationError.value
  && intervalInput.value !== settings.value?.overrideDownloadMinIntervalMs
)

async function saveOverride() {
  if (validationError.value) return

  isSaving.value = true
  try {
    settings.value = await $fetch<IiifSettings>('/api/admin/settings/iiif', {
      method: 'PUT',
      body: { downloadMinIntervalMs: intervalInput.value }
    })
  } catch (requestError: unknown) {
    showApiErrorToast({
      title: 'Failed to save IIIF settings',
      error: requestError,
      fallback: 'The IIIF settings could not be updated.'
    })
  } finally {
    isSaving.value = false
  }
}

async function resetOverride() {
  isResetting.value = true
  try {
    settings.value = await $fetch<IiifSettings>('/api/admin/settings/iiif', {
      method: 'PUT',
      body: { downloadMinIntervalMs: null }
    })
    intervalInput.value = settings.value.effectiveDownloadMinIntervalMs
  } catch (requestError: unknown) {
    showApiErrorToast({
      title: 'Failed to reset IIIF settings',
      error: requestError,
      fallback: 'The IIIF settings could not be reset.'
    })
  } finally {
    isResetting.value = false
  }
}

function formatUpdatedAt(value: string | null | undefined) {
  if (!value) return 'Not overridden'
  return formatDateTime(value, {
    dateStyle: 'medium',
    timeStyle: 'short'
  })
}

const toolbarRefresh = useRefreshFeedback(() => refresh())
</script>

<template>
  <UDashboardPanel id="admin-iiif-settings">
    <template #header>
      <UDashboardNavbar title="IIIF Settings">
        <template #right>
          <UButton
            v-bind="toolbarRefresh"
            icon="i-lucide-refresh-cw"
            color="neutral"
            variant="ghost"
            :loading="pending || toolbarRefresh.loading"
            aria-label="Refresh IIIF settings"
          />
        </template>
      </UDashboardNavbar>
    </template>

    <template #body>
      <div class="mx-auto flex w-full max-w-4xl flex-col gap-6 p-6">
        <UAlert
          v-if="error"
          color="error"
          variant="subtle"
          icon="i-lucide-circle-alert"
          title="Could not load IIIF settings"
          :description="error.message"
        />

        <div class="grid gap-4 sm:grid-cols-3">
          <UCard>
            <p class="text-sm text-muted">
              Deployment default
            </p>
            <p class="mt-2 text-2xl font-semibold text-highlighted">
              {{ settings?.deploymentDefaultDownloadMinIntervalMs ?? '—' }} ms
            </p>
          </UCard>
          <UCard>
            <p class="text-sm text-muted">
              Effective interval
            </p>
            <p class="mt-2 text-2xl font-semibold text-highlighted">
              {{ settings?.effectiveDownloadMinIntervalMs ?? '—' }} ms
            </p>
          </UCard>
          <UCard>
            <p class="text-sm text-muted">
              Configuration source
            </p>
            <div class="mt-3">
              <UBadge :color="hasOverride ? 'warning' : 'neutral'" variant="subtle">
                {{ hasOverride ? 'Admin override' : 'Deployment default' }}
              </UBadge>
            </div>
          </UCard>
        </div>

        <UCard>
          <template #header>
            <div class="flex items-start gap-3">
              <div class="flex size-10 shrink-0 items-center justify-center rounded-lg bg-primary/10">
                <UIcon name="i-lucide-gauge" class="size-5 text-primary" />
              </div>
              <div>
                <h2 class="font-semibold text-highlighted">
                  Download pacing
                </h2>
                <p class="mt-1 text-sm text-muted">
                  The minimum delay between image download starts to the same IIIF host.
                </p>
              </div>
            </div>
          </template>

          <div class="space-y-5">
            <UAlert
              color="neutral"
              variant="subtle"
              icon="i-lucide-info"
              title="Adaptive cooldown remains active"
              description="A value of 0 disables fixed pacing, but HTTP 429 and Retry-After responses still pause preview and download traffic for that host."
            />

            <UFormField
              label="Minimum download interval"
              description="Applies per remote IIIF host. Allowed range: 0–60,000 ms."
              :error="validationError"
            >
              <UInput
                v-model.number="intervalInput"
                type="number"
                min="0"
                max="60000"
                step="1"
                class="max-w-xs"
              >
                <template #trailing>
                  <span class="text-xs text-muted">ms</span>
                </template>
              </UInput>
            </UFormField>

            <div class="flex flex-wrap gap-3">
              <UButton
                icon="i-lucide-save"
                :loading="isSaving"
                :disabled="pending || !!validationError || !hasChanges"
                @click="saveOverride"
              >
                Save override
              </UButton>
              <UButton
                icon="i-lucide-rotate-ccw"
                color="neutral"
                variant="outline"
                :loading="isResetting"
                :disabled="pending || !hasOverride"
                @click="resetOverride"
              >
                Reset to deployment default
              </UButton>
            </div>
          </div>

          <template #footer>
            <p class="text-xs text-muted">
              Last changed: {{ formatUpdatedAt(settings?.updatedAt) }}
              <template v-if="settings?.updatedByUserId">
                by {{ settings.updatedByUserId }}
              </template>
            </p>
          </template>
        </UCard>

        <UCard>
          <template #header>
            <div class="flex items-start gap-3">
              <div class="flex size-10 shrink-0 items-center justify-center rounded-lg bg-primary/10">
                <UIcon name="i-lucide-link" class="size-5 text-primary" />
              </div>
              <div>
                <h2 class="font-semibold text-highlighted">
                  Linked images
                </h2>
                <p class="mt-1 text-sm text-muted">
                  Let IIIF imports keep images at their source instead of downloading them. LAREX loads each image from the source when someone opens it and keeps a temporary copy in its cache.
                </p>
              </div>
            </div>
          </template>

          <div class="space-y-5">
            <USwitch
              v-model="linkedEnabledInput"
              :disabled="pending"
              label="Allow linked images"
              description="All workspaces can then link images. Workspace admins can turn this off for their workspace."
            />

            <UFormField
              label="Allowed hosts"
              description="One host per line, such as iiif.example.org or *.example.org. Leave empty to allow any public host."
            >
              <UTextarea
                v-model="allowedHostsInput"
                :rows="4"
                autoresize
                class="w-full max-w-xl font-mono"
                placeholder="iiif.example.org"
                :disabled="pending"
              />
            </UFormField>

            <UButton
              icon="i-lucide-save"
              :loading="isSavingLinked"
              :disabled="pending || !hasLinkedChanges"
              @click="saveLinkedImages"
            >
              Save linked image settings
            </UButton>
          </div>
        </UCard>
      </div>
    </template>
  </UDashboardPanel>
</template>
