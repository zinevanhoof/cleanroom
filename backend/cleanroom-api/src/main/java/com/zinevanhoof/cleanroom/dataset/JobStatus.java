package com.zinevanhoof.cleanroom.dataset;

import java.util.Set;

public enum JobStatus {
	QUEUED, RUNNING, DONE, FAILED;

	/** Jobs that count against {@code cleanroom.limits.max-active-jobs}. */
	public static final Set<JobStatus> ACTIVE = Set.of(QUEUED, RUNNING);
}
