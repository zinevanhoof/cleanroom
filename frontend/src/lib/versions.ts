import type { VersionResponse } from "@/api/version"
import type { ScanType } from "@/api/scan"

/** How the history names the scan an action's selection came from. */
const SCAN_NAMES: Record<ScanType, string> = { DISGUISED_NULLS: "disguised nulls scan" }

/** What made a version, e.g. "Set 12 cells to empty in 2 columns · disguised nulls scan". */
export function describeVersion(version: VersionResponse): string {
  const action = version.action
  if (!action)
    return "Uploaded"
  if (action.type === "RESTORE")
    return `Restored version ${action.restoredFrom}`
  const columns = action.columnsChanged ?? 0
  const cells = `${action.cellsChanged.toLocaleString()} ${action.cellsChanged === 1 ? "cell" : "cells"}`
  const where = `in ${columns} ${columns === 1 ? "column" : "columns"}`
  const what = action.type === "REPLACE"
    ? `Replaced ${cells} with "${action.replacement}" ${where}`
    : `Set ${cells} to empty ${where}`
  return action.scan ? `${what} · ${SCAN_NAMES[action.scan]}` : what
}
