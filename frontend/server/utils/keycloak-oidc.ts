import type { H3Event } from 'h3'

export interface KeycloakConfig {
  serverUrl: string
  serverUrlInternal?: string
  realm: string
  clientId: string
  clientSecret: string
  redirectURL: string
}

export function useKeycloakConfig(event?: H3Event): KeycloakConfig {
  return useRuntimeConfig(event).oauth.keycloak as KeycloakConfig
}

export function resolveKeycloakOidcConfig(keycloak: KeycloakConfig, dark?: unknown) {
  const publicUrl = `${keycloak.serverUrl}/realms/${keycloak.realm}/protocol/openid-connect`
  const internalUrl = `${keycloak.serverUrlInternal || keycloak.serverUrl}/realms/${keycloak.realm}/protocol/openid-connect`

  return {
    clientId: keycloak.clientId,
    clientSecret: keycloak.clientSecret,
    redirectURL: keycloak.redirectURL,
    scope: ['openid'],
    openidConfig: {
      authorization_endpoint: `${publicUrl}/auth`,
      token_endpoint: `${internalUrl}/token`,
      userinfo_endpoint: `${internalUrl}/userinfo`
    },
    params: {
      authorization_endpoint: dark === 'true' || dark === 'false' ? { dark } : {}
    }
  }
}

export function isStaleLoginAttempt(error: unknown): boolean {
  const { statusCode, message, data } = error as { statusCode?: number, message?: string, data?: { error?: string } }
  return (statusCode === 401 && data?.error === 'invalid_grant')
    || (statusCode === 500 && !!message?.endsWith('state mismatch'))
}
