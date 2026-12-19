<script setup lang="ts">
import type { ColumnProfileResponse } from "@/api/version"
import type { CellHighlight } from "@/lib/cells"
import type { Cell, GridSelection } from "@/lib/selection"
import { useVirtualizer } from "@tanstack/vue-virtual"
import { useResizeObserver } from "@vueuse/core"
import { computed, nextTick, onBeforeUnmount, reactive, ref, shallowReactive, watch } from "vue"
import { getRows } from "@/api/version"
import { Button } from "@/components/ui/button"
import { ContextMenu, ContextMenuContent, ContextMenuTrigger } from "@/components/ui/context-menu"
import { columnLetter, isRightAligned, visible } from "@/lib/cells"
import { contains, emptySelection, isSelected, selectCell, selectColumn, selectRow } from "@/lib/selection"

/**
 * A spreadsheet-like view of one version of a dataset. Rows and columns are virtualized, so only what is on screen is
 * rendered; rows are fetched from the API in blocks as the user scrolls. Columns use TanStack's virtualizer; rows, all
 * the same height, are placed here, because a big table is taller than a browser lets an element be (see MAX_HEIGHT).
 *
 * Selecting works like a spreadsheet: click a cell, drag (the grid scrolls at its edges) or shift-click for a rectangle, ctrl/cmd-click for another
 * one; click row numbers for whole rows and headers for whole columns (with shift and ctrl the same way). Right-click a
 * cell for its menu (the `cell-menu` slot), a column header for the column's (the `column-menu` slot); either selects
 * what was clicked when it is not selected yet.
 */
const props = defineProps<{
  datasetId: string
  version: number
  /** The version's columns, with their stats for the header. */
  columns: ColumnProfileResponse[]
  /** Marks cells, e.g. those with values picked in a scan. */
  highlight?: CellHighlight
}>()

const selection = defineModel<GridSelection>("selection", { required: true })

const emit = defineEmits<{
  /** The anchor cell and its value, for the cell bar; null without one. */
  focusCell: [cell: { row: number, column: number, value: string | null } | null]
  /** Delete or Backspace on a selection. */
  erase: []
  /** A character typed on a selection. */
  type: [text: string]
}>()

defineSlots<{
  "cell-menu": (props: { cell: Cell, value: string | null | undefined, column: ColumnProfileResponse }) => unknown
  "column-menu": (props: { column: ColumnProfileResponse }) => unknown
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

/**
 * Browsers cap how tall an element can be (Firefox about 17.9 million px, Chrome about 33.5 million): 1.5 million rows of
 * 28 px are 42 million. Past the cap the table would be cut short and the scrollbar would keep shrinking as rows are
 * placed below it. So the table is at most this tall on the page, and a taller one scrolls scaled: one scrolled pixel
 * moves `scale` pixels of the full table. The wheel and the keyboard still move by the full table's pixels, the wheel
 * gliding there like the browser's own smooth scrolling.
 */
const MAX_HEIGHT = 8_000_000
/** Rows rendered above and below the visible ones, so fast scrolling shows no gaps. */
const ROW_OVERSCAN = 12

const viewportHeight = ref(0)
useResizeObserver(scroller, () => {
  viewportHeight.value = scroller.value?.clientHeight ?? 0
})

/** The table's full height, header included, as if every row were on the page. */
const totalHeight = computed(() => HEADER_HEIGHT + totalRows.value * ROW_HEIGHT)
/** Its height on the page. */
const pageHeight = computed(() => Math.min(totalHeight.value, MAX_HEIGHT))
/** Full-table pixels per scrolled pixel; 1 unless the table is taller than MAX_HEIGHT. */
const scale = computed(() => {
  const room = pageHeight.value - viewportHeight.value
  return room > 0 ? Math.max(1, (totalHeight.value - viewportHeight.value) / room) : 1
})
/** How far down the table is scrolled, in full-table pixels. */
const top = ref(0)
/** The scroller's scrollTop (page pixels). */
const scrollTop = ref(0)
/** The scrollTop the grid set itself, until the user scrolls elsewhere (with the scrollbar, say). */
let written: number | null = null

function onScroll() {
  const element = scroller.value
  if (!element)
    return
  scrollTop.value = element.scrollTop
  if (written !== null && Math.abs(element.scrollTop - written) < 1)
    return
  // The user scrolled some other way (the scrollbar, a key): that wins over a glide.
  stopGliding()
  written = null
  top.value = element.scrollTop * scale.value
}

/** Scrolls the table to `next` full-table pixels down. */
function scrollToTop(next: number) {
  const element = scroller.value
  if (!element)
    return
  top.value = Math.min(Math.max(0, totalHeight.value - viewportHeight.value), Math.max(0, next))
  element.scrollTop = top.value / scale.value
  // What the browser made of it (rounded to its pixels).
  written = element.scrollTop
  scrollTop.value = element.scrollTop
}

/**
 * A wheel glide: from where it started to where it is heading (full-table pixels), over GLIDE_MS from `startedAt`.
 * Timed, not stepped per frame, so it takes as long on a 144 Hz screen as on a 60 Hz one.
 */
let glideFrom = 0
let glideTarget: number | null = null
let glideStartedAt = 0
let glideFrame: number | undefined
/** About as long as the browser's own smooth wheel scrolling. */
const GLIDE_MS = 250
const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)")
/** Fast at first, slowing down at the end. */
const easeOut = (t: number) => 1 - (1 - t) ** 3

