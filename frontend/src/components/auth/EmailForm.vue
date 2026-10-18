<script setup lang="ts">
import type { UiContainer } from "@ory/kratos-client-fetch"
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
  FieldError,
  FieldGroup,
  FieldLabel,
} from "@/components/ui/field"
import { Input } from "@/components/ui/input"
import { useFlowErrors } from "@/composables/useFlowErrors"

const props = defineProps<{
  flow: { ui: UiContainer }
  loading?: boolean
  error?: string
  title: string
  description: string
  submitLabel: string
}>()

const emit = defineEmits<{
  submit: [email: string]
}>()

const schema = z.object({
  email: z.email("Enter a valid email address."),
})

const form = useForm({ validationSchema: schema, initialValues: { email: "" } })
useFlowErrors(form, () => props.flow, { email: "email" })

const onSubmit = form.handleSubmit(values => emit("submit", values.email))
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
          <VeeField v-slot="{ componentField, errors }" name="email">
            <Field :data-invalid="!!errors.length">
              <FieldLabel for="email">
                Email
              </FieldLabel>
              <Input
                id="email"
                v-bind="componentField"
                type="email"
                autocomplete="email"
                placeholder="m@example.com"
                :aria-invalid="!!errors.length"
              />
              <FieldError v-if="errors.length" :errors="errors" />
            </Field>
          </VeeField>
          <Field>
            <Button type="submit" :disabled="loading">
              {{ submitLabel }}
            </Button>
            <slot name="footer" />
          </Field>
        </FieldGroup>
      </form>
    </CardContent>
  </Card>
</template>
