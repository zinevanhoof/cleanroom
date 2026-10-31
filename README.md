# cleanroom

Upload a tabular file, get a profile of every column, then clean it.

- `frontend/`: Vue + Vite app (sign-in via Ory Kratos, upload, dataset pages)
- `backend/`: Spring Boot API (`cleanroom-api`) and worker (`cleanroom-worker`), one Gradle build
- `infra/compose.yaml`: local Postgres, RabbitMQ, Garage (S3), Ory Kratos and a mail catcher

## Run it locally

```sh
cd backend && ./gradlew :cleanroom-api:bootRun      # :8080, starts infra/compose.yaml and migrates the DB
cd backend && ./gradlew :cleanroom-worker:bootRun   # :8081, consumes profile jobs
cd frontend && npm install && npm run dev           # http://localhost:5173
```

Sign up at http://localhost:5173 (verification codes arrive in the mail UI at http://localhost:4436), then
drop a CSV, TSV, Parquet, JSON or Excel file (up to 1 GB) on the home page. The dataset page follows the upload
through queued → profiling → ready and then shows a profile for each column: null and blank shares, distinct
values, samples, how many values parse as each type, the detected type, and spelling variants such as
Belgium / belgium / Belgie. A messy sample file is in
[backend/cleanroom-worker/src/test/resources/fixtures/customers.csv](backend/cleanroom-worker/src/test/resources/fixtures/customers.csv).

How it works: the browser uploads straight to Garage with a presigned URL. The API confirms the upload and
publishes a `DatasetUploaded` event (Spring Modulith outbox → RabbitMQ exchange `cleanroom.jobs`, routing key
`profile`). The worker loads the file into DuckLake (catalog in Postgres, parquet in the `lake` bucket) as the
dataset's first version and profiles it with DuckDB.

## Local infrastructure

`./gradlew :cleanroom-api:bootRun` starts the compose stack automatically (Spring Boot Docker Compose).
To start it by hand:

```sh
docker compose -f infra/compose.yaml up -d
```

| Service    | URL                                  | Notes                                              |
|------------|--------------------------------------|----------------------------------------------------|
| Garage S3  | http://localhost:3900                | region `garage`, path-style; key in compose.yaml   |
| Garage admin | http://localhost:3903              | bearer token `GARAGE_ADMIN_TOKEN` in compose.yaml  |
| Kratos     | http://localhost:4433 (public), :4434 (admin) | browsers use it via http://localhost:5173/kratos |
| Mail UI    | http://localhost:4436                | verification and recovery codes                    |
| RabbitMQ   | amqp://localhost:5672                | `myuser` / `secret`                                |
| Postgres   | localhost:5432                       | `mydatabase`, `myuser` / `secret`; Kratos has its own `kratos` database |

### Garage buckets

Garage creates its default key and the `uploads` bucket at startup (`--single-node --default-bucket`).
The `garage-init` service ([infra/garage/init.sh](infra/garage/init.sh)) then:

- creates `lake` (DuckLake parquet data, all versions) and `exports` (cleaned data) and grants the default key on them;
- sets CORS on `uploads` so the frontend (`http://localhost:5173`) can `PUT` presigned uploads directly
  (methods PUT/GET/HEAD, `ETag` exposed).

It is idempotent and stays running (healthy once done), so `docker compose up --wait`, which Spring Boot uses, waits for the buckets. Garage keeps no volume in dev, so a recreated Garage container starts empty; rerun the init with:

```sh
docker compose -f infra/compose.yaml restart garage-init
```
