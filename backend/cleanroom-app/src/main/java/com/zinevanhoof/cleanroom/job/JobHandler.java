package com.zinevanhoof.cleanroom.job;

import com.zinevanhoof.cleanroom.job.JobClaims.Claim;

/** The work of one job type, run by {@link JobRunner} for a job this worker claimed. */
public interface JobHandler {

	JobType type();

	/**
	 * Does the job. It finishes by writing its result together with {@link JobClaims#done}; throwing fails the job
	 * ({@link JobClaims#fail}), except {@link JobLostException}, which discards the work.
	 */
	void run(Claim claim) throws Exception;

}
