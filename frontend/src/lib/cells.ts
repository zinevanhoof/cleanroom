// Display helpers for the dataset viewer.

/** Spreadsheet column letters: 0 → A, 25 → Z, 26 → AA. */
export function columnLetter(index: number): string {
  let letters = ""
  for (let n = index + 1; n > 0; n = Math.floor((n - 1) / 26))
    letters = String.fromCharCode(65 + ((n - 1) % 26)) + letters
  return letters
}

/** A cell reference such as C12 (rows count from 1). */
export function cellReference(column: number, row: number): string {
  return `${columnLetter(column)}${row + 1}`
}

const NUMERIC = /^(TINYINT|SMALLINT|INTEGER|BIGINT|HUGEINT|UTINYINT|USMALLINT|UINTEGER|UBIGINT|UHUGEINT|FLOAT|DOUBLE|DECIMAL)/
const TEMPORAL = /^(DATE|TIME|TIMESTAMP|INTERVAL)/

/** Numbers and dates are right-aligned in monospace, like a spreadsheet. */
export function isRightAligned(dataType: string): boolean {
  return NUMERIC.test(dataType) || TEMPORAL.test(dataType)
}

export const isText = (dataType: string) => dataType === "VARCHAR"

/** Whether a cell (its column position and value; NULL is null) is one the action under review would change. */
export type CellHighlight = (position: number, value: string | null) => boolean

/** The value as an action compares it: trimmed for text, the string form for other types. */
export function comparable(value: string, dataType: string): string {
  return isText(dataType) ? value.trim() : value
}

const MARKS: Record<string, string> = { " ": "·", "\t": "→", "\n": "↵", "\r": "↵" }

/**
 * Makes whitespace visible. `edges` marks only leading and trailing whitespace (and whitespace-only values), which
 * is what hides in a cell; `all` marks every whitespace character, for shapes and the cell bar.
 */
export function visible(value: string, mode: "edges" | "all" = "edges"): string {
  const mark = (text: string) => text.replace(/[ \t\r\n]/g, c => MARKS[c] ?? c)
  if (mode === "all")
    return mark(value)
  const match = /^(\s*)(.*?)(\s*)$/s.exec(value)
  if (!match)
    return value
  const [, lead = "", middle = "", trail = ""] = match
  return mark(lead) + middle.replace(/[\t\r\n]/g, c => MARKS[c] ?? c) + mark(trail)
}

/** Shapes are shown with every whitespace character visible. */
export const visibleShape = (shape: string) => visible(shape, "all")
