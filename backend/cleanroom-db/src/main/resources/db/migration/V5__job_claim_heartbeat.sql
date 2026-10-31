-- Which worker instance runs a job, and when it last said it was still alive. The API's job reaper requeues
-- (or fails) RUNNING jobs whose heartbeat is too old; workers make every write conditional on still owning the job.
ALTER TABLE job ADD COLUMN claimed_by TEXT;
ALTER TABLE job ADD COLUMN heartbeat_at TIMESTAMP WITH TIME ZONE;

CREATE INDEX job_running_heartbeat_idx ON job (heartbeat_at) WHERE status = 'RUNNING';
