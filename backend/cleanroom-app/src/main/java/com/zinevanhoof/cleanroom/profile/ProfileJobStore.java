package com.zinevanhoof.cleanroom.profile;

import java.util.List;

import com.zinevanhoof.cleanroom.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeSnapshot;
import com.zinevanhoof.cleanroom.job.JobClaims;
import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Writes a finished PROFILE job: the upload becomes version 1 with its profiles and their shapes. */
@Component
@RequiredArgsConstructor
public class ProfileJobStore {

	private final JobClaims jobs;

	private final DatasetRepository datasets;

	/** Nothing is written when the claim is gone (the job update comes first). */
	@Transactional
	public void complete(Claim claim, LakeSnapshot snapshot, List<LakeColumn> columns, List<ColumnProfile> profiles) {
		jobs.done(claim);
		datasets.findById(claim.dataset().getId()).orElseThrow().addVersion(null, snapshot, columns, profiles);
	}

}
