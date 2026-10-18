<script setup lang="ts">
import type { RegistrationFlow } from "@ory/kratos-client-fetch"
import { Field as VeeField, useForm } from "vee-validate"
import { RouterLink } from "vue-router"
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
import { Input } from '@/components/ui/input'
import { useFlowErrors } from "@/composables/useFlowErrors"
import { nodeValue } from "@/lib/kratos"

const props = defineProps<{
  flow: RegistrationFlow
  loading?: boolean
  error?: string
}>()

const emit = defineEmits<{
  submit: [values: { firstName: string, lastName: string, email: string, password: string }]
}>()

const schema = z.object({
  firstName: z.string().trim().min(1, "Enter your first name."),
  lastName: z.string().trim().min(1, "Enter your last name."),
  email: z.email("Enter a valid email address."),
  password: z.string().min(8, "Password is too short."),
  confirmPassword: z.string(),
}).refine(values => values.password === values.confirmPassword, {
  message: "Passwords do not match.",
  path: ["confirmPassword"],
})

const form = useForm({
  validationSchema: schema,
  initialValues: {
    firstName: nodeValue(props.flow, "traits.name.first") ?? "",
    lastName: nodeValue(props.flow, "traits.name.last") ?? "",
    email: nodeValue(props.flow, "traits.email") ?? "",
    password: "",
    confirmPassword: "",
  },
})
useFlowErrors(form, () => props.flow, {
  firstName: "traits.name.first",
  lastName: "traits.name.last",
  email: "traits.email",
  password: "password",
})

const onSubmit = form.handleSubmit(({ confirmPassword: _, ...values }) => emit("submit", values))
</script>

<template>
  <Card>
    <CardHeader>
      <CardTitle>Create an account</CardTitle>
      <CardDescription>
        Enter your information below to create your account
      </CardDescription>
    </CardHeader>
    <CardContent>
      <form novalidate @submit="onSubmit">
        <FieldGroup>
          <FlowMessages :messages="flow.ui.messages" :error="error" />
          <div class="grid grid-cols-2 gap-4">
            <VeeField v-slot="{ componentField, errors }" name="firstName">
              <Field :data-invalid="!!errors.length">
                <FieldLabel for="first-name">
                  First name
                </FieldLabel>
                <Input
                  id="first-name"
                  v-bind="componentField"
                  type="text"
                  autocomplete="given-name"
                  placeholder="John"
                  :aria-invalid="!!errors.length"
                />
                <FieldError v-if="errors.length" :errors="errors" />
              </Field>
            </VeeField>
            <VeeField v-slot="{ componentField, errors }" name="lastName">
              <Field :data-invalid="!!errors.length">
                <FieldLabel for="last-name">
                  Last name
                </FieldLabel>
                <Input
                  id="last-name"
                  v-bind="componentField"
                  type="text"
                  autocomplete="family-name"
                  placeholder="Doe"
                  :aria-invalid="!!errors.length"
                />
                <FieldError v-if="errors.length" :errors="errors" />
              </Field>
            </VeeField>
          </div>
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
              <FieldDescription>
                We'll use this to contact you. We will not share your email with
                anyone else.
              </FieldDescription>
              <FieldError v-if="errors.length" :errors="errors" />
            </Field>
          </VeeField>
          <VeeField v-slot="{ componentField, errors }" name="password">
            <Field :data-invalid="!!errors.length">
              <FieldLabel for="password">
                Password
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
              <FieldDescription>Please confirm your password.</FieldDescription>
              <FieldError v-if="errors.length" :errors="errors" />
            </Field>
          </VeeField>
          <FieldGroup>
            <Field>
              <Button type="submit" :disabled="loading">
                Create Account
              </Button>
              <FieldDescription class="px-6 text-center">
                Already have an account?
                <RouterLink :to="{ name: 'login' }">
                  Sign in
                </RouterLink>
              </FieldDescription>
            </Field>
          </FieldGroup>
        </FieldGroup>
      </form>
    </CardContent>
  </Card>
</template>
