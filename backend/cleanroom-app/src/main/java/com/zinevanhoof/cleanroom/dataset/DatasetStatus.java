package com.zinevanhoof.cleanroom.dataset;

public enum DatasetStatus {
	/** Created; the browser is uploading the file to the presigned URL. */
	AWAITING_UPLOAD,
	/** The file is in the uploads bucket and a PROFILE job is queued or running. */
	UPLOADED,
	/** In the lake with at least version 1: the user can view it and apply actions. */
	AWAITING_REVIEW,
	FAILED
}
