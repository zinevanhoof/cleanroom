<script setup lang="ts">
import type { ActionParamsRequest, ActionResponse } from "@/api/action"
import type { DatasetResponse } from "@/api/dataset"
import type { ScanResponse, ScanType } from "@/api/scan"
import type { ColumnProfileResponse, VersionResponse } from "@/api/version"
import type { CellHighlight } from "@/lib/cells"
import type { Component } from "vue"
import { ArrowLeft, Check, CircleAlert, Columns3, History, LoaderCircle, PanelRightClose, PanelRightOpen, ScanSearch, Sparkles } from "@lucide/vue"
import { computed, onBeforeUnmount, ref, watch } from "vue"
import { RouterLink } from "vue-router"
import { toast } from "vue-sonner"
import { getAction, restoreVersion, startAction } from "@/api/action"
import { datasetEventsUrl, getDataset } from "@/api/dataset"
import { discardScan, getScan, startScan } from "@/api/scan"
import { getProfile, getVersions } from "@/api/version"
import CellBar from "@/components/datasets/CellBar.vue"
import ColumnPanel from "@/components/datasets/ColumnPanel.vue"
import DataGrid from "@/components/datasets/DataGrid.vue"
import DisguisedNullsPanel from "@/components/datasets/DisguisedNullsPanel.vue"
import PhaseBadge from "@/components/datasets/PhaseBadge.vue"
import VersionHistory from "@/components/datasets/VersionHistory.vue"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Button } from "@/components/ui/button"
import { Progress } from "@/components/ui/progress"
import { useAppHeader } from "@/composables/useAppHeader"
import { ApiError } from "@/lib/api"
import { formatBytes } from "@/lib/format"
import { describeVersion } from "@/lib/versions"

const props = defineProps<{ id: string }>()

const dataset = ref<DatasetResponse>()
const error = ref<string>()
/** The profile of the version shown in the grid. */
const profile = ref<ColumnProfileResponse[]>()
const versions = ref<VersionResponse[]>([])
/** The version shown in the grid; the current one unless the user picked an older one. */
const viewing = ref<number>()
/**
 * The panel that shows each scan type's result. It lets the user pick from it, emits an action's params for what they
 * picked (started with the scan's id), and may emit the cells those would change.
 */
const scanPanels: Record<ScanType, Component> = { DISGUISED_NULLS: DisguisedNullsPanel }
/** The open scan: running, or its result under review. */
const scan = ref<ScanResponse>()
/** The cells its panel says the picked values select. */
const scanHighlight = ref<CellHighlight>()
/** An action started from the scan's panel whose APPLY job has not ended yet. */
const applying = ref<ActionResponse>()
/** Why the last action from the scan's panel could not start or failed. */
const actionError = ref<string>()
const submitting = ref(false)
const tab = ref<"column" | "scan" | "history">("column")

// The side panel can be hidden for a full-width grid; the choice is remembered in this browser.
const PANEL_KEY = "cleanroom.dataset.panel"
function storedPanel(): boolean {
  try {
    return localStorage.getItem(PANEL_KEY) !== "hidden"
  }
  catch {
    return true
  }
}
const panelOpen = ref(storedPanel())
watch(panelOpen, (open) => {
  try {
    localStorage.setItem(PANEL_KEY, open ? "shown" : "hidden")
  }
  catch {
    // Storage may be unavailable (private window); the panel still toggles.
  }
})

/** Shows the panel on a tab, e.g. when a scan starts. */
function showPanel(on: typeof tab.value) {
  tab.value = on
  panelOpen.value = true
}
const selectedColumn = ref<number | null>(null)
const selectedCell = ref<{ row: number, column: number, value: string | null } | null>(null)

let events: EventSource | undefined
/** A job was started (or was running when the page opened) and its end has not been handled yet. */
let pendingJob = false

