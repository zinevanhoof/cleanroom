package com.zinevanhoof.cleanroom.dataset;

public enum DatasetStatus {
	/** Created; the browser is uploading the file to the presigned URL. */
	AWAITING_UPLOAD,
	/** The file is in the uploads bucket and a PROFILE job is queued or running. */
	UPLOADED,
	/** Profiled; waiting for the user to review the profile. */
	AWAITING_REVIEW,
	FAILED
}
