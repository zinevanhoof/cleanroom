package com.zinevanhoof.cleanroom.scan.nulls;

import com.zinevanhoof.cleanroom.job.JobStore.Claim;
import com.zinevanhoof.cleanroom.scan.ScanKind;
import com.zinevanhoof.cleanroom.scan.ScanStore.Context;
import com.zinevanhoof.cleanroom.scan.ScanType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * DISGUISED_NULLS: values that stand for "no value" (n/a, -, 0000-00-00, blanks, …), found per column in the scan's
 * scope by {@link NullScanner}. The user picks values from the result and sets them to NULL or replaces them with an
 * action ({@code SET_NULL}, {@code REPLACE}).
 */
@Component
@RequiredArgsConstructor
class DisguisedNullsScan implements ScanKind<NullScanResult> {

	private final NullScanner scanner;

	@Override
	public ScanType type() {
		return ScanType.DISGUISED_NULLS;
	}

	@Override
	public NullScanResult scan(Claim claim, Context context) throws Exception {
		return scanner.scan(claim, context);
	}

}
