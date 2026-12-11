<script setup lang="ts">
import type { ColumnProfileResponse } from "@/api/version"
import { Sparkles } from "@lucide/vue"
import { computed } from "vue"
import { Button } from "@/components/ui/button"
import { visible, visibleShape } from "@/lib/cells"
import { formatPercent } from "@/lib/format"

/** Everything the profile knows about one column: counts, value shapes and spelling variants. */
const props = defineProps<{
  column: ColumnProfileResponse
  /** A job is running, so no action can start. */
  busy: boolean
}>()

const emit = defineEmits<{ findDisguisedNulls: [] }>()

const values = computed(() => props.column.rowCount - props.column.nullCount - props.column.blankCount)
const stats = computed(() => [
  { label: "Rows", value: props.column.rowCount.toLocaleString() },
  { label: "Null", value: `${props.column.nullCount.toLocaleString()} · ${formatPercent(props.column.nullCount, props.column.rowCount)}` },
  { label: "Blank", value: `${props.column.blankCount.toLocaleString()} · ${formatPercent(props.column.blankCount, props.column.rowCount)}` },
  { label: "Distinct", value: props.column.distinctCount.toLocaleString() },
])
</script>

<template>
  <div class="flex flex-col gap-5">
    <div>
      <h3 class="truncate font-semibold" :title="column.name">
        {{ column.name }}
      </h3>
      <p class="text-muted-foreground font-mono text-xs">
        {{ column.dataType }}
      </p>
    </div>

    <Button variant="outline" size="sm" class="w-fit" :disabled="busy" @click="emit('findDisguisedNulls')">
      <Sparkles />
      Scan this column for disguised nulls
    </Button>

    <dl class="grid grid-cols-2 gap-2">
      <div v-for="stat in stats" :key="stat.label" class="bg-muted/50 rounded-md px-3 py-2">
        <dt class="text-muted-foreground text-xs">
          {{ stat.label }}
        </dt>
        <dd class="text-sm font-medium tabular-nums">
          {{ stat.value }}
        </dd>
      </div>
    </dl>

    <section class="flex flex-col gap-2">
      <div class="flex items-baseline justify-between">
        <h4 class="text-sm font-medium">
          Shapes
        </h4>
        <span class="text-muted-foreground text-xs">{{ column.shapeCount.toLocaleString() }} in total</span>
      </div>
      <p class="text-muted-foreground text-xs">
        Each value with upper-case letters as <code>A</code>, other letters as <code>a</code> and digits as <code>9</code>.
        A rare shape among common ones often marks a placeholder or a typo.
      </p>
      <p v-if="!column.shapes.length" class="text-muted-foreground text-xs italic">
        No shapes (no values, or a nested type).
      </p>
      <ul v-else class="flex flex-col divide-y rounded-md border">
        <li v-for="shape in column.shapes" :key="shape.shape" class="flex flex-col gap-1 px-3 py-2">
          <div class="flex items-center justify-between gap-3">
            <code class="truncate font-mono text-xs whitespace-pre" :title="shape.shape">{{ visibleShape(shape.shape) }}</code>
            <span class="text-muted-foreground shrink-0 text-xs tabular-nums">
              {{ shape.count.toLocaleString() }} · {{ formatPercent(shape.count, values) }}
            </span>
          </div>
          <div class="bg-muted h-1 overflow-hidden rounded-full">
            <div class="bg-primary/60 h-full" :style="{ width: `${values ? (shape.count / values) * 100 : 0}%` }" />
          </div>
          <div class="flex flex-wrap items-center gap-1">
            <code
              v-for="example in shape.examples"
              :key="example"
              class="bg-muted max-w-40 truncate rounded px-1.5 py-0.5 text-[11px] whitespace-pre"
              :title="example"
            >{{ visible(example) }}</code>
            <span v-if="shape.distinctValues > shape.examples.length" class="text-muted-foreground text-[11px]">
              +{{ (shape.distinctValues - shape.examples.length).toLocaleString() }} more
            </span>
          </div>
        </li>
      </ul>
    </section>

    <section v-if="column.valueClusters.length" class="flex flex-col gap-2">
      <h4 class="text-sm font-medium">
        Possible spellings of the same value
      </h4>
      <ul class="flex flex-col gap-2">
        <li v-for="cluster in column.valueClusters" :key="cluster.canonical" class="flex flex-wrap items-center gap-1.5 text-sm">
          <span class="font-medium">{{ cluster.canonical }}</span>
          <span class="text-muted-foreground text-xs">({{ cluster.totalCount }})</span>
          <span class="text-muted-foreground">←</span>
          <code
            v-for="variant in cluster.variants.filter(v => v.value !== cluster.canonical)"
            :key="variant.value"
            class="rounded border px-1.5 py-0.5 text-[11px] whitespace-pre"
            :title="`similarity ${variant.similarity}`"
          >{{ visible(variant.value) }} <span class="text-muted-foreground">×{{ variant.count }}</span></code>
        </li>
      </ul>
    </section>
  </div>
</template>
