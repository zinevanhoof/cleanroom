import type { MeResponse } from "@/api/auth"
import { ref } from "vue"
import { getMe } from "@/api/auth"
import { ApiError } from "@/lib/api"

// Shared across components: undefined while loading, null when signed out.
const me = ref<MeResponse | null>()
let pending: Promise<MeResponse | null> | undefined

/** The signed-in user according to our API (which asks Kratos), or null. Cached until `reset()`. */
export function loadMe(): Promise<MeResponse | null> {
  pending ??= getMe()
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
