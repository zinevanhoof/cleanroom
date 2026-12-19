package com.zinevanhoof.cleanroom.scan.disguisednulls;

import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import com.zinevanhoof.cleanroom.scan.ScanKind;
import com.zinevanhoof.cleanroom.scan.ScanJobStore.Context;
import com.zinevanhoof.cleanroom.scan.ScanType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * DISGUISED_NULLS: values that stand for "no value" (n/a, -, 0000-00-00, blanks, …), found per column in the scan's
 * scope by {@link DisguisedNullsScanner}. The user picks values from the result and sets them to NULL or replaces them with an
 * action ({@code SET_NULL}, {@code REPLACE}).
 */
@Component
@RequiredArgsConstructor
class DisguisedNullsScan implements ScanKind<DisguisedNullsScanResult> {

	private final DisguisedNullsScanner scanner;

	@Override
	public ScanType type() {
		return ScanType.DISGUISED_NULLS;
	}

	@Override
	public DisguisedNullsScanResult scan(Claim claim, Context context) throws Exception {
		return scanner.scan(claim, context);
	}

}