function stopGliding() {
  glideTarget = null
  if (glideFrame !== undefined)
    cancelAnimationFrame(glideFrame)
  glideFrame = undefined
}

function glide(now: number) {
  glideFrame = undefined
  if (glideTarget === null)
    return
  const t = Math.min(1, Math.max(0, (now - glideStartedAt) / GLIDE_MS))
  scrollToTop(glideFrom + (glideTarget - glideFrom) * easeOut(t))
  if (t < 1)
    glideFrame = requestAnimationFrame(glide)
  else
    glideTarget = null
}

/**
 * A scaled table scrolls by the wheel's own distance, not that distance times `scale`, and glides there. Ticks that
 * come while gliding add to where it is heading, so a fast spin keeps going smoothly.
 */
function onWheel(event: WheelEvent) {
  if (scale.value === 1 || !event.deltaY || event.ctrlKey || event.shiftKey)
    return
  event.preventDefault()
  const unit = event.deltaMode === WheelEvent.DOM_DELTA_LINE ? ROW_HEIGHT : event.deltaMode === WheelEvent.DOM_DELTA_PAGE ? viewportHeight.value : 1
  if (event.deltaX)
    scroller.value!.scrollLeft += event.deltaX * unit
  const max = Math.max(0, totalHeight.value - viewportHeight.value)
  const target = Math.min(max, Math.max(0, (glideTarget ?? top.value) + event.deltaY * unit))
  if (reducedMotion.matches) {
    scrollToTop(target)
    return
  }
  // A tick while gliding starts a new glide from here to the further target, so a fast spin keeps moving.
  glideFrom = top.value
  glideTarget = target
  glideStartedAt = performance.now()
  if (glideFrame === undefined)
    glideFrame = requestAnimationFrame(glide)
}
onBeforeUnmount(stopGliding)

/** Scrolls as little as needed to show the row below the header. */
function showRow(index: number) {
  stopGliding()
  const start = index * ROW_HEIGHT
  if (start < top.value)
    scrollToTop(start)
  else if (HEADER_HEIGHT + start + ROW_HEIGHT > top.value + viewportHeight.value)
    scrollToTop(HEADER_HEIGHT + start + ROW_HEIGHT - viewportHeight.value)
}

// Fewer rows (another version) can leave the table scrolled past its end.
watch(totalHeight, () => scrollToTop(top.value))

/** The rows to render, each with its top on the page. */
const virtualRows = computed(() => {
  const count = totalRows.value
  if (!count || !viewportHeight.value)
    return []
  const first = Math.max(0, Math.floor((top.value - HEADER_HEIGHT) / ROW_HEIGHT) - ROW_OVERSCAN)
  const last = Math.min(count - 1, Math.floor((top.value + viewportHeight.value - HEADER_HEIGHT) / ROW_HEIGHT) + ROW_OVERSCAN)
  const shift = scrollTop.value - top.value
  const rows: { index: number, start: number }[] = []
  for (let index = first; index <= last; index++)
    rows.push({ index, start: HEADER_HEIGHT + index * ROW_HEIGHT + shift })
  return rows
})

