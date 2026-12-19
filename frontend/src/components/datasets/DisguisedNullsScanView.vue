<script setup lang="ts">
import type { ActionPart, PreviewResponse } from "@/api/action"
import type { ScanResponse } from "@/api/scan"
import { ChevronDown, CircleAlert, Eye, LoaderCircle, PencilLine, Plus, Sparkles, X } from "@lucide/vue"
import { computed, onBeforeUnmount, ref, watch } from "vue"
import { previewInput } from "@/api/action"
import PreviewSamples from "@/components/datasets/PreviewSamples.vue"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Checkbox } from "@/components/ui/checkbox"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { draftNames, useWorkspace } from "@/composables/useWorkspace"
import { isText, visible, visibleShape } from "@/lib/cells"

/** What the user ticked in one column. */
interface ColumnChoice {
  values: Set<string>
  blanks: boolean
  /** Values the user typed in, which the scan did not list. */
  custom: string[]
}

/**
 * A DISGUISED_NULLS scan's result, full width: per column, the candidate values with the AI's verdict (left), and the
 * rows holding the ticked values (right). The ticked values go to a Set value(s) ("Use in"), or are marked in the grid
 * ("Show in data"). An out-of-date scan is only shown.
 */
const props = defineProps<{
  scan: ScanResponse
  /** It looked at an older version, so its values can no longer be used. */
  stale: boolean
}>()

const workspace = useWorkspace()
const dataset = workspace.dataset

const result = computed(() => props.scan.result?.type === "DISGUISED_NULLS" ? props.scan.result : null)
const choices = ref(new Map<number, ColumnChoice>())
const typing = ref(new Map<number, string>())

/** A fresh scan starts with what the AI calls placeholders, and the blanks, ticked; an out-of-date one with nothing. */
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
watch(() => props.scan.id, () => {
  choices.value = initialChoices(!props.stale)
}, { immediate: true })
watch(() => props.stale, (stale) => {
  if (stale)
    choices.value = initialChoices(false)
})

const ORDER: Record<ScanResponse.Verdict, number> = { NULL: 0, UNKNOWN: 1, VALUE: 2 }
function sorted(candidates: ScanResponse.Candidate[]) {
  return [...candidates].sort((a, b) => ORDER[a.verdict] - ORDER[b.verdict] || b.count - a.count)
}

const choice = (position: number) => choices.value.get(position)!

function toggle(position: number, value: string) {
  const values = choice(position).values
  if (!values.delete(value))
    values.add(value)
}

function tickAll(column: ScanResponse.ColumnResult, verdict: ScanResponse.Verdict | null) {
  const current = choice(column.position)
  current.values = new Set(verdict === null ? [] : column.candidates.filter(c => c.verdict === verdict).map(c => c.value))
  if (verdict === null)
    current.blanks = false
}

function addCustom(column: ScanResponse.ColumnResult) {
  const value = (typing.value.get(column.position) ?? "").trim()
  if (!value)
    return
  const current = choice(column.position)
  if (column.candidates.some(candidate => candidate.value === value))
    current.values.add(value)
  else if (!current.custom.includes(value))
    current.custom.push(value)
  typing.value.set(column.position, "")
}

function removeCustom(position: number, value: string) {
  const custom = choice(position).custom
  custom.splice(custom.indexOf(value), 1)
}

/** The ticked values as an input's parts: one per column, from this scan. */
const parts = computed<ActionPart.Matching[]>(() => {
  const list: ActionPart.Matching[] = []
  for (const column of result.value?.columns ?? []) {
    const current = choices.value.get(column.position)
    if (!current)
      continue
    const values = [...current.values, ...current.custom]
    const blanks = current.blanks && isText(column.dataType) && column.blankCount > 0
    if (values.length || blanks) {
      list.push({
        kind: "MATCHING",
        position: column.position,
        column: column.name,
        values,
        blanks,
        from: { kind: "SCAN", scanId: props.scan.id },
      })
    }
  }
  return list
})

