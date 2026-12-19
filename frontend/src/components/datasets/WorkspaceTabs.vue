<script setup lang="ts">
import type { DatasetResponse } from "@/api/dataset"
import type { ColumnProfileResponse } from "@/api/version"
import { CircleAlert, Clock, History, ListChecks, LoaderCircle, PencilLine, Plus, Table2, X } from "@lucide/vue"
import { computed } from "vue"
import { RouterLink, useRoute } from "vue-router"
import { Button } from "@/components/ui/button"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { draftNames, jobsBefore, scanJob, useWorkspace } from "@/composables/useWorkspace"
import { SCAN_NAMES } from "@/lib/parts"

/**
 * The dataset's tabs, like a browser's: the data, then every open scan and draft in the order they were opened. Each
 * shows its state. Closing stops a scan's job or takes a draft's apply out of the queue (a running apply can't be
 * stopped, so its tab can't be closed); the toast's Undo brings it back, queued again when it had not finished.
 */
const props = defineProps<{
  dataset: DatasetResponse
  profile: ColumnProfileResponse[]
}>()

const workspace = useWorkspace()
const route = useRoute()

type State = "draft" | "queued" | "running" | "failed" | "stale" | null

interface Tab {
  kind: "scan" | "action"
  id: string
  label: string
  detail: string
  state: State
  /** A tooltip for the state. */
  note: string
  closable: boolean
  createdAt: string
}

function scope(scan: DatasetResponse.OpenScan) {
  if (!scan.scope)
    return "all columns"
  const names = scan.scope.map(position => props.profile.find(column => column.position === position)?.name ?? `#${position}`)
  return names.length > 2 ? `${names.length} columns` : names.join(", ")
}

function queued(job: DatasetResponse.JobState | undefined): [State, string] {
  if (!job)
    return [null, ""]
  if (job.status === "RUNNING")
    return ["running", job.message ?? "Running"]
  const before = jobsBefore(props.dataset, job)
  return ["queued", before > 0 ? `Queued: ${before} ${before === 1 ? "job" : "jobs"} before it` : "Queued: next"]
}

const tabs = computed<Tab[]>(() => {
  const names = draftNames(props.dataset)
  const scans = props.dataset.openScans.map((scan): Tab => {
    let [state, note] = queued(scanJob(props.dataset, scan.id))
    if (scan.status === "DRAFT")
      [state, note] = ["draft", "Not started: choose its columns, then start it"]
    else if (scan.status === "FAILED")
      [state, note] = ["failed", "This scan failed"]
    else if (scan.status === "SCANNED" && scan.baseVersion !== props.dataset.currentVersion)
      [state, note] = ["stale", `Out of date: it looked at version ${scan.baseVersion}`]
    return {
      kind: "scan",
      id: scan.id,
      label: SCAN_NAMES[scan.type],
      detail: scan.baseVersion ? `${scope(scan)} · v${scan.baseVersion}` : scope(scan),
      state,
      note,
      closable: true,
      createdAt: scan.createdAt,
    }
  })
  const drafts = props.dataset.drafts.map((draft): Tab => {
    const [state, note] = draft.status === "APPLYING"
      ? queued(props.dataset.jobs.find(job => job.actionId === draft.id))
      : [null, ""] as [State, string]
    return {
      kind: "action",
      id: draft.id,
      label: names.get(draft.id) ?? "Set value(s)",
      detail: "",
      state,
      note: draft.status === "APPLYING" ? (state === "running" ? `Being applied, can't be stopped · ${note}` : `Applying · ${note}`) : "",
      closable: draft.status === "DRAFT" || state === "queued",
      createdAt: draft.createdAt,
    }
  })
  return [...scans, ...drafts].sort((a, b) => a.createdAt.localeCompare(b.createdAt))
})

function active(tab: Tab | null) {
  if (!tab)
    return route.name === "dataset"
  return tab.kind === "scan" ? route.params.scanId === tab.id : route.params.actionId === tab.id
}

function to(tab: Tab) {
  return tab.kind === "scan"
    ? { name: "dataset-scan", params: { id: props.dataset.id, scanId: tab.id } }
    : { name: "dataset-action", params: { id: props.dataset.id, actionId: tab.id } }
}

function close(tab: Tab) {
  if (tab.kind === "scan")
    void workspace.closeScan(tab.id)
  else
    void workspace.closeDraft(tab.id)
}

const tabClass = (on: boolean) => on
  ? "bg-background text-foreground border-border border-b-background z-10"
  : "text-muted-foreground hover:bg-background/60 hover:text-foreground border-transparent"
</script>

<template>
  <nav class="bg-muted/50 flex shrink-0 items-end gap-0.5 overflow-x-auto border-b px-2 pt-1.5" aria-label="Workspace tabs">
    <RouterLink
      :to="{ name: 'dataset', params: { id: dataset.id } }"
      class="-mb-px flex h-9 shrink-0 items-center gap-1.5 rounded-t-md border px-3 text-sm"
      :class="tabClass(active(null))"
      :aria-current="active(null) ? 'page' : undefined"
    >
      <Table2 class="size-4" />
      Data
    </RouterLink>

    <div
      v-for="tab in tabs"
      :key="tab.id"
      class="group -mb-px flex h-9 max-w-64 min-w-0 shrink-0 items-center rounded-t-md border text-sm"
      :class="tabClass(active(tab))"
      :title="[tab.label, tab.detail, tab.note].filter(Boolean).join(' · ')"
    >
      <RouterLink :to="to(tab)" class="flex h-full min-w-0 items-center gap-1.5 pr-1 pl-3" :aria-current="active(tab) ? 'page' : undefined">
        <LoaderCircle v-if="tab.state === 'running'" class="size-4 shrink-0 animate-spin" />
        <Clock v-else-if="tab.state === 'queued'" class="size-4 shrink-0" />
        <CircleAlert v-else-if="tab.state === 'failed'" class="text-destructive size-4 shrink-0" />
        <History v-else-if="tab.state === 'stale'" class="size-4 shrink-0 text-amber-600" />
        <ListChecks v-else-if="tab.kind === 'scan'" class="size-4 shrink-0" />
        <PencilLine v-else class="size-4 shrink-0" />
        <span class="truncate">{{ tab.label }}</span>
        <span v-if="tab.detail" class="text-muted-foreground truncate text-xs">{{ tab.detail }}</span>
      </RouterLink>
      <Button
        v-if="tab.closable"
        type="button"
        variant="ghost"
        size="icon-xs"
        class="text-muted-foreground hover:text-foreground mr-1 size-5"
        :aria-label="`Close ${tab.label}`"
        @click="close(tab)"
      >
        <X class="size-3.5" />
      </Button>
      <span v-else class="w-2" />
    </div>

    <DropdownMenu>
      <DropdownMenuTrigger as-child>
        <Button
          type="button"
          variant="ghost"
          size="icon-sm"
          class="text-muted-foreground hover:text-foreground mb-1 size-7"
          aria-label="Open a tab"
        >
          <Plus class="size-4" />
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="start" class="w-64">
        <DropdownMenuLabel>Scan</DropdownMenuLabel>
        <DropdownMenuItem @select="workspace.newScan('DISGUISED_NULLS')">
          <ListChecks /> Disguised nulls
        </DropdownMenuItem>
        <DropdownMenuSeparator />
        <DropdownMenuLabel>Action</DropdownMenuLabel>
        <DropdownMenuItem @select="workspace.newDraft()">
          <PencilLine /> Set value(s)
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  </nav>
</template>
