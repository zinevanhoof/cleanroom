import { createRouter, createWebHistory } from "vue-router"
import { loadMe } from "@/composables/useMe"

// The auth routes must match the `ui_url`s in infra/kratos/kratos.yml.
export const router = createRouter({
  history: createWebHistory(),
  routes: [
    // `header`: shown below the app's one AppHeader (see App.vue); the auth pages have their own full-screen layout.
    { path: "/", name: "home", component: () => import("@/views/LandingView.vue"), meta: { header: true } },
    { path: "/datasets", name: "datasets", component: () => import("@/views/DatasetsView.vue"), meta: { requiresAuth: true, header: true } },
    // The dataset page is a shell with browser-like tabs: the data, and each open scan and draft action. It has no app
    // header, to leave the window to the workspace; its back arrow leads to the datasets page, which has one.
    {
      path: "/datasets/:id",
      component: () => import("@/views/DatasetView.vue"),
      props: true,
      meta: { requiresAuth: true },
      children: [
        { path: "", name: "dataset", component: () => import("@/views/dataset/DataTab.vue") },
        { path: "scans/:scanId", name: "dataset-scan", component: () => import("@/views/dataset/ScanTab.vue"), props: true },
        { path: "actions/:actionId", name: "dataset-action", component: () => import("@/views/dataset/ActionTab.vue"), props: true },
      ],
    },
    { path: "/login", name: "login", component: () => import("@/views/auth/LoginView.vue") },
    { path: "/registration", name: "registration", component: () => import("@/views/auth/RegistrationView.vue") },
    { path: "/verification", name: "verification", component: () => import("@/views/auth/VerificationView.vue") },
    { path: "/recovery", name: "recovery", component: () => import("@/views/auth/RecoveryView.vue") },
    { path: "/settings", name: "settings", component: () => import("@/views/auth/SettingsView.vue") },
    { path: "/error", name: "error", component: () => import("@/views/auth/ErrorView.vue") },
  ],
})

// Signed-out visitors of dataset pages go to the landing page, which offers sign-in.
router.beforeEach(async (to) => {
  if (to.meta.requiresAuth && !(await loadMe().catch(() => null)))
    return { name: "home" }
})
