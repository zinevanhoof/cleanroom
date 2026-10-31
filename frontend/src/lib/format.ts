const UNITS = ["B", "KB", "MB", "GB", "TB"]

/** Bytes in binary units (1 GB = 1024³ bytes, matching the API's limit), e.g. "1 GB", "12.5 MB". */
export function formatBytes(bytes: number): string {
  let value = bytes
  let unit = 0
  while (value >= 1024 && unit < UNITS.length - 1) {
    value /= 1024
    unit++
  }
  return `${Number.isInteger(value) ? value : value.toFixed(1)} ${UNITS[unit]}`
}

export function formatPercent(part: number, whole: number): string {
  if (whole === 0)
    return "–"
  const percent = (part / whole) * 100
  return `${percent < 10 && percent > 0 ? percent.toFixed(1) : Math.round(percent)}%`
}

export function formatDate(iso: string): string {
  return new Date(iso).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" })
}
