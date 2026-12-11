# cleanroom frontend

Vue 3 + TypeScript + Vite, styled with Tailwind CSS and shadcn-vue components (`src/components/ui/`). See the
repository's [README](../README.md) for what the app does and how to run the whole stack.

```sh
npm install
npm run dev      # http://localhost:5173; needs the backend on :8080 and Kratos on :4433
npm run build    # type-check (vue-tsc) and build into dist/
```

In development, Vite proxies `/api` to the backend and `/kratos` to Kratos's public API, so the browser only talks to
one origin and no CORS is needed.

- `src/api/`: one file per backend feature (`dataset`, `version`, `scan`, `action`, `auth`, `error`) with the same
  `*Request` / `*Response` types as the backend's `api` package, and the calls for its endpoints. Keep them in step
  with the backend.
- `src/lib/api.ts`: the fetch wrapper (sends the `X-XSRF-TOKEN` header from the `XSRF-TOKEN` cookie).
- `src/views/`: the landing page, the dataset list, the dataset view (spreadsheet, column profile, scan panel, version
  history) and the Kratos self-service flows under `auth/`.
- `src/components/datasets/`: the upload zone, data grid, column panel, the disguised-nulls scan panel and the version
  history.
