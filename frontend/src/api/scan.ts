// Mirrors backend `api/scan`.
import { api } from "@/lib/api"

export type ScanType = "DISGUISED_NULLS"

export type ScanStatus = "SCANNING" | "SCANNED" | "DISCARDED" | "FAILED"

/** Starts a scan of the current version. */
export interface StartScanRequest {
  type: ScanType
  /** The positions of the columns to look at; every column when null or empty. */
  columns?: number[] | null
}

/** A scan: it looks at one version and never changes the data; actions can use what it found. */
export interface ScanResponse {
  id: string
  type: ScanType
  status: ScanStatus
  /** The version it looked at. */
  baseVersion: number
  /** The positions of the columns it looks at; null for every column. */
  scope: number[] | null
  /** What it found, once SCANNED. */
  result: ScanResponse.Result | null
  /** Why it failed. */
  message: string | null
  createdAt: string
}

export declare namespace ScanResponse {
  type Result = DisguisedNullsResult

  /** DISGUISED_NULLS: per column, values that may stand for "no value", with the AI's verdict. */
  interface DisguisedNullsResult {
    type: "DISGUISED_NULLS"
    aiAvailable: boolean
    aiMessage: string | null
    /** False when the placeholder detector could not score the text columns (their candidates then come from SQL rules only). */
    detectorAvailable: boolean
    columns: ColumnResult[]
  }

  interface ColumnResult {
    position: number
    name: string
    dataType: string
    /** VARCHAR only: values that are empty after trimming (always offered, no verdict needed). */
    blankCount: number
    candidates: Candidate[]
  }

  interface Candidate {
    /** Trimmed (VARCHAR) or the string form of the value. */
    value: string
    count: number
    shape: string
    verdict: Verdict
    /** The AI's short explanation, when it gave one. */
    reason: string | null
    /** The placeholder detector's score (relative to the column; higher = more likely a placeholder); null when not scored. */
    detectorScore: number | null
  }

  /** The AI's verdict: NULL is a placeholder, VALUE a real value, UNKNOWN not judged. */
  type Verdict = "NULL" | "VALUE" | "UNKNOWN"
}

/** Starts a scan; follow the dataset's events until its job is done. */
export function startScan(id: string, type: ScanType, columns?: number[] | null) {
  const request: StartScanRequest = { type, columns: columns ?? null }
  return api<ScanResponse>(`/api/datasets/${id}/scans`, { json: request })
}

export const getScan = (id: string, scanId: string) => api<ScanResponse>(`/api/datasets/${id}/scans/${scanId}`)

export const discardScan = (id: string, scanId: string) =>
  api<void>(`/api/datasets/${id}/scans/${scanId}/discard`, { method: "POST" })
