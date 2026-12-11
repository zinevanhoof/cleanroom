package com.zinevanhoof.cleanroom.action;

public enum ActionStatus {
	/** Its APPLY job is queued or running. */
	APPLYING,
	/** It made a new version ({@code resultVersion}). */
	APPLIED,
	FAILED
}
