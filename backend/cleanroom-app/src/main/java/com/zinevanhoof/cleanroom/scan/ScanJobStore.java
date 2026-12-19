package com.zinevanhoof.cleanroom.scan;

import com.zinevanhoof.cleanroom.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.job.JobClaims;
import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import com.zinevanhoof.cleanroom.version.DatasetVersionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and writes for SCAN jobs, each in its own short transaction. The result is only written together with
 * {@link JobClaims#done}, which throws first when the claim is gone.
 */
@Component
@RequiredArgsConstructor
public class ScanJobStore {

	private final JobClaims jobs;

	private final ScanRepository scans;

	private final DatasetVersionRepository versions;

	private final DatasetRepository datasets;

	/** A job's scan with the version it looks at, profiles loaded. */
	public record Context(Scan scan, DatasetVersion base) {
	}

	/** The scan, which from now on looks at the dataset's current version. */
	@Transactional
	public Context load(Claim claim) {
		Scan scan = scans.findById(claim.requireScanId()).orElseThrow();
		int current = datasets.findById(scan.getDatasetId()).orElseThrow().requireCurrentVersion().getNumber();
		scan.looksAt(current);
		return new Context(scan, versions.getWithProfiles(scan.getDatasetId(), current));
	}

	@Transactional
	public void scanned(Claim claim, ScanResult result) {
		jobs.done(claim);
		scans.findById(claim.requireScanId()).orElseThrow().scanned(result);
	}

}
