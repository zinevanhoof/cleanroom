package com.zinevanhoof.cleanroom.scan;

import com.zinevanhoof.cleanroom.job.JobHandler;
import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import com.zinevanhoof.cleanroom.job.JobType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Runs a SCAN job: the scan's kind looks at its base version ({@link ScanKind#scan}) and the result is stored. */
@Component
@RequiredArgsConstructor
class ScanJob implements JobHandler {

	private final ScanJobStore store;

	private final ScanKinds kinds;

	@Override
	public JobType type() {
		return JobType.SCAN;
	}

	@Override
	public void run(Claim claim) throws Exception {
		ScanJobStore.Context context = store.load(claim);
		store.scanned(claim, kinds.get(context.scan().getType()).scan(claim, context));
	}

}
