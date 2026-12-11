<script setup lang="ts">
import type { ActionParamsRequest, ValuesSelection } from "@/api/action"
import type { ScanResponse } from "@/api/scan"
import type { CellHighlight } from "@/lib/cells"
import { CircleAlert, History, LoaderCircle, Plus, Sparkles, X } from "@lucide/vue"
import { computed, ref, watch } from "vue"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Progress } from "@/components/ui/progress"
import { comparable, isText, visible, visibleShape } from "@/lib/cells"

/** What the user picked in one column. */
export interface ColumnChoice {
  values: Set<string>
  blanks: boolean
  /** Values the user typed in, which the scan did not list. */
  custom: string[]
}

/**
 * A DISGUISED_NULLS scan's result: per column, the candidate values with the AI's verdict. The user ticks values and
 * chooses what happens to them (set to empty or replaced), which is an action and makes a new version. The scan stays
 * open afterwards, so other values from it can get another action.
 */
const props = defineProps<{
  scan: ScanResponse
  /** What the scan looks at, e.g. "All columns" or "Column age". */
  scopeLabel: string
  /** The dataset's current version, which an action is applied to. */
  currentVersion: number
  /** Progress of the job while the scan runs or an action from it is applied. */
  job: { progress: number, message: string | null } | null
  /** An action from this scan is being applied. */
  applying: boolean
  error?: string
  submitting: boolean
}>()

const emit = defineEmits<{
  apply: [params: ActionParamsRequest]
  discard: []
  /** The cells the ticked values select, while the scan is open. */
  highlight: [cells: CellHighlight | undefined]
}>()

const choices = ref(new Map<number, ColumnChoice>())
const drafts = ref(new Map<number, string>())
/** What happens to the ticked values. */
const mode = ref<"SET_NULL" | "REPLACE">("SET_NULL")
const replacement = ref("")

const result = computed(() => props.scan.result?.type === "DISGUISED_NULLS" ? props.scan.result : null)
/** The scan looked at an older version; its counts are from then. */
const older = computed(() => props.scan.baseVersion !== props.currentVersion)

/** Per column, nothing ticked, or (for a fresh scan) the values the AI calls placeholders and the blanks. */
function initialChoices(suggested: boolean) {
  const next = new Map<number, ColumnChoice>()
  for (const column of result.value?.columns ?? []) {
    next.set(column.position, {
      values: new Set(suggested ? column.candidates.filter(candidate => candidate.verdict === "NULL").map(candidate => candidate.value) : []),
      blanks: suggested && column.blankCount > 0,
      custom: [],
    })
  }
  return next
}

watch(() => [props.scan.id, props.scan.status], () => {
  choices.value = initialChoices(!older.value)
}, { immediate: true })
// An action from this scan made a new version: what was ticked is done, so start from nothing.
watch(() => props.currentVersion, () => {
  choices.value = initialChoices(false)
  replacement.value = ""
})

// Reads the ticked values when the grid calls it, so the grid follows every tick (they are reactive).
const highlight = computed<CellHighlight | undefined>(() => {
  if (props.scan.status !== "SCANNED")
    return undefined
  const selection = choices.value
  const types = new Map(result.value?.columns.map(column => [column.position, column.dataType]))
  return (position, value) => {
    const choice = selection.get(position)
    const dataType = types.get(position)
    if (!choice || value === null || !dataType)
      return false
    const text = comparable(value, dataType)
    return choice.values.has(text) || choice.custom.includes(text) || (choice.blanks && isText(dataType) && text === "")
  }
})
watch(highlight, value => emit("highlight", value), { immediate: true })

const ORDER: Record<ScanResponse.Verdict, number> = { NULL: 0, UNKNOWN: 1, VALUE: 2 }
function sorted(candidates: ScanResponse.Candidate[]) {
  return [...candidates].sort((a, b) => ORDER[a.verdict] - ORDER[b.verdict] || b.count - a.count)
}

function choice(position: number): ColumnChoice {
  return choices.value.get(position)!
}

function toggle(position: number, value: string) {
  const values = choice(position).values
  if (!values.delete(value))
    values.add(value)
}

function addCustom(column: ScanResponse.ColumnResult) {
  const value = (drafts.value.get(column.position) ?? "").trim()
  if (!value)
    return
  const current = choice(column.position)
  if (column.candidates.some(candidate => candidate.value === value))
    current.values.add(value)
  else if (!current.custom.includes(value))
    current.custom.push(value)
  drafts.value.set(column.position, "")
}

function removeCustom(position: number, value: string) {
  const custom = choice(position).custom
  custom.splice(custom.indexOf(value), 1)
}

/** The ticked values per column, as an action's selection. */
const selection = computed<ValuesSelection>(() => {
  const columns: ValuesSelection.Column[] = []
  for (const column of result.value?.columns ?? []) {
    const current = choices.value.get(column.position)
    if (!current)
      continue
    const values = [...current.values, ...current.custom]
    const blanks = current.blanks && isText(column.dataType) && column.blankCount > 0
    if (values.length || blanks)
      columns.push({ position: column.position, values, blanks })
  }
  return { columns }
})

