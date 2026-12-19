<script setup lang="ts">
import type { ColumnProfileResponse, ShapesResponse } from "@/api/version"
import { LoaderCircle } from "@lucide/vue"
import { useElementVisibility } from "@vueuse/core"
import { computed, ref, useTemplateRef, watch } from "vue"
import { getShapes } from "@/api/version"
import { Button } from "@/components/ui/button"
import { visible, visibleShape } from "@/lib/cells"
import { formatPercent } from "@/lib/format"

/**
 * Everything the profile knows about one column: counts and value shapes. Clicking a value selects
 * every cell with it (when `pickable`). Shapes load a page at a time while the end of the list is
 * in view, up to the ones the server stores (the most common 1,000).
 */
const props = defineProps<{
  datasetId: string
  column: ColumnProfileResponse
  /** Values can be picked: the grid shows the current version. */
  pickable: boolean
}>()

const emit = defineEmits<{
  /** Select every cell of the column with this value; `add` keeps the rest of the selection. */
  pickValue: [value: string, add: boolean]
}>()

const pickTitle = (value: string) => `Select every cell of ${props.column.name} that is "${value}" (ctrl/cmd-click adds to the selection)`

const values = computed(() => props.column.rowCount - props.column.nullCount - props.column.blankCount)
const PAGE = 50

const shapes = ref<ShapesResponse.Shape[]>([])
/** Shapes the server has for this column; unknown until the first page. */
const stored = ref<number | null>(null)
const loading = ref(false)
const error = ref("")
const done = computed(() => stored.value !== null && shapes.value.length >= stored.value)

/** Values the loaded shapes cover; every non-null, non-blank value has exactly one shape. */
const covered = computed(() => shapes.value.reduce((sum, shape) => sum + shape.count, 0))
/** One decimal, and never 100% before every value is covered. */
const coverage = computed(() => {
  if (!values.value)
    return "–"
  if (covered.value >= values.value)
    return "100%"
  return `${Math.min(99.9, Math.floor((covered.value / values.value) * 1000) / 10)}%`
})
/** Shapes the server does not store: each has at most as many values as the last stored one. */
const notStored = computed(() => props.column.shapeCount - (stored.value ?? 0))

/** Bumped per column, so a page that arrives after switching columns is dropped. */
let request = 0

async function loadMore() {
  if (loading.value || done.value || error.value)
    return
  const mine = request
  loading.value = true
  try {
    const page = await getShapes(props.datasetId, props.column.version, props.column.position, shapes.value.length, PAGE)
    if (mine !== request)
      return
    stored.value = page.stored
    shapes.value = [...shapes.value, ...page.shapes]
    // A short page means the end, even when shapes were stored after the count was read.
    if (page.shapes.length < PAGE)
      stored.value = shapes.value.length
  }
  catch (e) {
    if (mine === request)
      error.value = (e as Error).message
  }
  finally {
    if (mine === request)
      loading.value = false
  }
}

function retry() {
  error.value = ""
  void loadMore()
}

// Loads the next page whenever the end of the list is (nearly) in view, also right after a page that did not fill it.
const end = useTemplateRef<HTMLElement>("end")
const endInView = useElementVisibility(end, { rootMargin: "200px" })
watch([endInView, loading], ([inView, busy]) => {
  if (inView && !busy)
    void loadMore()
})

watch(() => [props.datasetId, props.column.version, props.column.position], () => {
  request++
  shapes.value = []
  stored.value = props.column.shapeCount === 0 ? 0 : null
  loading.value = false
  error.value = ""
  void loadMore()
}, { immediate: true })

const stats = computed(() => [
  { label: "Rows", value: props.column.rowCount.toLocaleString() },
  { label: "Null", value: `${props.column.nullCount.toLocaleString()} · ${formatPercent(props.column.nullCount, props.column.rowCount)}` },
  { label: "Blank", value: `${props.column.blankCount.toLocaleString()} · ${formatPercent(props.column.blankCount, props.column.rowCount)}` },
  { label: "Distinct", value: props.column.distinctCount.toLocaleString() },
])
</script>

