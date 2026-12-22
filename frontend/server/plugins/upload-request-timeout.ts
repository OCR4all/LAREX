import type { Server } from 'node:http'

export default defineNitroPlugin((nitroApp) => {
  let applied = false
  nitroApp.hooks.hook('request', (event) => {
    if (applied) return
    const server = (event.node?.req?.socket as unknown as { server?: Server } | undefined)?.server
    if (!server) return
    server.requestTimeout = 0
    applied = true
  })
})
