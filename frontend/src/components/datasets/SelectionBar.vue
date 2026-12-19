<script setup lang="ts">
import type { ActionPart } from "@/api/action"
import { ChevronDown, Equal, LoaderCircle, PencilLine, Plus, SquareDashedMousePointer, X } from "@lucide/vue"
import { computed, onBeforeUnmount, ref, watch } from "vue"
import { previewInput } from "@/api/action"
import { Button } from "@/components/ui/button"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { draftNames, useWorkspace } from "@/composables/useWorkspace"
import { describePart, explainPart } from "@/lib/parts"

/**
 * Floats over the grid while cells are selected: what is selected (as removable chips) and how many cells, and what
 * to do with it: a new Set value(s), or add it to an open one. Nothing changes the data from here; the action's tab
 * shows what it would do first.
 */
const props = defineProps<{
  parts: ActionPart[]
  /** The version the grid shows; the selection can only be used when it is the current one. */
  version: number
}>()

const emit = defineEmits<{
  /** Opens a new Set value(s) with the selection. */
  setValue: []
  remove: [index: number]
  clear: []
}>()

const workspace = useWorkspace()
const dataset = workspace.dataset

const current = computed(() => props.version === dataset.value.currentVersion)
const drafts = computed(() => {
  const names = draftNames(dataset.value)
  return dataset.value.drafts.filter(draft => draft.status === "DRAFT").map(draft => ({ id: draft.id, name: names.get(draft.id)! }))
})
const adding = computed(() => drafts.value.find(draft => draft.id === workspace.addingTo.value))

// The exact number of selected cells (overlaps counted once), from the preview.
const cells = ref<number | null>(null)
const counting = ref(false)
let timer: ReturnType<typeof setTimeout> | undefined
let request = 0
watch(() => [props.parts, props.version] as const, ([parts, version]) => {
  clearTimeout(timer)
  cells.value = null
  if (!parts.length)
    return
  counting.value = true
  const mine = ++request
  timer = setTimeout(async () => {
    try {
      const preview = await previewInput(dataset.value.id, { version, parts })
      if (mine === request)
        cells.value = preview.columns.reduce((sum, column) => sum + column.selected, 0)
    }
    catch {
      // The count is a nicety; the action's tab shows the real preview.
    }
    finally {
      if (mine === request)
        counting.value = false
    }
  }, 250)
}, { immediate: true, deep: true })
onBeforeUnmount(() => clearTimeout(timer))

function addTo(id: string) {
  void workspace.addToDraft(id, props.parts)
  emit("clear")
}

const icon = (part: ActionPart) => part.kind === "MATCHING" ? Equal : SquareDashedMousePointer
</script>

<template>
  <div class="bg-background/95 pointer-events-auto flex max-w-[min(100%,56rem)] flex-wrap items-center gap-2 rounded-lg border px-3 py-2 shadow-lg backdrop-blur">
    <div class="flex min-w-0 flex-1 flex-wrap items-center gap-1">
      <span
        v-for="(part, index) in parts.slice(0, 6)"
        :key="index"
        class="bg-muted inline-flex max-w-56 items-center gap-1 rounded-md py-0.5 pr-0.5 pl-1.5 text-xs"
        :title="explainPart(part)"
      >
        <component :is="icon(part)" class="text-muted-foreground size-3 shrink-0" />
        <span class="truncate">{{ describePart(part) }}</span>
        <Button type="button" variant="ghost" size="icon-xs" class="text-muted-foreground hover:text-foreground size-4 rounded-sm" aria-label="Remove from the selection" @click="emit('remove', index)">
          <X class="size-3" />
        </Button>
      </span>
      <span v-if="parts.length > 6" class="text-muted-foreground text-xs">+{{ parts.length - 6 }} more</span>
      <span class="text-muted-foreground ml-1 flex items-center gap-1 text-xs tabular-nums">
        <LoaderCircle v-if="counting" class="size-3 animate-spin" />
        <template v-else-if="cells !== null">{{ cells.toLocaleString() }} {{ cells === 1 ? "cell" : "cells" }}</template>
      </span>
    </div>

    <template v-if="!current">
      <span class="text-muted-foreground text-xs">Go back to the current version to change cells.</span>
    </template>
    <template v-else-if="adding">
      <Button size="sm" @click="addTo(adding.id)">
        <Plus /> Add to {{ adding.name }}
      </Button>
    </template>
    <template v-else>
      <Button size="sm" title="Opens Set value(s) with these cells; you choose the value and see a preview before anything changes" @click="emit('setValue')">
        <PencilLine /> Set value(s)…
      </Button>
      <DropdownMenu v-if="drafts.length">
        <DropdownMenuTrigger as-child>
          <Button size="sm" variant="outline">
            Add to <ChevronDown />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end">
          <DropdownMenuLabel>Open drafts</DropdownMenuLabel>
          <DropdownMenuItem v-for="draft in drafts" :key="draft.id" @select="addTo(draft.id)">
            <PencilLine /> {{ draft.name }}
          </DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
    </template>
    <Button size="icon-sm" variant="ghost" aria-label="Clear the selection" title="Clear the selection (Esc)" @click="emit('clear')">
      <X />
    </Button>
  </div>
</template>
