<script setup lang="ts">
import type { LoginFlow } from "@ory/kratos-client-fetch"
import type { HTMLAttributes } from "vue"
import { cn } from "cn"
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
  class?: HTMLAttributes["class"]
  flow: LoginFlow
  loading?: boolean
  error?: string
  /** Values to start with, e.g. the dev user. An identifier from the flow wins. */
  defaults?: { identifier: string, password: string }
}>()

const emit = defineEmits<{
  submit: [values: { identifier: string, password: string }]
}>()

const schema = z.object({
  identifier: z.email("Enter a valid email address."),
  password: z.string().min(1, "Enter your password."),
})

const form = useForm({
  validationSchema: schema,
  initialValues: {
    identifier: nodeValue(props.flow, "identifier") ?? props.defaults?.identifier ?? "",
    password: props.defaults?.password ?? "",
  },
})
useFlowErrors(form, () => props.flow, { identifier: "identifier", password: "password" })

const onSubmit = form.handleSubmit(values => emit("submit", values))
</script>

<template>
  <div :class="cn('flex flex-col gap-6', props.class)">
    <Card>
      <CardHeader>
        <CardTitle>Login to your account</CardTitle>
        <CardDescription>
          Enter your email below to login to your account
        </CardDescription>
      </CardHeader>
      <CardContent>
        <form novalidate @submit="onSubmit">
          <FieldGroup>
            <FlowMessages :messages="flow.ui.messages" :error="error" />
            <VeeField v-slot="{ componentField, errors }" name="identifier">
              <Field :data-invalid="!!errors.length">
                <FieldLabel for="email">
                  Email
                </FieldLabel>
                <Input
                  id="email"
                  v-bind="componentField"
                  type="email"
                  autocomplete="username"
                  placeholder="m@example.com"
                  :aria-invalid="!!errors.length"
                />
                <FieldError v-if="errors.length" :errors="errors" />
              </Field>
            </VeeField>
            <VeeField v-slot="{ componentField, errors }" name="password">
              <Field :data-invalid="!!errors.length">
                <div class="flex items-center">
                  <FieldLabel for="password">
                    Password
                  </FieldLabel>
                  <RouterLink
                    :to="{ name: 'recovery' }"
                    class="ml-auto inline-block text-sm underline-offset-4 hover:underline"
                  >
                    Forgot your password?
                  </RouterLink>
                </div>
                <Input
                  id="password"
                  v-bind="componentField"
                  type="password"
                  autocomplete="current-password"
                  :aria-invalid="!!errors.length"
                />
                <FieldError v-if="errors.length" :errors="errors" />
              </Field>
            </VeeField>
            <Field>
              <Button type="submit" :disabled="loading">
                Login
              </Button>
              <FieldDescription class="text-center">
                Don't have an account?
                <RouterLink :to="{ name: 'registration' }">
                  Sign up
                </RouterLink>
              </FieldDescription>
            </Field>
          </FieldGroup>
        </form>
      </CardContent>
    </Card>
  </div>
</template>
