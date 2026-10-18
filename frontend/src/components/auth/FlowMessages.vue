<script setup lang="ts">
import type { UiText } from "@ory/kratos-client-fetch"
import { CircleAlert, CircleCheck, Info } from "@lucide/vue"
import { Alert, AlertDescription } from "@/components/ui/alert"

defineProps<{
  messages?: UiText[]
  error?: string
}>()
</script>

<template>
  <div v-if="messages?.length || error" class="flex flex-col gap-3">
    <Alert
      v-for="message in messages"
      :key="message.id"
      :variant="message.type === 'error' ? 'destructive' : 'default'"
    >
      <CircleAlert v-if="message.type === 'error'" />
      <CircleCheck v-else-if="message.type === 'success'" />
      <Info v-else />
      <AlertDescription>{{ message.text }}</AlertDescription>
    </Alert>
    <Alert v-if="error" variant="destructive">
      <CircleAlert />
      <AlertDescription>{{ error }}</AlertDescription>
    </Alert>
  </div>
</template>
