<script setup lang="ts">
import type { TableColumn } from '@nuxt/ui'
import type { ActionActivationRequest, ActionAssignmentResponse, ActionDefinitionResponse, ActionExecuteRole, ActionExecuteRoleRequest } from '~/types/action'
import type { WorkspaceActionRow } from '~/utils/workspace-action-activation'

interface WorkspaceActionSettings {
  definitions: ActionDefinitionResponse[]
  assignments: ActionAssignmentResponse[]
  projects: Array<{ id: string, name: string }>
}

const workspaceStore = useWorkspaceStore()
const toast = useToast()
const requestFetch = useRequestFetch()
const selectedWorkspace = computed(() => workspaceStore.selectedWorkspaceId)

const canManage = computed(() => workspaceStore.currentWorkspace?.isPersonal === true || workspaceStore.canManageProjects)

const emptySettings = (): WorkspaceActionSettings => ({ definitions: [], assignments: [], projects: [] })
const settingsKey = computed(() => selectedWorkspace.value
  ? wsKey(selectedWorkspace.value, 'workspace-action-settings')
  : globalKey('pending', 'workspace-action-settings'))

const { data: settings, status, error: loadFailure, refresh: refreshSettings } = useLazyAsyncData<WorkspaceActionSettings>(settingsKey, async () => {
  const workspaceId = selectedWorkspace.value
  if (!workspaceId || !canManage.value) return emptySettings()
  const [definitions, assignments, projects] = await Promise.all([
    requestFetch<ActionDefinitionResponse[]>(`/api/workspaces/${workspaceId}/actions/processors/available`),
    requestFetch<ActionAssignmentResponse[]>(`/api/workspaces/${workspaceId}/actions/assignments`, { query: { allScopes: true } }),
    requestFetch<Array<{ id: string, name: string }>>(`/api/workspaces/${workspaceId}/projects`)
  ])
  return { definitions, assignments, projects }
}, { default: emptySettings, watch: [canManage] })

const definitions = computed(() => settings.value.definitions)
const projects = computed(() => settings.value.projects)
const assignments = computed({
  get: () => settings.value.assignments,
  set: (value: ActionAssignmentResponse[]) => { settings.value = { ...settings.value, assignments: value } }
})
const loading = computed(() => status.value === 'pending')
const loadActions = () => refreshSettings()
const loadError = computed(() => loadFailure.value ? extractApiErrorMessage(loadFailure.value, 'Please try again.') : '')

const workflowBuilder = ref<{ create: () => void, editById: (id: string) => Promise<void>, canEdit: (id: string) => boolean } | null>(null)
const search = ref('')
const projectFilter = ref('ALL')
const expanded = ref<Record<string, boolean>>({})
const addOpen = ref(false)
const addSearch = ref('')
const selectedIds = ref<string[]>([])
const adding = ref(false)
const addError = ref('')
const editRow = ref<WorkspaceActionRow | null>(null)
const editOpen = ref(false)
const editScope = ref<ActionActivationRequest['scope']>('WORKSPACE')
const editProjectIds = ref<string[]>([])
const editRole = ref<ActionExecuteRole | 'DEFAULT'>('DEFAULT')
const editError = ref('')
const pendingIds = ref<string[]>([])
const removingIds = ref<string[]>([])
let generation = 0