/** Cells that will change, as far as the scan's counts tell (custom values are not counted). */
const summary = computed(() => {
  let cells = 0
  let custom = 0
  for (const column of result.value?.columns ?? []) {
    const current = choices.value.get(column.position)
    if (!current)
      continue
    cells += column.candidates.filter(candidate => current.values.has(candidate.value))
      .reduce((sum, candidate) => sum + candidate.count, 0) + (current.blanks ? column.blankCount : 0)
    custom += current.custom.length
  }
  return { cells, columns: selection.value.columns.length, custom }
})

/** Ticked columns that are not text, whose type the replacement must fit, e.g. "age (BIGINT)". */
const typedColumns = computed(() => {
  const ticked = new Set(selection.value.columns.map(column => column.position))
  return (result.value?.columns ?? [])
    .filter(column => ticked.has(column.position) && !isText(column.dataType))
    .map(column => `${column.name} (${column.dataType})`)
})

const canApply = computed(() => selection.value.columns.length > 0 && (mode.value === "SET_NULL" || replacement.value.length > 0))

function apply() {
  if (mode.value === "SET_NULL")
    emit("apply", { type: "SET_NULL", selection: selection.value })
  else
    emit("apply", { type: "REPLACE", selection: selection.value, replacement: replacement.value })
}

const verdicts: Record<ScanResponse.Verdict, { label: string, class: string }> = {
  NULL: { label: "Placeholder", class: "border-amber-300 bg-amber-50 text-amber-800 dark:border-amber-500/40 dark:bg-amber-500/15 dark:text-amber-200" },
  VALUE: { label: "Real value", class: "border-emerald-300 bg-emerald-50 text-emerald-800 dark:border-emerald-500/40 dark:bg-emerald-500/15 dark:text-emerald-200" },
  UNKNOWN: { label: "No verdict", class: "text-muted-foreground" },
}
</script>

