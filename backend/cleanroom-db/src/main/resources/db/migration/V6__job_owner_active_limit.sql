-- Active-job limits enforced by the database, not only by a count in Java.
-- owner_id is copied from the dataset so the per-user count needs no join.
ALTER TABLE job ADD COLUMN owner_id UUID;
UPDATE job SET owner_id = dataset.owner_id FROM dataset WHERE dataset.id = job.dataset_id;
ALTER TABLE job ALTER COLUMN owner_id SET NOT NULL;

-- At most one queued or running job per dataset.
CREATE UNIQUE INDEX job_one_active_per_dataset ON job (dataset_id) WHERE status IN ('QUEUED', 'RUNNING');
-- The per-user limit (cleanroom.limits.max-active-jobs) is counted under a per-owner advisory lock.
CREATE INDEX job_owner_active_idx ON job (owner_id) WHERE status IN ('QUEUED', 'RUNNING');
