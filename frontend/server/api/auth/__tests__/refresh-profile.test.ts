import { afterEach, expect, it, vi } from 'vitest'

const user = { id: 'user-1', login: 'user', name: 'User', email: '', roles: ['GLOBAL_ADMIN'] }
vi.mock('#server/utils/session-profile', () => ({ buildSessionUser: vi.fn(async () => structuredClone(user)) }))
vi.mock('#server/utils/auth', () => ({ refreshTokenIfExpired: vi.fn() }))
afterEach(() => vi.unstubAllGlobals())

it('replaces the session instead of merging into it, so roles do not accumulate in the cookie', async () => {
  const secure = { accessToken: 'access-token', refreshToken: 'refresh-token', accessTokenExpires: 1000 }
  const session = { user: { ...user, roles: ['GLOBAL_ADMIN', 'GLOBAL_ADMIN'] }, secure }
  const merge = vi.fn()
  const replace = vi.fn()
  vi.stubGlobal('defineEventHandler', (handler: unknown) => handler)
  vi.stubGlobal('getUserSession', async () => session)
  vi.stubGlobal('setUserSession', merge)
  vi.stubGlobal('replaceUserSession', replace)
  vi.stubGlobal('useRuntimeConfig', () => ({ oauth: { keycloak: { serverUrl: 'http://keycloak', realm: 'larex' } } }))
  vi.stubGlobal('$fetch', vi.fn().mockResolvedValue({ sub: 'user-1' }))

  const { default: handler } = await import('../refresh-profile.post')
  const event = {} as never
  await expect(handler(event)).resolves.toMatchObject({ success: true })
  expect(merge).not.toHaveBeenCalled()
  expect(replace).toHaveBeenCalledExactlyOnceWith(event, { user, secure })
})