const viewable = computed(() => dataset.value?.phase === "READY" || dataset.value?.phase === "WORKING")
const working = computed(() => dataset.value?.phase === "WORKING")
const currentVersion = computed(() => dataset.value?.currentVersion ?? undefined)
const viewingCurrent = computed(() => viewing.value === currentVersion.value)
const column = computed(() => profile.value?.find(c => c.position === selectedColumn.value))
const cellColumn = computed(() => selectedCell.value ? profile.value?.[selectedCell.value.column] : undefined)

// Upload progress, until the file is in the lake.
const steps: { phase: DatasetResponse.Phase, label: string }[] = [
  { phase: "UPLOADING", label: "Uploading" },
  { phase: "QUEUED", label: "Queued" },
  { phase: "PROFILING", label: "Loading and profiling" },
  { phase: "READY", label: "Ready" },
]
const step = computed(() => steps.findIndex(s => s.phase === dataset.value?.phase))

function close() {
  events?.close()
  events = undefined
}

/** Follows the dataset's status until no job is running. */
function follow() {
  close()
  events = new EventSource(datasetEventsUrl(props.id))
  events.addEventListener("status", (event) => {
    onStatus(JSON.parse((event as MessageEvent<string>).data) as DatasetResponse).catch((e) => {
      error.value = (e as Error).message
    })
  })
}

async function onStatus(next: DatasetResponse) {
  const wasViewable = viewable.value
  dataset.value = next
  if (next.phase === "READY" || next.phase === "FAILED")
    close()
  if (!wasViewable && (next.phase === "READY" || next.phase === "WORKING")) {
    await openWorkspace()
    return
  }
  if (pendingJob && (next.phase === "READY" || next.phase === "FAILED")) {
    pendingJob = false
    await jobFinished()
  }
}

async function load(id: string) {
  close()
  pendingJob = false
  dataset.value = undefined
  profile.value = undefined
  scan.value = undefined
  applying.value = undefined
  versions.value = []
  error.value = undefined
  selectedColumn.value = null
  selectedCell.value = null
  try {
    dataset.value = await getDataset(id)
  }
  catch (e) {
    error.value = e instanceof ApiError && e.status === 404 ? "This dataset doesn't exist." : (e as Error).message
    return
  }
  if (viewable.value)
    await openWorkspace()
  if (dataset.value.phase === "WORKING")
    pendingJob = true
  if (dataset.value.phase !== "READY" && dataset.value.phase !== "FAILED")
    follow()
}

async function openWorkspace() {
  const current = dataset.value!
  viewing.value = current.currentVersion!
  const [columns, history] = await Promise.all([getProfile(current.id), getVersions(current.id)])
  profile.value = columns
  versions.value = history
  if (selectedColumn.value === null && columns.length)
    selectedColumn.value = columns[0]!.position
  if (current.openScan) {
    scan.value = await getScan(current.id, current.openScan.id)
    tab.value = "scan"
  }
  if (current.phase === "WORKING" && current.job?.type === "APPLY" && current.job.actionId) {
    const running = await getAction(current.id, current.job.actionId)
    applying.value = running.scanId && running.scanId === scan.value?.id ? running : undefined
  }
}

