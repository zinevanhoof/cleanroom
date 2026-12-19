<script setup lang="ts">
import type { ActionPart, ActionResponse, ActionNewValue, PreviewResponse } from "@/api/action"
import { Check, ChevronDown, CircleAlert, CloudOff, Columns3, Equal, History, Keyboard, ListChecks, LoaderCircle, Play, Plus, RotateCcw, SquareDashedMousePointer, X } from "@lucide/vue"
import { computed, nextTick, onBeforeUnmount, onDeactivated, ref, watch } from "vue"
import { useRoute } from "vue-router"
import { applyAction, previewInput, updateDraft } from "@/api/action"
import PreviewSamples from "@/components/datasets/PreviewSamples.vue"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Button } from "@/components/ui/button"
import { Checkbox } from "@/components/ui/checkbox"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { Progress } from "@/components/ui/progress"
import { RadioGroup, RadioGroupItem } from "@/components/ui/radio-group"
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select"
import { Textarea } from "@/components/ui/textarea"
import { actionJob, draftNames, jobsBefore, useWorkspace } from "@/composables/useWorkspace"
import { isText } from "@/lib/cells"
import { describePart, describeValue, explainPart, SCAN_NAMES } from "@/lib/parts"

/**
 * Builds a Set value(s) action: CHANGE (the input: parts from scans, the grid or typed), TO (the value) and a PREVIEW of
 * what applying would do to the current version. The draft is saved on the server as the user edits, so it survives a
 * reload. Applying queues it; it makes one new version.
 */
const props = defineProps<{ action: ActionResponse }>()

const emit = defineEmits<{
  /** The action changed on the server (saved or applied). */
  changed: [action: ActionResponse]
}>()

const workspace = useWorkspace()
const dataset = workspace.dataset
const route = useRoute()

const initial = props.action.params.type === "SET_VALUE" ? props.action.params : { parts: [], newValue: null }
/**
 * A copy of parts, so editing does not change what they came from. Parts are JSON data; the action and the parts
 * other tabs hand over live in refs, at any depth Vue's reactive proxies, which structuredClone cannot copy.
 */
const copy = (from: readonly ActionPart[]): ActionPart[] => JSON.parse(JSON.stringify(from))
const parts = ref<ActionPart[]>(copy(initial.parts))
const kind = ref<ActionNewValue.Kind | null>(initial.newValue?.kind ?? null)
const text = ref(initial.newValue?.kind === "TEXT" ? initial.newValue.text ?? "" : "")

const editable = computed(() => props.action.status === "DRAFT")
const newValue = computed<ActionNewValue | null>(() => kind.value === null
  ? null
  : { kind: kind.value, text: kind.value === "TEXT" ? text.value : null })
const name = computed(() => draftNames(dataset.value).get(props.action.id) ?? "Set value(s)")

// The reason the last apply failed, until the draft is edited.
const failure = ref(props.action.message)

// Saving: 500 ms after the last edit, and when the tab is left.
const saveState = ref<"saved" | "saving" | "error">("saved")
let saveTimer: ReturnType<typeof setTimeout> | undefined
let dirty = false

async function save() {
  clearTimeout(saveTimer)
  if (!dirty || !editable.value)
    return
  dirty = false
  saveState.value = "saving"
  try {
    emit("changed", await updateDraft(dataset.value.id, props.action.id, parts.value, newValue.value))
    saveState.value = dirty ? "saving" : "saved"
  }
  catch {
    dirty = true
    saveState.value = "error"
  }
}

watch([parts, newValue], () => {
  if (!editable.value)
    return
  dirty = true
  failure.value = null
  saveState.value = "saving"
  clearTimeout(saveTimer)
  saveTimer = setTimeout(() => void save(), 500)
}, { deep: true })
onDeactivated(() => void save())
onBeforeUnmount(() => void save())

