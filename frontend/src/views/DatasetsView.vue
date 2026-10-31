<script setup lang="ts">
import type { Dataset } from "@/lib/datasets"
import { CircleAlert } from "@lucide/vue"
import { onMounted, ref } from "vue"
import { RouterLink } from "vue-router"
import AppHeader from "@/components/AppHeader.vue"
import PhaseBadge from "@/components/datasets/PhaseBadge.vue"
import { Alert, AlertDescription } from "@/components/ui/alert"
import { Button } from "@/components/ui/button"
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table"
import { listDatasets } from "@/lib/datasets"
import { formatBytes, formatDate } from "@/lib/format"

const datasets = ref<Dataset[]>()
const error = ref<string>()

onMounted(async () => {
  try {
    datasets.value = await listDatasets()
  }
  catch (e) {
    error.value = (e as Error).message
  }
})
</script>

<template>
  <div class="flex min-h-svh flex-col">
    <AppHeader />
    <main class="mx-auto flex w-full max-w-5xl flex-1 flex-col gap-6 px-4 py-10">
      <div class="flex items-center justify-between">
        <h1 class="text-2xl font-semibold tracking-tight">
          Datasets
        </h1>
        <Button as-child>
          <RouterLink :to="{ name: 'home' }">
            Upload
          </RouterLink>
        </Button>
      </div>

      <Alert v-if="error" variant="destructive">
        <CircleAlert />
        <AlertDescription>{{ error }}</AlertDescription>
      </Alert>

      <p v-else-if="datasets?.length === 0" class="text-muted-foreground rounded-xl border border-dashed p-10 text-center">
        No datasets yet.
        <RouterLink :to="{ name: 'home' }" class="text-primary underline underline-offset-4">
          Upload your first file
        </RouterLink>
      </p>

      <div v-else-if="datasets" class="rounded-lg border">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Name</TableHead>
              <TableHead>Format</TableHead>
              <TableHead class="text-right">
                Size
              </TableHead>
              <TableHead>Uploaded</TableHead>
              <TableHead>Status</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="dataset in datasets" :key="dataset.id">
              <TableCell class="font-medium">
                <RouterLink :to="{ name: 'dataset', params: { id: dataset.id } }" class="hover:underline">
                  {{ dataset.name }}
                </RouterLink>
              </TableCell>
              <TableCell class="uppercase">
                {{ dataset.fileFormat }}
              </TableCell>
              <TableCell class="text-right tabular-nums">
                {{ formatBytes(dataset.sizeBytes) }}
              </TableCell>
              <TableCell>{{ formatDate(dataset.createdAt) }}</TableCell>
              <TableCell>
                <PhaseBadge :phase="dataset.phase" />
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </div>
    </main>
  </div>
</template>
