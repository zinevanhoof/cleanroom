package com.zinevanhoof.cleanroom.action;

public enum ActionStatus {
	/** Being built by the user (SET_VALUE); stored, so its tab survives the browser closing. */
	DRAFT,
	/** Its APPLY job is queued or running. */
	APPLYING,
	/** It made a new version ({@code resultVersion}). */
	APPLIED,
	/** Its job failed (RESTORE; a SET_VALUE action becomes a draft again instead). */
	FAILED
}
