# cleanroom

> **Work in progress.** cleanroom runs locally but is not finished: it finds one kind of problem so far, has no
> export yet, and its API, database schema and storage format can still change without migrations. See
> [Not done yet](#not-done-yet).

## Demo
https://github.com/user-attachments/assets/b07f400a-fdfc-4769-b907-a4b5c786200b

Upload a table, see what is in every column, find the values that are wrong, and fix them one reviewed step at a
time, with every step kept as a version you can go back to.

The first kind of problem it finds is **disguised nulls**: cells that look filled but mean "no value", such as
`n/a`, `-`, `onbekend`, `à définir`, `0000-00-00`, `999` in an age column or `1900-01-01` as a birth date. They are
the hardest to catch with rules because every dataset spells them differently, in several languages. cleanroom
finds them with SQL rules, a trained placeholder detector and an LLM. The user decides what happens to them.

- [`frontend/`](frontend/): Vue 3 + Vite + TypeScript app: sign-in, upload, a spreadsheet viewer with a per-column
  profile, scan results to pick from, version history.
- [`backend/`](backend/): one Spring Boot 4 app (`cleanroom-app`, Java 25) that serves the API and runs the jobs.
- [`detector/`](detector/): the placeholder detector: a Rust service and the Python pipeline that trains its model.
- [`infra/`](infra/): Docker Compose for local Postgres, Garage (S3), Ory Kratos, the detector, a mail catcher and
  pgAdmin; and the script that starts the local LLM.

## What a user does

1. **Upload** a CSV, TSV, TXT, Parquet, JSON (also JSONL/NDJSON) or Excel (.xlsx) file, up to 1 GB.
2. **Look**: once it is loaded, the dataset opens as a spreadsheet. Each column has a profile: nulls, blank strings,
   distinct values, the most common values and its **shapes**.
3. **Scan**: "find disguised nulls" in all columns or the ones you tick. The scan lists candidate values per column, each
   with a verdict (placeholder or not) and, for text columns, the detector's score.
4. **Act**: tick values from the scan and set them to empty (NULL) or replace them with another value. Each action
   makes a new version.
5. **Go back**: the history lists every version and the action that made it; restoring an older version is itself
   an action and makes a new version.

Values keep the types the file gave them: Parquet, JSON and Excel keep theirs, and CSV/TSV/TXT columns stay text
exactly as written. Nothing is guessed. A shape is the value with upper-case letters as `A`, other letters as `a` and
digits as `9` (`1985-03-12` → `9999-99-99`, `Gent` → `Aaaa`). Shapes show what a column normally looks like, so the
odd value out stands out.

## How it works

### Upload, ingest and profile

The browser uploads the file straight to Garage with a presigned PUT, so the app never streams the file. The API
then checks the object, marks the dataset uploaded and queues a PROFILE job. The worker loads the file with DuckDB
into **DuckLake** (catalog in Postgres, Parquet in the `lake` bucket) as table `ds_<id>`, and profiles every column.
That is **version 1**.

The frontend follows progress through a server-sent event stream. It then reads the profile and pages of rows. The
rows endpoint reads one version's snapshot by rowid range, so a page only touches the Parquet row groups that hold it.

### Scans and actions are separate

Looking and changing are kept apart:

- A **scan** reads one version and stores what it found. It never writes to the lake and makes no version; its
  DuckDB session has the lake attached read-only. A dataset can have any number of open scans, each in its own tab,
  and one scan can feed several actions: some values set to NULL, others to another value.
- An **action** is applied to the current version and makes exactly one new version: `SET_VALUE` (set cells to NULL,
  a blank string or a given text) or `RESTORE` (go back to an earlier version). A `SET_VALUE` is built as a draft
  from **parts**, each from its own source: values ticked in a scan, cells selected in the grid, typed values, or
  whole rows and columns. Applying it never reads the scan again. Some parts follow the data, such as typed values
  or whole columns, and are checked again on whatever version is current. Others are tied to the version they were
  picked on, such as a scan's values or a range of rows. If a newer version exists, those are refused as stale and
  the draft offers to scan or select again.
- Every version after the first is one DuckLake snapshot, tagged with the action that made it. A retried job finds
  its own commit instead of applying twice. Only the changed columns are profiled again; the other profiles are
  copied. Restoring rewrites the table with the old snapshot's rows, and the history stays intact.

This keeps the AI's part advisory: a scan only suggests, and nothing changes until the user picks values and starts
an action. It also makes each scan or action type a small plug-in. A scan type is a `ScanKind` bean with its result
record, and an action type is an `ActionKind` bean with its params record; the lifecycle, jobs, versions and API are
shared.

### Finding disguised nulls

Per column of the scan's version (`scan/disguisednulls`):

1. **Text or not.** The LLM classifies each text column as TEXT (words: names, cities, categories, comments) or OTHER
   (numbers, dates, codes) from its name and shapes. Typed columns are OTHER without asking.
2. **Candidates from SQL**, for every column:
   - values with no letter or digit;
   - values with a rare shape in a column that has a usual one;
   - the most frequent repeated values;
   - **known markers**: about 4,400 placeholder spellings from the detector's corpus, compared case-, accent- and
     punctuation-insensitively (`N.v.t.` = `nvt`), and their typos (one edit, for keys of 6+ characters).
3. **Candidates from the placeholder detector**, for TEXT columns: every distinct value is scored, and the best 50
   per column become candidates too.
4. **The LLM's verdict.** It sees the column's shapes with examples and all candidates, and answers with the
   placeholders only. The answer is a JSON schema whose enum is exactly the values shown, so it cannot invent or
   misspell one.

Columns can have millions of distinct values, so nothing holds a whole column in memory. The worker streams values
into an NDJSON request file, the detector embeds big columns a block at a time, and the worker reads the answer
score by score, keeping only each column's best values.

**Why a detector, and not just rules or the LLM?** Rules and marker lists only catch spellings someone wrote down.
Real tables say "nog te bepalen", "pas renseigné" or "k.A.", in Dutch, French, German and English, with typos. An LLM
recognizes those, but it cannot read every value of a column with 100,000 distinct values, and asking it per value
would take hours. The detector is the fast, cheap filter in between: it ranks all values on the CPU (~100K values/s)
so the LLM only has to judge a short list.

**How the detector works** ([detector/README.md](detector/README.md) has the details and the numbers): each value is
lower-cased and embedded with a static embedding model. That model is Potion multilingual, further trained with
Tokenlearn on table values with Qwen3-Embedding-4B as teacher, and trimmed to the nl/fr/de/en vocabulary. Three
signals are z-scored within the column:

- a logistic-regression classifier on the vector;
- **isolation**: how far the value sits from its nearest neighbours in the column;
- the value's frequency.

A second logistic regression combines them, plus a punctuation-only signal, with weights that depend on the column's
size. On test tables from websites and placeholder concepts never seen in training it reaches AP 0.857 and recall@20
96%. Letting the LLM rerank the detector's top 30 raised AP from 0.891 to 0.937 in a separate measurement, which is
why the worker shows the detector's candidates to the LLM. The service is written in Rust (axum, model2vec-rs) and
runs the model as int8 in about 250 MB. Numbers and dates are left to the SQL rules: an embedding cannot know that
`999` is impossible for an age.

### LLM use

The worker talks to any **OpenAI-compatible** server through Spring AI (`LLM_BASE_URL` including `/v1`, `LLM_MODEL`,
`LLM_API_KEY`, `LLM_TIMEOUT`). It asks two questions per column: TEXT or OTHER, and which of these values are
placeholders. Both are answered at temperature 0, in a JSON schema, with thinking turned off. The prompts are not
written for one model, but choosing a model that judges well enough is up to you. It was developed and measured with
Bonsai 2 27B, running locally in llama.cpp's `llama-server`.

The LLM is optional. When it cannot be reached or answers badly, the scan still finishes: TEXT columns are decided by
a word rule (≥ 20 filled cells, ≥ 70% of distinct values are words), and the candidates are reported without a
verdict, with the detector's top picks added. When the detector is down, the LLM judges the SQL candidates alone. The
result says which of the two was missing.

Locally, `bootRun` starts `llama-server` through [infra/llm/start.sh](infra/llm/start.sh) when
[infra/llm/llm.env](infra/llm/llm.env.example) exists (copy `llm.env.example` and set the server binary and model
file). The server keeps running after the app stops; `./gradlew :cleanroom-app:stopLlm` stops it. Another server
(Ollama, vLLM, a hosted API) needs no `llm.env`: set the `LLM_*` variables instead.

### Jobs

There is no message broker. A job is a row in the `job` table, queued in the same transaction as the request that
makes it. The app's worker threads claim the oldest queued job with `SELECT … FOR UPDATE SKIP LOCKED`, keep a
heartbeat while it runs, and write every result conditionally on still owning it. A reaper on every instance requeues
jobs whose heartbeat stopped, and fails them after three attempts. A failed scan or action fails only itself, never
the dataset. Each job works in its own on-disk DuckDB, and no database transaction is held during DuckDB work. The
same jar can run as a web-only instance (`cleanroom.worker.enabled=false`) next to instances that run jobs.

Limits are enforced in the database: one active job per dataset (a partial unique index) and a per-user maximum
(an advisory lock around the count).

### Auth and API

Sign-up, sign-in, verification and recovery are Ory Kratos self-service flows rendered by the frontend. The API is
stateless: it checks the `ory_kratos_session` cookie against Kratos (cached for 60 s) and scopes every dataset lookup
to its owner. CSRF uses Spring's SPA setup. In development, Vite proxies `/api` and `/kratos`, so the browser stays
same-origin and no CORS is configured.

The request and response bodies are records in the backend's `api` package, mirrored one-to-one in
`frontend/src/api/`. Stored JSON (scan results, action params, profiles) is never sent as is; responses copy it, so a
storage format can change without changing the API.

## Run it locally

Requirements: Docker, JDK 25, Node, network access on first run (DuckDB downloads its extensions into `~/.duckdb`).
Optional: an LLM (see above).

The placeholder detector is optional. Its Docker image is built from trained model files that are not in git
(`detector/models/`, made with the scripts in [detector/](detector/README.md)), so it is in the compose profile
`detector`. `bootRun` turns that profile on when the `cleanroom-detector` image or those files exist, and otherwise
starts everything else; scans then run without the detector. `SPRING_DOCKER_COMPOSE_PROFILES_ACTIVE`, when set,
decides instead.

```sh
cd backend && ./gradlew :cleanroom-app:bootRun   # :8080, starts infra/compose.yaml (and the local LLM), migrates the DB
cd frontend && npm install && npm run dev        # http://localhost:5173
```

Sign up at http://localhost:5173 (verification codes arrive in the mail UI at http://localhost:4436) and drop a file
on the home page. Two sample files are in
[backend/cleanroom-app/src/test/resources/fixtures/](backend/cleanroom-app/src/test/resources/fixtures/):
`customers.csv` is generally messy, and `placeholders.csv` has disguised nulls with known counts.

### Local infrastructure

`bootRun` starts the compose stack itself (Spring Boot Docker Compose). To start it by hand:

```sh
docker compose -f infra/compose.yaml up -d                      # without the detector
docker compose -f infra/compose.yaml --profile detector up -d   # with it
```

| Service      | URL                                           | Notes                                                                   |
| ------------ | --------------------------------------------- | ----------------------------------------------------------------------- |
| Garage S3    | http://localhost:3900                         | region `garage`, path-style; buckets `uploads`, `lake`, `exports`       |
| Garage admin | http://localhost:3903                         | bearer token `GARAGE_ADMIN_TOKEN` in compose.yaml                       |
| Kratos       | http://localhost:4433 (public), :4434 (admin) | browsers use it via http://localhost:5173/kratos                        |
| Mail UI      | http://localhost:4436                         | verification and recovery codes                                         |
| Postgres     | localhost:5432                                | `mydatabase`, `myuser` / `secret`; Kratos has its own `kratos` database |
| pgAdmin      | http://localhost:5050                         | no login; the server is pre-registered, password `secret`               |
| Detector     | http://localhost:8095                         | `POST /score`; compose profile `detector`                               |
| LLM          | http://localhost:8090/v1                      | not in compose; started by `bootRun` when `infra/llm/llm.env` exists    |

Garage creates its default key and the `uploads` bucket at startup. The `garage-init` service
([infra/garage/init.sh](infra/garage/init.sh)) creates `lake` and `exports` and sets CORS on `uploads`, so the
browser can PUT to it. It then stays up as healthy, so `docker compose up --wait` waits for the buckets. Garage keeps
no volume in dev, so a recreated Garage container starts empty; run the init again with:

```sh
docker compose -f infra/compose.yaml restart garage-init
```

The database schema is one Flyway migration (`V1__schema.sql`). Local data is disposable, so the file is changed in
place and the Postgres container is recreated after a change.

## Tests

```sh
cd backend && ./gradlew build
```

Tests run against real infrastructure in Testcontainers: Postgres, Garage and Kratos, with real browser sessions.
Nothing is stubbed. Tests that need the detector use the built `cleanroom-detector` image and are skipped when it is
missing. Tests run without an LLM, so they cover the fallback. `ScanWithLlmTests` runs against a real server when
`CLEANROOM_TEST_LLM_URL` is set (for example `http://localhost:8090/v1`).

## Not done yet

- Exporting the cleaned data (the `exports` bucket exists, nothing writes to it yet).
- More scans and actions: proposed casts for a "change type" action, removing duplicates.
- A detector for numeric sentinels, and a yardstick of real (not generated) labelled placeholders.
