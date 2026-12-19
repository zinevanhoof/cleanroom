<script setup lang="ts">
import type { ActionPart } from "@/api/action"
import type { ColumnProfileResponse } from "@/api/version"
import type { CellHighlight } from "@/lib/cells"
import type { GridSelection } from "@/lib/selection"
import { Columns3, Copy, Equal, Eye, History, PanelRightClose, PanelRightOpen, PencilLine, Plus, X } from "@lucide/vue"
import { computed, ref, watch } from "vue"
import { toast } from "vue-sonner"
import { getProfile } from "@/api/version"
import CellBar from "@/components/datasets/CellBar.vue"
import ColumnPanel from "@/components/datasets/ColumnPanel.vue"
import DataGrid from "@/components/datasets/DataGrid.vue"
import SelectionBar from "@/components/datasets/SelectionBar.vue"
import VersionHistory from "@/components/datasets/VersionHistory.vue"
import { Button } from "@/components/ui/button"
import { ContextMenuItem, ContextMenuLabel, ContextMenuSeparator } from "@/components/ui/context-menu"
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select"
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs"
import { draftNames, useWorkspace } from "@/composables/useWorkspace"
import { comparable, isText, visible } from "@/lib/cells"
import { valuesHighlight } from "@/lib/parts"
import { addValues, emptySelection, hasSelection, removeRange, removeValues, selectionParts } from "@/lib/selection"
import { describeVersion } from "@/lib/versions"

/**
 * The Data tab: the grid of one version (the current one unless the user picks an older one), with a side panel for
 * the selected column and the history. Cells selected here become a Set value(s)'s input.
 */
const workspace = useWorkspace()
const { dataset, versions } = workspace

/** The version shown; the current one unless the user picked an older one. */
const viewing = ref(dataset.value.currentVersion!)
const olderProfile = ref<ColumnProfileResponse[]>()
const current = computed(() => viewing.value === dataset.value.currentVersion)
const profile = computed(() => current.value ? workspace.profile.value : olderProfile.value ?? [])

const selection = ref<GridSelection>(emptySelection())
const focused = ref<{ row: number, column: number, value: string | null } | null>(null)
const tab = ref<"column" | "history">("column")

// The side panel can be hidden for a full-width grid; the choice is remembered in this browser.
const PANEL_KEY = "cleanroom.dataset.panel"
function storedPanel(): boolean {
  try {
    return localStorage.getItem(PANEL_KEY) !== "hidden"
  }
  catch {
    return true
  }
}
const panelOpen = ref(storedPanel())
watch(panelOpen, (open) => {
  try {
    localStorage.setItem(PANEL_KEY, open ? "shown" : "hidden")
  }
  catch {
    // Storage may be unavailable (private window); the panel still toggles.
  }
})

/** The panel's column follows the anchor cell. */
const column = computed(() => {
  const anchor = selection.value.anchor
  return anchor ? profile.value[anchor.column] : profile.value[0]
})
const focusedColumn = computed(() => focused.value ? profile.value[focused.value.column] : undefined)

async function showVersion(version: number) {
  if (version === viewing.value)
    return
  if (version !== dataset.value.currentVersion)
    olderProfile.value = await getProfile(dataset.value.id, version)
  viewing.value = version
  selection.value = emptySelection()
}

// A new version was made: when the grid showed the one before, it moves on (and the selection, made on it, is cleared).
watch(() => dataset.value.currentVersion, (now, before) => {
  if (now !== null && viewing.value === before) {
    viewing.value = now
    selection.value = emptySelection()
  }
})

// Another tab asked to show cells, e.g. a scan's ticked values on the version it looked at.
watch(workspace.shown, (shown) => {
  if (shown)
    void showVersion(shown.version)
}, { immediate: true })

const dataTypes = computed(() => new Map(profile.value.map(c => [c.position, c.dataType])))

/** Cells to mark: values picked for the selection, and those another tab asked to show. */
const highlight = computed<CellHighlight | undefined>(() => {
  const marks = [
    valuesHighlight(selection.value.values, dataTypes.value),
    workspace.shown.value && workspace.shown.value.version === viewing.value
      ? valuesHighlight(workspace.shown.value.parts, dataTypes.value)
      : undefined,
  ].filter(mark => mark !== undefined)
  return marks.length ? (position, value) => marks.some(mark => mark(position, value)) : undefined
})

const parts = computed(() => selectionParts(selection.value, profile.value, viewing.value))

/** An "every cell with this value" part for a cell's value; null for NULL, which no value matches. */
function valuesPart(columnProfile: ColumnProfileResponse, value: string | null | undefined): ActionPart.Matching | null {
  if (value === null || value === undefined)
    return null
  const text = comparable(value, columnProfile.dataType)
  const blank = isText(columnProfile.dataType) && text === ""
  return {
    kind: "MATCHING",
    position: columnProfile.position,
    column: columnProfile.name,
    values: blank ? [] : [text],
    blanks: blank,
    from: { kind: "GRID" },
  }
}

