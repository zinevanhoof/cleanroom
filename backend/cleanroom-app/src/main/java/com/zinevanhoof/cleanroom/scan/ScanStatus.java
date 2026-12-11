package com.zinevanhoof.cleanroom.scan;

import java.util.Set;

public enum ScanStatus {
	/** Its SCAN job is queued or running. */
	SCANNING,
	/** Its result is ready for the user to review and act on. */
	SCANNED,
	/** The user discarded it, or started another scan. */
	DISCARDED,
	FAILED;

	/** Scans the dataset page shows as open. */
	public static final Set<ScanStatus> OPEN = Set.of(SCANNING, SCANNED);
}
