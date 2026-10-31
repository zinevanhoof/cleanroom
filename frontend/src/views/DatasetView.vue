<script setup lang="ts">
import type { ColumnProfile, Dataset, Phase } from "@/lib/datasets"
import { Check, CircleAlert, LoaderCircle } from "@lucide/vue"
import { computed, onBeforeUnmount, ref, watch } from "vue"
import { RouterLink } from "vue-router"
import AppHeader from "@/components/AppHeader.vue"
import PhaseBadge from "@/components/datasets/PhaseBadge.vue"
import ProfileTable from "@/components/datasets/ProfileTable.vue"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Progress } from "@/components/ui/progress"
import { ApiError } from "@/lib/api"
import { datasetEventsUrl, getDataset, getProfile } from "@/lib/datasets"
import { formatBytes } from "@/lib/format"

const props = defineProps<{ id: string }>()

const dataset = ref<Dataset>()
const profile = ref<ColumnProfile[]>()
const error = ref<string>()
let events: EventSource | undefined

const steps: { phase: Phase, label: string }[] = [
  { phase: "UPLOADING", label: "Uploading" },
  { phase: "QUEUED", label: "Queued" },
  { phase: "PROFILING", label: "Profiling" },
  { phase: "READY", label: "Ready" },
]
const current = computed(() => steps.findIndex(step => step.phase === dataset.value?.phase))

function close() {
  events?.close()
  events = undefined
}

async function update(value: Dataset) {
  dataset.value = value
  if (value.phase === "READY" || value.phase === "FAILED")
    close()
  if (value.phase === "READY" && !profile.value)
    profile.value = await getProfile(value.id)
}

async function load(id: string) {
  close()
  dataset.value = undefined
  profile.value = undefined
  error.value = undefined
  let initial: Dataset
  try {
    initial = await getDataset(id)
    await update(initial)
  }
  catch (e) {
    error.value = e instanceof ApiError && e.status === 404 ? "This dataset doesn't exist." : (e as Error).message
    return
  }
  if (initial.phase === "READY" || initial.phase === "FAILED")
    return
  events = new EventSource(datasetEventsUrl(id))
  events.addEventListener("status", (event) => {
    update(JSON.parse((event as MessageEvent<string>).data) as Dataset).catch((e) => {
      error.value = (e as Error).message
    })
  })
}

watch(() => props.id, load, { immediate: true })
onBeforeUnmount(close)
</script>

<template>
  <div class="flex min-h-svh flex-col">
    <AppHeader />
    <main class="mx-auto flex w-full max-w-6xl flex-1 flex-col gap-8 px-4 py-10">
      <RouterLink :to="{ name: 'datasets' }" class="text-muted-foreground hover:text-foreground text-sm">
        ← All datasets
      </RouterLink>

      <Alert v-if="error" variant="destructive">
        <CircleAlert />
        <AlertDescription>{{ error }}</AlertDescription>
      </Alert>

      <template v-if="dataset">
        <div class="flex flex-wrap items-baseline justify-between gap-2">
          <h1 class="text-2xl font-semibold tracking-tight">
            {{ dataset.name }}
          </h1>
          <div class="text-muted-foreground flex items-center gap-3 text-sm">
            <span>{{ dataset.fileFormat.toUpperCase() }} · {{ formatBytes(dataset.sizeBytes) }}</span>
            <PhaseBadge :phase="dataset.phase" />
          </div>
        </div>

        <Alert v-if="dataset.phase === 'FAILED'" variant="destructive">
          <CircleAlert />
          <AlertTitle>Processing failed</AlertTitle>
          <AlertDescription>{{ dataset.job?.message ?? "The file could not be processed." }}</AlertDescription>
        </Alert>

        <ol v-else-if="dataset.phase !== 'READY'" class="flex flex-col gap-4 rounded-xl border p-6">
          <li v-for="(step, index) in steps" :key="step.phase" class="flex items-center gap-3">
            <span
              class="flex size-6 items-center justify-center rounded-full border text-xs"
              :class="index < current ? 'bg-primary text-primary-foreground border-primary' : index === current ? 'border-primary' : 'text-muted-foreground'"
            >
              <Check v-if="index < current" class="size-3.5" />
              <LoaderCircle v-else-if="index === current" class="size-3.5 animate-spin" />
              <template v-else>{{ index + 1 }}</template>
            </span>
            <span :class="index > current ? 'text-muted-foreground' : ''">{{ step.label }}</span>
            <div v-if="step.phase === 'PROFILING' && index === current && dataset.job" class="ml-4 flex flex-1 items-center gap-3">
              <Progress :model-value="dataset.job.progress" class="max-w-xs" />
              <span class="text-muted-foreground text-sm">{{ dataset.job.message }}</span>
            </div>
          </li>
        </ol>

        <section v-if="profile" class="flex flex-col gap-3">
          <div class="flex items-baseline justify-between">
            <h2 class="text-lg font-semibold">
              Profile
            </h2>
            <span class="text-muted-foreground text-sm">
              {{ profile.length }} columns · {{ (profile[0]?.rowCount ?? 0).toLocaleString() }} rows
            </span>
          </div>
          <ProfileTable :columns="profile" />
        </section>
      </template>
    </main>
  </div>
</template>
