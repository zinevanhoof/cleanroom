<script setup lang="ts">
import type { UiContainer } from "@ory/kratos-client-fetch"
import { Field as VeeField, useForm } from "vee-validate"
import { REGEXP_ONLY_DIGITS } from "vue-input-otp"
import { watch } from "vue"
import { z } from "zod"
import FlowMessages from "@/components/auth/FlowMessages.vue"
import { Button } from '@/components/ui/button'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/components/ui/card'
import {
  Field,
  FieldDescription,
  FieldError,
  FieldGroup,
  FieldLabel,
} from '@/components/ui/field'
import {
  InputOTP,
  InputOTPGroup,
  InputOTPSlot,
} from '@/components/ui/input-otp'
import { useFlowErrors } from "@/composables/useFlowErrors"
import { nodeMessages, nodeValue } from "@/lib/kratos"

const props = defineProps<{
  flow: { ui: UiContainer }
  loading?: boolean
  error?: string
  title: string
  description: string
  label: string
  submitLabel: string
}>()

const emit = defineEmits<{
  submit: [code: string]
  resend: []
}>()

const schema = z.object({
  code: z.string().regex(/^\d{6}$/, "Enter the 6-digit code."),
})

const form = useForm({ validationSchema: schema, initialValues: { code: nodeValue(props.flow, "code") ?? "" } })

// A code copied from the email usually comes with surrounding whitespace or line breaks.
function digitsOnly(pasted: string | undefined) {
  return (pasted ?? "").replace(/\D/g, "")
}

const onSubmit = form.handleSubmit(({ code }) => emit("submit", code))

// Kratos returns a fresh flow after each submit; clear a rejected code so it can be retyped.
watch(() => props.flow, (flow) => {
  if (nodeMessages(flow, "code").length > 0 || flow.ui.messages?.some(m => m.type === "error")) {
    form.setFieldValue("code", "", false)
  }
})
// Registered after the watch above, so the server's message is set after the code is cleared.
useFlowErrors(form, () => props.flow, { code: "code" })
</script>

<template>
  <Card>
    <CardHeader>
      <CardTitle>{{ title }}</CardTitle>
      <CardDescription>{{ description }}</CardDescription>
    </CardHeader>
    <CardContent>
      <form novalidate @submit="onSubmit">
        <FieldGroup>
          <FlowMessages :messages="flow.ui.messages" :error="error" />
          <VeeField v-slot="{ componentField, errors }" name="code">
            <Field :data-invalid="!!errors.length">
              <FieldLabel for="otp">
                {{ label }}
              </FieldLabel>
              <InputOTP
                id="otp"
                v-bind="componentField"
                :maxlength="6"
                :pattern="REGEXP_ONLY_DIGITS"
                :paste-transformer="digitsOnly"
                class="justify-center"
                inputmode="numeric"
                autocomplete="one-time-code"
                :aria-invalid="!!errors.length"
              >
                <InputOTPGroup class="gap-2.5 *:data-[slot=input-otp-slot]:rounded-md *:data-[slot=input-otp-slot]:border">
                  <InputOTPSlot :index="0" />
                  <InputOTPSlot :index="1" />
                  <InputOTPSlot :index="2" />
                  <InputOTPSlot :index="3" />
                  <InputOTPSlot :index="4" />
                  <InputOTPSlot :index="5" />
                </InputOTPGroup>
              </InputOTP>
              <FieldDescription>
                Enter the 6-digit code sent to your email.
              </FieldDescription>
              <FieldError v-if="errors.length" :errors="errors" />
            </Field>
          </VeeField>
          <FieldGroup>
            <Button type="submit" :disabled="loading">
              {{ submitLabel }}
            </Button>
            <FieldDescription class="text-center">
              Didn't receive the code?
              <a href="#" @click.prevent="emit('resend')">Resend</a>
            </FieldDescription>
            <slot name="footer" />
          </FieldGroup>
        </FieldGroup>
      </form>
    </CardContent>
  </Card>
</template>
