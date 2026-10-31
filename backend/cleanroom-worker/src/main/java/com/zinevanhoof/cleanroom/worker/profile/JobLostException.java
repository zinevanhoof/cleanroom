package com.zinevanhoof.cleanroom.worker.profile;

import java.util.UUID;

/** The job is no longer RUNNING under this worker's claim: the reaper requeued or failed it. Its work is discarded. */
class JobLostException extends RuntimeException {

	JobLostException(UUID jobId) {
		super("Job " + jobId + " is no longer claimed by this worker");
	}

}
