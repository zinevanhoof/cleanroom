// Mirrors backend `api/action`.
import { api } from "@/lib/api"

export type ActionType = "SET_VALUE" | "RESTORE"

/** DRAFT: being built in its tab. APPLYING: its job is queued or running. A failed SET_VALUE goes back to DRAFT. */
export type ActionStatus = "DRAFT" | "APPLYING" | "APPLIED" | "FAILED"

/**
 * One part of an action's input, by its `kind`: the cells with some values in one column, or a range of rows and
 * columns. Scan values and ranges with rows are bound to the version they were made on; the others follow the data.
 */
export type ActionPart = ActionPart.Matching | ActionPart.Range

export declare namespace ActionPart {
  /**
   * Every cell of a column whose trimmed (VARCHAR) or string value is one of `values`, and with `blanks` every VARCHAR
   * cell that is empty after trimming.
   */
  interface Matching {
    kind: "MATCHING"
    position: number
    /** The column's name, checked against the version it is used on. */
    column: string
    values: string[]
    blanks: boolean
    from: Source
  }

  /** Rows `rows` of `version` in the columns `columns`; whole columns without rows, whole rows without columns. */
  interface Range {
    kind: "RANGE"
    /** The version whose row numbers `rows` are; needed with rows. */
    version: number | null
    rows: Rows | null
    columns: ColumnRef[] | null
  }

  /** Where values came from: a scan's result (`scanId`), the grid, or typed by the user. */
  interface Source {
    kind: SourceKind
    scanId?: string | null
  }

  type SourceKind = "SCAN" | "GRID" | "TYPED"

  /** Row numbers from 0, both ends included. */
  interface Rows {
    from: number
    to: number
  }

  interface ColumnRef {
    position: number
    name: string
  }
}

/** What a SET_VALUE action sets the cells to: NULL, blank text (VARCHAR only) or `text` (cast to the column's type). */
export interface ActionNewValue {
  kind: ActionNewValue.Kind
  text: string | null
}

export declare namespace ActionNewValue {
  type Kind = "NULL" | "BLANK" | "TEXT"
}

/** What a draft does, by its type; it may be incomplete while the user builds it. */
export type ActionParamsRequest = ActionParamsRequest.SetValue

export declare namespace ActionParamsRequest {
  interface SetValue {
    type: "SET_VALUE"
    parts?: ActionPart[] | null
    newValue?: ActionNewValue | null
  }
}

/** Creates a draft, which the user builds in its own tab and applies later. */
export interface CreateDraftRequest {
  params: ActionParamsRequest
}

/** Replaces a draft's params; the builder saves as the user edits. */
export interface UpdateDraftRequest {
  params: ActionParamsRequest
}

/** Which cells an input selects, and what setting a value would change. */
export interface PreviewRequest {
  /** The version to look at; the current one when left out. */
  version?: number | null
  parts: ActionPart[]
  /** Without one only the selected cells are counted. */
  newValue?: ActionNewValue | null
}

/** What an input selects on one version, and what setting the value would change. */
export interface PreviewResponse {
  version: number
  /** Per touched column, in column order. */
  columns: PreviewResponse.Column[]
  /** The first rows with a selected cell, with those cells' current values. */
  samples: PreviewResponse.SampleRow[]
  /** What keeps the input and value from being applied to this version. */
  problems: PreviewResponse.Problem[]
  /** Per part (in the order sent), how many cells it selects; null for a part with a problem. */
  parts: (number | null)[]
}

export declare namespace PreviewResponse {
  interface Column {
    position: number
    name: string
    dataType: string
    /** How many of its cells the input selects. */
    selected: number
    /** How many of those do not have the value yet; null without a value. */
    changed: number | null
  }

  interface SampleRow {
    /** The row number in the version (from 0). */
    row: number
    cells: SampleCell[]
  }

  interface SampleCell {
    position: number
    /** The cell's current value; null for NULL. */
    before: string | null
  }

  interface Problem {
    /** `invalid_request`, or `stale_input` for a part made on another version (or whose column changed). */
    error: "invalid_request" | "stale_input"
    message: string
    /** The index of the part it is about; null for the whole input or the value. */
    part: number | null
  }
}

/** An action: a draft, or one that is being or was applied. */
export interface ActionResponse {
  id: string
  type: ActionType
  status: ActionStatus
  /** The version it is applied to; null while it is a draft. */
  baseVersion: number | null
  params: ActionResponse.Params
  /** The version it made, once APPLIED. */
  resultVersion: number | null
  cellsChanged: number | null
  /** Why it failed (a draft keeps the reason its last apply failed). */
  message: string | null
  createdAt: string
  updatedAt: string
}

export declare namespace ActionResponse {
  type Params = SetValue | Restore

  /** SET_VALUE: the cells its parts select get `newValue` (none yet in a draft). */
  interface SetValue {
    type: "SET_VALUE"
    parts: ActionPart[]
    newValue: ActionNewValue | null
  }

  /** RESTORE: the version whose data became the new version. */
  interface Restore {
    type: "RESTORE"
    targetVersion: number
  }
}

/** Creates a Set value(s) draft, possibly with parts and a value already. */
export function createDraft(id: string, parts: ActionPart[] = [], newValue: ActionNewValue | null = null) {
  const request: CreateDraftRequest = { params: { type: "SET_VALUE", parts, newValue } }
  return api<ActionResponse>(`/api/datasets/${id}/actions`, { json: request })
}

export function updateDraft(id: string, actionId: string, parts: ActionPart[], newValue: ActionNewValue | null) {
  const request: UpdateDraftRequest = { params: { type: "SET_VALUE", parts, newValue } }
  return api<ActionResponse>(`/api/datasets/${id}/actions/${actionId}`, { method: "PUT", json: request })
}

/** Closes a draft, or an action whose apply is still queued; 409 `already_applying` once it runs. */
export const deleteDraft = (id: string, actionId: string) =>
  api<void>(`/api/datasets/${id}/actions/${actionId}`, { method: "DELETE" })

/** Applies a draft to the current version; follow the dataset's events until its job is done. */
export const applyAction = (id: string, actionId: string) =>
  api<ActionResponse>(`/api/datasets/${id}/actions/${actionId}/apply`, { method: "POST" })

/** Makes a new version with an older version's data (a RESTORE action), applied right away. */
export const restoreVersion = (id: string, version: number) =>
  api<ActionResponse>(`/api/datasets/${id}/versions/${version}/restore`, { method: "POST" })

export const getAction = (id: string, actionId: string) => api<ActionResponse>(`/api/datasets/${id}/actions/${actionId}`)

/** Problems are part of the answer, not errors. */
export function previewInput(id: string, request: PreviewRequest) {
  return api<PreviewResponse>(`/api/datasets/${id}/preview`, { json: request })
}
