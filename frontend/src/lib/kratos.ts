import type { ContinueWith, UiContainer, UiNode, UiText } from "@ory/kratos-client-fetch"
import { Configuration, FrontendApi } from "@ory/kratos-client-fetch"

// Kratos' public API is reached through the Vite proxy (/kratos -> localhost:4433), so the
// browser stays same-origin. `Accept: application/json` makes browser flows return JSON
// instead of redirecting, which is what a SPA wants.
export const kratos = new FrontendApi(
  new Configuration({
    basePath: "/kratos",
    credentials: "include",
    headers: { Accept: "application/json" },
  }),
)

interface FlowLike {
  ui: UiContainer
}

function findNode(flow: FlowLike, name: string): UiNode | undefined {
  return flow.ui.nodes.find(node => "name" in node.attributes && node.attributes.name === name)
}

export function nodeValue(flow: FlowLike, name: string): string | undefined {
  const node = findNode(flow, name)
  if (!node || !("value" in node.attributes))
    return undefined
  const value = node.attributes.value
  return typeof value === "string" && value !== "" ? value : undefined
}

export function csrfToken(flow: FlowLike): string {
  return nodeValue(flow, "csrf_token") ?? ""
}

export function nodeMessages(flow: FlowLike, name: string): UiText[] {
  return findNode(flow, name)?.messages ?? []
}

/** Kratos' instruction for where the browser should go next, if it gave one. */
export function nextStep(continueWith: ContinueWith[] | undefined) {
  for (const item of continueWith ?? []) {
    switch (item.action) {
      case "show_verification_ui":
        return { name: "verification", flow: item.flow.id } as const
      case "show_settings_ui":
        return { name: "settings", flow: item.flow.id } as const
      case "show_recovery_ui":
        return { name: "recovery", flow: item.flow.id } as const
    }
  }
  return undefined
}
