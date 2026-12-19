<script setup lang="ts">
import type { ActionPart, ActionResponse, ActionNewValue } from "@/api/action"
import type { DatasetResponse } from "@/api/dataset"
import type { ScanType } from "@/api/scan"
import type { ColumnProfileResponse, VersionResponse } from "@/api/version"
import type { ShownCells, Workspace } from "@/composables/useWorkspace"
import { ArrowLeft, Check, CircleAlert, LoaderCircle } from "@lucide/vue"
import { computed, onBeforeUnmount, provide, ref, shallowRef, watch } from "vue"
import { RouterLink, useRoute, useRouter } from "vue-router"
import { toast } from "vue-sonner"
import { applyAction, createDraft, deleteDraft, getAction, restoreVersion } from "@/api/action"
import { datasetEventsUrl, getDataset } from "@/api/dataset"
import { createScan, discardScan, reopenScan, startScan } from "@/api/scan"
import { getProfile, getVersions } from "@/api/version"
import JobQueueStatus from "@/components/datasets/JobQueueStatus.vue"
import PhaseBadge from "@/components/datasets/PhaseBadge.vue"
import WorkspaceTabs from "@/components/datasets/WorkspaceTabs.vue"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Button } from "@/components/ui/button"
import { Progress } from "@/components/ui/progress"
import { draftNames, WORKSPACE } from "@/composables/useWorkspace"
import { ApiError } from "@/lib/api"
import { formatBytes } from "@/lib/format"
import { SCAN_NAMES } from "@/lib/parts"
import { describeVersion } from "@/lib/versions"

/**
 * One dataset: its upload's progress, then the workspace. The workspace is browser-like tabs: the data (always there)
 * and every open scan and draft action, each a child route. Its open scans and drafts are stored on the server, so the
 * tabs come back after a reload. This shell follows the dataset's events and tells the user when a job ends.
 */
const props = defineProps<{ id: string }>()

const route = useRoute()
const router = useRouter()

const dataset = ref<DatasetResponse>()
const error = ref<string>()
const profile = ref<ColumnProfileResponse[]>([])
const versions = ref<VersionResponse[]>([])
/** The workspace is ready to show: the current version's profile and the history are loaded. */
const opened = ref(false)
const addingTo = ref<string | null>(null)
const shown = shallowRef<ShownCells | null>(null)
const pendingParts = ref(new Map<string, ActionPart[]>())

const viewable = computed(() => dataset.value?.phase === "READY" || dataset.value?.phase === "WORKING")

// Upload progress, until the file is in the lake.
const steps: { phase: DatasetResponse.Phase, label: string }[] = [
  { phase: "UPLOADING", label: "Uploading" },
  { phase: "QUEUED", label: "Queued" },
  { phase: "PROFILING", label: "Loading and profiling" },
  { phase: "READY", label: "Ready" },
]
const step = computed(() => steps.findIndex(s => s.phase === dataset.value?.phase))

let events: EventSource | undefined

function close() {
  events?.close()
  events = undefined
}

/** Follows the dataset's status until no job is queued or running; the stream ends there. */
function follow() {
  if (events)
    return
  events = new EventSource(datasetEventsUrl(props.id))
  events.addEventListener("status", (event) => {
    onStatus(JSON.parse((event as MessageEvent<string>).data) as DatasetResponse).catch((e) => {
      error.value = (e as Error).message
    })
  })
  // The server ends the stream when nothing is queued; the browser would reconnect, so it is closed here instead.
  events.onerror = () => close()
}

async function onStatus(next: DatasetResponse) {
  const previous = dataset.value
  dataset.value = next
  if (next.phase === "READY" || next.phase === "FAILED")
    close()
  if (!opened.value) {
    if (viewable.value)
      await openWorkspace()
    return
  }
  if (previous)
    await announce(previous, next)
}

