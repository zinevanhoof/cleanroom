-- A user's uploaded file and the jobs that process it. owner_id is the Kratos identity id.
CREATE TABLE dataset
(
  id               UUID                     NOT NULL,
  owner_id         UUID                     NOT NULL,
  name             TEXT                     NOT NULL,
  file_format      TEXT                     NOT NULL,
  content_type     TEXT                     NOT NULL,
  size_bytes       BIGINT                   NOT NULL,
  object_key       TEXT                     NOT NULL,
  status           TEXT                     NOT NULL,
  lake_table       TEXT,
  lake_snapshot_id BIGINT,
  created_at       TIMESTAMP WITH TIME ZONE NOT NULL,
  updated_at       TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (id)
);
CREATE INDEX dataset_owner_created_idx ON dataset (owner_id, created_at DESC);

CREATE TABLE job
(
  id          UUID                     NOT NULL,
  dataset_id  UUID                     NOT NULL REFERENCES dataset (id) ON DELETE CASCADE,
  type        TEXT                     NOT NULL,
  status      TEXT                     NOT NULL,
  attempts    INT                      NOT NULL DEFAULT 0,
  progress    INT                      NOT NULL DEFAULT 0,
  message     TEXT,
  created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
  started_at  TIMESTAMP WITH TIME ZONE,
  finished_at TIMESTAMP WITH TIME ZONE,
  PRIMARY KEY (id)
);
CREATE INDEX job_dataset_idx ON job (dataset_id);
CREATE INDEX job_status_idx ON job (status);
