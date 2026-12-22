import { useKeycloakConfig } from '#server/utils/keycloak-oidc'

export default defineEventHandler(async (event) => {
  const keycloak = useKeycloakConfig(event)

  return buildKeycloakActionUrl({
    serverUrl: keycloak.serverUrl,
    realm: keycloak.realm,
    clientId: keycloak.clientId,
    redirectUrl: keycloak.redirectURL,
    callback: 'password-change',
    action: 'UPDATE_PASSWORD'
  })
})
