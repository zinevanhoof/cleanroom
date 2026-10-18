<script setup lang="ts">
import { useRouter } from "vue-router"
import { toast } from "vue-sonner"
import AuthLayout from "@/components/auth/AuthLayout.vue"
import NewPasswordForm from "@/components/auth/NewPasswordForm.vue"
import { useKratosFlow } from "@/composables/useKratosFlow"
import { csrfToken, kratos } from "@/lib/kratos"

const router = useRouter()

// For now this page only handles changing the password (used at the end of account recovery).
const { flow, loading, error, submit } = useKratosFlow({
  create: () => kratos.createBrowserSettingsFlow(),
  get: id => kratos.getSettingsFlow({ id }),
})

async function changePassword(password: string) {
  const result = await submit(flow => kratos.updateSettingsFlow({
    flow: flow.id,
    updateSettingsFlowBody: { method: "password", csrf_token: csrfToken(flow), password },
  }))
  if (!result)
    return
  toast.success("Password changed")
  await router.push({ name: "home" })
}
</script>

<template>
  <AuthLayout>
    <NewPasswordForm
      v-if="flow"
      :flow="flow"
      :loading="loading"
      :error="error"
      @submit="changePassword"
    />
  </AuthLayout>
</template>
