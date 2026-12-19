package com.zinevanhoof.cleanroom.job;

import java.util.Set;

public enum JobStatus {
	QUEUED, RUNNING, DONE, FAILED;

	/** Jobs in the queue: they count against {@code cleanroom.limits.max-queued-jobs}. */
	public static final Set<JobStatus> ACTIVE = Set.of(QUEUED, RUNNING);
}
