// Mirrors backend `api/version`.
import type { ActionType } from "@/api/action"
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
  /** The most common values. */
  sampleValues: string[]
  /** Most common first; at most 20. */
  shapes: ColumnProfileResponse.Shape[]
  /** Distinct shapes in total. */
  shapeCount: number
  /** Spelling variants of the same value, most common first. */
  valueClusters: ColumnProfileResponse.ValueCluster[]
}

export declare namespace ColumnProfileResponse {
  /** Values that look alike: upper-case letters as A, other letters as a, digits as 9, everything else kept. */
  interface Shape {
    /** E.g. `9999-99-99`. */
    shape: string
    count: number
    distinctValues: number
    /** The shape's most common values. */
    examples: string[]
  }

  /** Spellings of what is probably one value, e.g. Belgium / belgium / Belgie. */
  interface ValueCluster {
    canonical: string
    totalCount: number
    variants: Variant[]
  }

  interface Variant {
    value: string
    count: number
    /** Jaro-Winkler similarity (0..1) of this variant's normalized form to the canonical one's. */
    similarity: number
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
    cellsChanged: number
    /** The type of the scan its selection came from, if any. */
    scan: ScanType | null
    /** SET_NULL, REPLACE: how many columns it changed. */
    columnsChanged: number | null
    /** REPLACE: the value the cells got. */
    replacement: string | null
    /** RESTORE: the version whose data it has. */
    restoredFrom: number | null
  }
}

/** One version's column profile; the current version without `version`. */
export function getProfile(id: string, version?: number) {
  return api<ColumnProfileResponse[]>(`/api/datasets/${id}/profile${version === undefined ? "" : `?version=${version}`}`)
}

/** Most rows the API returns per page. */
export const MAX_ROWS_PAGE = 500

export function getRows(id: string, version: number, offset: number, limit: number) {
  return api<RowsResponse>(`/api/datasets/${id}/rows?version=${version}&offset=${offset}&limit=${limit}`)
}

/** Newest first, each with the action that made it. */
export const getVersions = (id: string) => api<VersionResponse[]>(`/api/datasets/${id}/versions`)
