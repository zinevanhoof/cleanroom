<script setup lang="ts">
import { RouterLink, useRouter } from "vue-router"
import AuthLayout from "@/components/auth/AuthLayout.vue"
import EmailForm from "@/components/auth/EmailForm.vue"
import OTPForm from "@/components/new-york-v4/blocks/otp-01/components/OTPForm.vue"
import { FieldDescription } from "@/components/ui/field"
import { useKratosFlow } from "@/composables/useKratosFlow"
import { csrfToken, kratos, nextStep, nodeValue } from "@/lib/kratos"

const router = useRouter()

const { flow, loading, error, submit } = useKratosFlow({
  create: () => kratos.createBrowserRecoveryFlow(),
  get: id => kratos.getRecoveryFlow({ id }),
})

// Kratos answers the same way whether or not the address exists, and only mails known addresses.
async function sendCode(email: string) {
  const result = await submit(flow => kratos.updateRecoveryFlow({
    flow: flow.id,
    updateRecoveryFlowBody: { method: "code", csrf_token: csrfToken(flow), email },
  }))
  if (result)
    flow.value = result
}

async function recover(code: string) {
  const result = await submit(flow => kratos.updateRecoveryFlow({
    flow: flow.id,
    updateRecoveryFlowBody: { method: "code", csrf_token: csrfToken(flow), code },
  }))
  if (!result)
    return
  // A valid code signs the user in and hands over a settings flow to choose a new password.
  const next = nextStep(result.continue_with)
  if (next)
    await router.push({ name: next.name, query: { flow: next.flow } })
  else
    flow.value = result
}

function resend() {
  const email = flow.value && nodeValue(flow.value, "email")
  if (email)
    sendCode(email)
}
</script>

<template>
  <AuthLayout>
    <template v-if="flow">
      <OTPForm
        v-if="flow.state === 'sent_email'"
        :flow="flow"
        :loading="loading"
        :error="error"
        title="Enter recovery code"
        description="If an account exists for that email, we sent it a 6-digit code."
        label="Recovery code"
        submit-label="Continue"
        @submit="recover"
        @resend="resend"
      >
        <template #footer>
          <FieldDescription class="text-center">
            <RouterLink :to="{ name: 'login' }">
              Back to login
            </RouterLink>
          </FieldDescription>
        </template>
      </OTPForm>

      <EmailForm
        v-else
        :flow="flow"
        :loading="loading"
        :error="error"
        title="Forgot your password?"
        description="Enter your email address and we'll send you a code to reset your password."
        submit-label="Send recovery code"
        @submit="sendCode"
      >
        <template #footer>
          <FieldDescription class="text-center">
            Remembered it?
            <RouterLink :to="{ name: 'login' }">
              Back to login
            </RouterLink>
          </FieldDescription>
        </template>
      </EmailForm>
    </template>
  </AuthLayout>
</template>
