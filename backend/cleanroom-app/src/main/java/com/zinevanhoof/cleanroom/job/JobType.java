package com.zinevanhoof.cleanroom.job;

public enum JobType {
	/** Load the upload into the lake and profile it (version 1). */
	PROFILE,
	/** Run a scan: look at a version and store what was found. */
	SCAN,
	/** Apply an action, creating a new version. */
	APPLY
}
