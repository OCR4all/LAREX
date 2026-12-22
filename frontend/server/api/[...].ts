import { Readable } from 'node:stream'
import { pipeline } from 'node:stream/promises'

export default defineEventHandler(async (event) => {
  const config = useRuntimeConfig(event)

  const path = getRequestURL(event).pathname.replace(/^\/api\/?/, '')
  const method = toHttpMethod(event.node.req.method)

  if (path.startsWith('auth/')) {
    throw createError({
      statusCode: 404,
      statusMessage: 'Not Found'
    })
  }

  const contentType = event.node.req.headers['content-type'] || ''
  if (contentType.includes('multipart/form-data')) {
    throw createError({
      statusCode: 400,
      statusMessage: 'File uploads must use /api/upload-proxy/ endpoint'
    })
  }

  const { user, secure } = await getUserSession(event)

  if (!user || !secure?.accessToken) {
    throw createError({
      statusCode: 401,
      statusMessage: 'Unauthorized'
    })
  }

  const { refreshTokenIfExpired } = await import('#server/utils/auth')
  await refreshTokenIfExpired(event, { user, secure })

  const updatedSession = await getUserSession(event)

  const headers: Record<string, string> = {
    'Authorization': `Bearer ${updatedSession.secure?.accessToken}`,
    'Content-Type': event.node.req.headers['content-type'] || 'application/json'
  }
  copyRequestHeader(headers, 'Range', event.node.req.headers.range)
  copyRequestHeader(headers, 'If-Range', event.node.req.headers['if-range'])
  copyRequestHeader(headers, 'If-None-Match', event.node.req.headers['if-none-match'])

  let body: unknown
  if (method !== 'GET' && method !== 'HEAD') {
    try {
      body = await readBody(event)
    } catch {
      // Ignore parsing failures for empty or non-JSON request bodies.
    }
  }

  const backendUrl = `${config.apiBaseInternal}/${path}`

  // H3 defaults string responses to HTML, including XML returned by $fetch.
  function forwardContentHeaders(response: Response) {
    for (const name of ['Content-Type', 'Content-Disposition', 'Content-Security-Policy', 'X-Content-Type-Options']) {
      const value = response.headers.get(name)
      if (value) setHeader(event, name, value)
    }
  }

  if (method === 'GET' && /^projects\/[^/]+\/pages(?:\/[^/]+)?$/.test(path)) {
    setHeader(event, 'Cache-Control', 'no-store')
  }

  try {
    const isBlobRequest = path.includes('/blob') || path.includes('/export') || path.includes('/download') || path.endsWith('/presentation') || path.endsWith('/thumbnail')

    if (isBlobRequest) {
      const query = getQuery(event) as Record<string, string | string[] | undefined>
      const queryString = toQueryString(query)
      const fullUrl = `${backendUrl}${queryString}`

      const response = await fetch(fullUrl, {
        method,
        headers,
        body: toRequestBody(body)
      })

      if (!response.ok) {
        const retryAfter = response.headers.get('retry-after')
        if (retryAfter) setHeader(event, 'Retry-After', Number.parseInt(retryAfter, 10) || 2)
        setHeader(event, 'Cache-Control', 'no-store')
        const data = await response.json().catch(() => null) as { message?: string } | null
        throw createError({ statusCode: response.status, statusMessage: data?.message || response.statusText })
      }

      forwardContentHeaders(response)
      if (!response.headers.has('content-type')) {
        setHeader(event, 'Content-Type', 'application/octet-stream')
      }
      const cacheControl = response.headers.get('cache-control')
      const contentLength = response.headers.get('content-length')
      const connection = response.headers.get('connection')
      const contentRange = response.headers.get('content-range')
      const acceptRanges = response.headers.get('accept-ranges')
      const etag = response.headers.get('etag')

      if (cacheControl) {
        setHeader(event, 'Cache-Control', cacheControl)
      }
      if (contentLength) {
        const parsedLength = Number.parseInt(contentLength, 10)
        if (!Number.isNaN(parsedLength)) {
          setHeader(event, 'Content-Length', parsedLength)
        }
      }
      if (connection) {
        setHeader(event, 'Connection', connection)
      }
      if (contentRange) setHeader(event, 'Content-Range', contentRange)
      if (acceptRanges) setHeader(event, 'Accept-Ranges', acceptRanges)
      if (etag) setHeader(event, 'ETag', etag)
      for (const name of ['X-Original-Width', 'X-Original-Height', 'X-Export-Warnings']) {
        const value = response.headers.get(name)
        if (value) setHeader(event, name, value)
      }

      // H3's Web Stream adapter does not wait for the Node response's drain
      // event. Large exports can therefore be buffered in the frontend process
      // until the container reaches its memory limit. Node's pipeline preserves
      // backpressure and also tears down the upstream stream when the client
      // disconnects.
      await pipeline(
        Readable.fromWeb(response.body! as unknown as Parameters<typeof Readable.fromWeb>[0]),
        event.node.res
      )
      return
    } else {
      const response = await $fetch.raw(backendUrl, {
        method,
        headers,
        body: body as Record<string, unknown> | BodyInit | null | undefined,
        query: getQuery(event)
      })
      forwardContentHeaders(response)
      if (typeof response._data === 'string' && !response.headers.has('content-type')) {
        setHeader(event, 'Content-Type', 'text/plain; charset=utf-8')
      }
      return response._data
    }
  } catch (error: unknown) {
    if (isExpectedDisconnectError(error)) {
      console.debug(`[api proxy] Client disconnected while streaming /api/${path}`)
      return
    }

    const resolvedError = error as {
      response?: { status?: number, statusText?: string }
      statusCode?: number
      statusMessage?: string
      data?: unknown
      message?: string
    }
    const statusCode = resolvedError.response?.status || resolvedError.statusCode || 500
    const errorData = isErrorResponseData(resolvedError.data) ? resolvedError.data : undefined

    if (statusCode === 401) {
      throw createError({
        statusCode: 401,
        statusMessage: 'Unauthorized',
        data: errorData
      })
    }

    throw createError({
      statusCode,
      statusMessage: errorData?.message
        || resolvedError.statusMessage
        || resolvedError.response?.statusText
        || resolvedError.message
        || 'Internal Server Error',
      data: errorData
    })
  }
})