const columnVirtualizer = useVirtualizer(computed(() => ({
  horizontal: true,
  count: props.columns.length,
  getScrollElement: () => scroller.value ?? null,
  estimateSize: (index: number) => width(props.columns[index]!),
  paddingStart: GUTTER,
  overscan: 4,
})))

const virtualColumns = computed(() => columnVirtualizer.value.getVirtualItems())
const totalWidth = computed(() => columnVirtualizer.value.getTotalSize())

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

/** The blocks holding the rows on screen. */
function visibleBlocks(): number[] {
  const items = virtualRows.value
  if (!items.length)
    return []
  const first = Math.floor(items[0]!.index / BLOCK)
  const last = Math.floor(items[items.length - 1]!.index / BLOCK)
  return Array.from({ length: last - first + 1 }, (_, i) => first + i)
}

function loadVisible() {
  clearTimeout(loadTimer)
  for (const block of visibleBlocks())
    void load(block)
}

/**
 * Rows are fetched once the view has held still this long, so scrolling past blocks does not request each of them.
 * An empty grid (first view, another version) fetches at once.
 */
const LOAD_DELAY_MS = 250
let loadTimer: ReturnType<typeof setTimeout> | undefined

watch(virtualRows, () => {
  const missing = visibleBlocks().filter(block => !blocks.has(block) && !loading.has(block))
  clearTimeout(loadTimer)
  if (!missing.length)
    return
  if (!blocks.size && !loading.size)
    loadVisible()
  else
    loadTimer = setTimeout(loadVisible, LOAD_DELAY_MS)
}, { immediate: true })
onBeforeUnmount(() => clearTimeout(loadTimer))

/** Drops every fetched row, e.g. after a new version was made. */
function reload() {
  generation++
  blocks.clear()
  loading.clear()
  loadVisible()
}

watch(() => [props.datasetId, props.version], reload)

watch(() => props.columns.map(column => `${column.position}:${column.name}`).join("|"), async () => {
  await nextTick()
  columnVirtualizer.value.measure()
})

defineExpose({ reload })

// Selection.
type Mode = "set" | "extend" | "add"
const mode = (event: MouseEvent | KeyboardEvent): Mode => event.shiftKey ? "extend" : event.metaKey || event.ctrlKey ? "add" : "set"

/** What a drag extends: cells, rows (from the row numbers) or nothing. */
let dragging: "cells" | "rows" | null = null
/** Where the pointer is during a drag, in viewport coordinates. */
let pointer: { x: number, y: number } | null = null
let scrollFrame: number | undefined

/** How close to an edge (px) the pointer starts scrolling, and the fastest it scrolls (px per frame). */
const EDGE = 40
const MAX_SPEED = 48

/** The grid's visible cell area in viewport coordinates: below the header, right of the row numbers, without scrollbars. */
function cellArea() {
  const element = scroller.value!
  const rect = element.getBoundingClientRect()
  const left = rect.left + element.clientLeft
  const top = rect.top + element.clientTop
  return { left: left + GUTTER, top: top + HEADER_HEIGHT, right: left + element.clientWidth, bottom: top + element.clientHeight, x0: left, y0: top }
}

/** The cell under a point, clamped to the grid, so a pointer past an edge means the cell at that edge. */
function cellAt(x: number, y: number) {
  const element = scroller.value!
  const area = cellArea()
  const clampedX = Math.min(Math.max(x, area.left), area.right - 1)
  const clampedY = Math.min(Math.max(y, area.top), area.bottom - 1)
  const rowIndex = Math.floor((clampedY - area.y0 + top.value - HEADER_HEIGHT) / ROW_HEIGHT)
  const offset = clampedX - area.x0 + element.scrollLeft
  const item = columnVirtualizer.value.getVirtualItemForOffset(offset)
  return {
    row: Math.min(Math.max(rowIndex, 0), totalRows.value - 1),
    column: Math.min(Math.max(item?.index ?? props.columns.length - 1, 0), props.columns.length - 1),
  }
}

