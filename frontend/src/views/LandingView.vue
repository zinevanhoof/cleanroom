<script setup lang="ts">
import type { Session } from "@ory/kratos-client-fetch"
import { computed, onMounted, ref } from "vue"
import { RouterLink } from "vue-router"
import { Button } from "@/components/ui/button"
import {
  Card,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card"
import { kratos } from "@/lib/kratos"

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
}

const placeholders = [
  { title: "Feature one", description: "A short placeholder describing the first feature." },
  { title: "Feature two", description: "A short placeholder describing the second feature." },
  { title: "Feature three", description: "A short placeholder describing the third feature." },
]
</script>

<template>
  <div class="flex min-h-svh flex-col">
    <header class="border-b">
      <div class="mx-auto flex h-14 w-full max-w-5xl items-center justify-between px-4">
        <RouterLink :to="{ name: 'home' }" class="font-semibold tracking-tight">
          cleanroom
        </RouterLink>
        <nav v-if="session !== undefined" class="flex items-center gap-2">
          <template v-if="session">
            <span class="text-muted-foreground mr-2 text-sm">Signed in as {{ displayName }}</span>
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
      <p class="mx-auto max-w-5xl px-4 py-2 text-sm">
        Your email address is not verified yet.
        <RouterLink :to="{ name: 'verification' }" class="underline underline-offset-4">
          Verify it now
        </RouterLink>
      </p>
    </div>

    <main class="mx-auto flex w-full max-w-5xl flex-1 flex-col gap-16 px-4 py-20">
      <section class="flex flex-col items-center gap-6 text-center">
        <h1 class="text-4xl font-bold tracking-tight md:text-5xl">
          Placeholder headline for cleanroom
        </h1>
        <p class="text-muted-foreground max-w-2xl text-lg">
          A placeholder subheading that explains what cleanroom does and why someone would want to use it.
        </p>
        <div v-if="session === null" class="flex gap-3">
          <Button size="lg" as-child>
            <RouterLink :to="{ name: 'registration' }">
              Get started
            </RouterLink>
          </Button>
          <Button size="lg" variant="outline" as-child>
            <RouterLink :to="{ name: 'login' }">
              Sign in
            </RouterLink>
          </Button>
        </div>
      </section>

      <section class="grid gap-4 md:grid-cols-3">
        <Card v-for="item in placeholders" :key="item.title">
          <CardHeader>
            <CardTitle>{{ item.title }}</CardTitle>
            <CardDescription>{{ item.description }}</CardDescription>
          </CardHeader>
        </Card>
      </section>
    </main>

    <footer class="text-muted-foreground border-t py-6 text-center text-sm">
      © cleanroom
    </footer>
  </div>
</template>
