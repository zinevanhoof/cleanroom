<script setup lang="ts">
import AppHeader from "@/components/AppHeader.vue"
import UploadZone from "@/components/datasets/UploadZone.vue"
</script>

<template>
  <div class="flex min-h-svh flex-col">
    <AppHeader />

    <main class="mx-auto flex w-full max-w-5xl flex-1 flex-col gap-16 px-4 py-20">
      <section class="flex flex-col items-center gap-6 text-center">
        <h1 class="text-4xl font-bold tracking-tight md:text-5xl">
          Placeholder headline for cleanroom
        </h1>
        <p class="text-muted-foreground max-w-2xl text-lg">
          A placeholder subheading that explains what cleanroom does and why someone would want to use it.
        </p>
      </section>

      <section class="mx-auto w-full max-w-2xl">
        <UploadZone />
      </section>
    </main>

    <footer class="text-muted-foreground border-t py-6 text-center text-sm">
      © cleanroom
    </footer>
  </div>
</template>
