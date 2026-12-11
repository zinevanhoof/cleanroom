// Fetch wrapper for our own API (/api, proxied to the Spring Boot app in dev). Authentication is
// the Kratos session cookie, which the browser sends because the API is same-origin. Spring
// Security's CSRF protection expects the XSRF-TOKEN cookie echoed back as X-XSRF-TOKEN on
// state-changing requests.

import type { ErrorResponse } from "@/api/error"

export class ApiError extends Error {
  readonly status: number
  readonly code: string | undefined

  constructor(status: number, code: string | undefined, message: string) {
    super(message)
    this.status = status
    this.code = code
  }
}

const UNSAFE_METHODS = new Set(["POST", "PUT", "PATCH", "DELETE"])

function cookie(name: string): string | undefined {
  const prefix = `${name}=`
  return document.cookie
    .split("; ")
    .find(part => part.startsWith(prefix))
    ?.slice(prefix.length)
}

export async function api<T>(path: string, init: RequestInit & { json?: unknown } = {}): Promise<T> {
  const { json, ...rest } = init
  const method = (rest.method ?? (json === undefined ? "GET" : "POST")).toUpperCase()
  const headers = new Headers(rest.headers)
  headers.set("Accept", "application/json")
  if (json !== undefined)
    headers.set("Content-Type", "application/json")
  if (UNSAFE_METHODS.has(method)) {
    const token = cookie("XSRF-TOKEN")
    if (token)
      headers.set("X-XSRF-TOKEN", decodeURIComponent(token))
  }

  const response = await fetch(path, {
    ...rest,
    method,
    headers,
    credentials: "same-origin",
    body: json === undefined ? rest.body : JSON.stringify(json),
  })

  if (!response.ok) {
    const body: Partial<ErrorResponse> = await response.json().catch(() => ({}))
    throw new ApiError(response.status, body.error, body.message ?? `Request failed (${response.status})`)
  }
  if (response.status === 204)
    return undefined as T
  return await response.json() as T
}
