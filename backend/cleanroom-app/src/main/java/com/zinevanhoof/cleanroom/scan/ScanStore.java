package com.zinevanhoof.cleanroom.scan;

import com.zinevanhoof.cleanroom.job.JobStore;
import com.zinevanhoof.cleanroom.job.JobStore.Claim;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and writes for SCAN jobs, each in its own short transaction. The result is only written together with
 * {@link JobStore#done}, which throws first when the claim is gone.
 */
@Component
@RequiredArgsConstructor
public class ScanStore {

	private final JobStore jobs;

	private final ScanRepository scans;

	private final DatasetVersionRepository versions;

	/** A job's scan with the version it looks at, profiles loaded. */
	public record Context(Scan scan, DatasetVersion base) {
	}

	@Transactional(readOnly = true)
	public Context load(Claim claim) {
		Scan scan = scans.findById(claim.requireScanId()).orElseThrow();
		return new Context(scan, versions.getWithProfiles(scan.getDatasetId(), scan.getBaseVersion()));
	}

	@Transactional
	public void scanned(Claim claim, ScanResult result) {
		jobs.done(claim);
		scans.findById(claim.requireScanId()).orElseThrow().scanned(result);
	}

}