/** Tells the user what the jobs that ended between two states did, and keeps the versions up to date. */
async function announce(previous: DatasetResponse, next: DatasetResponse) {
  if (previous.currentVersion !== next.currentVersion) {
    const [columns, history] = await Promise.all([getProfile(props.id), getVersions(props.id)])
    profile.value = columns
    versions.value = history
    const made = history.find(version => version.version === next.currentVersion)
    if (made?.action) {
      const base = made.action.baseVersion
      toast.success(`Version ${made.version} created`, {
        description: describeVersion(made),
        action: base === null ? undefined : { label: "Undo", onClick: () => void restore(base) },
        duration: 10000,
      })
    }
  }
  // Drafts that were being applied: closed when applied, or back to a draft when the apply failed.
  for (const draft of previous.drafts) {
    if (draft.status !== "APPLYING")
      continue
    const now = next.drafts.find(d => d.id === draft.id)
    if (!now && route.params.actionId === draft.id)
      await router.replace({ name: "dataset", params: { id: props.id } })
    if (now?.status === "DRAFT") {
      const failed = await getAction(props.id, draft.id)
      toast.error("Set value(s) could not be applied", {
        description: failed.message ?? undefined,
        action: route.params.actionId === draft.id ? undefined : { label: "Open", onClick: () => void openDraft(draft.id) },
      })
    }
  }
  // Restores, which have no tab.
  const draftIds = new Set(previous.drafts.map(draft => draft.id))
  for (const job of previous.jobs) {
    if (job.type !== "APPLY" || !job.actionId || draftIds.has(job.actionId) || next.jobs.some(j => j.id === job.id))
      continue
    const action = await getAction(props.id, job.actionId)
    if (action.status === "FAILED")
      toast.error("Restoring failed", { description: action.message ?? undefined })
  }
  // Scans that ended while their tab was not shown.
  for (const scan of previous.openScans) {
    const now = next.openScans.find(s => s.id === scan.id)
    if (scan.status !== "SCANNING" || !now || now.status === "SCANNING" || route.params.scanId === scan.id)
      continue
    const name = `${SCAN_NAMES[scan.type]} scan`
    const open = { label: "Open", onClick: () => void openScan(scan.id) }
    if (now.status === "SCANNED")
      toast.success(`${name} finished`, { action: open })
    else if (now.status === "FAILED")
      toast.error(`${name} failed`, { action: open })
  }
}

async function load(id: string) {
  close()
  opened.value = false
  dataset.value = undefined
  error.value = undefined
  addingTo.value = null
  shown.value = null
  pendingParts.value = new Map()
  try {
    dataset.value = await getDataset(id)
  }
  catch (e) {
    error.value = e instanceof ApiError && e.status === 404 ? "This dataset doesn't exist." : (e as Error).message
    return
  }
  if (viewable.value)
    await openWorkspace()
  if (dataset.value.phase !== "READY" && dataset.value.phase !== "FAILED")
    follow()
}

async function openWorkspace() {
  const [columns, history] = await Promise.all([getProfile(props.id), getVersions(props.id)])
  profile.value = columns
  versions.value = history
  opened.value = true
}

async function refresh() {
  const next = await getDataset(props.id)
  const previous = dataset.value
  dataset.value = next
  if (previous && opened.value)
    await announce(previous, next)
  if (next.phase !== "READY" && next.phase !== "FAILED")
    follow()
}

/** Runs a request that queues or changes something, then reads the dataset again; failures become a toast. */
async function attempt(title: string, request: () => Promise<unknown>): Promise<boolean> {
  try {
    await request()
  }
  catch (e) {
    toast.error(title, { description: (e as Error).message })
    return false
  }
  await refresh()
  return true
}

const openData = async () => {
  await router.push({ name: "dataset", params: { id: props.id } })
}
const openScan = async (scanId: string) => {
  await router.push({ name: "dataset-scan", params: { id: props.id, scanId } })
}
const openDraft = async (actionId: string) => {
  await router.push({ name: "dataset-action", params: { id: props.id, actionId } })
}

