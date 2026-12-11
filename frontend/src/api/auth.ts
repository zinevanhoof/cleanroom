// Mirrors backend `api/auth`.
import { api } from "@/lib/api"

/** The signed-in user and the upload limits that apply to them. */
export interface MeResponse {
  id: string
  email: string
  emailVerified: boolean
  limits: MeResponse.Limits
}

export declare namespace MeResponse {
  interface Limits {
    maxFileBytes: number
    allowedExtensions: string[]
  }
}

export const getMe = () => api<MeResponse>("/api/me")