const rows = computed(() => groupWorkspaceActions(assignments.value))
const filteredRows = computed(() => filterWorkspaceActions(rows.value, search.value, projectFilter.value === 'ALL' ? '' : projectFilter.value))
const available = computed(() => unconfiguredActions(definitions.value, assignments.value))
const filteredAvailable = computed(() => {
  const query = addSearch.value.trim().toLowerCase()
  return available.value.filter(action => !query || [action.name, action.processorKey, action.description]
    .some(value => value?.toLowerCase().includes(query)))
})
const projectOptions = computed(() => projects.value.map(project => ({ label: project.name, value: project.id })))
const filterOptions = computed(() => [{ label: 'All projects', value: 'ALL' }, ...projectOptions.value])
const columns: TableColumn<WorkspaceActionRow>[] = [
  { id: 'details', header: '' },
  { id: 'action', header: 'Action' },
  { id: 'kind', header: 'Kind' },
  { id: 'availability', header: 'Availability' },
  { id: 'scope', header: 'Activation scope' },
  { id: 'role', header: 'Who can run' },
  { id: 'status', header: 'Status' },
  { id: 'controls', header: '' }
]
const addColumns: TableColumn<ActionDefinitionResponse>[] = [
  { id: 'select', header: '' },
  { id: 'action', header: 'Action' },
  { id: 'kind', header: 'Kind' },
  { id: 'availability', header: 'Availability' }
]
const scopeOptions = [{ label: 'Entire workspace', value: 'WORKSPACE' }, { label: 'Selected projects', value: 'PROJECTS' }]
const roleOptions = computed(() => [
  { label: `Default (${roleLabel(editRow.value ? defaultRole(editRow.value) : 'CURATOR')})`, description: 'As declared by the Action definition.', value: 'DEFAULT' },
  { label: 'Editors and curators', value: 'EDITOR' },
  { label: 'Curators only', value: 'CURATOR' }
])

function message(error: unknown) {
  const response = error as { data?: { statusMessage?: string, data?: { message?: string } } }
  return response?.data?.data?.message || response?.data?.statusMessage || 'Please try again.'
}

function roleLabel(role: ActionExecuteRole) {
  return role === 'CURATOR' ? 'Curators only' : 'Editors and curators'
}

function defaultRole(row: WorkspaceActionRow): ActionExecuteRole {
  return row.processor.defaultExecuteRole ?? row.processor.executeRole
}

function scopeLabel(row: WorkspaceActionRow) {
  if (row.scope === 'WORKSPACE') return 'Entire workspace'
  return row.projectIds.map(id => projects.value.find(project => project.id === id)?.name ?? 'Unavailable project').join(', ')
}

function reset() {
  generation++
  settings.value = emptySettings()
  search.value = ''
  projectFilter.value = 'ALL'
  expanded.value = {}
  addOpen.value = false
  addSearch.value = ''
  selectedIds.value = []
  adding.value = false
  addError.value = ''
  editOpen.value = false
  editRow.value = null
  editProjectIds.value = []
  editScope.value = 'WORKSPACE'
  editRole.value = 'DEFAULT'
  editError.value = ''
  pendingIds.value = []
  removingIds.value = []
}

watch([selectedWorkspace, canManage], reset)
onBeforeUnmount(() => {
  generation++
})

function openAdd() {
  addSearch.value = ''
  selectedIds.value = []
  addError.value = ''
  addOpen.value = true
}

function selectAction(id: string, checked: boolean) {
  selectedIds.value = checked ? [...new Set([...selectedIds.value, id])] : selectedIds.value.filter(value => value !== id)
}

const selectAllState = computed<boolean | 'indeterminate'>(() => {
  const selectedCount = filteredAvailable.value.filter(action => selectedIds.value.includes(action.id)).length
  if (selectedCount === 0) return false
  return selectedCount === filteredAvailable.value.length ? true : 'indeterminate'
})

function selectAllVisible(checked: boolean) {
  const visibleIds = filteredAvailable.value.map(action => action.id)
  selectedIds.value = checked
    ? [...new Set([...selectedIds.value, ...visibleIds])]
    : selectedIds.value.filter(id => !visibleIds.includes(id))
}

