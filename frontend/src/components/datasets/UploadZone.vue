<script setup lang="ts">
import { CircleAlert, LoaderCircle, Upload } from "@lucide/vue"
import { computed, ref } from "vue"
import { RouterLink, useRouter } from "vue-router"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Button } from "@/components/ui/button"
import { Card, CardContent } from "@/components/ui/card"
import { Progress } from "@/components/ui/progress"
import { useMe } from "@/composables/useMe"
import { confirmDataset, createDataset, uploadToPresignedUrl } from "@/api/dataset"
import { formatBytes } from "@/lib/format"

type Failure =
  | { kind: "invalid", message: string }
  | { kind: "create" | "upload", message: string }
  | { kind: "confirm", message: string, datasetId: string }

const router = useRouter()
const { me } = useMe()

const dragging = ref(false)
const step = ref<"idle" | "creating" | "uploading" | "confirming">("idle")
const progress = ref(0)
const fileName = ref<string>()
const failure = ref<Failure>()
const input = ref<HTMLInputElement>()

const busy = computed(() => step.value !== "idle")
const extensions = computed(() => me.value?.limits.allowedExtensions ?? [])
const accept = computed(() => extensions.value.map(extension => `.${extension}`).join(","))

const failureTitle: Record<Failure["kind"], string> = {
  invalid: "This file can't be uploaded",
  create: "Couldn't start the upload",
  upload: "Upload failed",
  confirm: "Couldn't finish the upload",
}

function validate(file: File): string | undefined {
  const limits = me.value!.limits
  const extension = file.name.includes(".") ? file.name.split(".").pop()!.toLowerCase() : ""
  if (!limits.allowedExtensions.includes(extension))
    return `Only ${limits.allowedExtensions.map(e => `.${e}`).join(", ")} files are supported.`
  if (file.size === 0)
    return "The file is empty."
  if (file.size > limits.maxFileBytes)
    return `The file is ${formatBytes(file.size)}; the limit is ${formatBytes(limits.maxFileBytes)}.`
  return undefined
}

async function start(file: File) {
  if (busy.value)
    return
  failure.value = undefined
  fileName.value = file.name
  const invalid = validate(file)
  if (invalid) {
    failure.value = { kind: "invalid", message: invalid }
    return
  }

  step.value = "creating"
  let upload
  try {
    upload = await createDataset(file)
  }
  catch (e) {
    return fail({ kind: "create", message: (e as Error).message })
  }

  step.value = "uploading"
  progress.value = 0
  try {
    await uploadToPresignedUrl(file, upload.uploadUrl, upload.headers, (fraction) => {
      progress.value = Math.round(fraction * 100)
    })
  }
  catch (e) {
    return fail({ kind: "upload", message: (e as Error).message })
  }

  await confirm(upload.datasetId)
}

async function confirm(datasetId: string) {
  step.value = "confirming"
  failure.value = undefined
  try {
    await confirmDataset(datasetId)
  }
  catch (e) {
    return fail({ kind: "confirm", message: (e as Error).message, datasetId })
  }
  step.value = "idle"
  await router.push({ name: "dataset", params: { id: datasetId } })
}

function fail(value: Failure) {
  failure.value = value
  step.value = "idle"
}

function onDrop(event: DragEvent) {
  dragging.value = false
  const file = event.dataTransfer?.files[0]
  if (file)
    start(file)
}

function onPick(event: Event) {
  const target = event.target as HTMLInputElement
  const file = target.files?.[0]
  target.value = "" // so picking the same file again still fires change
  if (file)
    start(file)
}
</script>

<template>
  <Card v-if="me === null" class="items-center py-12 text-center">
    <CardContent class="flex flex-col items-center gap-4">
      <Upload class="text-muted-foreground size-8" />
      <div>
        <p class="font-medium">
          Sign in to upload a dataset
        </p>
        <p class="text-muted-foreground text-sm">
          Your files stay private to your account.
        </p>
      </div>
      <div class="flex gap-2">
        <Button as-child>
          <RouterLink :to="{ name: 'login' }">
            Sign in
          </RouterLink>
        </Button>
        <Button variant="outline" as-child>
          <RouterLink :to="{ name: 'registration' }">
            Create an account
          </RouterLink>
        </Button>
      </div>
    </CardContent>
  </Card>

  <div v-else-if="me" class="flex flex-col gap-4">
    <div
      class="flex flex-col items-center justify-center gap-3 rounded-xl border-2 border-dashed px-6 py-12 text-center transition-colors"
      :class="dragging ? 'border-primary bg-primary/5' : 'border-border'"
      @dragover.prevent="dragging = !busy"
      @dragleave="dragging = false"
      @drop.prevent="onDrop"
    >
      <template v-if="!busy">
        <Upload class="text-muted-foreground size-8" />
        <p class="font-medium">
          Drop a file here, or
          <Button type="button" variant="link" class="h-auto p-0 text-base underline" @click="input?.click()">
            choose one
          </Button>
        </p>
        <p class="text-muted-foreground text-sm">
          CSV, TSV, Parquet, JSON or Excel, up to {{ formatBytes(me.limits.maxFileBytes) }}
        </p>
        <input ref="input" type="file" class="hidden" :accept="accept" @change="onPick">
      </template>

      <div v-else class="flex w-full max-w-sm flex-col gap-3">
        <p class="truncate font-medium">
          {{ fileName }}
        </p>
        <template v-if="step === 'uploading'">
          <Progress :model-value="progress" />
          <p class="text-muted-foreground text-sm">
            Uploading… {{ progress }}%
          </p>
        </template>
        <p v-else class="text-muted-foreground flex items-center justify-center gap-2 text-sm">
          <LoaderCircle class="size-4 animate-spin" />
          {{ step === 'creating' ? 'Preparing upload…' : 'Finishing upload…' }}
        </p>
      </div>
    </div>

    <Alert v-if="failure" variant="destructive">
      <CircleAlert />
      <AlertTitle>{{ failureTitle[failure.kind] }}</AlertTitle>
      <AlertDescription class="flex flex-col items-start gap-2">
        <span>{{ failure.message }}</span>
        <Button
          v-if="failure.kind === 'confirm'"
          size="sm"
          variant="outline"
          @click="confirm(failure.datasetId)"
        >
          Try again
        </Button>
      </AlertDescription>
    </Alert>
  </div>
</template>
