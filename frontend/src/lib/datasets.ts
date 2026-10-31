import { api } from "@/lib/api"

export type Phase = "UPLOADING" | "QUEUED" | "PROFILING" | "READY" | "FAILED"

export interface Dataset {
  id: string
  name: string
  fileFormat: string
  sizeBytes: number
  status: "AWAITING_UPLOAD" | "UPLOADED" | "AWAITING_REVIEW" | "FAILED"
  phase: Phase
  createdAt: string
  job: { type: "PROFILE", status: "QUEUED" | "RUNNING" | "DONE" | "FAILED", progress: number, message: string | null } | null
}

export const castTypes = ["BOOLEAN", "INTEGER", "BIGINT", "HUGEINT", "DECIMAL", "DOUBLE", "DATE", "TIME", "TIMESTAMP", "TIMESTAMPTZ", "INTERVAL", "UUID", "JSON", "VARCHAR"] as const

/** Types the worker tries, most specific first; VARCHAR counts the values that cast to no other type. */
export type CastableType = typeof castTypes[number]

/** Cast-count key: the lowercase type name. */
export type CastType = Lowercase<CastableType>

export interface ValueCluster {
  canonical: string
  totalCount: number
  variants: { value: string, count: number, similarity: number }[]
}

export interface ColumnProfile {
  position: number
  name: string
  rowCount: number
  nullCount: number
  /** Values that are blank after trimming; empty fields count as nulls. */
  emptyCount: number
  distinctCount: number
  sampleValues: string[]
  /** Profiles from before a type was added lack its key. */
  castCounts: Partial<Record<CastType, number>>
  detectedType: CastableType
  valueClusters: ValueCluster[]
}

interface CreatedUpload {
  datasetId: string
  uploadUrl: string
  headers: Record<string, string>
}

export const listDatasets = () => api<Dataset[]>("/api/datasets")

export const getDataset = (id: string) => api<Dataset>(`/api/datasets/${id}`)

export const getProfile = (id: string) => api<ColumnProfile[]>(`/api/datasets/${id}/profile`)

export function createDataset(file: File) {
  return api<CreatedUpload>("/api/datasets", {
    json: { name: file.name, sizeBytes: file.size, contentType: file.type || "application/octet-stream" },
  })
}

export const confirmDataset = (id: string) => api<void>(`/api/datasets/${id}/confirm`, { method: "POST" })

/** Server-sent status updates; the stream ends once the dataset is ready or failed. */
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