async function newScan(type: ScanType, columns?: number[] | null, start = false) {
  let scanId: string | undefined
  if (await attempt(start ? "Could not start the scan" : "Could not open the scan", async () => {
    scanId = (await createScan(props.id, type, columns)).id
    if (start)
      await startScan(props.id, scanId)
  }))
    await openScan(scanId!)
}

async function newDraft(parts: ActionPart[] = [], value: ActionNewValue | null = null, focusValue = false) {
  let actionId: string | undefined
  if (await attempt("Could not open Set value(s)", async () => {
    actionId = (await createDraft(props.id, parts, value)).id
  }))
    await router.push({ name: "dataset-action", params: { id: props.id, actionId: actionId! }, query: focusValue ? { focus: "value" } : {} })
}

async function addToDraft(actionId: string, parts: ActionPart[]) {
  const pending = new Map(pendingParts.value)
  pending.set(actionId, [...(pending.get(actionId) ?? []), ...parts])
  pendingParts.value = pending
  addingTo.value = null
  await openDraft(actionId)
}

/** Leaves a tab that is about to close for the Data tab. */
async function leave(param: "scanId" | "actionId", id: string) {
  if (route.params[param] === id)
    await openData()
}

/**
 * Closes a scan's tab (deleting a draft, stopping a job), with Undo: a draft comes back as a new one with the same
 * columns, a finished scan as it was, others are queued again.
 */
async function closeScan(scanId: string) {
  const scan = dataset.value?.openScans.find(s => s.id === scanId)
  await leave("scanId", scanId)
  if (!await attempt("Could not close the scan", () => discardScan(props.id, scanId)) || !scan)
    return
  if (scan.status === "DRAFT") {
    toast(`${SCAN_NAMES[scan.type]} scan closed`, {
      action: { label: "Undo", onClick: () => void newScan(scan.type, scan.scope) },
    })
    return
  }
  const finished = scan.status === "SCANNED" || scan.status === "FAILED"
  toast(`${SCAN_NAMES[scan.type]} scan closed`, {
    description: finished ? undefined : "It was stopped. Undo queues it again.",
    action: { label: "Undo", onClick: () => void reopen(scanId) },
  })
}

async function reopen(scanId: string) {
  if (await attempt("Could not reopen the scan", () => reopenScan(props.id, scanId)))
    await openScan(scanId)
}

/**
 * Closes a draft's tab, or takes its apply out of the queue (one being applied can't be stopped), with Undo: the draft
 * comes back, and one that was queued is queued again at the back.
 */
async function closeDraft(actionId: string) {
  const name = dataset.value ? draftNames(dataset.value).get(actionId) ?? "Set value(s)" : "Set value(s)"
  await leave("actionId", actionId)
  if (addingTo.value === actionId)
    addingTo.value = null
  let closing: ActionResponse | undefined
  try {
    closing = await getAction(props.id, actionId)
  }
  catch {
    // Closing still works; there is just nothing to undo to.
  }
  if (!await attempt(`Could not close ${name}`, () => deleteDraft(props.id, actionId)))
    return
  const params = closing?.params.type === "SET_VALUE" ? closing.params : undefined
  if (!params || (!params.parts.length && !params.newValue))
    return
  const queued = closing!.status === "APPLYING"
  toast(`${name} closed`, {
    description: queued ? "It was taken out of the queue. Undo queues it again." : undefined,
    action: { label: "Undo", onClick: () => void reopenDraft(params.parts, params.newValue, queued) },
  })
}

