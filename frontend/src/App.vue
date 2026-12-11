<script setup lang="ts">
import { computed } from "vue"
import { useRoute } from "vue-router"
import AppHeader from "@/components/AppHeader.vue"
import { Toaster } from "@/components/ui/sonner"
import { useAppHeader } from "@/composables/useAppHeader"
import "vue-sonner/style.css"

const route = useRoute()
const withHeader = computed(() => route.meta.header === true)
const { wide } = useAppHeader()
</script>

<template>
  <!-- One header for all pages that have one, so it is not rebuilt (nor the session fetched again) on navigation.
       The page scrolls below it. -->
  <div v-if="withHeader" class="flex h-svh flex-col">
    <AppHeader :wide="wide" />
    <div class="flex min-h-0 flex-1 flex-col overflow-y-auto">
      <RouterView />
    </div>
  </div>
  <RouterView v-else />
  <Toaster />
</template>