/** Extends the dragged selection to the cell (or row) under the pointer. */
function extendToPointer() {
  if (!dragging || !pointer || !scroller.value || !totalRows.value || !props.columns.length)
    return
  const cell = cellAt(pointer.x, pointer.y)
  const head = selection.value.head
  if (dragging === "rows") {
    if (head?.row !== cell.row)
      selection.value = selectRow(selection.value, cell.row, "extend")
  }
  else if (head?.row !== cell.row || head?.column !== cell.column) {
    selection.value = selectCell(selection.value, cell, "extend")
  }
}

/** Scroll speed for a pointer `distance` px into (or past) an edge zone: faster the farther out it is. */
const speed = (distance: number) => Math.min(MAX_SPEED, Math.max(2, distance * 0.4))

/** While the pointer is near or past an edge, scrolls a step each frame and extends the selection with it. */
function autoScroll() {
  scrollFrame = undefined
  const element = scroller.value
  if (!dragging || !pointer || !element)
    return
  const area = cellArea()
  let dx = 0
  let dy = 0
  if (pointer.y < area.top + EDGE)
    dy = -speed(area.top + EDGE - pointer.y)
  else if (pointer.y > area.bottom - EDGE)
    dy = speed(pointer.y - (area.bottom - EDGE))
  if (dragging === "cells") {
    if (pointer.x < area.left + EDGE)
      dx = -speed(area.left + EDGE - pointer.x)
    else if (pointer.x > area.right - EDGE)
      dx = speed(pointer.x - (area.right - EDGE))
  }
  const before = [element.scrollLeft, top.value]
  if (dx)
    element.scrollLeft += dx
  if (dy) {
    stopGliding()
    scrollToTop(top.value + dy)
  }
  if (element.scrollLeft !== before[0] || top.value !== before[1]) {
    extendToPointer()
    scrollFrame = requestAnimationFrame(autoScroll)
  }
}

function onDragMove(event: MouseEvent) {
  if (!dragging)
    return
  pointer = { x: event.clientX, y: event.clientY }
  extendToPointer()
  if (scrollFrame === undefined)
    scrollFrame = requestAnimationFrame(autoScroll)
}

function stopDragging() {
  dragging = null
  pointer = null
  if (scrollFrame !== undefined)
    cancelAnimationFrame(scrollFrame)
  scrollFrame = undefined
}
window.addEventListener("mousemove", onDragMove)
window.addEventListener("mouseup", stopDragging)
onBeforeUnmount(() => {
  stopDragging()
  window.removeEventListener("mousemove", onDragMove)
  window.removeEventListener("mouseup", stopDragging)
})

function cellDown(event: MouseEvent, rowIndex: number, columnIndex: number) {
  if (event.button !== 0)
    return
  event.preventDefault()
  scroller.value?.focus({ preventScroll: true })
  selection.value = selectCell(selection.value, { row: rowIndex, column: columnIndex }, mode(event))
  dragging = "cells"
}

function rowDown(event: MouseEvent, rowIndex: number) {
  if (event.button !== 0)
    return
  event.preventDefault()
  scroller.value?.focus({ preventScroll: true })
  selection.value = selectRow(selection.value, rowIndex, mode(event))
  dragging = "rows"
}

function columnClick(event: MouseEvent, columnIndex: number) {
  scroller.value?.focus({ preventScroll: true })
  selection.value = selectColumn(selection.value, columnIndex, mode(event))
}

function selectAll() {
  if (!props.columns.length)
    return
  selection.value = { ...emptySelection(), ranges: [{ rows: null, columns: { from: 0, to: props.columns.length - 1 } }], anchor: { row: 0, column: 0 }, head: { row: 0, column: 0 } }
}

/**
 * What the context menu was opened on: a cell, or a column header (row null). Cleared at the start of every right-click
 * (capture phase), so the menu never shows a cell from an earlier one, and does not open on anything else.
 */
const menuCell = ref<{ row: number | null, column: number } | null>(null)
const menuOpen = ref(false)
watch(menuOpen, (open) => {
  if (open && !menuCell.value)
    menuOpen.value = false
})

