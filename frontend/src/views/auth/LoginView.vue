<script setup lang="ts">
import { useRouter } from "vue-router"
import AuthLayout from "@/components/auth/AuthLayout.vue"
import LoginForm from "@/components/new-york-v4/blocks/login-01/components/LoginForm.vue"
import { useKratosFlow } from "@/composables/useKratosFlow"
import { csrfToken, kratos } from "@/lib/kratos"

const router = useRouter()

// The dev user that infra's kratos-seed creates (infra/kratos/seed-identity.json). Only in dev builds.
const devUser = import.meta.env.DEV
  ? { identifier: "dev@cleanroom.dev", password: "cleanroom-dev" }
  : undefined

const { flow, loading, error, submit } = useKratosFlow({
  create: () => kratos.createBrowserLoginFlow(),
  get: id => kratos.getLoginFlow({ id }),
})

async function onSubmit(values: { identifier: string, password: string }) {
  const result = await submit(flow => kratos.updateLoginFlow({
    flow: flow.id,
    updateLoginFlowBody: {
      method: "password",
      csrf_token: csrfToken(flow),
      identifier: values.identifier,
      password: values.password,
    },
  }))
  if (result)
    await router.push({ name: "home" })
}
</script>

<template>
  <AuthLayout>
    <LoginForm v-if="flow" :flow="flow" :loading="loading" :error="error" :defaults="devUser" @submit="onSubmit" />
  </AuthLayout>
</template>