async function addActions() {
  const workspaceId = selectedWorkspace.value
  if (!workspaceId || !canManage.value || adding.value || !selectedIds.value.length) return
  const version = generation
  adding.value = true
  addError.value = ''
  const succeeded: string[] = []
  try {
    // Each Action saves atomically; retain failed selections if a later addition fails.
    for (const id of [...selectedIds.value]) {
      if (version !== generation) return
      const result = await $fetch<ActionAssignmentResponse[]>(`/api/workspaces/${workspaceId}/actions/processors/${id}/activation`, {
        method: 'PUT', body: { scope: 'WORKSPACE', projectIds: [], enabled: true } satisfies ActionActivationRequest
      })
      if (version !== generation) return
      assignments.value = [...assignments.value.filter(assignment => assignment.processor.id !== id), ...result]
      succeeded.push(id)
      selectedIds.value = selectedIds.value.filter(value => value !== id)
    }
    addOpen.value = false
    toast.add({ title: succeeded.length === 1 ? 'Action added' : 'Actions added', color: 'success' })
  } catch (error) {
    if (version === generation) addError.value = `${succeeded.length ? `${succeeded.length} Action(s) added. ` : ''}${message(error)}`
  } finally {
    if (version === generation) adding.value = false
  }
}

function openEdit(row: WorkspaceActionRow) {
  editRow.value = row
  editScope.value = row.scope
  editProjectIds.value = [...row.projectIds]
  editRole.value = row.executeRoleOverride ?? 'DEFAULT'
  editError.value = ''
  editOpen.value = true
}

async function updateActivation(row: WorkspaceActionRow, request: ActionActivationRequest) {
  const workspaceId = selectedWorkspace.value
  if (!workspaceId || !canManage.value || pendingIds.value.includes(row.id)) return
  const version = generation
  pendingIds.value = [...pendingIds.value, row.id]
  try {
    const result = await $fetch<ActionAssignmentResponse[]>(`/api/workspaces/${workspaceId}/actions/processors/${row.id}/activation`, {
      method: 'PUT', body: request
    })
    if (version !== generation) return
    assignments.value = [...assignments.value.filter(assignment => assignment.processor.id !== row.id), ...result]
    toast.add({ title: request.enabled ? 'Action enabled' : 'Action disabled', color: 'success' })
  } catch (error) {
    if (version === generation) toast.add({ title: 'Could not update Action', description: message(error), color: 'error' })
  } finally {
    if (version === generation) pendingIds.value = pendingIds.value.filter(id => id !== row.id)
  }
}

async function removeAction(row: WorkspaceActionRow) {
  const workspaceId = selectedWorkspace.value
  if (!workspaceId || !canManage.value || pendingIds.value.includes(row.id)) return
  const version = generation
  pendingIds.value = [...pendingIds.value, row.id]
  removingIds.value = [...removingIds.value, row.id]
  try {
    await $fetch(`/api/workspaces/${workspaceId}/actions/processors/${row.id}/activation`, { method: 'DELETE' })
    if (version !== generation) return
    assignments.value = assignments.value.filter(assignment => assignment.processor.id !== row.id)
    delete expanded.value[row.id]
    if (editRow.value?.id === row.id) {
      editOpen.value = false
      editRow.value = null
    }
    toast.add({ title: 'Action removed', color: 'success' })
  } catch (error) {
    if (version === generation) toast.add({ title: 'Could not remove Action', description: message(error), color: 'error' })
  } finally {
    if (version === generation) {
      pendingIds.value = pendingIds.value.filter(id => id !== row.id)
      removingIds.value = removingIds.value.filter(id => id !== row.id)
    }
  }
}

