<script setup lang="ts">
import type { ActionNewValue, PreviewResponse } from "@/api/action"
import { ArrowRight } from "@lucide/vue"
import { computed } from "vue"
import { visible } from "@/lib/cells"
import { valueAfter } from "@/lib/parts"

/**
 * The first rows with selected cells, as a small table of the touched columns: each selected cell's value, and with a
 * new value what it becomes. Cells that are not selected stay empty.
 */
const props = defineProps<{
  preview: PreviewResponse
  newValue?: ActionNewValue | null
}>()

const after = computed(() => props.newValue ? valueAfter(props.newValue) : undefined)

function cell(row: PreviewResponse.SampleRow, position: number) {
  return row.cells.find(c => c.position === position)
}

/** Whether a cell already has the value, so it does not change (as far as the string form tells). */
function same(before: string | null) {
  return after.value !== undefined && before === after.value
}
</script>

<template>
  <div class="overflow-x-auto rounded-md border">
    <table class="w-full text-xs">
      <thead class="bg-muted/60">
        <tr>
          <th class="text-muted-foreground w-14 px-2 py-1.5 text-right font-normal">
            Row
          </th>
          <th v-for="column in preview.columns" :key="column.position" class="px-2 py-1.5 text-left font-medium whitespace-nowrap">
            {{ column.name }} <span class="text-muted-foreground font-mono text-[10px] font-normal">{{ column.dataType }}</span>
          </th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="row in preview.samples" :key="row.row" class="border-t">
          <td class="text-muted-foreground px-2 py-1 text-right font-mono tabular-nums">
            {{ row.row + 1 }}
          </td>
          <td v-for="column in preview.columns" :key="column.position" class="max-w-64 px-2 py-1">
            <template v-if="cell(row, column.position)">
              <span class="inline-flex max-w-full items-center gap-1" :class="same(cell(row, column.position)!.before) ? 'opacity-50' : ''">
                <span
                  class="truncate rounded px-1 font-mono whitespace-pre"
                  :class="after !== undefined && !same(cell(row, column.position)!.before) ? 'bg-red-100 line-through decoration-red-400/70 dark:bg-red-500/20' : 'bg-amber-100 dark:bg-amber-500/25'"
                >
                  <template v-if="cell(row, column.position)!.before === null"><i>null</i></template>
                  <template v-else-if="cell(row, column.position)!.before!.trim() === ''"><i>blank</i></template>
                  <template v-else>{{ visible(cell(row, column.position)!.before!) }}</template>
                </span>
                <template v-if="after !== undefined && !same(cell(row, column.position)!.before)">
                  <ArrowRight class="text-muted-foreground size-3 shrink-0" />
                  <span class="truncate rounded bg-emerald-100 px-1 font-mono whitespace-pre dark:bg-emerald-500/20">
                    <template v-if="after === null"><i>null</i></template>
                    <template v-else-if="after === ''"><i>blank</i></template>
                    <template v-else>{{ visible(after) }}</template>
                  </span>
                </template>
              </span>
            </template>
          </td>
        </tr>
      </tbody>
    </table>
    <p v-if="!preview.samples.length" class="text-muted-foreground px-3 py-4 text-center text-xs">
      No cells selected.
    </p>
  </div>
</template>
