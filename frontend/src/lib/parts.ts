// How the parts of a Set value(s) input and its value are named and shown.
import type { ActionPart, ActionNewValue } from "@/api/action"
import type { ScanType } from "@/api/scan"
import type { CellHighlight } from "@/lib/cells"
import { cellReference, columnLetter, comparable, isText } from "@/lib/cells"

/** How each scan type is named in tabs, chips and the history. */
export const SCAN_NAMES: Record<ScanType, string> = { DISGUISED_NULLS: "Disguised nulls" }

/** E.g. `empty (null)`, `blank text`, `"unknown"`. */
export function describeValue(value: ActionNewValue): string {
  switch (value.kind) {
    case "NULL":
      return "empty (null)"
    case "BLANK":
      return "blank text"
    case "TEXT":
      return `"${value.text ?? ""}"`
  }
}

/** The value a cell gets, as the preview shows it after the arrow; null for NULL. */
export function valueAfter(value: ActionNewValue): string | null {
  return value.kind === "NULL" ? null : value.kind === "BLANK" ? "" : value.text ?? ""
}

const rows = (range: ActionPart.Rows) => range.from === range.to ? `Row ${range.from + 1}` : `Rows ${range.from + 1}–${range.to + 1}`

function columnNames(columns: ActionPart.ColumnRef[]) {
  if (columns.length <= 3)
    return columns.map(column => column.name).join(", ")
  return `${columns.slice(0, 2).map(column => column.name).join(", ")} +${columns.length - 2}`
}

/** Whether the columns are next to each other, so a range can be written like `B2:D9`. */
function contiguous(columns: ActionPart.ColumnRef[]) {
  return columns.every((column, index) => index === 0 || column.position === columns[index - 1]!.position + 1)
}

/** A part as a chip shows it, e.g. `country: n/a, -, blank`, `B2:D9`, `Rows 3–7`, `Columns age, name`. */
export function describePart(part: ActionPart): string {
  if (part.kind === "MATCHING") {
    const values = part.values.map(value => value === "" ? "(empty)" : value)
    if (part.blanks)
      values.push("blank")
    const shown = values.length > 4 ? `${values.slice(0, 3).join(", ")} +${values.length - 3}` : values.join(", ")
    return `${part.column}: ${shown}`
  }
  if (!part.rows)
    return `${part.columns!.length === 1 ? "Column" : "Columns"} ${columnNames(part.columns!)}`
  if (!part.columns)
    return rows(part.rows)
  const columns = part.columns
  if (contiguous(columns)) {
    const first = cellReference(columns[0]!.position, part.rows.from)
    const last = cellReference(columns[columns.length - 1]!.position, part.rows.to)
    return first === last ? first : `${first}:${last}`
  }
  return `${rows(part.rows)} of ${columnNames(columns)}`
}

/** A part's longer description, for a tooltip. */
export function explainPart(part: ActionPart): string {
  if (part.kind === "MATCHING") {
    const what = part.values.length
      ? `every cell of ${part.column} that is ${part.values.map(value => `"${value}"`).join(", ")}${part.blanks ? " or blank" : ""}`
      : `every blank cell of ${part.column}`
    const from = part.from.kind === "SCAN" ? "picked from a scan" : part.from.kind === "GRID" ? "picked in the grid" : "typed"
    return `${what} (${from})`
  }
  const columns = part.columns ? part.columns.map(column => `${column.name} (${columnLetter(column.position)})`).join(", ") : "every column"
  return part.rows ? `${rows(part.rows)} of ${columns}, as numbered in version ${part.version}` : `every cell of ${columns}`
}

/** Whether a part can only be used on the version it was made on (scan values, rows). */
export const boundToVersion = (part: ActionPart) =>
  part.kind === "MATCHING" ? part.from.kind === "SCAN" : part.rows !== null

/**
 * The cells that values parts select, for the grid to mark; ranges are not included (the grid marks its own selection).
 *
 * @param dataTypes each column's type, by position
 */
export function valuesHighlight(parts: ActionPart[], dataTypes: Map<number, string>): CellHighlight | undefined {
  const byPosition = new Map<number, { values: Set<string>, blanks: boolean }>()
  for (const part of parts) {
    if (part.kind !== "MATCHING")
      continue
    const entry = byPosition.get(part.position) ?? { values: new Set<string>(), blanks: false }
    part.values.forEach(value => entry.values.add(value))
    entry.blanks ||= part.blanks
    byPosition.set(part.position, entry)
  }
  if (!byPosition.size)
    return undefined
  return (position, value) => {
    const entry = byPosition.get(position)
    const dataType = dataTypes.get(position)
    if (!entry || value === null || !dataType)
      return false
    const text = comparable(value, dataType)
    return entry.values.has(text) || (entry.blanks && isText(dataType) && text === "")
  }
}
