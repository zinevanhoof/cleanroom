import type { VersionResponse } from "@/api/version"
import { describeValue, SCAN_NAMES } from "@/lib/parts"

const plural = (count: number, one: string, many = `${one}s`) => `${count.toLocaleString()} ${count === 1 ? one : many}`

/** What made a version, e.g. "Set 12 cells to empty (null) in 2 columns · from disguised nulls scan". */
export function describeVersion(version: VersionResponse): string {
  const action = version.action
  if (!action)
    return "Uploaded"
  if (action.type === "RESTORE")
    return `Restored version ${action.restoredFrom}`
  const what = `Set ${plural(action.cellsChanged, "cell")} to ${action.newValue ? describeValue(action.newValue) : "a value"} in ${plural(action.columnsChanged ?? 0, "column")}`
  const sources = [
    ...action.scans.map(scan => SCAN_NAMES[scan].toLowerCase() + " scan"),
    ...(action.fromGrid ? ["the grid"] : []),
  ]
  return sources.length ? `${what} · from ${sources.join(" and ")}` : what
}
