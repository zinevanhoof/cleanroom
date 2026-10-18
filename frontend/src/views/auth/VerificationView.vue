<script setup lang="ts">
import { watch } from "vue"
import { useRouter } from "vue-router"
import { toast } from "vue-sonner"
import AuthLayout from "@/components/auth/AuthLayout.vue"
import EmailForm from "@/components/auth/EmailForm.vue"
import OTPForm from "@/components/new-york-v4/blocks/otp-01/components/OTPForm.vue"
import { useKratosFlow } from "@/composables/useKratosFlow"
import { csrfToken, kratos, nodeMessages, nodeValue } from "@/lib/kratos"

const router = useRouter()

const { flow, loading, error, submit } = useKratosFlow({
  create: () => kratos.createBrowserVerificationFlow(),
  get: id => kratos.getVerificationFlow({ id }),
})

async function sendCode(email: string) {
  const result = await submit(flow => kratos.updateVerificationFlow({
    flow: flow.id,
    updateVerificationFlowBody: { method: "code", csrf_token: csrfToken(flow), email },
  }))
  if (result)
    flow.value = result
}

async function verify(code: string) {
  const result = await submit(flow => kratos.updateVerificationFlow({
    flow: flow.id,
    updateVerificationFlowBody: { method: "code", csrf_token: csrfToken(flow), code },
  }))
  if (!result)
    return
  // A rejected code also comes back as a 200, still in `sent_email`, with a message on the code node.
  if (result.state === "passed_challenge") {
    toast.success("Email verified")
    await router.push({ name: "home" })
  }
  else {
    flow.value = result
  }
}

function resend() {
  const email = flow.value && nodeValue(flow.value, "email")
  if (email)
    sendCode(email)
}

// The link in the email goes to Kratos, which pre-fills the code on the flow and redirects here.
// Submit it right away so clicking the link is enough to verify.
let autoSubmitted = false
watch(flow, (current) => {
  if (autoSubmitted || current?.state !== "sent_email")
    return
  const code = nodeValue(current, "code")
  if (code && nodeMessages(current, "code").length === 0) {
    autoSubmitted = true
    verify(code)
  }
})
</script>

<template>
  <AuthLayout>
    <template v-if="flow">
      <OTPForm
        v-if="flow.state === 'sent_email'"
        :flow="flow"
        :loading="loading"
        :error="error"
        title="Verify your email"
        description="We sent a 6-digit code to your email."
        label="Verification code"
        submit-label="Verify"
        @submit="verify"
        @resend="resend"
      />

      <EmailForm
        v-else
        :flow="flow"
        :loading="loading"
        :error="error"
        title="Verify your email"
        description="Enter your email address and we'll send you a verification code."
        submit-label="Send code"
        @submit="sendCode"
      />
    </template>
  </AuthLayout>
</template>
