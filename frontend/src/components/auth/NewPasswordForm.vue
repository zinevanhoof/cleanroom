<script setup lang="ts">
import type { SettingsFlow } from "@ory/kratos-client-fetch"
import { Field as VeeField, useForm } from "vee-validate"
import { z } from "zod"
import FlowMessages from "@/components/auth/FlowMessages.vue"
import { Button } from "@/components/ui/button"
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card"
import {
  Field,
  FieldDescription,
  FieldError,
  FieldGroup,
  FieldLabel,
} from "@/components/ui/field"
import { Input } from "@/components/ui/input"
import { useFlowErrors } from "@/composables/useFlowErrors"

const props = defineProps<{
  flow: SettingsFlow
  loading?: boolean
  error?: string
}>()

const emit = defineEmits<{
  submit: [password: string]
}>()

const schema = z.object({
  password: z.string().min(8, "Password is too short."),
  confirmPassword: z.string(),
}).refine(values => values.password === values.confirmPassword, {
  message: "Passwords do not match.",
  path: ["confirmPassword"],
})

const form = useForm({ validationSchema: schema, initialValues: { password: "", confirmPassword: "" } })
useFlowErrors(form, () => props.flow, { password: "password" })

const onSubmit = form.handleSubmit(values => emit("submit", values.password))
</script>

<template>
  <Card>
    <CardHeader>
      <CardTitle>Choose a new password</CardTitle>
      <CardDescription>
        Enter a new password for your account
      </CardDescription>
    </CardHeader>
    <CardContent>
      <form novalidate @submit="onSubmit">
        <FieldGroup>
          <FlowMessages :messages="flow.ui.messages" :error="error" />
          <VeeField v-slot="{ componentField, errors }" name="password">
            <Field :data-invalid="!!errors.length">
              <FieldLabel for="password">
                New password
              </FieldLabel>
              <Input
                id="password"
                v-bind="componentField"
                type="password"
                autocomplete="new-password"
                :aria-invalid="!!errors.length"
              />
              <FieldDescription>Must be at least 8 characters long.</FieldDescription>
              <FieldError v-if="errors.length" :errors="errors" />
            </Field>
          </VeeField>
          <VeeField v-slot="{ componentField, errors }" name="confirmPassword">
            <Field :data-invalid="!!errors.length">
              <FieldLabel for="confirm-password">
                Confirm Password
              </FieldLabel>
              <Input
                id="confirm-password"
                v-bind="componentField"
                type="password"
                autocomplete="new-password"
                :aria-invalid="!!errors.length"
              />
              <FieldError v-if="errors.length" :errors="errors" />
            </Field>
          </VeeField>
          <Field>
            <Button type="submit" :disabled="loading">
              Save password
            </Button>
          </Field>
        </FieldGroup>
      </form>
    </CardContent>
  </Card>
</template>