async function reopenDraft(parts: ActionPart[], value: ActionNewValue | null, queue: boolean) {
  let actionId: string | undefined
  if (!await attempt("Could not bring it back", async () => {
    actionId = (await createDraft(props.id, parts, value)).id
    if (queue) {
      try {
        await applyAction(props.id, actionId)
      }
      catch (e) {
        // It is back as a draft, whose tab shows what is wrong.
        toast.error("Could not queue it again", { description: (e as Error).message })
      }
    }
  }))
    return
  await openDraft(actionId!)
}

async function restore(version: number) {
  await attempt("Could not restore", () => restoreVersion(props.id, version))
}

watch(() => props.id, load, { immediate: true })

onBeforeUnmount(close)

// The tabs are only shown once the dataset is loaded, so for them it is always there.
provide(WORKSPACE, {
  dataset: dataset as Workspace["dataset"],
  profile,
  versions,
  addingTo,
  shown,
  pendingParts,
  refresh,
  newScan,
  newDraft,
  addToDraft,
  closeScan,
  closeDraft,
  restore,
  openData,
  openScan,
  openDraft,
})
</script>

<template>
  <!-- Fills the window (the page has no app header); each tab scrolls inside it. -->
  <div class="flex h-svh flex-col">
    <Alert v-if="error" variant="destructive" class="mx-auto mt-6 max-w-3xl">
      <CircleAlert />
      <AlertDescription>{{ error }}</AlertDescription>
    </Alert>

    <!-- Until the upload is in the lake: its progress. -->
    <main v-if="dataset && !viewable" class="mx-auto flex min-h-0 w-full max-w-3xl flex-col gap-8 overflow-y-auto px-4 py-10">
      <RouterLink :to="{ name: 'datasets' }" class="text-muted-foreground hover:text-foreground text-sm">
        ← All datasets
      </RouterLink>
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
      <ol v-else class="flex flex-col gap-4 rounded-xl border p-6">
        <li v-for="(s, index) in steps" :key="s.phase" class="flex items-center gap-3">
          <span
            class="flex size-6 items-center justify-center rounded-full border text-xs"
            :class="index < step ? 'bg-primary text-primary-foreground border-primary' : index === step ? 'border-primary' : 'text-muted-foreground'"
          >
            <Check v-if="index < step" class="size-3.5" />
            <LoaderCircle v-else-if="index === step" class="size-3.5 animate-spin" />
            <template v-else>{{ index + 1 }}</template>
          </span>
          <span :class="index > step ? 'text-muted-foreground' : ''">{{ s.label }}</span>
          <div v-if="s.phase === 'PROFILING' && index === step && dataset.job" class="ml-4 flex flex-1 items-center gap-3">
            <Progress :model-value="dataset.job.progress" class="max-w-xs" />
            <span class="text-muted-foreground text-sm">{{ dataset.job.message }}</span>
          </div>
        </li>
      </ol>
    </main>

    <!-- The workspace: the tab strip, then the open tab. -->
    <template v-else-if="dataset && opened">
      <div class="flex shrink-0 items-center gap-3 px-3 pt-2 pb-1">
        <Button variant="ghost" size="icon-sm" as-child aria-label="All datasets">
          <RouterLink :to="{ name: 'datasets' }">
            <ArrowLeft />
          </RouterLink>
        </Button>
        <h1 class="max-w-72 truncate font-semibold" :title="dataset.name">
          {{ dataset.name }}
        </h1>
        <PhaseBadge :phase="dataset.phase" />
        <span class="text-muted-foreground hidden text-xs sm:inline">
          {{ dataset.fileFormat.toUpperCase() }} · {{ formatBytes(dataset.sizeBytes) }} · version {{ dataset.currentVersion }}
        </span>
        <div class="flex-1" />
        <JobQueueStatus :dataset="dataset" />
      </div>
      <WorkspaceTabs :dataset="dataset" :profile="profile" />
      <RouterView v-slot="{ Component, route: child }">
        <KeepAlive :max="12">
          <component :is="Component" :key="child.path" />
        </KeepAlive>
      </RouterView>
    </template>
  </div>
</template>
