import { createRouter, createWebHistory } from "vue-router"

// The auth routes must match the `ui_url`s in infra/kratos/kratos.yml.
export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: "/", name: "home", component: () => import("@/views/LandingView.vue") },
    { path: "/login", name: "login", component: () => import("@/views/auth/LoginView.vue") },
    { path: "/registration", name: "registration", component: () => import("@/views/auth/RegistrationView.vue") },
    { path: "/verification", name: "verification", component: () => import("@/views/auth/VerificationView.vue") },
    { path: "/recovery", name: "recovery", component: () => import("@/views/auth/RecoveryView.vue") },
    { path: "/settings", name: "settings", component: () => import("@/views/auth/SettingsView.vue") },
    { path: "/error", name: "error", component: () => import("@/views/auth/ErrorView.vue") },
  ],
})
