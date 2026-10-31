-- Per-column profile of a dataset, written by the worker's PROFILE job.
-- cast_counts: values that TRY_CAST to each type, keyed integer/decimal/date/timestamp/boolean.
-- value_clusters: groups of spellings of the same value, e.g. Belgium/belgium/Belgie.
CREATE TABLE column_profile
(
  dataset_id     UUID   NOT NULL REFERENCES dataset (id) ON DELETE CASCADE,
  position       INT    NOT NULL,
  name           TEXT   NOT NULL,
  row_count      BIGINT NOT NULL,
  null_count     BIGINT NOT NULL,
  empty_count    BIGINT NOT NULL,
  distinct_count BIGINT NOT NULL,
  sample_values  JSONB  NOT NULL,
  cast_counts    JSONB  NOT NULL,
  detected_type  TEXT   NOT NULL,
  value_clusters JSONB  NOT NULL,
  PRIMARY KEY (dataset_id, position)
);