/** A job of ours ended: show the scan's result, or the action's outcome and the new version. */
async function jobFinished() {
  const current = dataset.value!
  const job = current.job
  if (job?.type === "SCAN" && job.scanId) {
    const finished = await getScan(current.id, job.scanId)
    if (scan.value?.id === finished.id)
      scan.value = finished
    else if (finished.status === "FAILED")
      toast.error("The scan failed", { description: finished.message ?? undefined })
    return
  }
  applying.value = undefined
  const finished = job?.type === "APPLY" && job.actionId ? await getAction(current.id, job.actionId) : undefined
  versions.value = await getVersions(current.id)
  if (finished?.status === "APPLIED") {
    viewing.value = current.currentVersion!
    profile.value = await getProfile(current.id)
    selectedCell.value = null
    const params = finished.params
    const cells = `${(finished.cellsChanged ?? 0).toLocaleString()} ${finished.cellsChanged === 1 ? "cell" : "cells"}`
    if (params.type === "RESTORE")
      toast.success(`Version ${params.targetVersion} restored as version ${finished.resultVersion}`)
    else if (params.type === "REPLACE")
      toast.success(`Version ${finished.resultVersion} created`, { description: `${cells} replaced with "${params.replacement}"` })
    else
      toast.success(`Version ${finished.resultVersion} created`, { description: `${cells} set to empty` })
  }
  else if (finished?.status === "FAILED") {
    // An action from the open scan shows its failure in the scan's panel.
    if (finished.scanId && finished.scanId === scan.value?.id)
      actionError.value = finished.message ?? "The action failed"
    else
      toast.error(finished.type === "RESTORE" ? "Restoring failed" : "The action failed", { description: finished.message ?? undefined })
  }
}

async function showVersion(version: number) {
  viewing.value = version
  selectedCell.value = null
  profile.value = await getProfile(props.id, version)
}

/**
 * Starts a scan of the current version; its panel opens to show the result. The scan under review is discarded.
 *
 * @param columns the positions of the columns to look at; every column when left out
 */
async function runScan(type: ScanType, columns?: number[]) {
  actionError.value = undefined
  if (!viewingCurrent.value && currentVersion.value)
    await showVersion(currentVersion.value)
  try {
    scan.value = await startScan(props.id, type, columns)
    scanHighlight.value = undefined
    showPanel("scan")
    pendingJob = true
    follow()
  }
  catch (e) {
    toast.error("Could not start the scan", { description: (e as Error).message })
  }
}

/** Starts an action on what the user picked from the open scan. */
async function apply(params: ActionParamsRequest) {
  if (!scan.value)
    return
  actionError.value = undefined
  submitting.value = true
  try {
    applying.value = await startAction(props.id, params, scan.value.id)
    pendingJob = true
    follow()
  }
  catch (e) {
    actionError.value = (e as Error).message
  }
  finally {
    submitting.value = false
  }
}

async function discard() {
  if (!scan.value)
    return
  try {
    await discardScan(props.id, scan.value.id)
  }
  catch (e) {
    toast.error("Could not discard", { description: (e as Error).message })
    return
  }
  scan.value = undefined
  scanHighlight.value = undefined
  actionError.value = undefined
  tab.value = "column"
}

async function restore(version: number) {
  try {
    await restoreVersion(props.id, version)
  }
  catch (e) {
    toast.error("Could not restore", { description: (e as Error).message })
    return
  }
  pendingJob = true
  follow()
}

/** What the scan looks at, e.g. "All columns" or "Column age". */
const scopeLabel = computed(() => {
  const scope = scan.value?.scope
  if (!scope)
    return "All columns"
  const names = scope.map(position => profile.value?.find(c => c.position === position)?.name ?? `#${position}`)
  return `${names.length === 1 ? "Column" : "Columns"} ${names.join(", ")}`
})

/**
 * Cells the picked values select, while the grid shows the version the scan looked at or the current one (which an
 * action from it changes).
 */
const highlight = computed(() => {
  const open = scan.value
  return open && (viewing.value === open.baseVersion || viewingCurrent.value) ? scanHighlight.value : undefined
})

function selectColumn(position: number) {
  selectedColumn.value = position
  if (tab.value === "history")
    tab.value = "column"
}

watch(() => props.id, load, { immediate: true })

// The shell's header spans the window while the grid is shown.
const header = useAppHeader()
watch(viewable, value => header.wide.value = value, { immediate: true })
onBeforeUnmount(() => {
  close()
  header.wide.value = false
})

const tabs = [
  { id: "column", label: "Column", icon: Columns3 },
  { id: "scan", label: "Scan", icon: ScanSearch },
  { id: "history", label: "History", icon: History },
] as const
</script>

