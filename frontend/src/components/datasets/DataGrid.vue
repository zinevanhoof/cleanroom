<script setup lang="ts">
import type { ColumnProfileResponse } from "@/api/version"
import type { CellHighlight } from "@/lib/cells"
import { useVirtualizer } from "@tanstack/vue-virtual"
import { computed, nextTick, reactive, ref, shallowReactive, watch } from "vue"
import { getRows } from "@/api/version"
import { columnLetter, isRightAligned, visible } from "@/lib/cells"

/**
 * A spreadsheet-like view of one version of a dataset. Rows and columns are virtualized, so only what is on screen is
 * rendered; rows are fetched from the API in blocks as the user scrolls.
 */
const props = defineProps<{
  datasetId: string
  version: number
  /** The version's columns, with their stats for the header. */
  columns: ColumnProfileResponse[]
  selectedColumn: number | null
  /** Marks cells, e.g. those a pending action would change. */
  highlight?: CellHighlight
}>()

const emit = defineEmits<{
  selectColumn: [position: number]
  selectCell: [cell: { row: number, column: number, value: string | null } | null]
}>()

const ROW_HEIGHT = 28
const HEADER_HEIGHT = 58
const GUTTER = 64
const BLOCK = 200
const MAX_CACHED_BLOCKS = 40

const scroller = ref<HTMLDivElement>()
const totalRows = computed(() => props.columns[0]?.rowCount ?? 0)

// Column widths, by position; text gets more room than numbers.
const widths = reactive(new Map<number, number>())
function width(column: ColumnProfileResponse) {
  return widths.get(column.position) ?? (isRightAligned(column.dataType) ? 120 : 170)
}

const rowVirtualizer = useVirtualizer(computed(() => ({
  count: totalRows.value,
  getScrollElement: () => scroller.value ?? null,
  estimateSize: () => ROW_HEIGHT,
  paddingStart: HEADER_HEIGHT,
  overscan: 12,
})))

const columnVirtualizer = useVirtualizer(computed(() => ({
  horizontal: true,
  count: props.columns.length,
  getScrollElement: () => scroller.value ?? null,
  estimateSize: (index: number) => width(props.columns[index]!),
  paddingStart: GUTTER,
  overscan: 4,
})))

const virtualRows = computed(() => rowVirtualizer.value.getVirtualItems())
const virtualColumns = computed(() => columnVirtualizer.value.getVirtualItems())
const totalWidth = computed(() => columnVirtualizer.value.getTotalSize())
const totalHeight = computed(() => rowVirtualizer.value.getTotalSize())

// Row blocks: fetched once per version, a bounded number kept.
const blocks = shallowReactive(new Map<number, (string | null)[][]>())
const loading = new Set<number>()
const failed = ref<string>()
let generation = 0

function row(index: number): (string | null)[] | undefined {
  return blocks.get(Math.floor(index / BLOCK))?.[index % BLOCK]
}

async function load(block: number) {
  if (blocks.has(block) || loading.has(block))
    return
  loading.add(block)
  const started = generation
  try {
    const page = await getRows(props.datasetId, props.version, block * BLOCK, BLOCK)
    if (started !== generation)
      return
    blocks.set(block, page.rows)
    failed.value = undefined
    if (blocks.size > MAX_CACHED_BLOCKS) {
      // Forget the block farthest from this one.
      const farthest = [...blocks.keys()].sort((a, b) => Math.abs(b - block) - Math.abs(a - block))[0]!
      blocks.delete(farthest)
    }
  }
  catch (e) {
    if (started === generation)
      failed.value = (e as Error).message
  }
  finally {
    loading.delete(block)
  }
}

watch(virtualRows, (items) => {
  if (!items.length)
    return
  const first = Math.floor(items[0]!.index / BLOCK)
  const last = Math.floor(items[items.length - 1]!.index / BLOCK)
  for (let block = first; block <= last; block++)
    void load(block)
}, { immediate: true })

/** Drops every fetched row, e.g. after a new version was made. */
function reload() {
  generation++
  blocks.clear()
  loading.clear()
  const items = virtualRows.value
  if (items.length) {
    for (let block = Math.floor(items[0]!.index / BLOCK); block <= Math.floor(items[items.length - 1]!.index / BLOCK); block++)
      void load(block)
  }
}

