-- A user's uploaded file. owner_id is the Kratos identity id.
CREATE TABLE dataset
(
  id                 UUID                     NOT NULL,
  owner_id           UUID                     NOT NULL,
  name               TEXT                     NOT NULL,
  file_format        TEXT                     NOT NULL,
  content_type       TEXT                     NOT NULL,
  size_bytes         BIGINT                   NOT NULL,
  object_key         TEXT                     NOT NULL,
  status             TEXT                     NOT NULL,
  -- Set once the upload is in the lake (table ds_<id>).
  current_version_id UUID,
  created_at         TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at         TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX dataset_owner_created_idx ON dataset (owner_id, created_at DESC);

-- A look at one version of a dataset: it reads the data and stores what it found, and never changes the data or
-- makes a version. An action can use what it found (its input parts name the scan).
CREATE TABLE scan
(
  id           UUID                     NOT NULL,
  dataset_id   UUID                     NOT NULL REFERENCES dataset (id) ON DELETE CASCADE,
  -- DISGUISED_NULLS
  type         TEXT                     NOT NULL,
  -- DRAFT (the user chooses its columns; no job) -> SCANNING (its job queued or running) -> SCANNED, or FAILED. A
  -- closed draft is deleted; any other -> DISCARDED when the user closes its tab. A dataset can have any number of
  -- open (DRAFT, SCANNING, SCANNED or FAILED) scans.
  status       TEXT                     NOT NULL,
  -- The version it looks at: the current version when its job starts, so NULL as a draft and while the job is queued.
  base_version INT,
  -- The columns it looks at, as a JSON array of column positions, e.g. [1]. NULL means every column.
  scope        JSONB,
  -- What it found, as JSON with the scan type as "type" (ScanResult; DISGUISED_NULLS: candidate values per column
  -- with the LLM's verdicts).
  result       JSONB,
  message      TEXT,
  created_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX scan_dataset_idx ON scan (dataset_id, created_at DESC);

-- A change to a dataset: it is applied to the current version and makes the dataset's next version.
CREATE TABLE action
(
  id             UUID                     NOT NULL,
  dataset_id     UUID                     NOT NULL REFERENCES dataset (id) ON DELETE CASCADE,
  -- SET_VALUE | RESTORE
  type           TEXT                     NOT NULL,
  -- SET_VALUE: DRAFT (the user is still building it; deleted when they close its tab) -> APPLYING -> APPLIED; a failed
  -- apply goes back to DRAFT with the reason in message. RESTORE: APPLYING -> APPLIED, or FAILED.
  status         TEXT                     NOT NULL,
  -- The version it is applied to: the current one when it was applied, moved to the then current one when its job
  -- starts after an earlier queued action (if its input allows that). NULL while DRAFT.
  base_version   INT,
  -- What to do, as JSON with the action type as "type" (ActionParams; SET_VALUE: input parts, each recording where it
  -- came from (a scan, the grid, typed values), and the value; RESTORE: the target version). A draft's may be
  -- incomplete; they are checked when it is applied.
  params         JSONB                    NOT NULL,
  result_version INT,
  cells_changed  BIGINT,
  message        TEXT,
  created_at     TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at     TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX action_dataset_idx ON action (dataset_id, created_at DESC);

-- A dataset's versions: version 1 is the upload, every later one is made by exactly one action. Never updated.
CREATE TABLE dataset_version
(
  id           UUID                     NOT NULL,
  dataset_id   UUID                     NOT NULL REFERENCES dataset (id) ON DELETE CASCADE,
  number       INT                      NOT NULL,
  -- NULL for version 1 (the upload).
  action_id    UUID UNIQUE REFERENCES action (id) ON DELETE CASCADE,
  -- Which data: the DuckLake snapshot, the lowest rowid of its rows and how many there are. The rows have consecutive
  -- rowids (the worker checks this when it writes a version), so row n is rowid first_row_id + n and the rows endpoint
  -- reads a page as a rowid range instead of sorting the whole table for an OFFSET. Updates keep rowids; a rewrite
  -- (DELETE + INSERT, as restore does) gives the rows new ones.
  snapshot_id  BIGINT                   NOT NULL,
  first_row_id BIGINT                   NOT NULL,
  row_count    BIGINT                   NOT NULL,
  -- What the columns are, in column order: [{position, name, type}], with their type in the lake table.
  columns      JSONB                    NOT NULL,
  -- What is in them: one column_profile per column, through dataset_version_profile.
  created_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT dataset_version_number UNIQUE (dataset_id, number),
  -- What dataset's foreign key refers to.
  UNIQUE (dataset_id, id)
);
-- Both columns, so a dataset's current version can only be one of its own.
ALTER TABLE dataset ADD FOREIGN KEY (id, current_version_id) REFERENCES dataset_version (dataset_id, id);

-- What is in one column of a version: statistics about its values. Made when the column is profiled, never updated.
-- A version whose action did not change a column keeps that column's profile, and a restored version has its target's:
-- they share the row (dataset_version_profile).
CREATE TABLE column_profile
(
  id             UUID   NOT NULL,
  dataset_id     UUID   NOT NULL REFERENCES dataset (id) ON DELETE CASCADE,
  null_count     BIGINT NOT NULL,
  -- VARCHAR only: non-null values that are empty after trimming.
  blank_count    BIGINT NOT NULL,
  distinct_count BIGINT NOT NULL,
  -- Distinct value shapes in the column; the most common ones are in column_shape.
  shape_count    BIGINT NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX column_profile_dataset_idx ON column_profile (dataset_id);

-- A version's profiles, one per column: position is the column's position in dataset_version.columns.
CREATE TABLE dataset_version_profile
(
  version_id UUID NOT NULL REFERENCES dataset_version (id) ON DELETE CASCADE,
  position   INT  NOT NULL,
  profile_id UUID NOT NULL REFERENCES column_profile (id) ON DELETE CASCADE,
  PRIMARY KEY (version_id, position)
);
CREATE INDEX dataset_version_profile_profile_idx ON dataset_version_profile (profile_id);

-- The most common value shapes of one column profile, at most cleanroom.worker.shapes.max-shapes (1000) of them. A
-- shape is a value with upper-case letters as A, other letters as a and digits as 9, everything else kept (same length
-- as the value). Written with the profile, never updated; versions that share the profile share its shapes.
CREATE TABLE column_shape
(
  profile_id      UUID   NOT NULL REFERENCES column_profile (id) ON DELETE CASCADE,
  -- 0 for the most common shape (most values, then by shape), then 1, 2, ... without gaps.
  rank            INT    NOT NULL,
  shape           TEXT   NOT NULL,
  -- Values with this shape, and how many of them are distinct.
  value_count     BIGINT NOT NULL,
  distinct_values BIGINT NOT NULL,
  -- Its most common values (cleanroom.worker.shapes.examples-per-shape), most common first.
  examples        TEXT[] NOT NULL,
  PRIMARY KEY (profile_id, rank)
);

-- Work on a dataset, and the job queue itself: the app polls for QUEUED jobs and claims one with
-- SELECT ... FOR UPDATE SKIP LOCKED (oldest first).
CREATE TABLE job
(
  id           UUID                     NOT NULL,
  dataset_id   UUID                     NOT NULL REFERENCES dataset (id) ON DELETE CASCADE,
  -- Copied from the dataset so the per-user count needs no join.
  owner_id     UUID                     NOT NULL,
  -- PROFILE | SCAN | APPLY. A SCAN job belongs to a scan, an APPLY job to an action; PROFILE jobs have neither.
  type         TEXT                     NOT NULL,
  action_id    UUID REFERENCES action (id) ON DELETE CASCADE,
  scan_id      UUID REFERENCES scan (id) ON DELETE CASCADE,
  status       TEXT                     NOT NULL,
  attempts     INT                      NOT NULL DEFAULT 0,
  progress     INT                      NOT NULL DEFAULT 0,
  message      TEXT,
  created_at   TIMESTAMP WITH TIME ZONE NOT NULL,
  started_at   TIMESTAMP WITH TIME ZONE,
  finished_at  TIMESTAMP WITH TIME ZONE,
  -- Which worker instance runs the job, and when it last said it was still alive. The job reaper requeues (or fails)
  -- RUNNING jobs whose heartbeat is too old; workers make every write conditional on still owning the job.
  claimed_by   TEXT,
  heartbeat_at TIMESTAMP WITH TIME ZONE,
  PRIMARY KEY (id),
  CHECK (num_nonnulls(action_id, scan_id) <= 1)
);
CREATE INDEX job_dataset_idx ON job (dataset_id);
CREATE INDEX job_status_idx ON job (status);
CREATE INDEX job_queued_idx ON job (created_at) WHERE status = 'QUEUED';
CREATE INDEX job_running_heartbeat_idx ON job (heartbeat_at) WHERE status = 'RUNNING';
-- A dataset's jobs queue up and run one at a time, oldest first (the claim skips datasets with a RUNNING job; this
-- index backs that up).
CREATE UNIQUE INDEX job_one_running_per_dataset ON job (dataset_id) WHERE status = 'RUNNING';
-- The per-user limit (cleanroom.limits.max-queued-jobs) is counted under a per-owner advisory lock.
CREATE INDEX job_owner_active_idx ON job (owner_id) WHERE status IN ('QUEUED', 'RUNNING');

-- DuckLake catalog (METADATA_SCHEMA 'ducklake'). The worker's DuckDB creates and manages the tables in it;
-- they are not mapped by JPA. Data files live in the "lake" bucket.
CREATE SCHEMA ducklake;
