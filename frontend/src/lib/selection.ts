// The grid's selection: rectangles of cells, whole rows and whole columns, plus "every cell with this value" parts.
import type { ActionPart } from "@/api/action"

/** Both ends included. */
export interface Span {
  from: number
  to: number
}

/**
 * A rectangle of the grid in row numbers and column indexes (the column's place in the grid). Without rows it is whole
 * columns, without columns whole rows.
 */
export interface GridRange {
  rows: Span | null
  columns: Span | null
}

export interface Cell {
  row: number
  column: number
}

export interface GridSelection {
  ranges: GridRange[]
  /** Where the last range started: the cell the cell bar and the column panel show. */
  anchor: Cell | null
  /** The other end of the last range, moved by shift-click and shift+arrows. */
  head: Cell | null
  /** "Every cell with this value" parts, picked from a cell's menu or a column's values. */
  values: ActionPart.Matching[]
}

export const emptySelection = (): GridSelection => ({ ranges: [], anchor: null, head: null, values: [] })

const span = (a: number, b: number): Span => ({ from: Math.min(a, b), to: Math.max(a, b) })

const inSpan = (s: Span | null, n: number) => s === null || (n >= s.from && n <= s.to)

export function contains(range: GridRange, row: number, column: number) {
  return inSpan(range.rows, row) && inSpan(range.columns, column)
}

export function isSelected(selection: GridSelection, row: number, column: number) {
  return selection.ranges.some(range => contains(range, row, column))
}

export function hasSelection(selection: GridSelection) {
  return selection.ranges.length > 0 || selection.values.length > 0
}

/** One cell, or (with `extend`) the rectangle from the anchor to it; with `add` a new rectangle next to the others. */
export function selectCell(selection: GridSelection, cell: Cell, mode: "set" | "extend" | "add" = "set"): GridSelection {
  if (mode === "extend" && selection.anchor) {
    const anchor = selection.anchor
    const last: GridRange = { rows: span(anchor.row, cell.row), columns: span(anchor.column, cell.column) }
    return { ...selection, ranges: [...selection.ranges.slice(0, -1), last], head: cell }
  }
  const range: GridRange = { rows: span(cell.row, cell.row), columns: span(cell.column, cell.column) }
  return {
    ranges: mode === "add" ? [...selection.ranges, range] : [range],
    anchor: cell,
    head: cell,
    values: mode === "add" ? selection.values : [],
  }
}

/** Whole rows: one, the span from the anchor's row (`extend`), or another one (`add`). */
export function selectRow(selection: GridSelection, row: number, mode: "set" | "extend" | "add" = "set"): GridSelection {
  const column = selection.anchor?.column ?? 0
  if (mode === "extend" && selection.anchor) {
    const last: GridRange = { rows: span(selection.anchor.row, row), columns: null }
    return { ...selection, ranges: [...selection.ranges.slice(0, -1), last], head: { row, column } }
  }
  const range: GridRange = { rows: span(row, row), columns: null }
  return {
    ranges: mode === "add" ? [...selection.ranges, range] : [range],
    anchor: { row, column },
    head: { row, column },
    values: mode === "add" ? selection.values : [],
  }
}

/** Whole columns: one, the span from the anchor's column (`extend`), or another one (`add`). */
export function selectColumn(selection: GridSelection, column: number, mode: "set" | "extend" | "add" = "set"): GridSelection {
  const row = selection.anchor?.row ?? 0
  if (mode === "extend" && selection.anchor) {
    const last: GridRange = { rows: null, columns: span(selection.anchor.column, column) }
    return { ...selection, ranges: [...selection.ranges.slice(0, -1), last], head: { row, column } }
  }
  const range: GridRange = { rows: null, columns: span(column, column) }
  return {
    ranges: mode === "add" ? [...selection.ranges, range] : [range],
    anchor: { row, column },
    head: { row, column },
    values: mode === "add" ? selection.values : [],
  }
}

/** Adds (or with `replace`, sets) an "every cell with this value" part; one per column, values merged. */
export function addValues(selection: GridSelection, part: ActionPart.Matching, replace: boolean): GridSelection {
  if (replace)
    return { ranges: [], anchor: selection.anchor, head: selection.head, values: [part] }
  const values = [...selection.values]
  const same = values.findIndex(existing => existing.position === part.position)
  if (same < 0) {
    values.push(part)
  }
  else {
    const existing = values[same]!
    values[same] = {
      ...existing,
      values: [...new Set([...existing.values, ...part.values])],
      blanks: existing.blanks || part.blanks,
    }
  }
  return { ...selection, values }
}

export function removeRange(selection: GridSelection, index: number): GridSelection {
  return { ...selection, ranges: selection.ranges.filter((_, i) => i !== index) }
}

export function removeValues(selection: GridSelection, index: number): GridSelection {
  return { ...selection, values: selection.values.filter((_, i) => i !== index) }
}

/** The grid's columns, by index: their position and name. */
export type GridColumns = readonly { position: number, name: string }[]

/** A range as an action's part, on `version` (whose row numbers the rows are). */
export function rangePart(range: GridRange, columns: GridColumns, version: number): ActionPart.Range {
  const refs = range.columns
    ? columns.slice(range.columns.from, range.columns.to + 1).map(column => ({ position: column.position, name: column.name }))
    : null
  return {
    kind: "RANGE",
    version: range.rows ? version : null,
    rows: range.rows ? { from: range.rows.from, to: range.rows.to } : null,
    columns: refs,
  }
}

/** The whole selection as an action's input. */
export function selectionParts(selection: GridSelection, columns: GridColumns, version: number): ActionPart[] {
  return [...selection.ranges.map(range => rangePart(range, columns, version)), ...selection.values]
}

/** How many cells the rectangles cover, counted twice where they overlap; values parts are not counted. */
export function rangeCells(selection: GridSelection, rowCount: number, columnCount: number) {
  return selection.ranges.reduce((sum, range) => {
    const rows = range.rows ? range.rows.to - range.rows.from + 1 : rowCount
    const columns = range.columns ? range.columns.to - range.columns.from + 1 : columnCount
    return sum + rows * columns
  }, 0)
}
