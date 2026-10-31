<script setup lang="ts">
import type { Phase } from "@/lib/datasets"
import { Badge } from "@/components/ui/badge"

defineProps<{ phase: Phase }>()

const labels: Record<Phase, string> = {
  UPLOADING: "Uploading",
  QUEUED: "Queued",
  PROFILING: "Profiling",
  READY: "Ready",
  FAILED: "Failed",
}
</script>

<template>
  <Badge :variant="phase === 'FAILED' ? 'destructive' : phase === 'READY' ? 'default' : 'secondary'">
    {{ labels[phase] }}
  </Badge>
</template>