async function saveEdit() {
  const row = editRow.value
  const workspaceId = selectedWorkspace.value
  if (!row || !workspaceId || !canManage.value || pendingIds.value.includes(row.id)) return
  if (editScope.value === 'PROJECTS' && !editProjectIds.value.length) return
  const version = generation
  pendingIds.value = [...pendingIds.value, row.id]
  editError.value = ''
  try {
    const result = await $fetch<ActionAssignmentResponse[]>(`/api/workspaces/${workspaceId}/actions/processors/${row.id}/activation`, {
      method: 'PUT',
      body: {
        scope: editScope.value,
        projectIds: editScope.value === 'WORKSPACE' ? [] : editProjectIds.value,
        enabled: row.enabled
      } satisfies ActionActivationRequest
    })
    if (version !== generation) return
    assignments.value = [...assignments.value.filter(assignment => assignment.processor.id !== row.id), ...result]
    const executeRole = editRole.value === 'DEFAULT' ? null : editRole.value
    if (!row.processor.workflowId && executeRole !== row.executeRoleOverride) {
      await $fetch<ActionAssignmentResponse[]>(`/api/workspaces/${workspaceId}/actions/processors/${row.id}/execute-role`, {
        method: 'PUT', body: { executeRole } satisfies ActionExecuteRoleRequest
      })
      if (version !== generation) return
      void loadActions()
    }
    editOpen.value = false
    toast.add({ title: 'Action settings saved', color: 'success' })
  } catch (error) {
    if (version === generation) editError.value = message(error)
  } finally {
    if (version === generation) pendingIds.value = pendingIds.value.filter(id => id !== row.id)
  }
}
</script>

