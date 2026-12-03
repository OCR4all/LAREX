import { describe, expect, it } from 'vitest'
import type { ActionAssignmentResponse, ActionDefinitionResponse } from '~/types/action'
import { filterWorkspaceActions, groupWorkspaceActions, unconfiguredActions } from '../workspace-action-activation'

const processor: ActionDefinitionResponse = {
  id: 'action', name: 'Copy pages', processorKey: 'copy', description: 'Preserve full images and XML',
  yaml: '', endpointUrl: '', endpointTimeoutSeconds: 30, kind: 'PROCESSING', executeRole: 'CURATOR',
  lockMode: 'NONE', tags: [], targets: ['PAGE'],
  inputs: { images: { level: 'NONE', requiredForTargets: [] }, xml: { level: 'NONE', requiredForTargets: [] } },
  acceptsImages: false, acceptsXml: false, outputsImages: false, outputsXml: false, outputsFiles: false, overwrites: {},
  enabled: true, global: true, created: '', updated: '', trainingSplits: null, parameters: {}
}
function assignment(projectId: string | null, enabled = true): ActionAssignmentResponse {
  return { id: projectId ?? 'workspace', workspaceId: 'workspace', projectId, enabled, processor }
}

describe('workspace Action table', () => {
  it('groups project assignments into one row with unique projects', () => {
    const rows = groupWorkspaceActions([assignment('a'), assignment('b'), assignment('a')])
    expect(rows).toHaveLength(1)
    expect(rows[0]).toMatchObject({ scope: 'PROJECTS', projectIds: ['a', 'b'], enabled: true })
  })

  it('orders rows by Action name regardless of assignment order', () => {
    const named = (id: string, name: string, enabled: boolean): ActionAssignmentResponse =>
      ({ ...assignment(null, enabled), id, processor: { ...processor, id, name } })
    const rows = groupWorkspaceActions([named('b', 'Binarize', true), named('a', 'Align', false), named('c', 'Crop', true)])
    expect(rows.map(row => row.id)).toEqual(['a', 'b', 'c'])
  })

  it('gives an enabled workspace assignment precedence over legacy project assignments', () => {
    expect(groupWorkspaceActions([assignment('a'), assignment(null)])[0])
      .toMatchObject({ scope: 'WORKSPACE', projectIds: [], enabled: true })
    expect(groupWorkspaceActions([assignment(null, false), assignment('a')])[0])
      .toMatchObject({ scope: 'PROJECTS', projectIds: ['a'], enabled: true })
  })

  it('retains scope for disabled Actions', () => {
    expect(groupWorkspaceActions([assignment('a', false), assignment('b', false)])[0])
      .toMatchObject({ scope: 'PROJECTS', projectIds: ['a', 'b'], enabled: false })
    expect(groupWorkspaceActions([assignment(null, false), assignment('a', false)])[0])
      .toMatchObject({ scope: 'WORKSPACE', enabled: false })
  })

  it('includes workspace-wide Actions in every project filter and searches descriptions and keys', () => {
    const workspace = groupWorkspaceActions([assignment(null)])
    expect(filterWorkspaceActions(workspace, 'full images', 'any')).toHaveLength(1)
    expect(filterWorkspaceActions(workspace, 'copy', '')).toHaveLength(1)
    expect(filterWorkspaceActions(workspace, 'missing', '')).toHaveLength(0)
    const scoped = groupWorkspaceActions([assignment('a', false)])
    expect(filterWorkspaceActions(scoped, '', 'a')).toHaveLength(1)
    expect(filterWorkspaceActions(scoped, '', 'b')).toHaveLength(0)
  })

  it('carries the workspace role override onto the row', () => {
    expect(groupWorkspaceActions([assignment(null)])[0]!.executeRoleOverride).toBeNull()
    expect(groupWorkspaceActions([{ ...assignment('a'), executeRoleOverride: 'EDITOR' }, assignment('b')])[0]!.executeRoleOverride)
      .toBe('EDITOR')
  })

  it('excludes configured Actions including disabled and project-only assignments from Add', () => {
    expect(unconfiguredActions([processor], [assignment('a', false)])).toEqual([])
    expect(unconfiguredActions([processor], [])).toEqual([processor])
  })
})
