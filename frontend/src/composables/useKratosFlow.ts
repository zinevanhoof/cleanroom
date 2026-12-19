import type { UiContainer } from "@ory/kratos-client-fetch";
import type { Ref } from "vue";
import { ResponseError } from "@ory/kratos-client-fetch";
import { ref, shallowRef, watch } from "vue";
import { useRoute, useRouter } from "vue-router";

interface Flow {
  id: string;
  ui: UiContainer;
}

interface KratosErrorBody {
  ui?: UiContainer;
  error?: { id?: string; message?: string; reason?: string };
  redirect_browser_to?: string;
}

/**
 * Loads the Kratos flow named in `?flow=` (or creates a new one), keeps the URL in sync so a
 * refresh resumes the same flow, and turns Kratos' error responses into navigation or form errors.
 */
export function useKratosFlow<T extends Flow>(api: {
  create: () => Promise<T>;
  get: (id: string) => Promise<T>;
}) {
  const route = useRoute();
  const router = useRouter();
  const routeName = route.name;
  const flow = shallowRef<T>() as Ref<T | undefined>;
  const loading = ref(false);
  const error = ref<string>();

  async function load(forceNew = false) {
    const id = forceNew ? undefined : route.query.flow;
    error.value = undefined;
    try {
      flow.value =
        typeof id === "string" ? await api.get(id) : await api.create();
      if (route.query.flow !== flow.value.id)
        await router.replace({
          query: { ...route.query, flow: flow.value.id },
        });
    } catch (e) {
      await handleError(e);
    }
  }

  async function handleError(e: unknown) {
    if (!(e instanceof ResponseError)) throw e;
    const body: KratosErrorBody = await e.response.json().catch(() => ({}));

    // A late response for a page we already navigated away from must not redirect again.
    if (route.name !== routeName) return;

    // Validation errors: Kratos returns the same flow with messages attached to its nodes.
    if (e.response.status === 400 && body.ui) {
      flow.value = body as unknown as T;
      return;
    }

    switch (body.error?.id) {
      case "session_already_available":
        await router.push({ name: "home" });
        return;
      case "session_inactive":
        await router.push({ name: "login" });
        return;
      case "browser_location_change_required":
      case "session_refresh_required":
        if (body.redirect_browser_to) {
          window.location.href = body.redirect_browser_to;
          return;
        }
        break;
      case "self_service_flow_expired":
      case "security_csrf_violation":
        await load(true);
        return;
    }

    // Unknown or expired flow id in the URL: start over with a fresh flow.
    if (e.response.status === 404 || e.response.status === 410) {
      await load(true);
      return;
    }

    error.value =
      body.error?.reason ??
      body.error?.message ??
      "Something went wrong. Please try again.";
  }

  /** Runs a flow update; on a validation error the returned flow (with messages) replaces the current one. */
  async function submit<R>(
    update: (flow: T) => Promise<R>,
  ): Promise<R | undefined> {
    if (!flow.value || loading.value) return undefined;
    loading.value = true;
    error.value = undefined;
    try {
      return await update(flow.value);
    } catch (e) {
      await handleError(e);
      return undefined;
    } finally {
      loading.value = false;
    }
  }

  // Kratos (or our own router.push) may point the same page at a different flow. Only react while
  // this page's route is active: when navigating to another flow page (e.g. recovery -> settings),
  // the new `?flow=` belongs to that page and must not be loaded as one of ours.
  watch(
    () => route.query.flow,
    (id) => {
      if (
        route.name === routeName &&
        typeof id === "string" &&
        id !== flow.value?.id
      )
        load();
    },
  );

  load();

  return { flow, loading, error, submit, reload: () => load(true) };
}
