<script setup lang="ts">
import type { Session } from "@ory/kratos-client-fetch"
import { computed, onMounted, ref } from "vue"
import { RouterLink, useRouter } from "vue-router"
import { Button } from "@/components/ui/button"
import { useMe } from "@/composables/useMe"
import { kratos } from "@/lib/kratos"

/** wide: spans the whole window instead of the centered column, e.g. above the dataset viewer. */
const props = defineProps<{ wide?: boolean }>()

/** The header's inner width: centered like the pages below it, or the full window. */
const container = computed(() => props.wide ? "w-full px-3" : "mx-auto w-full max-w-5xl px-4")

const router = useRouter()
const { reset } = useMe()
const session = ref<Session | null>()

const traits = computed(() => session.value?.identity?.traits as
  { email?: string, name?: { first?: string, last?: string } } | undefined)
const displayName = computed(() => traits.value?.name?.first || traits.value?.email)
const unverified = computed(() =>
  session.value?.identity?.verifiable_addresses?.some(address => !address.verified) ?? false)

onMounted(async () => {
  try {
    session.value = await kratos.toSession()
  }
  catch {
    session.value = null // 401: not signed in
  }
})

async function logout() {
  const { logout_token } = await kratos.createBrowserLogoutFlow()
  await kratos.updateLogoutFlow({ token: logout_token })
  session.value = null
  reset()
  await router.push({ name: "home" })
}
</script>

<template>
  <header class="border-b">
    <div class="flex h-14 items-center justify-between" :class="container">
      <div class="flex items-center gap-6">
        <RouterLink :to="{ name: 'home' }" class="font-semibold tracking-tight">
          cleanroom
        </RouterLink>
        <RouterLink
          v-if="session"
          :to="{ name: 'datasets' }"
          class="text-muted-foreground hover:text-foreground text-sm"
          active-class="text-foreground"
        >
          Datasets
        </RouterLink>
      </div>
      <nav v-if="session !== undefined" class="flex items-center gap-2">
        <template v-if="session">
          <span class="text-muted-foreground mr-2 hidden text-sm sm:inline">Signed in as {{ displayName }}</span>
          <Button variant="outline" size="sm" @click="logout">
            Log out
          </Button>
        </template>
        <template v-else>
          <Button variant="ghost" size="sm" as-child>
            <RouterLink :to="{ name: 'login' }">
              Sign in
            </RouterLink>
          </Button>
          <Button size="sm" as-child>
            <RouterLink :to="{ name: 'registration' }">
              Sign up
            </RouterLink>
          </Button>
        </template>
      </nav>
    </div>
  </header>

  <div v-if="session && unverified" class="bg-muted border-b">
    <p class="py-2 text-sm" :class="container">
      Your email address is not verified yet.
      <RouterLink :to="{ name: 'verification' }" class="underline underline-offset-4">
        Verify it now
      </RouterLink>
    </p>
  </div>
</template>
