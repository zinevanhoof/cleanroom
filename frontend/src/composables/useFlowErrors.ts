import type { UiContainer } from "@ory/kratos-client-fetch"
import type { FormContext, GenericObject, Path } from "vee-validate"
import { onMounted, watch } from "vue"
import { nodeMessages } from "@/lib/kratos"

/**
 * Shows Kratos' per-field messages as vee-validate field errors, so a `FieldError` renders both
 * the zod schema's errors and the server's. `nodes` maps a form field to the Kratos node it is
 * submitted as, e.g. `{ email: "traits.email" }`.
 */
export function useFlowErrors<TValues extends GenericObject>(
  form: Pick<FormContext<TValues>, "setFieldError">,
  flow: () => { ui: UiContainer },
  nodes: Partial<Record<Path<TValues>, string>>,
) {
  function apply() {
    for (const [field, node] of Object.entries(nodes) as [Path<TValues>, string][])
      form.setFieldError(field, nodeMessages(flow(), node).map(m => m.text))
  }

  // Fields register with the form while the template mounts, so the first flow is applied then.
  onMounted(apply)
  // Kratos answers each rejected submit with a fresh flow carrying that attempt's messages.
  watch(flow, apply)
}
