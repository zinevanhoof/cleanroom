<script setup lang="ts">
import { RouterLink } from "vue-router"
</script>

<template>
  <div class="bg-muted flex min-h-svh w-full flex-col items-center justify-center gap-6 p-6 md:p-10">
    <RouterLink :to="{ name: 'home' }" class="text-lg font-semibold tracking-tight">
      cleanroom
    </RouterLink>
    <div class="w-full max-w-sm">
      <slot />
    </div>
  </div>
</template>