<template>
  <!-- Fills the space below the shell's header; the grid scrolls inside it. -->
  <div class="flex min-h-0 flex-1 flex-col">

    <Alert v-if="error" variant="destructive" class="mx-auto mt-6 max-w-3xl">
      <CircleAlert />
      <AlertDescription>{{ error }}</AlertDescription>
    </Alert>

    <!-- Until the upload is in the lake: its progress. -->
    <main v-if="dataset && !viewable" class="mx-auto flex w-full max-w-3xl flex-col gap-8 px-4 py-10">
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

    <!-- The workspace: a spreadsheet of one version, with panels beside it. -->
    <template v-else-if="dataset && profile && viewing !== undefined">
      <div class="flex shrink-0 flex-wrap items-center gap-x-3 gap-y-2 border-b px-3 py-2">
        <Button variant="ghost" size="icon-sm" as-child aria-label="All datasets">
          <RouterLink :to="{ name: 'datasets' }">
            <ArrowLeft />
          </RouterLink>
        </Button>
        <h1 class="max-w-72 truncate font-semibold" :title="dataset.name">
          {{ dataset.name }}
        </h1>
        <PhaseBadge :phase="dataset.phase" />
        <label class="text-muted-foreground flex items-center gap-2 text-sm">
          Version
          <select
            class="border-input bg-background text-foreground h-8 max-w-72 rounded-md border px-2 text-sm"
            :value="viewing"
            @change="showVersion(Number(($event.target as HTMLSelectElement).value))"
          >
            <option v-for="version in versions" :key="version.version" :value="version.version">
              v{{ version.version }} · {{ describeVersion(version) }}{{ version.current ? " (current)" : "" }}
            </option>
          </select>
        </label>
        <div class="flex-1" />
        <div v-if="working && dataset.job" class="flex items-center gap-2">
          <LoaderCircle class="size-4 animate-spin" />
          <Progress :model-value="dataset.job.progress" class="w-32" />
          <span class="text-muted-foreground max-w-56 truncate text-xs">{{ dataset.job.message ?? "Queued" }}</span>
        </div>
        <Button
          size="sm"
          :disabled="working"
          :title="scan?.status === 'SCANNED' ? 'Starts over on every column; the scan under review is discarded' : 'Looks at every column'"
          @click="runScan('DISGUISED_NULLS')"
        >
          <Sparkles />
          {{ scan?.status === "SCANNED" ? "Scan for disguised nulls again" : "Scan for disguised nulls" }}
        </Button>
        <Button
          variant="outline"
          size="icon-sm"
          :aria-label="panelOpen ? 'Hide side panel' : 'Show side panel'"
          :aria-expanded="panelOpen"
          :title="panelOpen ? 'Hide side panel' : 'Show side panel'"
          @click="panelOpen = !panelOpen"
        >
          <PanelRightClose v-if="panelOpen" />
          <PanelRightOpen v-else />
        </Button>
      </div>

      <CellBar :cell="selectedCell" :column="cellColumn" />

      <div v-if="!viewingCurrent" class="flex shrink-0 items-center gap-3 border-b bg-amber-50 px-3 py-1.5 text-sm text-amber-900 dark:bg-amber-500/15 dark:text-amber-100">
        <History class="size-4" />
        <span>Viewing version {{ viewing }} (read-only). The current version is {{ currentVersion }}.</span>
        <Button variant="outline" size="xs" @click="showVersion(currentVersion!)">
          Back to current
        </Button>
        <Button variant="outline" size="xs" :disabled="working" @click="restore(viewing)">
          Restore this version
        </Button>
      </div>

      <div class="flex min-h-0 flex-1 flex-col lg:flex-row">
        <DataGrid
          :dataset-id="dataset.id"
          :version="viewing"
          :columns="profile"
          :selected-column="selectedColumn"
          :highlight="highlight"
          @select-column="selectColumn"
          @select-cell="selectedCell = $event"
        />
        <!-- v-show, not v-if: hiding keeps the panel's state, such as the values ticked in a scan. -->
        <aside v-show="panelOpen" class="bg-background flex h-[45%] min-h-0 shrink-0 flex-col border-t lg:h-auto lg:w-[400px] lg:border-t-0 lg:border-l">
          <div class="flex shrink-0 border-b" role="tablist">
            <button
              v-for="t in tabs"
              :key="t.id"
              type="button"
              role="tab"
              :aria-selected="tab === t.id"
              class="flex flex-1 items-center justify-center gap-1.5 border-b-2 py-2.5 text-sm"
              :class="tab === t.id ? 'border-primary font-medium' : 'text-muted-foreground hover:text-foreground border-transparent'"
              @click="tab = t.id"
            >
              <component :is="t.icon" class="size-4" />
              {{ t.label }}
              <span v-if="t.id === 'scan' && scan && scan.status !== 'FAILED'" class="bg-primary size-1.5 rounded-full" />
            </button>
          </div>
          <div class="min-h-0 flex-1 overflow-y-auto p-4">
            <template v-if="tab === 'column'">
              <ColumnPanel
                v-if="column"
                :column="column"
                :busy="working"
                @find-disguised-nulls="runScan('DISGUISED_NULLS', [column.position])"
              />
              <p v-else class="text-muted-foreground text-sm">
                Click a column header to see its details.
              </p>
            </template>
            <template v-else-if="tab === 'scan'">
              <component
                :is="scanPanels[scan.type]"
                v-if="scan"
                :scan="scan"
                :scope-label="scopeLabel"
                :current-version="currentVersion!"
                :job="working && dataset.job ? dataset.job : null"
                :applying="applying !== undefined"
                :error="actionError"
                :submitting="submitting"
                @apply="apply"
                @discard="discard"
                @highlight="scanHighlight = $event"
              />
              <div v-else class="flex flex-col gap-3">
                <p class="text-muted-foreground text-sm">
                  A scan looks at the data without changing it. Then you choose what to do with what it found; every change
                  makes a new version, so you can always go back.
                </p>
                <div class="flex flex-col gap-2 rounded-md border p-3">
                  <span class="flex items-center gap-2 text-sm font-medium"><Sparkles class="size-4" /> Disguised nulls</span>
                  <span class="text-muted-foreground text-xs">
                    Finds values like <code>n/a</code>, <code>-</code> or <code>0000-00-00</code> by their shape and lets the AI
                    judge them. Then set the ones you choose to empty, or replace them with another value.
                  </span>
                  <div class="flex flex-wrap gap-2">
                    <Button size="sm" :disabled="working" @click="runScan('DISGUISED_NULLS')">
                      All columns
                    </Button>
                    <Button
                      v-if="column"
                      variant="outline"
                      size="sm"
                      class="max-w-full"
                      :disabled="working"
                      @click="runScan('DISGUISED_NULLS', [column.position])"
                    >
                      <span class="truncate">Only {{ column.name }}</span>
                    </Button>
                  </div>
                </div>
              </div>
            </template>
            <VersionHistory
              v-else
              :versions="versions"
              :viewing="viewing"
              :busy="working"
              @view="showVersion"
              @restore="restore"
            />
          </div>
        </aside>
      </div>

      <footer class="text-muted-foreground flex h-7 shrink-0 items-center gap-4 border-t px-3 text-xs">
        <span class="tabular-nums">{{ (profile[0]?.rowCount ?? 0).toLocaleString() }} rows × {{ profile.length }} columns</span>
        <span>{{ dataset.fileFormat.toUpperCase() }} · {{ formatBytes(dataset.sizeBytes) }}</span>
        <span>Version {{ viewing }}{{ viewingCurrent ? " (current)" : ` of ${currentVersion}` }}</span>
      </footer>
    </template>
  </div>
</template>