watch(() => [props.datasetId, props.version], () => {
  reload()
  selected.value = null
  emit("selectCell", null)
})

watch(() => props.columns.map(column => `${column.position}:${column.name}`).join("|"), async () => {
  await nextTick()
  columnVirtualizer.value.measure()
})

defineExpose({ reload })

// Selection: one cell, moved with clicks and the arrow keys.
const selected = ref<{ row: number, column: number } | null>(null)

function select(rowIndex: number, columnIndex: number) {
  const column = props.columns[columnIndex]
  if (!column)
    return
  selected.value = { row: rowIndex, column: columnIndex }
  emit("selectCell", { row: rowIndex, column: columnIndex, value: row(rowIndex)?.[columnIndex] ?? null })
  emit("selectColumn", column.position)
}

function onKeydown(event: KeyboardEvent) {
  const moves: Record<string, [number, number]> = {
    ArrowUp: [-1, 0],
    ArrowDown: [1, 0],
    ArrowLeft: [0, -1],
    ArrowRight: [0, 1],
    PageUp: [-20, 0],
    PageDown: [20, 0],
  }
  const move = moves[event.key]
  if (!move || !totalRows.value || !props.columns.length)
    return
  event.preventDefault()
  const current = selected.value ?? { row: 0, column: 0 }
  const rowIndex = Math.min(totalRows.value - 1, Math.max(0, current.row + move[0]))
  const columnIndex = Math.min(props.columns.length - 1, Math.max(0, current.column + move[1]))
  select(rowIndex, columnIndex)
  rowVirtualizer.value.scrollToIndex(rowIndex, { align: "auto" })
  columnVirtualizer.value.scrollToIndex(columnIndex, { align: "auto" })
}

// The selected cell's value arrives later when its block was not loaded yet.
watch(() => selected.value && row(selected.value.row)?.[selected.value.column], (value) => {
  if (selected.value && value !== undefined)
    emit("selectCell", { ...selected.value, value })
})

// Resizing: drag a header's right edge.
function startResize(event: PointerEvent, column: ColumnProfileResponse) {
  event.preventDefault()
  event.stopPropagation()
  const startX = event.clientX
  const startWidth = width(column)
  const onMove = (move: PointerEvent) => {
    widths.set(column.position, Math.min(800, Math.max(60, startWidth + move.clientX - startX)))
    columnVirtualizer.value.measure()
  }
  const onUp = () => {
    window.removeEventListener("pointermove", onMove)
    window.removeEventListener("pointerup", onUp)
  }
  window.addEventListener("pointermove", onMove)
  window.addEventListener("pointerup", onUp)
}

function blankTitle(value: string) {
  return value.length === 0 ? "Empty text" : `Blank: ${value.length} whitespace ${value.length === 1 ? "character" : "characters"}`
}

function share(part: number, whole: number) {
  return whole === 0 ? 0 : (part / whole) * 100
}
</script>

