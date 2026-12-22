import type { H3Event } from 'h3'
import type { RequestEvent } from 'nuxt/server'
import { isStaleLoginAttempt, resolveKeycloakOidcConfig, useKeycloakConfig } from '#server/utils/keycloak-oidc'
import { buildSessionUser } from '#server/utils/session-profile'

const createKeycloakHandler = (event: H3Event) => defineOAuthOidcEventHandler({
  config: resolveKeycloakOidcConfig(useKeycloakConfig(event), getQuery(event).dark),
  async onSuccess(_event, { user, tokens }) {
    const sessionUser = await buildSessionUser(event, user, tokens.access_token)

    await replaceUserSession(event, {
      user: sessionUser,
      secure: {
        accessToken: tokens.access_token,
        refreshToken: tokens.refresh_token ?? '',
        accessTokenExpires: Date.now() + (tokens.expires_in ?? 0) * 1000
      }
    })
    try {
      await $fetch(`${useRuntimeConfig(event).apiBaseInternal}/profile/login`, {
        method: 'POST',
        timeout: 5000,
        headers: { Authorization: `Bearer ${tokens.access_token}` }
      })
    } catch {
      // Account maintenance metadata must not prevent a successful sign-in.
      console.warn('[auth] Failed to record last login')
    }
    return sendRedirect(event, consumeAuthRedirect(event))
  },
  onError(_event, error) {
    consumeAuthRedirect(event)
    throw error
  }
})

export default defineEventHandler(async (event) => {
  const query = getQuery(event)

  if (!query.code && !query.error) {
    storeAuthRedirect(event, query.redirectTo)
  }

  try {
    return await createKeycloakHandler(event)(event as unknown as RequestEvent)
  } catch (error) {
    if (query.code && isStaleLoginAttempt(error)) {
      await clearUserSession(event)
      return sendRedirect(event, `/auth/keycloak?redirectTo=${encodeURIComponent(consumeAuthRedirect(event))}`)
    }
    throw error
  }
})
