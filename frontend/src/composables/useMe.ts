import { ref } from "vue"
import { api, ApiError } from "@/lib/api"

export interface Me {
  id: string
  email: string
  emailVerified: boolean
  limits: { maxFileBytes: number, allowedExtensions: string[] }
}

// Shared across components: undefined while loading, null when signed out.
const me = ref<Me | null>()
let pending: Promise<Me | null> | undefined

/** The signed-in user according to our API (which asks Kratos), or null. Cached until `reset()`. */
export function loadMe(): Promise<Me | null> {
  pending ??= api<Me>("/api/me")
    .then(value => (me.value = value))
    .catch((e) => {
      pending = undefined
      if (e instanceof ApiError && e.status === 401)
        return (me.value = null)
      throw e
    })
  return pending
}

export function useMe() {
  loadMe().catch(() => {})
  return {
    me,
    /** Forget the cached user, e.g. after logging out. */
    reset() {
      pending = undefined
      me.value = null
    },
  }
}
