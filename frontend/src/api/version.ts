// Mirrors backend `api/version`.
import type { ActionType, ActionNewValue } from "@/api/action"
import type { ScanType } from "@/api/scan"
import { api } from "@/lib/api"

/** One column of one version's profile. */
export interface ColumnProfileResponse {
  version: number
  position: number
  name: string
  /** The column's type in the lake: the upload's own type (CSV columns are VARCHAR). */
  dataType: string
  rowCount: number
  nullCount: number
  /** VARCHAR only: values that are empty after trimming. */
  blankCount: number
  distinctCount: number
  /** Distinct shapes in total; they come a page at a time from `getShapes`. */
  shapeCount: number
}

/** A page of one column's value shapes, most common first. */
export interface ShapesResponse {
  version: number
  position: number
  /** The first shape's rank (0 = the most common). */
  offset: number
  /** How many of the column's shapes are stored: all, or the most common 1,000. Pages end there. */
  stored: number
  /** Distinct shapes in the column. */
  shapeCount: number
  shapes: ShapesResponse.Shape[]
}

export declare namespace ShapesResponse {
  /** Values that look alike: upper-case letters as A, other letters as a, digits as 9, everything else kept. */
  interface Shape {
    /** E.g. `9999-99-99`. */
    shape: string
    count: number
    distinctValues: number
    /** The shape's most common values. */
    examples: string[]
  }
}

/** A page of one version's rows. */
export interface RowsResponse {
  version: number
  /** Rows in the version. */
  totalRows: number
  /** The first row's index (0-based) in the version. */
  offset: number
  columns: RowsResponse.Column[]
  /** Each row's values in column order, in their string form; NULL is null. */
  rows: (string | null)[][]
}

export declare namespace RowsResponse {
  interface Column {
    position: number
    name: string
    dataType: string
  }
}

/** One version in the dataset's history. */
export interface VersionResponse {
  version: number
  createdAt: string
  current: boolean
  /** The action that made it; null for version 1, the upload. */
  action: VersionResponse.MadeBy | null
}

export declare namespace VersionResponse {
  interface MadeBy {
    id: string
    type: ActionType
    /** The version it was applied to. */
    baseVersion: number | null
    cellsChanged: number
    /** SET_VALUE: how many columns its input touched. */
    columnsChanged: number | null
    /** SET_VALUE: what the cells got. */
    newValue: ActionNewValue | null
    /** The types of the scans its input's values came from. */
    scans: ScanType[]
    /** Whether part of its input came from the grid or was typed. */
    fromGrid: boolean
    /** RESTORE: the version whose data it has. */
    restoredFrom: number | null
  }
}

/** One version's column profile; the current version without `version`. */
export function getProfile(id: string, version?: number) {
  return api<ColumnProfileResponse[]>(`/api/datasets/${id}/profile${version === undefined ? "" : `?version=${version}`}`)
}

/** A page of one column's shapes, most common first. */
export function getShapes(id: string, version: number, column: number, offset: number, limit: number) {
  return api<ShapesResponse>(`/api/datasets/${id}/shapes?version=${version}&column=${column}&offset=${offset}&limit=${limit}`)
}

/** Most rows the API returns per page. */
export const MAX_ROWS_PAGE = 500

export function getRows(id: string, version: number, offset: number, limit: number) {
  return api<RowsResponse>(`/api/datasets/${id}/rows?version=${version}&offset=${offset}&limit=${limit}`)
}

/** Newest first, each with the action that made it. */
export const getVersions = (id: string) => api<VersionResponse[]>(`/api/datasets/${id}/versions`)
