import Keycloak from 'keycloak-js'

export const identity = new Keycloak({
  url: import.meta.env.VITE_KEYCLOAK_URL || 'http://127.0.0.1:8080',
  realm: import.meta.env.VITE_KEYCLOAK_REALM || 'incident-lab',
  clientId: 'incident-console',
})

export const consoleUrl = new URL('/', window.location.origin).href

export class ApiError extends Error {
  constructor(status, message) {
    super(message)
    this.status = status
  }
}

export async function request(path, { method = 'GET', body, key, signal } = {}) {
  try {
    await identity.updateToken(30)
  } catch {
    identity.clearToken()
    throw new ApiError(401, 'Your session expired. Sign in again to continue.')
  }

  const headers = { Authorization: `Bearer ${identity.token}`, Accept: 'application/json' }
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  if (key) headers['Idempotency-Key'] = key

  const response = await fetch(`/api${path}`, {
    method,
    body: JSON.stringify(body),
    headers,
    signal,
    cache: 'no-store',
    credentials: 'omit',
    redirect: 'error',
  })

  if (response.status === 401) {
    throw new ApiError(401, 'The service rejected this session. Sign in again.')
  }
  if (response.status === 403) {
    throw new ApiError(403, 'Your role does not allow this action.')
  }
  if (!response.ok) {
    const problem = await response.json().catch(() => null)
    throw new ApiError(response.status, problem?.detail || `Request failed (HTTP ${response.status}).`)
  }
  return response.status === 204 ? null : response.json()
}

export function alertPath(alert, suffix = '', params = {}) {
  const query = new URLSearchParams({ startsAt: alert.startsAt, ...params })
  return `/alerts/${encodeURIComponent(alert.fingerprint)}${suffix}?${query}`
}

export function incidentPath(id) {
  return `/incidents/${encodeURIComponent(id)}`
}

export function alertRef(alert) {
  return { fingerprint: alert.fingerprint, startsAt: alert.startsAt }
}

export function apply(path, body) {
  return request(path, { method: 'PUT', body })
}