<template>
  <div class="relative flex min-h-0 min-w-0 flex-1 flex-col">
    <div
      ref="scroller"
      class="bg-background relative min-h-0 flex-1 overflow-auto outline-none focus-visible:ring-2 focus-visible:ring-ring/40 focus-visible:ring-inset"
      tabindex="0"
      role="grid"
      :aria-rowcount="totalRows"
      :aria-colcount="columns.length"
      @keydown="onKeydown"
    >
      <div class="relative" :style="{ width: `${totalWidth}px`, height: `${totalHeight}px` }">
        <!-- Header: sticks to the top; its corner also sticks to the left. -->
        <div class="bg-muted/80 sticky top-0 z-20 border-b backdrop-blur" :style="{ height: `${HEADER_HEIGHT}px`, width: `${totalWidth}px` }">
          <div class="bg-muted sticky left-0 z-30 h-full border-r" :style="{ width: `${GUTTER}px` }" />
          <div
            v-for="item in virtualColumns"
            :key="columns[item.index]!.position"
            class="group absolute top-0 flex h-full cursor-pointer flex-col justify-center gap-0.5 border-r px-2 select-none"
            :class="selectedColumn === columns[item.index]!.position ? 'bg-primary/10' : 'hover:bg-muted'"
            :style="{ left: `${item.start}px`, width: `${item.size}px` }"
            role="columnheader"
            :title="`${columns[item.index]!.name} (${columns[item.index]!.dataType})`"
            @click="emit('selectColumn', columns[item.index]!.position)"
          >
            <div class="flex items-center justify-between gap-2">
              <span class="text-muted-foreground font-mono text-[10px]">{{ columnLetter(item.index) }}</span>
              <span class="text-muted-foreground truncate font-mono text-[10px]">{{ columns[item.index]!.dataType }}</span>
            </div>
            <span class="truncate text-sm font-medium">{{ columns[item.index]!.name }}</span>
            <!-- How much of the column is empty: nulls, then blanks. -->
            <div class="bg-background flex h-1 overflow-hidden rounded-full" :title="`${columns[item.index]!.nullCount} null, ${columns[item.index]!.blankCount} blank`">
              <div class="bg-muted-foreground/50 h-full" :style="{ width: `${share(columns[item.index]!.nullCount, columns[item.index]!.rowCount)}%` }" />
              <div class="h-full bg-amber-400" :style="{ width: `${share(columns[item.index]!.blankCount, columns[item.index]!.rowCount)}%` }" />
            </div>
            <div
              class="absolute top-0 right-0 h-full w-1.5 cursor-col-resize opacity-0 group-hover:opacity-100 hover:bg-primary/30"
              @pointerdown="startResize($event, columns[item.index]!)"
              @click.stop
            />
          </div>
        </div>

        <!-- Rows -->
        <div
          v-for="vrow in virtualRows"
          :key="vrow.index"
          class="absolute left-0 flex"
          :style="{ top: `${vrow.start}px`, height: `${ROW_HEIGHT}px`, width: `${totalWidth}px` }"
          role="row"
        >
          <div
            class="bg-muted text-muted-foreground sticky left-0 z-10 flex h-full items-center justify-end border-r border-b pr-2 font-mono text-[11px] tabular-nums"
            :class="selected?.row === vrow.index ? 'text-foreground font-semibold' : ''"
            :style="{ width: `${GUTTER}px` }"
          >
            {{ vrow.index + 1 }}
          </div>
          <template v-if="row(vrow.index)">
            <div
              v-for="item in virtualColumns"
              :key="columns[item.index]!.position"
              class="absolute top-0 flex h-full items-center overflow-hidden border-r border-b px-2 text-[13px] whitespace-pre"
              :class="[
                isRightAligned(columns[item.index]!.dataType) ? 'justify-end font-mono text-xs tabular-nums' : '',
                highlight?.(columns[item.index]!.position, row(vrow.index)![item.index] ?? null) ? 'bg-amber-100 dark:bg-amber-500/25' : selectedColumn === columns[item.index]!.position ? 'bg-primary/[0.04]' : '',
                selected?.row === vrow.index && selected?.column === item.index ? 'ring-primary z-[5] ring-2 ring-inset' : '',
              ]"
              :style="{ left: `${item.start}px`, width: `${item.size}px` }"
              role="gridcell"
              @click="select(vrow.index, item.index)"
            >
              <span v-if="row(vrow.index)![item.index] === null" class="text-muted-foreground/70 text-xs italic">null</span>
              <!-- Only whitespace (or nothing): labeled like null, so it is not mistaken for a value. -->
              <span
                v-else-if="row(vrow.index)![item.index]!.trim() === ''"
                class="text-xs text-amber-600/80 italic dark:text-amber-400/80"
                :title="blankTitle(row(vrow.index)![item.index]!)"
              >blank</span>
              <span v-else class="truncate">{{ visible(row(vrow.index)![item.index]!) }}</span>
            </div>
          </template>
          <div v-else class="absolute top-0 flex h-full items-center border-b px-2" :style="{ left: `${GUTTER}px`, width: `${totalWidth - GUTTER}px` }">
            <div class="bg-muted h-2.5 w-full max-w-md animate-pulse rounded" />
          </div>
        </div>
      </div>
    </div>
    <p v-if="failed" class="bg-destructive/10 text-destructive absolute right-3 bottom-3 rounded px-3 py-1.5 text-xs">
      Could not load rows: {{ failed }}
    </p>
  </div>
</template>