<template>
  <div class="flex flex-col gap-4">
    <div>
      <div class="flex items-baseline justify-between gap-2">
        <h3 class="font-semibold">
          Disguised nulls
        </h3>
        <span class="text-muted-foreground truncate text-xs" :title="scopeLabel">{{ scopeLabel }}</span>
      </div>
      <p class="text-muted-foreground text-sm">
        Values that stand for "no value", like <code>n/a</code>, <code>-</code> or <code>0000-00-00</code>. Tick values and
        choose what happens to them; that makes a new version. Highlighted cells in the grid show what changes.
      </p>
    </div>

    <div v-if="scan.status === 'SCANNING'" class="flex flex-col gap-2 rounded-md border p-4">
      <div class="flex items-center gap-2 text-sm">
        <LoaderCircle class="size-4 animate-spin" />
        Looking for placeholders…
      </div>
      <Progress :model-value="job?.progress ?? 0" />
      <p v-if="job?.message" class="text-muted-foreground text-xs">
        {{ job.message }}
      </p>
    </div>

    <Alert v-else-if="scan.status === 'FAILED'" variant="destructive">
      <CircleAlert />
      <AlertTitle>This scan failed</AlertTitle>
      <AlertDescription>{{ scan.message ?? "Something went wrong." }}</AlertDescription>
    </Alert>

    <template v-else-if="scan.status === 'SCANNED' && result">
      <Alert v-if="older">
        <History />
        <AlertTitle>Found on version {{ scan.baseVersion }}</AlertTitle>
        <AlertDescription>
          The counts are from then. Values from this scan still apply to version {{ currentVersion }}; scan again for
          fresh counts.
        </AlertDescription>
      </Alert>

      <Alert v-if="!result.aiAvailable">
        <CircleAlert />
        <AlertTitle>No AI verdicts</AlertTitle>
        <AlertDescription>{{ result.aiMessage ?? "The AI was not available. Choose the values yourself." }}</AlertDescription>
      </Alert>

      <p v-if="!result.columns.length" class="text-muted-foreground rounded-md border p-4 text-sm">
        No candidate placeholders or blank values found.
      </p>

      <section v-for="column in result.columns" :key="column.position" class="flex flex-col gap-2 rounded-md border p-3">
        <div class="flex items-baseline justify-between gap-2">
          <h4 class="truncate text-sm font-medium" :title="column.name">
            {{ column.name }}
          </h4>
          <span class="text-muted-foreground font-mono text-[11px]">{{ column.dataType }}</span>
        </div>

        <label v-if="column.blankCount > 0" class="hover:bg-muted/60 flex cursor-pointer items-center gap-2 rounded px-1 py-1 text-sm">
          <input v-model="choice(column.position).blanks" type="checkbox" class="accent-primary size-4">
          <span class="flex-1">Blank values <span class="text-muted-foreground">(only spaces or nothing)</span></span>
          <span class="text-muted-foreground text-xs tabular-nums">{{ column.blankCount.toLocaleString() }}</span>
        </label>

        <label
          v-for="candidate in sorted(column.candidates)"
          :key="candidate.value"
          class="hover:bg-muted/60 flex cursor-pointer items-center gap-2 rounded px-1 py-1 text-sm"
          :title="candidate.reason ?? undefined"
        >
          <input
            type="checkbox"
            class="accent-primary size-4 shrink-0"
            :checked="choice(column.position).values.has(candidate.value)"
            @change="toggle(column.position, candidate.value)"
          >
          <code class="bg-muted max-w-32 truncate rounded px-1.5 py-0.5 text-xs whitespace-pre">{{ visible(candidate.value) }}</code>
          <code class="text-muted-foreground min-w-0 flex-1 truncate text-[11px] whitespace-pre">{{ visibleShape(candidate.shape) }}</code>
          <Badge variant="outline" class="shrink-0 gap-1 text-[10px]" :class="verdicts[candidate.verdict].class">
            <Sparkles v-if="candidate.verdict !== 'UNKNOWN'" />
            {{ verdicts[candidate.verdict].label }}
          </Badge>
          <span class="text-muted-foreground w-10 shrink-0 text-right text-xs tabular-nums">{{ candidate.count.toLocaleString() }}</span>
        </label>

        <div v-if="choice(column.position).custom.length" class="flex flex-wrap gap-1 px-1">
          <span
            v-for="value in choice(column.position).custom"
            :key="value"
            class="bg-muted inline-flex items-center gap-1 rounded px-1.5 py-0.5 font-mono text-xs"
          >
            {{ value }}
            <button type="button" class="text-muted-foreground hover:text-foreground" :aria-label="`Remove ${value}`" @click="removeCustom(column.position, value)">
              <X class="size-3" />
            </button>
          </span>
        </div>
        <form class="flex gap-1.5 px-1" @submit.prevent="addCustom(column)">
          <Input
            :model-value="drafts.get(column.position) ?? ''"
            placeholder="Another value…"
            class="h-7 text-xs"
            @update:model-value="drafts.set(column.position, String($event))"
          />
          <Button type="submit" variant="outline" size="icon-sm" class="size-7" aria-label="Add value">
            <Plus />
          </Button>
        </form>
      </section>

      <Alert v-if="error" variant="destructive">
        <CircleAlert />
        <AlertDescription>{{ error }}</AlertDescription>
      </Alert>

      <div class="bg-background sticky bottom-0 -mx-4 flex flex-col gap-2 border-t px-4 py-3">
        <div class="flex rounded-md border p-0.5 text-sm" role="radiogroup" aria-label="What happens to the ticked values">
          <button
            v-for="option in [{ id: 'SET_NULL', label: 'Set to empty' }, { id: 'REPLACE', label: 'Replace with…' }] as const"
            :key="option.id"
            type="button"
            role="radio"
            :aria-checked="mode === option.id"
            class="flex-1 rounded px-2 py-1"
            :class="mode === option.id ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:text-foreground'"
            @click="mode = option.id"
          >
            {{ option.label }}
          </button>
        </div>
        <div v-if="mode === 'REPLACE'" class="flex flex-col gap-1">
          <Input v-model="replacement" placeholder="New value, e.g. unknown" class="h-8 text-sm" />
          <p v-if="typedColumns.length" class="text-muted-foreground text-xs">
            Must fit {{ typedColumns.join(", ") }}.
          </p>
        </div>
        <p class="text-sm">
          <template v-if="summary.cells || summary.custom">
            {{ mode === "SET_NULL" ? "Empty" : "Replace" }} <strong class="tabular-nums">{{ summary.cells.toLocaleString() }}</strong>
            cells in {{ summary.columns }} {{ summary.columns === 1 ? "column" : "columns" }}<template v-if="summary.custom">
              (plus {{ summary.custom }} typed {{ summary.custom === 1 ? "value" : "values" }})</template><template v-if="older">
              (counted on version {{ scan.baseVersion }})</template>
          </template>
          <span v-else class="text-muted-foreground">Tick the values to change.</span>
        </p>
        <div v-if="applying" class="flex items-center gap-2 text-xs">
          <LoaderCircle class="size-3.5 animate-spin" />
          <Progress :model-value="job?.progress ?? 0" class="flex-1" />
          <span class="text-muted-foreground">{{ job?.message ?? "Making the new version…" }}</span>
        </div>
        <div class="flex gap-2">
          <Button class="flex-1" :disabled="submitting || applying || !canApply" @click="apply">
            <LoaderCircle v-if="submitting || applying" class="animate-spin" />
            Apply as new version
          </Button>
          <Button variant="outline" :disabled="submitting || applying" @click="emit('discard')">
            Discard scan
          </Button>
        </div>
      </div>
    </template>
  </div>
</template>
