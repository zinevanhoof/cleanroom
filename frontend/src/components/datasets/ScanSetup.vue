<script setup lang="ts">
import type { ScanResponse, ScanType } from "@/api/scan"
import { Check, CloudOff, LoaderCircle, Play, Search } from "@lucide/vue"
import { computed, onBeforeUnmount, onDeactivated, ref, watch } from "vue"
import { startScan, updateScan } from "@/api/scan"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Checkbox } from "@/components/ui/checkbox"
import { Input } from "@/components/ui/input"
import { RadioGroup, RadioGroupItem } from "@/components/ui/radio-group"
import { useWorkspace } from "@/composables/useWorkspace"

/**
 * A draft scan: the user chooses the columns it looks at (all, or ticked ones), then starts it. The choice is saved on
 * the server as the user edits, so it survives a reload. Starting queues its job; it looks at the version that is
 * current when the job starts.
 */
const props = defineProps<{ scan: ScanResponse }>()

const emit = defineEmits<{
  /** The scan changed on the server (saved or started). */
  changed: [scan: ScanResponse]
}>()

/** Columns a scan type passes over, shown but not tickable. DISGUISED_NULLS: nested and BOOLEAN (as `DisguisedNullsScanner`). */
const SKIPPED: Record<ScanType, (dataType: string) => string | null> = {
  DISGUISED_NULLS: (type) => {
    if (type === "BOOLEAN")
      return "true/false columns are not scanned"
    if (type.startsWith("STRUCT(") || type.startsWith("MAP(") || type.startsWith("UNION(") || type.endsWith("]"))
      return "nested columns are not scanned"
    return null
  },
}

const workspace = useWorkspace()
const dataset = workspace.dataset

const columns = computed(() => workspace.profile.value.map(column => ({
  ...column,
  skipped: SKIPPED[props.scan.type](column.dataType),
})))
const scannable = computed(() => columns.value.filter(column => !column.skipped))

const known = new Set(workspace.profile.value.map(column => column.position))
const initial = props.scan.scope ?? []
const mode = ref<"all" | "chosen">(props.scan.scope ? "chosen" : "all")
// Columns that a restore took away since the draft was saved are dropped.
const ticked = ref<Set<number>>(new Set(initial.filter(position => known.has(position))))
const dropped = initial.length - ticked.value.size

/** What is saved: null for every column. */
const scope = computed<number[] | null>(() => mode.value === "all" ? null : [...ticked.value].sort((a, b) => a - b))

const filter = ref("")
const shown = computed(() => {
  const words = filter.value.trim().toLowerCase()
  return words ? columns.value.filter(column => column.name.toLowerCase().includes(words)) : columns.value
})

function tick(position: number, on: boolean) {
  const next = new Set(ticked.value)
  if (on)
    next.add(position)
  else
    next.delete(position)
  ticked.value = next
}

/** Ticks or unticks every shown column that can be scanned. */
function tickShown(on: boolean) {
  const next = new Set(ticked.value)
  for (const column of shown.value) {
    if (column.skipped)
      continue
    if (on)
      next.add(column.position)
    else
      next.delete(column.position)
  }
  ticked.value = next
}

// Saving: 500 ms after the last edit, and when the tab is left. A choice with nothing ticked is not saved (it would mean
// every column); starting is blocked until something is ticked.
/** "unsaved": "Choose columns" with nothing ticked, which is kept here until a column is ticked. */
const saveState = ref<"saved" | "saving" | "error" | "unsaved">("saved")
let saveTimer: ReturnType<typeof setTimeout> | undefined
let dirty = dropped > 0

async function save() {
  clearTimeout(saveTimer)
  if (!dirty)
    return
  if (scope.value && !scope.value.length) {
    saveState.value = "unsaved"
    return
  }
  dirty = false
  saveState.value = "saving"
  try {
    emit("changed", await updateScan(dataset.value.id, props.scan.id, scope.value))
    saveState.value = dirty ? "saving" : "saved"
    // The tab's label names the columns.
    void workspace.refresh()
  }
  catch {
    dirty = true
    saveState.value = "error"
  }
}

watch(scope, (next) => {
  dirty = true
  clearTimeout(saveTimer)
  if (next && !next.length) {
    saveState.value = "unsaved"
    return
  }
  saveState.value = "saving"
  saveTimer = setTimeout(() => void save(), 500)
})
if (dirty)
  void save()
onDeactivated(() => void save())
onBeforeUnmount(() => void save())

const count = computed(() => mode.value === "all" ? scannable.value.length : ticked.value.size)

const starting = ref(false)
const startError = ref<string>()

const blocked = computed(() => {
  if (mode.value === "chosen" && !ticked.value.size)
    return "Tick the columns to scan"
  if (!scannable.value.length)
    return "No column can be scanned"
  return null
})

