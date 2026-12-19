package com.zinevanhoof.cleanroom.scan;

import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import com.zinevanhoof.cleanroom.scan.ScanJobStore.Context;

/**
 * What one {@link ScanType} looks for; one Spring bean per type, found through {@link ScanKinds}. The lifecycle around
 * it is the same for every type: {@link ScanService} creates the scan and queues its SCAN job, {@code ScanJob} runs it
 * (claims, heartbeats, the reaper) and stores the result.
 * <p>
 * A scan only reads: it never changes the lake or makes a version. Open DuckDB with
 * {@link com.zinevanhoof.cleanroom.duckdb.DuckDbSessions#openReadOnly}, so a write fails.
 *
 * @param <R> what it finds, stored as {@code scan.result}
 */
public interface ScanKind<R extends ScanResult> {

	ScanType type();

	/** Run by the SCAN job on the scan's base version, over the columns in its scope. */
	R scan(Claim claim, Context context) throws Exception;

}
