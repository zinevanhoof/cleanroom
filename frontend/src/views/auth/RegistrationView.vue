<script setup lang="ts">
import { useRouter } from "vue-router"
import AuthLayout from "@/components/auth/AuthLayout.vue"
import SignupForm from "@/components/new-york-v4/blocks/signup-01/components/SignupForm.vue"
import { useKratosFlow } from "@/composables/useKratosFlow"
import { csrfToken, kratos, nextStep } from "@/lib/kratos"

const router = useRouter()

const { flow, loading, error, submit } = useKratosFlow({
  create: () => kratos.createBrowserRegistrationFlow(),
  get: id => kratos.getRegistrationFlow({ id }),
})

async function onSubmit(values: { firstName: string, lastName: string, email: string, password: string }) {
  const result = await submit(flow => kratos.updateRegistrationFlow({
    flow: flow.id,
    updateRegistrationFlowBody: {
      method: "password",
      csrf_token: csrfToken(flow),
      traits: {
        email: values.email,
        name: { first: values.firstName, last: values.lastName },
      },
      password: values.password,
    },
  }))
  if (!result)
    return
  // Kratos signs the user in and asks to show the verification UI (the code is already mailed).
  const next = nextStep(result.continue_with)
  await router.push(next ? { name: next.name, query: { flow: next.flow } } : { name: "home" })
}
</script>

<template>
  <AuthLayout>
    <SignupForm v-if="flow" :flow="flow" :loading="loading" :error="error" @submit="onSubmit" />
  </AuthLayout>
</template>
