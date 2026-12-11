// Mirrors backend `api/action`.
import { api } from "@/lib/api"

export type ActionType = "SET_NULL" | "REPLACE" | "RESTORE"

export type ActionStatus = "APPLYING" | "APPLIED" | "FAILED"

/** Cells by value, per column. */
export interface ValuesSelection {
  columns: ValuesSelection.Column[]
}

export declare namespace ValuesSelection {
  /** Cells of a column whose value is one of `values` (and, with `blanks`, VARCHAR blanks). */
  interface Column {
    position: number
    values: string[]
    blanks: boolean
  }
}

/** What an action does, by its type. */
export type ActionParamsRequest = ActionParamsRequest.SetNull | ActionParamsRequest.Replace | ActionParamsRequest.Restore

export declare namespace ActionParamsRequest {
  /** The selected cells become NULL. */
  interface SetNull {
    type: "SET_NULL"
    selection: ValuesSelection
  }

  /** The selected cells get `replacement` (cast to the column's type for columns that are not VARCHAR). */
  interface Replace {
    type: "REPLACE"
    selection: ValuesSelection
    replacement: string
  }

  interface Restore {
    type: "RESTORE"
    /** The version whose data becomes the new version. */
    targetVersion: number
  }
}

/** Starts an action on the current version; it is applied right away. */
export interface StartActionRequest {
  type: ActionType
  /** The scan its selection came from, if any; it may be of an older version while the selected columns did not change. */
  scanId?: string | null
  params: ActionParamsRequest
}

/** An action: the answer to starting, reading and restoring. */
export interface ActionResponse {
  id: string
  type: ActionType
  status: ActionStatus
  /** The version it is applied to. */
  baseVersion: number
  /** The scan its selection came from, if any. */
  scanId: string | null
  params: ActionResponse.Params
  /** The version it made, once APPLIED. */
  resultVersion: number | null
  cellsChanged: number | null
  /** Why it failed. */
  message: string | null
  createdAt: string
}

export declare namespace ActionResponse {
  type Params = SetNull | Replace | Restore

  /** SET_NULL: the cells set to NULL. */
  interface SetNull {
    type: "SET_NULL"
    selection: ValuesSelection
  }

  /** REPLACE: the cells that got `replacement`. */
  interface Replace {
    type: "REPLACE"
    selection: ValuesSelection
    replacement: string
  }

  /** RESTORE: the version whose data became the new version. */
  interface Restore {
    type: "RESTORE"
    targetVersion: number
  }
}

/** Starts an action; follow the dataset's events until its job is done. */
export function startAction(id: string, params: ActionParamsRequest, scanId?: string | null) {
  const request: StartActionRequest = { type: params.type, scanId: scanId ?? null, params }
  return api<ActionResponse>(`/api/datasets/${id}/actions`, { json: request })
}

/** Makes a new version with an older version's data (a RESTORE action). */
export const restoreVersion = (id: string, version: number) =>
  api<ActionResponse>(`/api/datasets/${id}/versions/${version}/restore`, { method: "POST" })

export const getAction = (id: string, actionId: string) => api<ActionResponse>(`/api/datasets/${id}/actions/${actionId}`)