<template>
  <div class="min-w-0">
    <UPageCard
      v-if="canManage"
      :ui="{ container: 'min-w-0 gap-y-6 lg:grid-cols-[minmax(0,1fr)]', body: 'w-full' }"
      class="min-w-0"
      variant="subtle"
    >
      <template #body>
        <div class="flex flex-wrap items-start justify-between gap-4">
          <div>
            <h2 class="text-base font-semibold text-highlighted">
              Actions
            </h2>
            <p class="mt-1 text-[15px] text-toned">
              Manage which Actions are enabled and where they can run.
            </p>
          </div>
          <div class="flex gap-2">
            <UButton
              label="Add Actions"
              icon="i-lucide-plus"
              :disabled="loading || !!loadError"
              @click="openAdd"
            />
          </div>
        </div>
      </template>
      <ActionWorkflowManager
        v-if="selectedWorkspace"
        ref="workflowBuilder"
        :key="selectedWorkspace"
        :workspace-id="selectedWorkspace"
        :processors="definitions"
        embedded
        @saved="loadActions"
      />
      <section aria-label="Configured Actions" class="min-w-0 rounded-lg border border-default bg-default">
        <div class="flex flex-wrap items-end gap-3 border-b border-default p-4">
          <UFormField label="Search configured Actions" class="flex-1 min-w-48">
            <UInput
              v-model="search"
              icon="i-lucide-search"
              placeholder="Name, key, or description…"
              class="w-full"
            />
          </UFormField>
          <UFormField label="Filter by project" class="w-full sm:w-56">
            <USelectMenu
              v-model="projectFilter"
              :items="filterOptions"
              value-key="value"
              :disabled="loading || !!loadError"
              class="w-full"
            />
          </UFormField>
        </div>
        <UAlert
          v-if="loadError"
          title="Could not load Actions"
          :description="loadError"
          color="error"
        >
          <template #actions>
            <UButton
              label="Retry"
              color="error"
              variant="outline"
              @click="loadActions"
            />
          </template>
        </UAlert>
        <div
          v-else-if="loading && !rows.length"
          role="status"
          aria-label="Loading Actions"
          class="space-y-3 p-4"
        >
          <USkeleton class="h-10 w-full" />
          <USkeleton class="h-20 w-full" />
          <USkeleton class="h-20 w-full" />
          <span class="sr-only">Loading Actions…</span>
        </div>
        <div v-else-if="!loading && !rows.length" class="px-4 py-8 text-center text-muted">
          No Actions are configured. Add an Action to enable it for the entire workspace.
        </div>
        <div v-else-if="!loading && !filteredRows.length" class="px-4 py-8 text-center text-muted">
          No Actions match your filters.
          <UButton label="Clear filters" variant="link" @click="search = ''; projectFilter = 'ALL'" />
        </div>
        <AppTable
          v-else
          v-model:expanded="expanded"
          table-id="workspace-action-settings"
          :data="filteredRows"
          :columns="columns"
          :loading="loading"
          :get-row-id="(row: WorkspaceActionRow) => row.id"
          :ui="{ base: 'table-auto border-separate border-spacing-0', thead: '[&>tr]:bg-default [&>tr]:after:content-none', th: 'py-3 border-b border-default', td: 'align-top border-b border-default' }"
          class="w-full min-w-0"
        >
          <template #details-cell="{ row }">
            <UButton
              :icon="row.getIsExpanded() ? 'i-lucide-chevron-down' : 'i-lucide-chevron-right'"
              :aria-label="`${row.getIsExpanded() ? 'Hide' : 'Show'} details for ${row.original.processor.name}`"
              color="neutral"
              variant="ghost"
              @click="row.toggleExpanded()"
            />
          </template>
          <template #action-cell="{ row }">
            <div class="min-w-56 max-w-xl whitespace-normal break-words">
              <p class="font-medium">
                {{ row.original.processor.name }}
                <UButton
                  v-if="row.original.processor.workflowId && !row.original.processor.global && workflowBuilder?.canEdit(row.original.processor.workflowId)"
                  label="Edit workflow"
                  size="xs"
                  variant="link"
                  @click="workflowBuilder?.editById(row.original.processor.workflowId!)"
                />
              </p>
              <p class="text-sm text-muted mt-1">
                {{ row.original.processor.description || 'No description provided.' }}
              </p>
            </div>
          </template>
          <template #kind-cell="{ row }">
            <ActionKindBadge :kind="row.original.processor.kind" :workflow="!!row.original.processor.workflowId" />
          </template>
          <template #availability-cell="{ row }">
            <ActionScopeBadge :global="row.original.processor.global" />
          </template>
          <template #scope-cell="{ row }">
            <p class="min-w-36 max-w-64 whitespace-normal break-words">
              {{ scopeLabel(row.original) }}
            </p>
          </template>
          <template #role-cell="{ row }">
            <div class="flex min-w-32 flex-col items-start gap-1">
              <ActionExecuteRoleBadge :role="row.original.processor.executeRole" size="md" />
              <span v-if="row.original.executeRoleOverride" class="text-xs text-muted">
                Changed for this workspace
              </span>
            </div>
          </template>
          <template #status-cell="{ row }">
            <UBadge
              :color="row.original.enabled ? 'success' : 'neutral'"
              :icon="row.original.enabled ? 'i-lucide-circle-check' : 'i-lucide-circle-pause'"
              variant="subtle"
              class="shrink-0"
            >
              {{ row.original.enabled ? 'Enabled' : 'Disabled' }}
            </UBadge>
          </template>
          <template #controls-cell="{ row }">
            <div class="flex items-center justify-end gap-1">
              <UTooltip text="Edit scope and access">
                <UButton
                  icon="i-lucide-pencil"
                  :aria-label="`Edit scope and access for ${row.original.processor.name}`"
                  color="neutral"
                  variant="ghost"
                  size="sm"
                  :disabled="pendingIds.includes(row.original.id)"
                  @click="openEdit(row.original)"
                />
              </UTooltip>
              <UTooltip :text="row.original.enabled ? 'Disable Action' : 'Enable Action'">
                <UButton
                  :icon="row.original.enabled ? 'i-lucide-circle-pause' : 'i-lucide-circle-play'"
                  :aria-label="`${row.original.enabled ? 'Disable' : 'Enable'} ${row.original.processor.name}`"
                  :color="row.original.enabled ? 'neutral' : 'primary'"
                  variant="ghost"
                  size="sm"
                  :loading="pendingIds.includes(row.original.id) && !removingIds.includes(row.original.id)"
                  @click="updateActivation(row.original, { scope: row.original.scope, projectIds: row.original.projectIds, enabled: !row.original.enabled })"
                />
              </UTooltip>
              <UTooltip text="Remove Action from workspace">
                <UButton
                  icon="i-lucide-trash-2"
                  :aria-label="`Remove ${row.original.processor.name} from workspace`"
                  color="error"
                  variant="ghost"
                  size="sm"
                  :disabled="pendingIds.includes(row.original.id)"
                  :loading="removingIds.includes(row.original.id)"
                  @click="removeAction(row.original)"
                />
              </UTooltip>
            </div>
          </template>
          <template #expanded="{ row }">
            <dl class="grid gap-6 rounded-lg border border-default bg-default p-4 sm:grid-cols-3 sm:p-5 whitespace-normal">
              <div class="flex min-w-0 items-start gap-3">
                <div class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-elevated">
                  <UIcon name="i-lucide-code" class="size-4 text-muted" />
                </div>
                <div class="min-w-0 space-y-2">
                  <dt class="text-xs font-medium text-muted opacity-70">
                    Action key
                  </dt>
                  <dd>
                    <code class="break-all text-sm font-medium">{{ row.original.processor.processorKey }}</code>
                  </dd>
                </div>
              </div>
              <div class="flex min-w-0 items-start gap-3">
                <div class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-elevated">
                  <UIcon name="i-lucide-shield-user" class="size-4 text-muted" />
                </div>
                <div class="min-w-0 space-y-2">
                  <dt class="text-xs font-medium text-muted opacity-70">
                    Default role
                  </dt>
                  <dd>
                    <UBadge color="neutral" variant="soft">
                      {{ defaultRole(row.original) === 'CURATOR' ? 'Curator' : 'Editor' }}
                    </UBadge>
                  </dd>
                </div>
              </div>
              <div class="flex min-w-0 items-start gap-3">
                <div class="flex size-9 shrink-0 items-center justify-center rounded-lg bg-elevated">
                  <UIcon :name="row.original.processor.lockMode === 'NONE' ? 'i-lucide-lock-open' : 'i-lucide-lock'" class="size-4 text-muted" />
                </div>
                <div class="min-w-0 space-y-2">
                  <dt class="text-xs font-medium text-muted opacity-70">
                    Locking
                  </dt>
                  <dd>
                    <UBadge color="neutral" variant="soft">
                      {{ row.original.processor.lockMode === 'NONE' ? 'No locking' : row.original.processor.lockMode === 'PAGES' ? 'Pages' : 'Project' }}
                    </UBadge>
                  </dd>
                </div>
              </div>
            </dl>
          </template>
        </AppTable>
      </section>
    </UPageCard>
    <UAlert
      v-else
      title="Actions management unavailable"
      description="You do not have permission to manage Actions for this workspace."
      color="neutral"
    />

    <UModal
      v-model:open="addOpen"
      title="Add Actions"
      description="Selected Actions will be enabled for the entire workspace. You can edit their scope afterward."
      :dismissible="!adding"
      :close="!adding"
      :ui="{ content: 'sm:max-w-4xl' }"
    >
      <template #body>
        <div class="space-y-4">
          <UInput
            v-model="addSearch"
            icon="i-lucide-search"
            aria-label="Search available Actions"
            placeholder="Search available Actions…"
            class="w-full"
          />
          <UAlert
            v-if="addError"
            title="Could not add all Actions"
            :description="addError"
            color="error"
          />
          <p v-if="!available.length" class="text-muted">
            No additional Actions are available. A global administrator can make more Actions available.
          </p>
          <p v-else-if="!filteredAvailable.length" class="text-muted">
            No available Actions match your search.
          </p>
          <AppTable
            v-else
            table-id="workspace-action-settings-available"
            :data="filteredAvailable"
            :columns="addColumns"
            :ui="{ base: 'table-auto border-separate border-spacing-0', thead: '[&>tr]:bg-default [&>tr]:after:content-none', td: 'align-top border-b border-default' }"
          >
            <template #select-header>
              <UCheckbox
                :model-value="selectAllState"
                :aria-label="selectAllState === true ? 'Deselect all Actions' : 'Select all Actions'"
                :disabled="adding"
                @update:model-value="selectAllVisible(selectAllState !== true)"
              />
            </template>
            <template #select-cell="{ row }">
              <UCheckbox
                :model-value="selectedIds.includes(row.original.id)"
                :aria-label="`Select ${row.original.name}`"
                :disabled="adding"
                @update:model-value="selectAction(row.original.id, $event === true)"
              />
            </template>
            <template #action-cell="{ row }">
              <div class="min-w-56 whitespace-normal break-words">
                <p class="font-medium">
                  {{ row.original.name }}
                </p><p class="text-muted text-sm mt-1">
                  {{ row.original.description || 'No description provided.' }}
                </p>
              </div>
            </template>
            <template #kind-cell="{ row }">
              <ActionKindBadge :kind="row.original.kind" :workflow="!!row.original.workflowId" />
            </template>
            <template #availability-cell="{ row }">
              <ActionScopeBadge :global="row.original.global" />
            </template>
          </AppTable>
        </div>
      </template>
      <template #footer>
        <div class="flex justify-end gap-2 w-full">
          <UButton
            label="Cancel"
            color="neutral"
            variant="outline"
            :disabled="adding"
            @click="addOpen = false"
          />
          <UButton
            :label="`Add${selectedIds.length ? ` (${selectedIds.length})` : ''}`"
            :loading="adding"
            :disabled="!selectedIds.length"
            @click="addActions"
          />
        </div>
      </template>
    </UModal>

    <UModal
      v-model:open="editOpen"
      title="Edit scope and access"
      :description="editRow?.processor.name"
      :dismissible="!editRow || !pendingIds.includes(editRow.id)"
      :close="!editRow || !pendingIds.includes(editRow.id)"
    >
      <template #body>
        <div v-if="editRow" class="space-y-4">
          <UAlert
            v-if="editError"
            title="Could not save changes"
            :description="editError"
            color="error"
          />
          <URadioGroup v-model="editScope" :items="scopeOptions" :disabled="!['PROCESSING', 'INTEGRATION'].includes(editRow.processor.kind) || pendingIds.includes(editRow.id)" />
          <p v-if="!['PROCESSING', 'INTEGRATION'].includes(editRow.processor.kind)" class="text-sm text-muted">
            Training and evaluation Actions must be enabled for the entire workspace.
          </p>
          <UFormField v-if="editScope === 'PROJECTS'" label="Projects" required>
            <USelectMenu
              v-model="editProjectIds"
              :items="projectOptions"
              value-key="value"
              multiple
              placeholder="Select projects"
              :disabled="pendingIds.includes(editRow.id)"
              class="w-full"
            />
          </UFormField>
          <USeparator />
          <UFormField v-if="!editRow.processor.workflowId" label="Who can run this Action">
            <URadioGroup v-model="editRole" :items="roleOptions" :disabled="pendingIds.includes(editRow.id)" />
          </UFormField>
          <UFormField v-else label="Who can run this workflow">
            <div class="flex flex-wrap items-center gap-2">
              <ActionExecuteRoleBadge :role="editRow.processor.executeRole" />
              <span class="text-sm text-muted">Follows the strictest role among its steps. Change a step's Action to change this.</span>
            </div>
          </UFormField>
        </div>
      </template>
      <template #footer>
        <div class="flex justify-end gap-2 w-full">
          <UButton
            label="Cancel"
            color="neutral"
            variant="outline"
            :disabled="!!editRow && pendingIds.includes(editRow.id)"
            @click="editOpen = false"
          />
          <UButton
            label="Save"
            :loading="!!editRow && pendingIds.includes(editRow.id)"
            :disabled="!editRow || (editScope === 'PROJECTS' && !editProjectIds.length)"
            @click="saveEdit"
          />
        </div>
      </template>
    </UModal>
  </div>
</template>
