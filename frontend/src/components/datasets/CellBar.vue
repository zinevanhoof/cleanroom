<script setup lang="ts">
import type { ColumnProfileResponse } from "@/api/version"
import { cellReference, visible } from "@/lib/cells"

/** Like a spreadsheet's formula bar: the selected cell's reference and its full value, whitespace visible. */
defineProps<{
  cell: { row: number, column: number, value: string | null } | null
  column: ColumnProfileResponse | undefined
}>()
</script>

<template>
  <div class="bg-background flex h-9 shrink-0 items-center gap-3 border-b px-3 text-sm">
    <span class="bg-muted w-16 shrink-0 rounded px-2 py-0.5 text-center font-mono text-xs">
      {{ cell ? cellReference(cell.column, cell.row) : "–" }}
    </span>
    <template v-if="cell && column">
      <span class="text-muted-foreground shrink-0 text-xs">
        {{ column.name }} <span class="font-mono">{{ column.dataType }}</span>
      </span>
      <span class="bg-border h-4 w-px shrink-0" />
      <span v-if="cell.value === null" class="text-muted-foreground text-xs italic">null</span>
      <span v-else-if="cell.value === ''" class="text-muted-foreground text-xs italic">blank (empty text)</span>
      <span v-else-if="cell.value.trim() === ''" class="text-muted-foreground text-xs italic">
        blank ({{ cell.value.length }} whitespace {{ cell.value.length === 1 ? "character" : "characters" }}:
        <code class="font-mono not-italic">{{ visible(cell.value, "all") }}</code>)
      </span>
      <code v-else class="min-w-0 flex-1 overflow-x-auto font-mono text-xs whitespace-pre">{{ visible(cell.value, "all") }}</code>
    </template>
    <span v-else class="text-muted-foreground text-xs">Select a cell to see its full value</span>
  </div>
</template>