// The rows holding the ticked values, on the version the scan looked at.
const preview = ref<PreviewResponse>()
const previewing = ref(false)
let timer: ReturnType<typeof setTimeout> | undefined
let request = 0
watch(parts, (next) => {
  clearTimeout(timer)
  const mine = ++request
  if (!next.length || props.scan.baseVersion === null) {
    preview.value = undefined
    previewing.value = false
    return
  }
  previewing.value = true
  timer = setTimeout(async () => {
    try {
      const answer = await previewInput(dataset.value.id, { version: props.scan.baseVersion, parts: next })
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
onBeforeUnmount(() => clearTimeout(timer))

const cells = computed(() => preview.value?.columns.reduce((sum, column) => sum + column.selected, 0) ?? null)

const drafts = computed(() => {
  const names = draftNames(dataset.value)
  return dataset.value.drafts.filter(draft => draft.status === "DRAFT").map(draft => ({ id: draft.id, name: names.get(draft.id)! }))
})

function useInNew() {
  void workspace.newDraft(parts.value)
}

function useIn(id: string) {
  void workspace.addToDraft(id, parts.value)
}

function showInData() {
  workspace.shown.value = { version: props.scan.baseVersion!, parts: parts.value, label: "values ticked in the disguised nulls scan" }
  void workspace.openData()
}

const verdicts: Record<ScanResponse.Verdict, { label: string, class: string }> = {
  NULL: { label: "Placeholder", class: "border-amber-300 bg-amber-50 text-amber-800 dark:border-amber-500/40 dark:bg-amber-500/15 dark:text-amber-200" },
  VALUE: { label: "Real value", class: "border-emerald-300 bg-emerald-50 text-emerald-800 dark:border-emerald-500/40 dark:bg-emerald-500/15 dark:text-emerald-200" },
  UNKNOWN: { label: "No verdict", class: "text-muted-foreground" },
}
</script>

<template>
  <!-- Grows with its content (no min-h-0): the scan tab scrolls it, and the preview and footer stick to that scroll.
       Shrunk to the tab's height, the content would run on past the footer, which then sits in the middle of it. -->
  <div v-if="result" class="flex flex-1 flex-col">
    <div class="grid flex-1 gap-6 p-4 xl:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
      <!-- Findings -->
      <section class="flex min-w-0 flex-col gap-3">
        <div>
          <h3 class="font-semibold">
            Findings
          </h3>
          <p class="text-muted-foreground text-sm">
            Values that may stand for "no value", like <code>n/a</code>, <code>-</code> or <code>0000-00-00</code>. Tick the
            ones to change; the AI's picks are ticked to start with.
          </p>
        </div>

        <Alert v-if="!result.aiAvailable">
          <CircleAlert />
          <AlertTitle>No AI verdicts</AlertTitle>
          <AlertDescription>{{ result.aiMessage ?? "The AI was not available. Choose the values yourself." }}</AlertDescription>
        </Alert>

        <p v-if="!result.columns.length" class="text-muted-foreground rounded-md border p-4 text-sm">
          No candidate placeholders or blank values found.
        </p>

        <fieldset :disabled="stale" class="grid gap-3 md:grid-cols-2 xl:grid-cols-1 2xl:grid-cols-2">
          <article
            v-for="column in result.columns"
            :key="column.position"
            class="flex min-w-0 flex-col gap-1.5 rounded-lg border p-3"
            :class="stale ? 'opacity-60' : ''"
          >
            <div class="flex items-baseline justify-between gap-2">
              <h4 class="truncate text-sm font-medium" :title="column.name">
                {{ column.name }}
              </h4>
              <span class="text-muted-foreground font-mono text-[11px]">{{ column.dataType }}</span>
            </div>
            <div v-if="!stale" class="text-muted-foreground flex gap-2 text-[11px]">
              <Button type="button" variant="link" size="xs" class="text-muted-foreground hover:text-foreground h-auto p-0 text-[11px] font-normal underline-offset-2" @click="tickAll(column, 'NULL')">
                Tick placeholders
              </Button>
              <Button type="button" variant="link" size="xs" class="text-muted-foreground hover:text-foreground h-auto p-0 text-[11px] font-normal underline-offset-2" @click="tickAll(column, null)">
                Untick all
              </Button>
            </div>

            <label v-if="column.blankCount > 0" class="hover:bg-muted/60 flex cursor-pointer items-center gap-2 rounded px-1 py-1 text-sm">
              <Checkbox v-model="choice(column.position).blanks" />
              <span class="flex-1">Blank values <span class="text-muted-foreground">(only spaces or nothing)</span></span>
              <span class="text-muted-foreground text-xs tabular-nums">{{ column.blankCount.toLocaleString() }}</span>
            </label>

            <label
              v-for="candidate in sorted(column.candidates)"
              :key="candidate.value"
              class="hover:bg-muted/60 flex cursor-pointer items-center gap-2 rounded px-1 py-1 text-sm"
              :title="candidate.reason ?? undefined"
            >
              <Checkbox
                :model-value="choice(column.position).values.has(candidate.value)"
                @update:model-value="toggle(column.position, candidate.value)"
              />
              <code class="bg-muted max-w-40 truncate rounded px-1.5 py-0.5 text-xs whitespace-pre">{{ visible(candidate.value) }}</code>
              <code class="text-muted-foreground min-w-0 flex-1 truncate text-[11px] whitespace-pre">{{ visibleShape(candidate.shape) }}</code>
              <Badge variant="outline" class="shrink-0 gap-1 text-[10px]" :class="verdicts[candidate.verdict].class">
                <Sparkles v-if="candidate.verdict !== 'UNKNOWN'" />
                {{ verdicts[candidate.verdict].label }}
              </Badge>
              <span class="text-muted-foreground w-12 shrink-0 text-right text-xs tabular-nums">{{ candidate.count.toLocaleString() }}</span>
            </label>

            <div v-if="choice(column.position).custom.length" class="flex flex-wrap gap-1 px-1">
              <span
                v-for="value in choice(column.position).custom"
                :key="value"
                class="bg-muted inline-flex items-center gap-1 rounded px-1.5 py-0.5 font-mono text-xs"
              >
                {{ value }}
                <Button type="button" variant="ghost" size="icon-xs" class="text-muted-foreground hover:text-foreground size-4 rounded-sm" :aria-label="`Remove ${value}`" @click="removeCustom(column.position, value)">
                  <X class="size-3" />
                </Button>
              </span>
            </div>
            <form v-if="!stale" class="flex gap-1.5 px-1" @submit.prevent="addCustom(column)">
              <Input
                :model-value="typing.get(column.position) ?? ''"
                placeholder="Another value…"
                class="h-7 text-xs"
                @update:model-value="typing.set(column.position, String($event))"
              />
              <Button type="submit" variant="outline" size="icon-sm" class="size-7" aria-label="Add value">
                <Plus />
              </Button>
            </form>
          </article>
        </fieldset>
      </section>

      <!-- Where the ticked values are -->
      <section class="flex min-w-0 flex-col gap-3 xl:sticky xl:top-0 xl:self-start">
        <div class="flex items-baseline justify-between gap-2">
          <h3 class="font-semibold">
            Where they are
          </h3>
          <span class="text-muted-foreground flex items-center gap-1 text-xs">
            <LoaderCircle v-if="previewing" class="size-3 animate-spin" />
            version {{ scan.baseVersion }}
          </span>
        </div>
        <template v-if="parts.length && preview">
          <table class="w-full text-sm">
            <tbody>
              <tr v-for="column in preview.columns" :key="column.position" class="border-b last:border-b-0">
                <td class="py-1 pr-2">
                  {{ column.name }}
                </td>
                <td class="text-muted-foreground py-1 text-right tabular-nums">
                  {{ column.selected.toLocaleString() }} {{ column.selected === 1 ? "cell" : "cells" }}
                </td>
              </tr>
            </tbody>
          </table>
          <h4 class="text-muted-foreground text-xs font-medium tracking-wide uppercase">
            First rows with ticked values
          </h4>
          <PreviewSamples :preview="preview" />
        </template>
        <p v-else-if="!parts.length" class="text-muted-foreground rounded-md border border-dashed p-6 text-center text-sm">
          Tick values to see where they are.
        </p>
      </section>
    </div>

    <footer class="bg-background sticky bottom-0 flex shrink-0 flex-wrap items-center gap-2 border-t px-4 py-3">
      <span class="text-sm">
        <template v-if="parts.length">
          Ticked: <strong class="tabular-nums">{{ cells === null ? "…" : cells.toLocaleString() }}</strong> cells in
          {{ parts.length }} {{ parts.length === 1 ? "column" : "columns" }}
        </template>
        <span v-else class="text-muted-foreground">Nothing ticked</span>
      </span>
      <div class="flex-1" />
      <Button variant="outline" size="sm" :disabled="!parts.length" title="Marks the ticked values in the grid" @click="showInData">
        <Eye /> Show in data
      </Button>
      <DropdownMenu>
        <DropdownMenuTrigger as-child>
          <Button size="sm" :disabled="!parts.length || stale" :title="stale ? 'Scan again to use its values' : 'Use the ticked values as the input of a Set value(s)'">
            <PencilLine /> Use in <ChevronDown />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" class="w-60">
          <DropdownMenuItem @select="useInNew">
            <Plus /> New Set value(s)
          </DropdownMenuItem>
          <template v-if="drafts.length">
            <DropdownMenuSeparator />
            <DropdownMenuLabel>Add to an open one</DropdownMenuLabel>
            <DropdownMenuItem v-for="draft in drafts" :key="draft.id" @select="useIn(draft.id)">
              <PencilLine /> {{ draft.name }}
            </DropdownMenuItem>
          </template>
        </DropdownMenuContent>
      </DropdownMenu>
    </footer>
  </div>
</template>
