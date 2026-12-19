<script setup lang="ts">
import type { ActionResponse } from "@/api/action"
import { CircleAlert, CircleCheck, LoaderCircle, Table2 } from "@lucide/vue"
import { computed, ref, watch } from "vue"
import { getAction } from "@/api/action"
import SetValueBuilder from "@/components/datasets/SetValueBuilder.vue"
import { Alert, AlertDescription } from "@/components/ui/alert"
import { Button } from "@/components/ui/button"
import { useWorkspace } from "@/composables/useWorkspace"
import { ApiError } from "@/lib/api"

/**
 * An action's tab: a draft's builder (also while it is being applied). An action that was applied or deleted has no
 * tab; opened by its link it says so.
 */
const props = defineProps<{ id: string, actionId: string }>()

const workspace = useWorkspace()
const dataset = workspace.dataset

const action = ref<ActionResponse>()
const error = ref<string>()

const open = computed(() => dataset.value.drafts.find(draft => draft.id === props.actionId))

async function load() {
  try {
    action.value = await getAction(props.id, props.actionId)
    error.value = undefined
  }
  catch (e) {
    error.value = e instanceof ApiError && e.status === 404 ? "This draft was deleted." : (e as Error).message
  }
}

// Read again when its state changes: applying, back to a draft when applying failed, or applied.
watch(() => open.value?.status ?? "closed", () => void load(), { immediate: true })
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col">
    <div v-if="error" class="mx-auto mt-10 flex max-w-md flex-col items-center gap-3 text-center">
      <Alert>
        <CircleAlert />
        <AlertDescription>{{ error }}</AlertDescription>
      </Alert>
      <Button variant="outline" size="sm" @click="workspace.openData()">
        <Table2 /> Back to the data
      </Button>
    </div>

    <template v-else-if="action">
      <!-- Keyed by status: when applying ends (or fails) the builder starts over from what was saved. -->
      <SetValueBuilder
        v-if="action.type === 'SET_VALUE' && (action.status === 'DRAFT' || action.status === 'APPLYING')"
        :key="`${action.id}:${action.status}`"
        :action="action"
        @changed="action = $event"
      />
      <div v-else class="mx-auto mt-10 flex max-w-md flex-col items-center gap-3 text-center text-sm">
        <CircleCheck v-if="action.status === 'APPLIED'" class="size-6 text-emerald-600" />
        <CircleAlert v-else class="text-destructive size-6" />
        <p v-if="action.status === 'APPLIED'">
          Applied: it made version {{ action.resultVersion }} ({{ (action.cellsChanged ?? 0).toLocaleString() }} cells changed).
        </p>
        <p v-else>
          This action failed{{ action.message ? `: ${action.message}` : "." }}
        </p>
        <Button variant="outline" size="sm" @click="workspace.openData()">
          <Table2 /> Back to the data
        </Button>
      </div>
    </template>

    <div v-else class="text-muted-foreground flex flex-1 items-center justify-center gap-2 text-sm">
      <LoaderCircle class="size-4 animate-spin" /> Loading…
    </div>
  </div>
</template>
