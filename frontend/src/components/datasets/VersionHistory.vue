<script setup lang="ts">
import type { VersionResponse } from "@/api/version"
import { Eye, History, RotateCcw } from "@lucide/vue"
import { ref } from "vue"
import { Button } from "@/components/ui/button"
import { describeVersion as describe } from "@/lib/versions"
import { formatDate } from "@/lib/format"

/**
 * The dataset's versions, newest first. Any version can be viewed (read-only) in the grid; restoring one makes a new
 * version with its data, so nothing is lost and a restore can be undone the same way.
 */
defineProps<{
  versions: VersionResponse[]
  /** The version shown in the grid. */
  viewing: number
}>()

const emit = defineEmits<{
  view: [version: number]
  restore: [version: number]
}>()

const confirming = ref<number>()
</script>

<template>
  <div class="flex flex-col gap-3">
    <div>
      <h3 class="font-semibold">
        History
      </h3>
      <p class="text-muted-foreground text-sm">
        Every action makes a new version. Restoring makes a new version too, so you can always go back. A restore waits for
        the jobs queued before it.
      </p>
    </div>
    <ol class="flex flex-col">
      <li
        v-for="(version, index) in versions"
        :key="version.version"
        class="relative flex gap-3 pl-1"
      >
        <!-- The circle sits in the item's vertical middle, with the line running through it to the versions above and
             below. The newest has no line above and the oldest (the upload) none below; both segments still take
             their space, so every circle stays centered. -->
        <div class="flex flex-col items-center">
          <span class="w-px flex-1" :class="index > 0 ? 'bg-border' : ''" />
          <span
            class="flex size-7 shrink-0 items-center justify-center rounded-full border text-xs font-semibold tabular-nums"
            :class="version.current ? 'bg-primary text-primary-foreground border-primary' : viewing === version.version ? 'border-primary' : 'bg-background'"
          >
            {{ version.version }}
          </span>
          <span class="w-px flex-1" :class="index < versions.length - 1 ? 'bg-border' : ''" />
        </div>
        <div class="flex min-w-0 flex-1 flex-col gap-1.5 py-2.5">
          <div class="flex flex-wrap items-baseline gap-x-2">
            <span class="text-sm font-medium">{{ describe(version) }}</span>
            <span v-if="version.current" class="text-primary text-xs font-medium">current</span>
            <span v-else-if="viewing === version.version" class="text-xs font-medium text-amber-600">viewing</span>
          </div>
          <span class="text-muted-foreground text-xs">{{ formatDate(version.createdAt) }}</span>
          <div v-if="!version.current" class="flex flex-wrap gap-1.5">
            <Button
              v-if="viewing !== version.version"
              variant="outline"
              size="xs"
              @click="emit('view', version.version)"
            >
              <Eye /> View
            </Button>
            <template v-if="confirming === version.version">
              <Button size="xs" @click="emit('restore', version.version); confirming = undefined">
                <RotateCcw /> Restore as new version
              </Button>
              <Button variant="ghost" size="xs" @click="confirming = undefined">
                Cancel
              </Button>
            </template>
            <Button v-else variant="outline" size="xs" @click="confirming = version.version">
              <History /> Restore…
            </Button>
          </div>
          <Button
            v-else-if="viewing !== version.version"
            variant="outline"
            size="xs"
            class="w-fit"
            @click="emit('view', version.version)"
          >
            <Eye /> Back to current
          </Button>
        </div>
      </li>
    </ol>
  </div>
</template>