// Parts handed over by other tabs (a scan's "Use in", the grid's "Add to").
watch(() => workspace.pendingParts.value.get(props.action.id), (pending) => {
  if (!pending?.length || !editable.value)
    return
  parts.value.push(...copy(pending))
  const rest = new Map(workspace.pendingParts.value)
  rest.delete(props.action.id)
  workspace.pendingParts.value = rest
}, { immediate: true })

// What applying would do to the current version.
const preview = ref<PreviewResponse>()
const previewing = ref(false)
let previewTimer: ReturnType<typeof setTimeout> | undefined
let request = 0
watch(() => [parts.value, newValue.value, dataset.value.currentVersion] as const, ([nextParts, nextNewValue]) => {
  clearTimeout(previewTimer)
  const mine = ++request
  if (!nextParts.length) {
    preview.value = undefined
    previewing.value = false
    return
  }
  previewing.value = true
  previewTimer = setTimeout(async () => {
    try {
      const answer = await previewInput(dataset.value.id, { parts: nextParts, newValue: nextNewValue })
      if (mine === request)
        preview.value = answer
    }
    catch {
      if (mine === request)
        preview.value = undefined
    }
    finally {
      if (mine === request)
        previewing.value = false
    }
  }, 300)
}, { immediate: true, deep: true })
onBeforeUnmount(() => clearTimeout(previewTimer))

function problem(index: number) {
  return preview.value?.problems.find(p => p.part === index)
}
const valueProblems = computed(() => preview.value?.problems.filter(p => p.part === null) ?? [])
const selected = computed(() => preview.value?.columns.reduce((sum, column) => sum + column.selected, 0) ?? null)
const changed = computed(() => preview.value?.columns.reduce((sum, column) => sum + (column.changed ?? 0), 0) ?? null)

/** Columns that are not text, where blank text does not fit, e.g. "age (BIGINT)". */
const typedColumns = computed(() => (preview.value?.columns ?? [])
  .filter(column => !isText(column.dataType))
  .map(column => `${column.name} (${column.dataType})`))

function removePart(index: number) {
  parts.value.splice(index, 1)
}

/** A scan part that is out of date: drop it and scan its column again. */
function scanAgain(index: number) {
  const part = parts.value[index]
  if (part?.kind !== "MATCHING")
    return
  const scan = dataset.value.openScans.find(s => s.id === part.from.scanId)
  removePart(index)
  void workspace.newScan(scan?.type ?? "DISGUISED_NULLS", [part.position], true)
}

function fromGrid() {
  workspace.addingTo.value = props.action.id
  void workspace.openData()
}

const usableScans = computed(() => dataset.value.openScans.filter(scan => scan.status === "SCANNED" && scan.baseVersion === dataset.value.currentVersion))

// Typing parts in: values of a column, or a whole column.
const typing = ref<"values" | "column" | null>(null)
const typedPosition = ref<number>(workspace.profile.value[0]?.position ?? 0)
const typedValues = ref("")
const typedBlanks = ref(false)
const typedColumn = computed(() => workspace.profile.value.find(column => column.position === typedPosition.value))

function addTyped() {
  const column = typedColumn.value
  if (!column)
    return
  if (typing.value === "column") {
    parts.value.push({ kind: "RANGE", version: null, rows: null, columns: [{ position: column.position, name: column.name }] })
  }
  else {
    const values = [...new Set(typedValues.value.split("\n").map(v => isText(column.dataType) ? v.trim() : v).filter(v => v.length > 0))]
    const blanks = typedBlanks.value && isText(column.dataType)
    if (!values.length && !blanks)
      return
    parts.value.push({ kind: "MATCHING", position: column.position, column: column.name, values, blanks, from: { kind: "TYPED" } })
  }
  typing.value = null
  typedValues.value = ""
  typedBlanks.value = false
}

