<script setup lang="ts">
import { onMounted, ref } from "vue"
import { RouterLink, useRoute } from "vue-router"
import AuthLayout from "@/components/auth/AuthLayout.vue"
import { Button } from "@/components/ui/button"
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card"
import { kratos } from "@/lib/kratos"

// Kratos redirects here (error.ui_url) with ?id=<error id> when a flow fails in a way it can't show in the form.
const route = useRoute()
const message = ref("An unexpected error occurred.")

onMounted(async () => {
  const id = route.query.id
  if (typeof id !== "string")
    return
  try {
    const flowError = await kratos.getFlowError({ id })
    const details = flowError.error as { message?: string, reason?: string } | undefined
    message.value = details?.reason ?? details?.message ?? message.value
  }
  catch {
    // Unknown or expired error id: keep the generic message.
  }
})
</script>

<template>
  <AuthLayout>
    <Card>
      <CardHeader>
        <CardTitle>Something went wrong</CardTitle>
        <CardDescription>{{ message }}</CardDescription>
      </CardHeader>
      <CardContent>
        <Button class="w-full" as-child>
          <RouterLink :to="{ name: 'home' }">
            Back to home
          </RouterLink>
        </Button>
      </CardContent>
    </Card>
  </AuthLayout>
</template>