function cellMenu(rowIndex: number, columnIndex: number) {
  menuCell.value = { row: rowIndex, column: columnIndex }
  if (!isSelected(selection.value, rowIndex, columnIndex))
    selection.value = selectCell(selection.value, { row: rowIndex, column: columnIndex }, "set")
}

function columnMenu(columnIndex: number) {
  menuCell.value = { row: null, column: columnIndex }
  if (!wholeColumn(columnIndex))
    selection.value = selectColumn(selection.value, columnIndex, "set")
}

function onKeydown(event: KeyboardEvent) {
  if (!totalRows.value || !props.columns.length)
    return
  const command = event.metaKey || event.ctrlKey
  if (command && event.key.toLowerCase() === "a") {
    event.preventDefault()
    selectAll()
    return
  }
  if (event.key === "Escape") {
    selection.value = { ...emptySelection(), anchor: selection.value.anchor, head: selection.value.anchor }
    return
  }
  const hasCells = selection.value.ranges.length > 0 || selection.value.values.length > 0
  if ((event.key === "Delete" || event.key === "Backspace") && hasCells) {
    event.preventDefault()
    emit("erase")
    return
  }
  if (event.key.length === 1 && !command && !event.altKey && hasCells && event.key !== " ") {
    event.preventDefault()
    emit("type", event.key)
    return
  }
  const moves: Record<string, [number, number]> = {
    ArrowUp: [-1, 0],
    ArrowDown: [1, 0],
    ArrowLeft: [0, -1],
    ArrowRight: [0, 1],
    PageUp: [-20, 0],
    PageDown: [20, 0],
  }
  const move = moves[event.key]
  if (!move)
    return
  event.preventDefault()
  const from = (event.shiftKey ? selection.value.head : selection.value.anchor) ?? { row: 0, column: 0 }
  const to = {
    row: Math.min(totalRows.value - 1, Math.max(0, from.row + move[0])),
    column: Math.min(props.columns.length - 1, Math.max(0, from.column + move[1])),
  }
  selection.value = selectCell(selection.value, to, event.shiftKey ? "extend" : "set")
  showRow(to.row)
  columnVirtualizer.value.scrollToIndex(to.column, { align: "auto" })
}

// The anchor cell's value, for the cell bar; it arrives later when its block was not loaded yet.
watch(() => {
  const anchor = selection.value.anchor
  return anchor ? [anchor.row, anchor.column, row(anchor.row)?.[anchor.column]] as const : null
}, (current) => {
  if (!current)
    emit("focusCell", null)
  else if (current[2] !== undefined)
    emit("focusCell", { row: current[0], column: current[1], value: current[2] })
}, { immediate: true })

const isAnchor = (rowIndex: number, columnIndex: number) =>
  selection.value.anchor?.row === rowIndex && selection.value.anchor?.column === columnIndex

/** Rows and columns with a selected cell, for the row numbers and headers. */
const rowSelected = (rowIndex: number) => selection.value.ranges.some(range => range.rows === null || (rowIndex >= range.rows.from && rowIndex <= range.rows.to))
const columnSelected = (columnIndex: number) => selection.value.ranges.some(range => range.columns === null || (columnIndex >= range.columns.from && columnIndex <= range.columns.to))
const wholeColumn = (columnIndex: number) => selection.value.ranges.some(range => range.rows === null && contains(range, 0, columnIndex))

