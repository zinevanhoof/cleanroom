// Mirrors backend `api/dataset`.
import type { ActionStatus, ActionType } from "@/api/action"
import type { ScanStatus, ScanType } from "@/api/scan"
import { api } from "@/lib/api"

export type DatasetStatus = "AWAITING_UPLOAD" | "UPLOADED" | "AWAITING_REVIEW" | "FAILED"

export type JobType = "PROFILE" | "SCAN" | "APPLY"

export type JobStatus = "QUEUED" | "RUNNING" | "DONE" | "FAILED"

/** Registers an upload. */
export interface CreateDatasetRequest {
  /** The file name; its extension decides the format. */
  name: string
  /** The exact size, which the presigned PUT signs. */
  sizeBytes: number
  contentType: string
}

/** Where the browser PUTs the file, answering {@link CreateDatasetRequest}. */
export interface DatasetUploadResponse {
  datasetId: string
  uploadUrl: string
  /** Signed headers to send with the PUT; the API leaves out Host and Content-Length, which the browser sets. */
  headers: Record<string, string>
}

/** A dataset: the list, one dataset, and every `status` event of its stream. Its open scans and drafts are its tabs. */
export interface DatasetResponse {
  id: string
  name: string
  fileFormat: string
  sizeBytes: number
  status: DatasetStatus
  /** READY: viewable, nothing queued. WORKING: viewable, scans' or actions' jobs are queued or running. */
  phase: DatasetResponse.Phase
  /** Null until the upload is in the lake. */
  currentVersion: number | null
  createdAt: string
  /** The job that runs now, else the next queued one, else the latest; null before the upload. */
  job: DatasetResponse.JobState | null
  /** The queued and running jobs, in the order they run. */
  jobs: DatasetResponse.JobState[]
  /** The scans whose tabs are open, oldest first. */
  openScans: DatasetResponse.OpenScan[]
  /** The actions whose tabs are open (drafts and those being applied), oldest first. */
  drafts: DatasetResponse.OpenDraft[]
}

export declare namespace DatasetResponse {
  type Phase = "UPLOADING" | "QUEUED" | "PROFILING" | "READY" | "WORKING" | "FAILED"

  interface JobState {
    id: string
    type: JobType
    status: JobStatus
    progress: number
    message: string | null
    /** The action an APPLY job applies. */
    actionId: string | null
    /** The scan a SCAN job runs. */
    scanId: string | null
  }

  interface OpenScan {
    id: string
    type: ScanType
    status: ScanStatus
    /** The version it looked at; null while its job is queued. */
    baseVersion: number | null
    /** The positions of the columns it looks at; null for every column. */
    scope: number[] | null
    createdAt: string
  }

  interface OpenDraft {
    id: string
    type: ActionType
    status: ActionStatus
    createdAt: string
  }
}

export const listDatasets = () => api<DatasetResponse[]>("/api/datasets")

export const getDataset = (id: string) => api<DatasetResponse>(`/api/datasets/${id}`)

export function createDataset(file: File) {
  const request: CreateDatasetRequest = {
    name: file.name,
    sizeBytes: file.size,
    contentType: file.type || "application/octet-stream",
  }
  return api<DatasetUploadResponse>("/api/datasets", { json: request })
}

export const confirmDataset = (id: string) => api<void>(`/api/datasets/${id}/confirm`, { method: "POST" })

/** Server-sent `status` events with a {@link DatasetResponse}; the stream ends once the dataset is ready (no job queued or running) or failed. */
export const datasetEventsUrl = (id: string) => `/api/datasets/${id}/events`

/**
 * PUTs the file straight to object storage with a presigned URL. XHR rather than fetch, because only XHR
 * reports upload progress. The browser sets Host and Content-Length itself; the API leaves them out of `headers`.
 */
export function uploadToPresignedUrl(
  file: File,
  url: string,
  headers: Record<string, string>,
  onProgress: (fraction: number) => void,
): Promise<void> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest()
    xhr.open("PUT", url)
    for (const [name, value] of Object.entries(headers))
      xhr.setRequestHeader(name, value)
    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable)
        onProgress(event.loaded / event.total)
    }
    xhr.onload = () => xhr.status >= 200 && xhr.status < 300
      ? resolve()
      : reject(new Error(`Storage answered ${xhr.status}`))
    xhr.onerror = () => reject(new Error("Network error"))
    xhr.send(file)
  })
}
