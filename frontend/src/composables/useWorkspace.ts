import type { InjectionKey, Ref } from "vue"
import type { ActionPart, ActionNewValue } from "@/api/action"
import type { DatasetResponse } from "@/api/dataset"
import type { ScanType } from "@/api/scan"
import type { ColumnProfileResponse, VersionResponse } from "@/api/version"
import { inject } from "vue"

/** Cells the Data tab marks for another tab, e.g. a scan's ticked values ("Show in data"). */
export interface ShownCells {
  /** The version the parts were made on; the Data tab shows it. */
  version: number
  parts: ActionPart[]
  /** What the banner says they are, e.g. "Values ticked in the disguised nulls scan". */
  label: string
}

/**
 * What the dataset page (the shell around the tabs) shares with its tabs: the dataset with its open scans, drafts and
 * jobs (kept up to date from its event stream), the current version, and the things a tab can ask the shell to do.
 */
export interface Workspace {
  dataset: Ref<DatasetResponse>
  /** The current version's columns. */
  profile: Ref<ColumnProfileResponse[]>
  /** Newest first. */
  versions: Ref<VersionResponse[]>
  /** The draft the Data tab adds its selection to, after "Add from the grid" in that draft. */
  addingTo: Ref<string | null>
  /** Cells another tab asked the Data tab to show. */
  shown: Ref<ShownCells | null>
  /** Parts waiting to be added to a draft by its tab, by draft id. */
  pendingParts: Ref<Map<string, ActionPart[]>>

  /** Reads the dataset again (and follows its events while jobs are queued). */
  refresh: () => Promise<void>
  /**
   * Opens a new draft scan in its tab, where the user chooses its columns (`columns` ticks them; every column when
   * left out). With `start` it is queued right away, e.g. to scan again with the same columns.
   */
  newScan: (type: ScanType, columns?: number[] | null, start?: boolean) => Promise<void>
  /** Creates a draft and opens its tab; `focusValue` puts the cursor in its value. */
  newDraft: (parts?: ActionPart[], value?: ActionNewValue | null, focusValue?: boolean) => Promise<void>
  /** Hands parts to a draft's tab and opens it. */
  addToDraft: (actionId: string, parts: ActionPart[]) => Promise<void>
  closeScan: (scanId: string) => Promise<void>
  closeDraft: (actionId: string) => Promise<void>
  /** Makes a new version with the data of `version`. */
  restore: (version: number) => Promise<void>
  openData: () => Promise<void>
  openScan: (scanId: string) => Promise<void>
  openDraft: (actionId: string) => Promise<void>
}

export const WORKSPACE: InjectionKey<Workspace> = Symbol("workspace")

export function useWorkspace(): Workspace {
  const workspace = inject(WORKSPACE)
  if (!workspace)
    throw new Error("useWorkspace() is only available inside the dataset page")
  return workspace
}

/** How many jobs run before this one; 0 when it runs now or is next. */
export function jobsBefore(dataset: DatasetResponse, job: DatasetResponse.JobState): number {
  return dataset.jobs.findIndex(other => other.id === job.id)
}

export const scanJob = (dataset: DatasetResponse, scanId: string) => dataset.jobs.find(job => job.scanId === scanId)

export const actionJob = (dataset: DatasetResponse, actionId: string) => dataset.jobs.find(job => job.actionId === actionId)

/** The names drafts go by in tabs and menus: "Set value(s)", then "Set value(s) 2", … in the order they were made. */
export function draftNames(dataset: DatasetResponse): Map<string, string> {
  const names = new Map<string, string>()
  dataset.drafts.forEach((draft, index) => names.set(draft.id, index === 0 ? "Set value(s)" : `Set value(s) ${index + 1}`))
  return names
}