<template>
  <div class="flex flex-col gap-5">
    <div>
      <h3 class="truncate font-semibold" :title="column.name">
        {{ column.name }}
      </h3>
      <p class="text-muted-foreground font-mono text-xs">
        {{ column.dataType }}
      </p>
    </div>

    <dl class="grid grid-cols-2 gap-2">
      <div v-for="stat in stats" :key="stat.label" class="bg-muted/50 rounded-md px-3 py-2">
        <dt class="text-muted-foreground text-xs">
          {{ stat.label }}
        </dt>
        <dd class="text-sm font-medium tabular-nums">
          {{ stat.value }}
        </dd>
      </div>
    </dl>

    <section class="flex flex-col gap-2">
      <div class="flex items-baseline justify-between">
        <h4 class="text-sm font-medium">
          Shapes
        </h4>
        <span class="text-muted-foreground text-xs">{{ column.shapeCount.toLocaleString() }} in total</span>
      </div>
      <p class="text-muted-foreground text-xs">
        Each value with upper-case letters as <code>A</code>, other letters as <code>a</code> and digits as <code>9</code>.
        A rare shape among common ones often marks a placeholder or a typo. Click a value to select every cell with it.
      </p>
      <p v-if="column.shapeCount === 0" class="text-muted-foreground text-xs italic">
        No shapes (no values, or a nested type).
      </p>
      <ul v-else-if="shapes.length" class="flex flex-col divide-y rounded-md border">
        <li v-for="shape in shapes" :key="shape.shape" class="flex flex-col gap-1 px-3 py-2">
          <div class="flex items-center justify-between gap-3">
            <code class="truncate font-mono text-xs whitespace-pre" :title="shape.shape">{{ visibleShape(shape.shape) }}</code>
            <span class="text-muted-foreground shrink-0 text-xs tabular-nums">
              {{ shape.count.toLocaleString() }} · {{ formatPercent(shape.count, values) }}
            </span>
          </div>
          <div class="bg-muted h-1 overflow-hidden rounded-full">
            <div class="bg-primary/60 h-full" :style="{ width: `${values ? (shape.count / values) * 100 : 0}%` }" />
          </div>
          <div class="flex flex-wrap items-center gap-1">
            <Button
              v-for="example in shape.examples"
              :key="example"
              type="button"
              variant="secondary"
              size="xs"
              class="bg-muted hover:bg-primary/15 block h-auto max-w-40 truncate rounded px-1.5 py-0.5 font-mono text-[11px] font-normal whitespace-pre disabled:pointer-events-auto disabled:cursor-default disabled:opacity-100"
              :title="pickable ? pickTitle(example) : example"
              :disabled="!pickable"
              @click="emit('pickValue', example, $event.metaKey || $event.ctrlKey)"
            >{{ visible(example) }}</Button>
            <span v-if="shape.distinctValues > shape.examples.length" class="text-muted-foreground text-[11px]">
              +{{ (shape.distinctValues - shape.examples.length).toLocaleString() }} more
            </span>
          </div>
        </li>
      </ul>

      <div ref="end" class="flex flex-col gap-1">
        <p v-if="loading" class="text-muted-foreground flex items-center gap-1.5 text-xs">
          <LoaderCircle class="size-3.5 animate-spin" /> Loading shapes…
        </p>
        <p v-else-if="error" class="text-destructive flex items-center gap-2 text-xs">
          {{ error }}
          <Button type="button" variant="outline" size="xs" @click="retry">
            Try again
          </Button>
        </p>
        <p v-else-if="done && notStored > 0" class="text-muted-foreground text-xs">
          Only the {{ (stored ?? 0).toLocaleString() }} most common shapes are kept. The other
          {{ notStored.toLocaleString() }} have at most {{ (shapes.at(-1)?.count ?? 0).toLocaleString() }}
          {{ shapes.at(-1)?.count === 1 ? "value" : "values" }} each.
        </p>
      </div>

      <p
        v-if="shapes.length"
        class="bg-background text-muted-foreground sticky -bottom-4 -mx-4 border-t px-4 py-2 text-xs tabular-nums"
      >
        {{ shapes.length.toLocaleString() }} of {{ column.shapeCount.toLocaleString() }} shapes · they cover
        <span class="text-foreground font-medium">{{ coverage }}</span> of the values
      </p>
    </section>
  </div>
</template>
