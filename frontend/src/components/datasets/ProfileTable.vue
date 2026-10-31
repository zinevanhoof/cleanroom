<script setup lang="ts">
import type { CastType, ColumnProfile } from "@/lib/datasets"
import { ChevronDown, ChevronRight } from "@lucide/vue"
import { ref } from "vue"
import { Badge } from "@/components/ui/badge"
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table"
import { castTypes } from "@/lib/datasets"
import { formatPercent } from "@/lib/format"

defineProps<{ columns: ColumnProfile[] }>()

/** Types with at least one value that casts (VARCHAR: to no other type), in detection order. */
function casts(column: ColumnProfile) {
  return castTypes
    .map(type => ({ type, key: type.toLowerCase() as CastType }))
    .filter(cast => (column.castCounts[cast.key] ?? 0) > 0)
}

const expanded = ref(new Set<number>())

function toggle(position: number) {
  const next = new Set(expanded.value)
  if (!next.delete(position))
    next.add(position)
  expanded.value = next
}

/** Non-blank values: what the cast counts are out of. */
function values(column: ColumnProfile) {
  return column.rowCount - column.nullCount - column.emptyCount
}

function share(column: ColumnProfile, key: CastType) {
  const total = values(column)
  return total === 0 ? 0 : (column.castCounts[key] ?? 0) / total
}
</script>

<template>
  <div class="overflow-x-auto rounded-lg border">
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>Column</TableHead>
          <TableHead>Type</TableHead>
          <TableHead class="text-right">
            Null
          </TableHead>
          <TableHead class="text-right">
            Empty
          </TableHead>
          <TableHead class="text-right">
            Distinct
          </TableHead>
          <TableHead>Samples</TableHead>
          <TableHead>Casts to</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <template v-for="column in columns" :key="column.position">
          <TableRow>
            <TableCell class="font-medium">
              <button
                v-if="column.valueClusters.length"
                type="button"
                class="flex items-center gap-1 text-left"
                :aria-expanded="expanded.has(column.position)"
                @click="toggle(column.position)"
              >
                <ChevronDown v-if="expanded.has(column.position)" class="size-4" />
                <ChevronRight v-else class="size-4" />
                {{ column.name }}
              </button>
              <span v-else class="pl-5">{{ column.name }}</span>
            </TableCell>
            <TableCell>
              <Badge variant="outline" class="font-mono">
                {{ column.detectedType }}
              </Badge>
            </TableCell>
            <TableCell class="text-right tabular-nums">
              {{ formatPercent(column.nullCount, column.rowCount) }}
            </TableCell>
            <TableCell class="text-right tabular-nums">
              {{ formatPercent(column.emptyCount, column.rowCount) }}
            </TableCell>
            <TableCell class="text-right tabular-nums">
              {{ column.distinctCount.toLocaleString() }}
            </TableCell>
            <TableCell class="max-w-64">
              <div class="flex flex-wrap gap-1">
                <code
                  v-for="sample in column.sampleValues"
                  :key="sample"
                  class="bg-muted max-w-40 truncate rounded px-1.5 py-0.5 text-xs whitespace-pre"
                  :title="sample"
                >{{ sample }}</code>
              </div>
            </TableCell>
            <TableCell>
              <span v-if="!casts(column).length" class="text-muted-foreground text-xs">no values</span>
              <div v-else class="grid grid-cols-[6rem_5rem_2.5rem] items-center gap-x-2 gap-y-0.5 text-xs">
                <template v-for="cast in casts(column)" :key="cast.key">
                  <span class="font-mono lowercase" :class="column.detectedType === cast.type ? 'font-semibold' : 'text-muted-foreground'">
                    {{ cast.type }}
                  </span>
                  <div class="bg-muted h-1.5 overflow-hidden rounded-full">
                    <div
                      class="h-full rounded-full"
                      :class="column.detectedType === cast.type ? 'bg-primary' : 'bg-muted-foreground/40'"
                      :style="{ width: `${share(column, cast.key) * 100}%` }"
                    />
                  </div>
                  <span class="text-muted-foreground text-right tabular-nums">
                    {{ formatPercent(column.castCounts[cast.key] ?? 0, values(column)) }}
                  </span>
                </template>
              </div>
            </TableCell>
          </TableRow>
          <TableRow v-if="expanded.has(column.position)" class="bg-muted/30 hover:bg-muted/30">
            <TableCell :colspan="7" class="py-3">
              <p class="text-muted-foreground mb-2 text-xs">
                Possible spellings of the same value. Review before merging; similar names can be different values.
              </p>
              <div class="flex flex-col gap-2">
                <div v-for="cluster in column.valueClusters" :key="cluster.canonical" class="flex flex-wrap items-center gap-1.5 text-sm">
                  <span class="font-medium">{{ cluster.canonical }}</span>
                  <span class="text-muted-foreground">({{ cluster.totalCount }})</span>
                  <span class="text-muted-foreground">←</span>
                  <code
                    v-for="variant in cluster.variants.filter(v => v.value !== cluster.canonical)"
                    :key="variant.value"
                    class="bg-background rounded border px-1.5 py-0.5 text-xs whitespace-pre"
                    :title="`similarity ${variant.similarity}`"
                  >{{ variant.value }} <span class="text-muted-foreground">×{{ variant.count }}</span></code>
                </div>
              </div>
            </TableCell>
          </TableRow>
        </template>
      </TableBody>
    </Table>
  </div>
</template>