const textInput = ref<InstanceType<typeof Input>>()
async function focusText() {
  await nextTick()
  const element = (textInput.value as unknown as { $el?: HTMLInputElement } | undefined)?.$el
  element?.focus()
  element?.setSelectionRange?.(element.value.length, element.value.length)
}
if (route.query.focus === "value" && kind.value === "TEXT")
  void focusText()

function choose(next: ActionNewValue.Kind) {
  kind.value = next
  if (next === "TEXT")
    void focusText()
}

// Applying.
const job = computed(() => actionJob(dataset.value, props.action.id))
const applying = ref(false)
const applyError = ref<string>()
const queuedBefore = computed(() => dataset.value.jobs.length)

const blocked = computed(() => {
  if (!parts.value.length)
    return "Add what to change"
  if (!newValue.value)
    return "Choose the value to set"
  if (newValue.value.kind === "TEXT" && !newValue.value.text)
    return "Type the value"
  if (previewing.value || !preview.value)
    return "Checking…"
  if (preview.value.problems.length)
    return "Fix the problems first"
  return null
})

async function apply() {
  applyError.value = undefined
  applying.value = true
  try {
    dirty = true
    await save()
    if (saveState.value === "error")
      throw new Error("The draft could not be saved")
    emit("changed", await applyAction(dataset.value.id, props.action.id))
    await workspace.refresh()
  }
  catch (e) {
    applyError.value = (e as Error).message
  }
  finally {
    applying.value = false
  }
}

const sourceIcon = (part: ActionPart) => part.kind === "RANGE"
  ? (part.rows ? SquareDashedMousePointer : Columns3)
  : part.from.kind === "SCAN" ? ListChecks : part.from.kind === "GRID" ? Equal : Keyboard

function sourceLabel(part: ActionPart) {
  if (part.kind === "RANGE")
    return part.rows ? `grid, version ${part.version}` : "whole column"
  if (part.from.kind === "SCAN") {
    const scan = dataset.value.openScans.find(s => s.id === part.from.scanId)
    return scan ? `${SCAN_NAMES[scan.type].toLowerCase()} scan, version ${scan.baseVersion}` : "a closed scan"
  }
  return part.from.kind === "GRID" ? "picked in the grid" : "typed"
}

