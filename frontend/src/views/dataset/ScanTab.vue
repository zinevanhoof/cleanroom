<script setup lang="ts">
import type { Component } from "vue"
import type { ScanResponse, ScanType } from "@/api/scan"
import { CircleAlert, Clock, History, ListChecks, LoaderCircle, RotateCcw, X } from "@lucide/vue"
import { computed, ref, watch } from "vue"
import { getScan, reopenScan } from "@/api/scan"
import DisguisedNullsScanView from "@/components/datasets/DisguisedNullsScanView.vue"
import ScanSetup from "@/components/datasets/ScanSetup.vue"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Button } from "@/components/ui/button"
import { Progress } from "@/components/ui/progress"
import { jobsBefore, scanJob, useWorkspace } from "@/composables/useWorkspace"
import { ApiError } from "@/lib/api"
import { SCAN_NAMES } from "@/lib/parts"

/**
 * A scan's tab: as a draft, the columns it will look at (`ScanSetup`); while it waits or runs, its place in the queue
 * and its progress; then its result, shown by its type's view. A scan only looks: the user picks from its result and uses that in a Set value(s), in its own tab.
 */
const props = defineProps<{ id: string, scanId: string }>()

/**
 * The view that shows each scan type's result and lets the user pick from it. This tab scrolls, so a view grows with
 * its content (no min-h-0 on its root) and keeps a footer in sight with sticky bottom-0.
 */
const scanViews: Record<ScanType, Component> = { DISGUISED_NULLS: DisguisedNullsScanView }

const workspace = useWorkspace()
const dataset = workspace.dataset

const scan = ref<ScanResponse>()
const error = ref<string>()

const open = computed(() => dataset.value.openScans.find(s => s.id === props.scanId))
const job = computed(() => scanJob(dataset.value, props.scanId))
const before = computed(() => job.value ? jobsBefore(dataset.value, job.value) : 0)
/** It looked at an older version, so its values can no longer be used. */
const stale = computed(() => scan.value?.status === "SCANNED" && scan.value.baseVersion !== dataset.value.currentVersion)

const scope = computed(() => {
  const columns = scan.value?.scope
  if (!columns)
    return "All columns"
  const names = columns.map(position => workspace.profile.value.find(c => c.position === position)?.name ?? `#${position}`)
  return `${names.length === 1 ? "Column" : "Columns"} ${names.join(", ")}`
})

async function load() {
  try {
    scan.value = await getScan(props.id, props.scanId)
    error.value = undefined
  }
  catch (e) {
    error.value = e instanceof ApiError && e.status === 404 ? "This scan doesn't exist." : (e as Error).message
  }
}

// Read again whenever its state in the dataset changes (queued → running → scanned or failed).
watch(() => open.value && `${open.value.status}:${open.value.baseVersion}`, () => void load(), { immediate: true })

async function reopen() {
  try {
    scan.value = await reopenScan(props.id, props.scanId)
  }
  catch (e) {
    error.value = (e as Error).message
    return
  }
  await workspace.refresh()
}

function again() {
  if (scan.value)
    void workspace.newScan(scan.value.type, scan.value.scope, true)
}
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col overflow-y-auto">
    <Alert v-if="error" variant="destructive" class="mx-auto mt-6 max-w-3xl">
      <CircleAlert />
      <AlertDescription>{{ error }}</AlertDescription>
    </Alert>

    <template v-else-if="scan">
      <header class="flex shrink-0 flex-wrap items-center gap-x-3 gap-y-2 border-b px-4 py-3">
        <ListChecks class="size-5" />
        <div class="min-w-0">
          <h2 class="font-semibold">
            {{ SCAN_NAMES[scan.type] }} scan
          </h2>
          <p class="text-muted-foreground text-xs">
            {{ scope }}<template v-if="scan.baseVersion"> · version {{ scan.baseVersion }}</template>
            · {{ scan.status === "DRAFT" ? "choose the columns, then start it" : "looks at the data, changes nothing" }}
          </p>
        </div>
        <div class="flex-1" />
        <Button v-if="stale || scan.status === 'FAILED'" size="sm" @click="again">
          <RotateCcw /> Scan again
        </Button>
        <Button v-if="scan.status !== 'DISCARDED'" variant="outline" size="sm" @click="workspace.closeScan(scan.id)">
          <X /> Close scan
        </Button>
      </header>

      <ScanSetup v-if="scan.status === 'DRAFT'" :key="scan.id" :scan="scan" @changed="scan = $event" />

      <div v-else-if="scan.status === 'DISCARDED'" class="mx-auto mt-10 flex max-w-md flex-col items-center gap-3 text-center">
        <p class="text-muted-foreground text-sm">
          This scan was closed.
        </p>
        <Button variant="outline" size="sm" @click="reopen">
          <RotateCcw /> Reopen
        </Button>
      </div>

      <div v-else-if="scan.status === 'SCANNING'" class="mx-auto mt-10 flex w-full max-w-md flex-col gap-3 rounded-lg border p-5">
        <template v-if="job?.status === 'RUNNING'">
          <div class="flex items-center gap-2 text-sm font-medium">
            <LoaderCircle class="size-4 animate-spin" />
            Looking for placeholders…
          </div>
          <Progress :model-value="job.progress" />
          <p v-if="job.message" class="text-muted-foreground text-xs">
            {{ job.message }}
          </p>
        </template>
        <template v-else>
          <div class="flex items-center gap-2 text-sm font-medium">
            <Clock class="size-4" />
            Queued
          </div>
          <p class="text-muted-foreground text-sm">
            {{ before > 0 ? `${before} ${before === 1 ? "job runs" : "jobs run"} on this dataset before it.` : "It starts as soon as the worker is free." }}
            It looks at the version that is current when it starts. You can keep working meanwhile.
          </p>
        </template>
      </div>

      <Alert v-else-if="scan.status === 'FAILED'" variant="destructive" class="mx-auto mt-6 max-w-3xl">
        <CircleAlert />
        <AlertTitle>This scan failed</AlertTitle>
        <AlertDescription>{{ scan.message ?? "Something went wrong." }}</AlertDescription>
      </Alert>

      <template v-else>
        <Alert v-if="stale" class="mx-4 mt-4 w-auto">
          <History />
          <AlertTitle>This scan is out of date</AlertTitle>
          <AlertDescription>
            It looked at version {{ scan.baseVersion }}, and the current version is {{ dataset.currentVersion }}, so what
            it found may have changed. Its values can no longer be used; scan again to act on them.
          </AlertDescription>
        </Alert>
        <component :is="scanViews[scan.type]" :scan="scan" :stale="stale" />
      </template>
    </template>

    <div v-else class="text-muted-foreground flex flex-1 items-center justify-center gap-2 text-sm">
      <LoaderCircle class="size-4 animate-spin" /> Loading the scan…
    </div>
  </div>
</template>