async function start() {
  startError.value = undefined
  starting.value = true
  try {
    dirty = true
    await save()
    if (saveState.value === "error")
      throw new Error("The scan's columns could not be saved")
    emit("changed", await startScan(dataset.value.id, props.scan.id))
    await workspace.refresh()
  }
  catch (e) {
    startError.value = (e as Error).message
  }
  finally {
    starting.value = false
  }
}
</script>

<template>
  <div class="mx-auto flex w-full max-w-3xl flex-col gap-4 p-4">
    <section class="flex flex-col gap-2">
      <div class="flex items-center gap-2">
        <h3 class="text-muted-foreground text-xs font-semibold tracking-wide uppercase">
          Columns to scan
        </h3>
        <div class="flex-1" />
        <span class="text-muted-foreground flex items-center gap-1 text-xs" aria-live="polite">
          <template v-if="saveState === 'saving'"><LoaderCircle class="size-3 animate-spin" /> Saving…</template>
          <template v-else-if="saveState === 'unsaved'">Not saved until a column is ticked</template>
          <template v-else-if="saveState === 'error'"><CloudOff class="text-destructive size-3" /> Not saved <Button type="button" variant="link" size="xs" class="h-auto p-0 text-xs" @click="dirty = true; save()">Retry</Button></template>
          <template v-else><Check class="size-3" /> Saved</template>
        </span>
      </div>

      <RadioGroup v-model="mode" class="grid gap-2 sm:grid-cols-2" aria-label="Columns to scan">
        <label class="has-[[data-state=checked]]:border-primary has-[[data-state=checked]]:bg-primary/5 flex cursor-pointer flex-col gap-0.5 rounded-md border px-3 py-2 text-sm">
          <span class="flex items-center gap-2 font-medium">
            <RadioGroupItem value="all" />
            All columns
          </span>
          <span class="text-muted-foreground text-xs">Every column that can be scanned ({{ scannable.length }})</span>
        </label>
        <label class="has-[[data-state=checked]]:border-primary has-[[data-state=checked]]:bg-primary/5 flex cursor-pointer flex-col gap-0.5 rounded-md border px-3 py-2 text-sm">
          <span class="flex items-center gap-2 font-medium">
            <RadioGroupItem value="chosen" />
            Choose columns
          </span>
          <span class="text-muted-foreground text-xs">One or more columns you tick</span>
        </label>
      </RadioGroup>

      <p v-if="dropped > 0" class="text-xs text-amber-700 dark:text-amber-300">
        {{ dropped === 1 ? "A column this draft had chosen is" : `${dropped} columns this draft had chosen are` }} no longer in the data.
      </p>

      <div v-if="mode === 'chosen'" class="flex flex-col gap-2 rounded-md border p-3">
        <div class="flex items-center gap-2">
          <div class="relative min-w-0 flex-1">
            <Search class="text-muted-foreground pointer-events-none absolute top-1/2 left-2.5 size-4 -translate-y-1/2" />
            <Input v-model="filter" placeholder="Filter columns" class="h-8 pl-8" aria-label="Filter columns" />
          </div>
          <Button type="button" variant="link" size="xs" @click="tickShown(true)">
            All
          </Button>
          <Button type="button" variant="link" size="xs" @click="tickShown(false)">
            None
          </Button>
        </div>

        <ul class="flex max-h-[28rem] flex-col overflow-y-auto">
          <li v-for="column in shown" :key="column.position">
            <label
              class="flex items-center gap-2.5 rounded px-1.5 py-1 text-sm"
              :class="column.skipped ? 'text-muted-foreground' : 'hover:bg-muted/60 cursor-pointer'"
              :title="column.skipped ?? undefined"
            >
              <Checkbox
                :model-value="ticked.has(column.position)"
                :disabled="!!column.skipped"
                @update:model-value="tick(column.position, $event === true)"
              />
              <span class="min-w-0 flex-1 truncate">{{ column.name }}</span>
              <span v-if="column.skipped" class="shrink-0 text-xs">not scanned</span>
              <Badge variant="outline" class="shrink-0 font-mono text-[11px]">{{ column.dataType }}</Badge>
            </label>
          </li>
          <li v-if="!shown.length" class="text-muted-foreground px-1.5 py-2 text-sm">
            No column matches "{{ filter }}".
          </li>
        </ul>
      </div>
    </section>

    <div class="bg-background sticky bottom-0 flex flex-wrap items-center gap-3 border-t py-3">
      <p class="text-muted-foreground text-sm">
        <template v-if="blocked">{{ blocked }}</template>
        <template v-else>
          Scans {{ count }} {{ count === 1 ? "column" : "columns" }} of the version current when it starts (now version {{ dataset.currentVersion }}).
        </template>
      </p>
      <p v-if="startError" class="text-destructive text-sm">
        {{ startError }}
      </p>
      <div class="flex-1" />
      <Button :disabled="!!blocked || starting" @click="start">
        <LoaderCircle v-if="starting" class="animate-spin" />
        <Play v-else />
        Start scan
      </Button>
    </div>
  </div>
</template>
