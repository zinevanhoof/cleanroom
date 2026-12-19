<script setup lang="ts">
import type { DatasetResponse } from "@/api/dataset"
import { Clock, LoaderCircle } from "@lucide/vue"
import { computed } from "vue"
import { Progress } from "@/components/ui/progress"
import { draftNames } from "@/composables/useWorkspace"
import { SCAN_NAMES } from "@/lib/parts"

/** The dataset's job queue in one line: what runs now and how many wait, e.g. "Disguised nulls scan · 2 waiting". */
const props = defineProps<{ dataset: DatasetResponse }>()

function label(job: DatasetResponse.JobState) {
  if (job.type === "PROFILE")
    return "Profiling"
  if (job.type === "SCAN") {
    const scan = props.dataset.openScans.find(s => s.id === job.scanId)
    return `${scan ? SCAN_NAMES[scan.type] : "Scan"} scan`
  }
  return (job.actionId && draftNames(props.dataset).get(job.actionId)) ?? "Restore"
}

const running = computed(() => props.dataset.jobs.find(job => job.status === "RUNNING"))
const waiting = computed(() => props.dataset.jobs.filter(job => job.status === "QUEUED"))
const title = computed(() => props.dataset.jobs.map((job, index) => `${index + 1}. ${label(job)} (${job.status === "RUNNING" ? "running" : "queued"})`).join("\n"))
</script>

<template>
  <div v-if="dataset.jobs.length" class="flex min-w-0 items-center gap-2 text-xs" :title="title">
    <template v-if="running">
      <LoaderCircle class="size-3.5 shrink-0 animate-spin" />
      <span class="truncate font-medium">{{ label(running) }}</span>
      <Progress :model-value="running.progress" class="w-24 shrink-0" />
      <span class="text-muted-foreground hidden max-w-56 truncate md:inline">{{ running.message }}</span>
    </template>
    <template v-else>
      <Clock class="text-muted-foreground size-3.5 shrink-0" />
      <span class="text-muted-foreground">Waiting for the worker</span>
    </template>
    <span v-if="running && waiting.length" class="text-muted-foreground shrink-0">· {{ waiting.length }} waiting</span>
    <span v-else-if="!running && waiting.length > 1" class="text-muted-foreground shrink-0">· {{ waiting.length }} queued</span>
  </div>
</template>
