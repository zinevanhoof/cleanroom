<script setup lang="ts">
import type { DatasetResponse } from "@/api/dataset"
import { Badge } from "@/components/ui/badge"

defineProps<{ phase: DatasetResponse.Phase }>()

const labels: Record<DatasetResponse.Phase, string> = {
  UPLOADING: "Uploading",
  QUEUED: "Queued",
  PROFILING: "Profiling",
  READY: "Ready",
  WORKING: "Working",
  FAILED: "Failed",
}
</script>

<template>
  <Badge :variant="phase === 'FAILED' ? 'destructive' : phase === 'READY' || phase === 'WORKING' ? 'default' : 'secondary'">
    {{ labels[phase] }}
  </Badge>
</template>