const VALUE_OPTIONS = [
  { kind: "NULL", label: "Empty (null)", hint: "No value at all" },
  { kind: "BLANK", label: "Blank text", hint: "Empty text \"\"; text columns only" },
  { kind: "TEXT", label: "Value", hint: "Cast to the column's type" },
] as const
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col">
    <header class="flex shrink-0 flex-wrap items-center gap-x-3 gap-y-2 border-b px-4 py-3">
      <div class="min-w-0">
        <h2 class="font-semibold">
          {{ name }}
        </h2>
        <p class="text-muted-foreground text-xs">
          Sets the cells you choose to one value; applying makes a new version.
        </p>
      </div>
      <div class="flex-1" />
      <span v-if="editable" class="text-muted-foreground flex items-center gap-1 text-xs" aria-live="polite">
        <template v-if="saveState === 'saving'"><LoaderCircle class="size-3 animate-spin" /> Saving…</template>
        <template v-else-if="saveState === 'error'"><CloudOff class="text-destructive size-3" /> Not saved <Button type="button" variant="link" size="xs" class="h-auto p-0 text-xs" @click="dirty = true; save()">Retry</Button></template>
        <template v-else><Check class="size-3" /> Saved</template>
      </span>
      <Button v-if="editable || job?.status === 'QUEUED'" variant="outline" size="sm" @click="workspace.closeDraft(action.id)">
        <X /> {{ editable ? "Close" : "Take out of the queue" }}
      </Button>
    </header>

    <div class="grid min-h-0 flex-1 gap-6 overflow-y-auto p-4 xl:grid-cols-[minmax(0,5fr)_minmax(0,6fr)]">
      <div class="flex min-w-0 flex-col gap-6">
        <Alert v-if="failure && editable" variant="destructive">
          <CircleAlert />
          <AlertTitle>The last apply failed</AlertTitle>
          <AlertDescription>{{ failure }}</AlertDescription>
        </Alert>

        <!-- CHANGE -->
        <section class="flex flex-col gap-2">
          <h3 class="text-muted-foreground text-xs font-semibold tracking-wide uppercase">
            Change
          </h3>
          <p v-if="!parts.length" class="text-muted-foreground rounded-md border border-dashed p-4 text-sm">
            Nothing yet. Add cells from the grid, values a scan found, or type values.
          </p>
          <ul v-else class="flex flex-col gap-1.5">
            <li
              v-for="(part, index) in parts"
              :key="index"
              class="flex flex-col gap-1 rounded-md border px-2.5 py-1.5"
              :class="problem(index)?.error === 'stale_input' ? 'border-amber-300 bg-amber-50/60 dark:border-amber-500/40 dark:bg-amber-500/10' : problem(index) ? 'border-destructive/40 bg-destructive/5' : ''"
            >
              <div class="flex items-center gap-2 text-sm" :title="explainPart(part)">
                <component :is="sourceIcon(part)" class="text-muted-foreground size-4 shrink-0" />
                <span class="min-w-0 flex-1 truncate">{{ describePart(part) }}</span>
                <span class="text-muted-foreground hidden shrink-0 text-xs sm:inline">{{ sourceLabel(part) }}</span>
                <span class="w-16 shrink-0 text-right text-xs tabular-nums">
                  <template v-if="preview?.parts[index] != null">{{ preview.parts[index]!.toLocaleString() }}</template>
                  <template v-else-if="problem(index)?.error === 'stale_input'"><span class="text-amber-700 dark:text-amber-300">out of date</span></template>
                  <template v-else-if="problem(index)"><span class="text-destructive">problem</span></template>
                </span>
                <Button v-if="editable" type="button" variant="ghost" size="icon-xs" class="text-muted-foreground hover:text-foreground size-5" aria-label="Remove" @click="removePart(index)">
                  <X class="size-4" />
                </Button>
              </div>
              <div v-if="problem(index)" class="flex flex-wrap items-center gap-2 pl-6 text-xs">
                <span :class="problem(index)!.error === 'stale_input' ? 'text-amber-800 dark:text-amber-200' : 'text-destructive'">{{ problem(index)!.message }}</span>
                <template v-if="editable && problem(index)!.error === 'stale_input'">
                  <Button v-if="part.kind === 'MATCHING' && part.from.kind === 'SCAN'" size="xs" variant="outline" @click="scanAgain(index)">
                    <RotateCcw /> Scan again
                  </Button>
                  <Button v-else size="xs" variant="outline" @click="removePart(index); fromGrid()">
                    <SquareDashedMousePointer /> Select again
                  </Button>
                </template>
              </div>
            </li>
          </ul>

          <div v-if="editable" class="flex flex-wrap gap-2">
            <DropdownMenu>
              <DropdownMenuTrigger as-child>
                <Button variant="outline" size="sm">
                  <Plus /> Add <ChevronDown />
                </Button>
              </DropdownMenuTrigger>
              <DropdownMenuContent align="start" class="w-72">
                <DropdownMenuItem @select="fromGrid">
                  <SquareDashedMousePointer /> From the grid…
                </DropdownMenuItem>
                <DropdownMenuSeparator />
                <DropdownMenuLabel>From a scan</DropdownMenuLabel>
                <DropdownMenuItem v-for="scan in usableScans" :key="scan.id" @select="workspace.openScan(scan.id)">
                  <ListChecks /> {{ SCAN_NAMES[scan.type] }} scan · v{{ scan.baseVersion }}
                </DropdownMenuItem>
                <DropdownMenuItem @select="workspace.newScan('DISGUISED_NULLS')">
                  <ListChecks /> New disguised nulls scan
                </DropdownMenuItem>
                <DropdownMenuSeparator />
                <DropdownMenuItem @select="typing = 'values'">
                  <Keyboard /> Type values…
                </DropdownMenuItem>
                <DropdownMenuItem @select="typing = 'column'">
                  <Columns3 /> Whole column…
                </DropdownMenuItem>
              </DropdownMenuContent>
            </DropdownMenu>
          </div>

          <form v-if="typing" class="bg-muted/40 flex flex-col gap-2 rounded-md border p-3" @submit.prevent="addTyped">
            <div class="flex items-center gap-2 text-sm">
              <span class="w-16 shrink-0">Column</span>
              <Select v-model="typedPosition">
                <SelectTrigger size="sm" class="bg-background min-w-0 flex-1" aria-label="Column">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  <SelectItem v-for="column in workspace.profile.value" :key="column.position" :value="column.position">
                    {{ column.name }} ({{ column.dataType }})
                  </SelectItem>
                </SelectContent>
              </Select>
            </div>
            <template v-if="typing === 'values'">
              <label class="flex items-start gap-2 text-sm">
                <span class="w-16 shrink-0 pt-1">Values</span>
                <Textarea
                  v-model="typedValues"
                  class="bg-background min-w-0 flex-1 font-mono"
                  placeholder="One per line, e.g. n/a"
                />
              </label>
              <label v-if="typedColumn && isText(typedColumn.dataType)" class="flex items-center gap-2 pl-[4.5rem] text-sm">
                <Checkbox v-model="typedBlanks" />
                Blank cells too
              </label>
              <p class="text-muted-foreground pl-[4.5rem] text-xs">
                Every cell of the column with one of these values{{ typedColumn && isText(typedColumn.dataType) ? " (compared without surrounding spaces)" : "" }}.
              </p>
            </template>
            <p v-else class="text-muted-foreground pl-[4.5rem] text-xs">
              Every cell of the column, on whichever version is current when it is applied.
            </p>
            <div class="flex gap-2 pl-[4.5rem]">
              <Button type="submit" size="sm">
                Add
              </Button>
              <Button type="button" size="sm" variant="ghost" @click="typing = null">
                Cancel
              </Button>
            </div>
          </form>
        </section>

        <!-- TO -->
        <section class="flex flex-col gap-2">
          <h3 class="text-muted-foreground text-xs font-semibold tracking-wide uppercase">
            To
          </h3>
          <RadioGroup
            :model-value="kind ?? undefined"
            :disabled="!editable"
            class="grid gap-2 sm:grid-cols-3"
            aria-label="The value to set"
            @update:model-value="choose($event as ActionNewValue.Kind)"
          >
            <label
              v-for="option in VALUE_OPTIONS"
              :key="option.kind"
              class="has-[[data-state=checked]]:border-primary has-[[data-state=checked]]:bg-primary/5 flex cursor-pointer flex-col gap-0.5 rounded-md border px-3 py-2 text-sm"
              :class="option.kind === 'BLANK' && typedColumns.length ? 'opacity-60' : ''"
            >
              <span class="flex items-center gap-2 font-medium">
                <RadioGroupItem :value="option.kind" />
                {{ option.label }}
              </span>
              <span class="text-muted-foreground text-xs">{{ option.kind === 'BLANK' && typedColumns.length ? `Doesn't fit ${typedColumns.join(", ")}` : option.hint }}</span>
            </label>
          </RadioGroup>
          <Input
            v-if="kind === 'TEXT'"
            ref="textInput"
            v-model="text"
            :disabled="!editable"
            placeholder="The value, e.g. unknown"
            class="font-mono"
            @keydown.enter.prevent
          />
          <p v-for="p in valueProblems" :key="p.message" class="text-destructive flex items-center gap-1.5 text-xs">
            <CircleAlert class="size-3.5" /> {{ p.message }}
          </p>
        </section>
      </div>

      <!-- PREVIEW -->
      <section class="flex min-w-0 flex-col gap-3">
        <div class="flex items-baseline justify-between gap-2">
          <h3 class="text-muted-foreground text-xs font-semibold tracking-wide uppercase">
            Preview
          </h3>
          <span class="text-muted-foreground flex items-center gap-1 text-xs">
            <LoaderCircle v-if="previewing" class="size-3 animate-spin" />
            on version {{ dataset.currentVersion }}
          </span>
        </div>
        <template v-if="preview && preview.columns.length">
          <table class="w-full text-sm">
            <thead class="text-muted-foreground text-xs">
              <tr>
                <th class="py-1 text-left font-normal">
                  Column
                </th>
                <th class="py-1 text-right font-normal">
                  Selected
                </th>
                <th class="py-1 text-right font-normal">
                  {{ newValue ? `Set to ${describeValue(newValue)}` : "Will change" }}
                </th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="column in preview.columns" :key="column.position" class="border-t">
                <td class="py-1">
                  {{ column.name }} <span class="text-muted-foreground font-mono text-[10px]">{{ column.dataType }}</span>
                </td>
                <td class="py-1 text-right tabular-nums">
                  {{ column.selected.toLocaleString() }}
                </td>
                <td class="py-1 text-right font-medium tabular-nums">
                  {{ column.changed === null ? "–" : column.changed.toLocaleString() }}
                </td>
              </tr>
            </tbody>
          </table>
          <p v-if="changed !== null && selected !== null && selected > changed" class="text-muted-foreground text-xs">
            {{ (selected - changed).toLocaleString() }} selected {{ selected - changed === 1 ? "cell has" : "cells have" }} that value already and
            {{ selected - changed === 1 ? "stays" : "stay" }} as {{ selected - changed === 1 ? "it is" : "they are" }}.
          </p>
          <PreviewSamples :preview="preview" :new-value="newValue" />
        </template>
        <p v-else class="text-muted-foreground rounded-md border border-dashed p-6 text-center text-sm">
          The cells you add show up here, with what they become.
        </p>
      </section>
    </div>

    <footer class="bg-background flex shrink-0 flex-wrap items-center gap-3 border-t px-4 py-3">
      <template v-if="action.status === 'APPLYING'">
        <LoaderCircle class="size-4 animate-spin" />
        <template v-if="job?.status === 'RUNNING'">
          <span class="text-sm">Applying…</span>
          <Progress :model-value="job.progress" class="w-40" />
          <span class="text-muted-foreground text-xs">{{ job.message }}</span>
        </template>
        <span v-else class="text-sm">
          Queued{{ job && jobsBefore(dataset, job) > 0 ? `: ${jobsBefore(dataset, job)} ${jobsBefore(dataset, job) === 1 ? "job runs" : "jobs run"} before it` : "" }}.
          It applies to the version that is current when it starts.
        </span>
      </template>
      <template v-else>
        <span class="text-sm">
          <template v-if="changed !== null && newValue">
            <strong class="tabular-nums">{{ changed.toLocaleString() }}</strong> {{ changed === 1 ? "cell" : "cells" }} will be set to {{ describeValue(newValue) }}
          </template>
          <span v-else class="text-muted-foreground">{{ blocked ?? "" }}</span>
        </span>
        <span v-if="applyError" class="text-destructive text-xs">{{ applyError }}</span>
        <div class="flex-1" />
        <span v-if="queuedBefore" class="text-muted-foreground flex items-center gap-1 text-xs">
          <History class="size-3.5" /> Runs after {{ queuedBefore }} queued {{ queuedBefore === 1 ? "job" : "jobs" }}
        </span>
        <Button :disabled="blocked !== null || applying" :title="blocked ?? undefined" @click="apply">
          <LoaderCircle v-if="applying" class="animate-spin" />
          <Play v-else />
          {{ queuedBefore ? "Apply (queued)" : `Apply · makes version ${(dataset.currentVersion ?? 0) + 1}` }}
        </Button>
      </template>
    </footer>
  </div>
</template>