function pickValue(columnProfile: ColumnProfileResponse, value: string | null | undefined, add: boolean) {
  const part = valuesPart(columnProfile, value)
  if (part)
    selection.value = addValues(selection.value, part, !add)
}

function removePart(index: number) {
  const ranges = selection.value.ranges.length
  selection.value = index < ranges ? removeRange(selection.value, index) : removeValues(selection.value, index - ranges)
}

function clear() {
  selection.value = { ...emptySelection(), anchor: selection.value.anchor, head: selection.value.anchor }
}

/** Opens a new Set value(s) with the selection; Delete starts it with Empty (null), typing with the typed value. */
async function setValue(start?: "erase" | string) {
  if (!current.value || !hasSelection(selection.value))
    return
  const value = start === undefined ? null : start === "erase" ? { kind: "NULL" as const, text: null } : { kind: "TEXT" as const, text: start }
  await workspace.newDraft(parts.value, value, start !== undefined && start !== "erase")
  clear()
}

function menuValueLabel(value: string | null | undefined) {
  if (value === null)
    return "null"
  if (value === undefined)
    return "…"
  return value.trim() === "" ? "blank" : `"${visible(value.length > 30 ? `${value.slice(0, 30)}…` : value)}"`
}

async function copy(value: string | null | undefined) {
  try {
    await navigator.clipboard.writeText(value ?? "")
  }
  catch {
    toast.error("Could not copy")
  }
}

const adding = computed(() => {
  const id = workspace.addingTo.value
  return id ? draftNames(dataset.value).get(id) : undefined
})