function cellClass(rowIndex: number, columnIndex: number, value: string | null) {
  const column = props.columns[columnIndex]!
  return [
    isRightAligned(column.dataType) ? "justify-end font-mono text-xs tabular-nums" : "",
    isSelected(selection.value, rowIndex, columnIndex)
      ? "bg-primary/15"
      : props.highlight?.(column.position, value) ? "bg-amber-100 dark:bg-amber-500/25" : "",
    isAnchor(rowIndex, columnIndex) ? "ring-primary z-[5] ring-2 ring-inset" : "",
  ]
}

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
    <ContextMenu v-model:open="menuOpen">
      <ContextMenuTrigger as-child>
        <div
          ref="scroller"
          class="bg-background relative min-h-0 flex-1 overflow-auto outline-none select-none focus-visible:ring-2 focus-visible:ring-ring/40 focus-visible:ring-inset"
          tabindex="0"
          role="grid"
          aria-multiselectable="true"
          :aria-rowcount="totalRows"
          :aria-colcount="columns.length"
          @keydown="onKeydown"
          @scroll="onScroll"
          @wheel="onWheel"
          @contextmenu.capture="menuCell = null"
        >
          <div class="relative" :style="{ width: `${totalWidth}px`, height: `${pageHeight}px` }">
            <!-- Header: sticks to the top; its corner also sticks to the left and selects every column. -->
            <div class="bg-muted/80 sticky top-0 z-20 border-b backdrop-blur" :style="{ height: `${HEADER_HEIGHT}px`, width: `${totalWidth}px` }">
              <Button
                type="button"
                variant="ghost"
                class="bg-muted hover:bg-muted-foreground/10 sticky left-0 z-30 h-full rounded-none border-r p-0"
                :style="{ width: `${GUTTER}px` }"
                title="Select every column"
                aria-label="Select every column"
                @click="selectAll"
              />
              <div
                v-for="item in virtualColumns"
                :key="columns[item.index]!.position"
                class="group absolute top-0 flex h-full cursor-pointer flex-col justify-center gap-0.5 border-r px-2"
                :class="wholeColumn(item.index) ? 'bg-primary/20' : columnSelected(item.index) ? 'bg-primary/10' : 'hover:bg-muted'"
                :style="{ left: `${item.start}px`, width: `${item.size}px` }"
                role="columnheader"
                :title="`${columns[item.index]!.name} (${columns[item.index]!.dataType}). Click to select the column; shift or ctrl/cmd for more.`"
                @click="columnClick($event, item.index)"
                @contextmenu="columnMenu(item.index)"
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
                class="text-muted-foreground sticky left-0 z-10 flex h-full cursor-pointer items-center justify-end border-r border-b pr-2 font-mono text-[11px] tabular-nums"
                :class="rowSelected(vrow.index) ? 'bg-primary/20 text-foreground font-semibold' : selection.anchor?.row === vrow.index ? 'bg-muted text-foreground font-semibold' : 'bg-muted hover:bg-muted-foreground/10'"
                :style="{ width: `${GUTTER}px` }"
                title="Click to select the row; drag, shift or ctrl/cmd for more"
                @mousedown="rowDown($event, vrow.index)"
              >
                {{ vrow.index + 1 }}
              </div>
              <template v-if="row(vrow.index)">
                <div
                  v-for="item in virtualColumns"
                  :key="columns[item.index]!.position"
                  class="absolute top-0 flex h-full items-center overflow-hidden border-r border-b px-2 text-[13px] whitespace-pre"
                  :class="cellClass(vrow.index, item.index, row(vrow.index)![item.index] ?? null)"
                  :style="{ left: `${item.start}px`, width: `${item.size}px` }"
                  role="gridcell"
                  :aria-selected="isSelected(selection, vrow.index, item.index)"
                  @mousedown="cellDown($event, vrow.index, item.index)"
                  @contextmenu="cellMenu(vrow.index, item.index)"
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
      </ContextMenuTrigger>
      <!-- No closing animation: its items open other tabs, and the Data tab (kept alive) must not be put away while the
           menu, teleported to the body, is still fading out. -->
      <ContextMenuContent v-if="menuCell && columns[menuCell.column]" class="w-72 data-[state=closed]:animate-none">
        <slot
          v-if="menuCell.row === null"
          name="column-menu"
          :column="columns[menuCell.column]!"
        />
        <slot
          v-else
          name="cell-menu"
          :cell="{ row: menuCell.row, column: menuCell.column }"
          :value="row(menuCell.row)?.[menuCell.column]"
          :column="columns[menuCell.column]!"
        />
      </ContextMenuContent>
    </ContextMenu>
    <p v-if="failed" class="bg-destructive/10 text-destructive absolute right-3 bottom-3 rounded px-3 py-1.5 text-xs">
      Could not load rows: {{ failed }}
    </p>
  </div>
</template>
