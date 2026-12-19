package com.zinevanhoof.cleanroom.scan;

import java.util.Set;

public enum ScanStatus {
	/** The user is choosing what it looks at; no job yet. */
	DRAFT,
	/** Its SCAN job is queued or running. */
	SCANNING,
	/** Its result is ready for the user to review and act on. */
	SCANNED,
	/** The user closed it. */
	DISCARDED,
	FAILED;

	/** Scans the dataset page shows as tabs; a failed one stays until the user closes it. */
	public static final Set<ScanStatus> OPEN = Set.of(DRAFT, SCANNING, SCANNED, FAILED);
}