const tabs = [
  { id: "column", label: "Column", icon: Columns3 },
  { id: "history", label: "History", icon: History },
] as const
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col">
    <div class="flex shrink-0 flex-wrap items-center gap-x-3 gap-y-2 border-b px-3 py-1.5">
      <div class="text-muted-foreground flex items-center gap-2 text-sm">
        Version
        <Select :model-value="viewing" @update:model-value="showVersion(Number($event))">
          <SelectTrigger size="sm" class="text-foreground max-w-80" aria-label="Version">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            <SelectItem v-for="version in versions" :key="version.version" :value="version.version">
              v{{ version.version }} · {{ describeVersion(version) }}{{ version.current ? " (current)" : "" }}
            </SelectItem>
          </SelectContent>
        </Select>
      </div>
      <span class="text-muted-foreground hidden text-xs lg:inline">
        Drag, shift-click or ctrl/cmd-click to select cells; click row numbers or headers for whole rows or columns. Right-click a cell for more.
      </span>
      <div class="flex-1" />
      <Button
        variant="outline"
        size="icon-sm"
        :aria-label="panelOpen ? 'Hide side panel' : 'Show side panel'"
        :aria-expanded="panelOpen"
        :title="panelOpen ? 'Hide side panel' : 'Show side panel'"
        @click="panelOpen = !panelOpen"
      >
        <PanelRightClose v-if="panelOpen" />
        <PanelRightOpen v-else />
      </Button>
    </div>

    <CellBar :cell="focused" :column="focusedColumn" />

    <div v-if="!current" class="flex shrink-0 items-center gap-3 border-b bg-amber-50 px-3 py-1.5 text-sm text-amber-900 dark:bg-amber-500/15 dark:text-amber-100">
      <History class="size-4" />
      <span>Viewing version {{ viewing }} (read-only). The current version is {{ dataset.currentVersion }}.</span>
      <Button variant="outline" size="xs" @click="showVersion(dataset.currentVersion!)">
        Back to current
      </Button>
      <Button variant="outline" size="xs" @click="workspace.restore(viewing)">
        Restore this version
      </Button>
    </div>

    <div v-if="adding" class="bg-primary/10 flex shrink-0 items-center gap-3 border-b px-3 py-1.5 text-sm">
      <Plus class="size-4" />
      <span>Select cells to add to <strong>{{ adding }}</strong>, then click "Add to {{ adding }}" below.</span>
      <Button variant="ghost" size="xs" @click="workspace.openDraft(workspace.addingTo.value!)">
        Back to {{ adding }}
      </Button>
      <Button variant="ghost" size="xs" @click="workspace.addingTo.value = null">
        Cancel
      </Button>
    </div>

    <div v-if="workspace.shown.value" class="flex shrink-0 items-center gap-3 border-b bg-amber-50 px-3 py-1.5 text-sm text-amber-900 dark:bg-amber-500/15 dark:text-amber-100">
      <Eye class="size-4" />
      <span>Marked: {{ workspace.shown.value.label }}<template v-if="workspace.shown.value.version !== viewing"> (on version {{ workspace.shown.value.version }})</template>.</span>
      <Button variant="ghost" size="xs" @click="workspace.shown.value = null">
        <X /> Clear
      </Button>
    </div>

    <div class="flex min-h-0 flex-1 flex-col lg:flex-row">
      <div class="relative flex min-h-0 min-w-0 flex-1 flex-col">
        <DataGrid
          v-model:selection="selection"
          :dataset-id="dataset.id"
          :version="viewing"
          :columns="profile"
          :highlight="highlight"
          @focus-cell="focused = $event"
          @erase="setValue('erase')"
          @type="setValue($event)"
        >
          <template #cell-menu="{ cell, value, column: menuColumn }">
            <ContextMenuLabel class="text-muted-foreground truncate text-xs font-normal">
              {{ menuColumn.name }} · row {{ cell.row + 1 }}
            </ContextMenuLabel>
            <ContextMenuItem :disabled="!current || value === null || value === undefined" @select="pickValue(menuColumn, value, false)">
              <Equal /> Select every {{ menuValueLabel(value) }} in {{ menuColumn.name }}
            </ContextMenuItem>
            <ContextMenuItem
              v-if="hasSelection(selection)"
              :disabled="!current || value === null || value === undefined"
              @select="pickValue(menuColumn, value, true)"
            >
              <Plus /> Add every {{ menuValueLabel(value) }} to the selection
            </ContextMenuItem>
            <ContextMenuSeparator />
            <ContextMenuItem :disabled="!current" @select="setValue()">
              <PencilLine /> Set value(s)…
            </ContextMenuItem>
            <ContextMenuItem :disabled="value === undefined" @select="copy(value)">
              <Copy /> Copy value
            </ContextMenuItem>
          </template>
          <template #column-menu="{ column: menuColumn }">
            <ContextMenuLabel class="text-muted-foreground truncate text-xs font-normal">
              {{ menuColumn.name }} · whole column
            </ContextMenuLabel>
            <ContextMenuItem :disabled="!current" @select="setValue()">
              <PencilLine /> Set value(s)…
            </ContextMenuItem>
            <ContextMenuItem @select="copy(menuColumn.name)">
              <Copy /> Copy column name
            </ContextMenuItem>
          </template>
        </DataGrid>
        <div v-if="hasSelection(selection) && parts.length" class="pointer-events-none absolute inset-x-0 bottom-3 z-30 flex justify-center px-3">
          <SelectionBar :parts="parts" :version="viewing" @set-value="setValue()" @remove="removePart" @clear="clear" />
        </div>
      </div>
      <!-- v-show, not v-if: hiding keeps the panel's state. -->
      <aside v-show="panelOpen" class="bg-background flex h-[45%] min-h-0 shrink-0 flex-col border-t lg:h-auto lg:w-[380px] lg:border-t-0 lg:border-l">
        <Tabs v-model="tab" class="min-h-0 flex-1 gap-0">
          <!-- Underlined tabs, as the panel had before: shadcn's raised-pill look turned off. -->
          <TabsList class="h-auto w-full shrink-0 rounded-none border-b bg-transparent p-0">
            <TabsTrigger
              v-for="t in tabs"
              :key="t.id"
              :value="t.id"
              class="text-muted-foreground hover:text-foreground data-[state=active]:border-primary data-[state=active]:text-foreground dark:data-[state=active]:border-primary h-auto rounded-none border-0 border-b-2 border-transparent py-2.5 font-normal data-[state=active]:bg-transparent data-[state=active]:font-medium data-[state=active]:shadow-none dark:data-[state=active]:bg-transparent"
            >
              <component :is="t.icon" />
              {{ t.label }}
            </TabsTrigger>
          </TabsList>
          <TabsContent value="column" class="min-h-0 overflow-y-auto p-4">
            <ColumnPanel
              v-if="column"
              :dataset-id="dataset.id"
              :column="column"
              :pickable="current"
              @pick-value="(value, add) => pickValue(column!, value, add)"
            />
            <p v-else class="text-muted-foreground text-sm">
              Select a cell to see its column.
            </p>
          </TabsContent>
          <TabsContent value="history" class="min-h-0 overflow-y-auto p-4">
            <VersionHistory
              :versions="versions"
              :viewing="viewing"
              @view="showVersion"
              @restore="workspace.restore"
            />
          </TabsContent>
        </Tabs>
      </aside>
    </div>

    <footer class="text-muted-foreground flex h-7 shrink-0 items-center gap-4 border-t px-3 text-xs">
      <span class="tabular-nums">{{ (profile[0]?.rowCount ?? 0).toLocaleString() }} rows × {{ profile.length }} columns</span>
      <span>Version {{ viewing }}{{ current ? " (current)" : ` of ${dataset.currentVersion}` }}</span>
    </footer>
  </div>
</template>