type ErrorResponseData = {
  status?: number
  error?: string
  message?: string
  path?: string
  details?: string[]
  code?: string
}

function toRequestBody(body: unknown): BodyInit | undefined {
  if (body == null) {
    return undefined
  }
  if (body instanceof ArrayBuffer) {
    return body
  }
  if (ArrayBuffer.isView(body)) {
    return body as unknown as BodyInit
  }
  if (typeof body === 'string') {
    return body
  }
  return JSON.stringify(body)
}

function toQueryString(query: Record<string, string | string[] | undefined>): string {
  const params = new URLSearchParams()
  for (const [key, rawValue] of Object.entries(query)) {
    if (rawValue == null) {
      continue
    }
    if (Array.isArray(rawValue)) {
      for (const value of rawValue) {
        params.append(key, String(value))
      }
      continue
    }
    params.append(key, String(rawValue))
  }
  const serialized = params.toString()
  return serialized ? `?${serialized}` : ''
}

function isErrorResponseData(value: unknown): value is ErrorResponseData {
  if (!value || typeof value !== 'object') {
    return false
  }

  const candidate = value as Record<string, unknown>
  return typeof candidate.message === 'string'
}

function copyRequestHeader(target: Record<string, string>, name: string, value: string | string[] | undefined): void {
  if (Array.isArray(value)) target[name] = value.join(', ')
  else if (value) target[name] = value
}

type ProxyMethod = 'GET' | 'HEAD' | 'POST' | 'PUT' | 'PATCH' | 'DELETE' | 'CONNECT' | 'OPTIONS' | 'TRACE'

function toHttpMethod(method: string | undefined): ProxyMethod {
  const normalized = method?.toUpperCase()
  switch (normalized) {
    case 'GET':
    case 'HEAD':
    case 'POST':
    case 'PUT':
    case 'PATCH':
    case 'DELETE':
    case 'CONNECT':
    case 'OPTIONS':
    case 'TRACE':
      return normalized
    default:
      return 'GET'
  }
}
