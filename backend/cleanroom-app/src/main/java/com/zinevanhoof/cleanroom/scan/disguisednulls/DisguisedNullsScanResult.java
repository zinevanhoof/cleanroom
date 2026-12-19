package com.zinevanhoof.cleanroom.scan.disguisednulls;

import java.util.List;

import com.zinevanhoof.cleanroom.scan.ScanResult;
import org.jspecify.annotations.Nullable;

/**
 * What a DISGUISED_NULLS scan found (written by its SCAN job): per column, values that may stand for "no value", with
 * the LLM's verdict.
 *
 * @param aiAvailable       false when the LLM could not be asked (or gave no usable answer) for at least one column
 * @param aiMessage         why, when it was not available
 * @param detectorAvailable false when the placeholder detector could not score the text columns (their candidates then
 *                          come from the SQL rules only); true when it scored them or no column needed it
 */
public record DisguisedNullsScanResult(boolean aiAvailable, @Nullable String aiMessage, boolean detectorAvailable,
		List<ColumnResult> columns) implements ScanResult {

	/** @param blankCount VARCHAR only: values that are empty after trimming (always offered, no verdict needed) */
	public record ColumnResult(int position, String name, String dataType, long blankCount, List<Candidate> candidates) {
	}

	/**
	 * @param value         trimmed (VARCHAR) or the string form of the value
	 * @param count         cells with this value
	 * @param reason        the LLM's short explanation, when it gave one
	 * @param detectorScore the placeholder detector's score (relative to the column; higher = more likely a
	 *                      placeholder), or null when the value was not scored (not a text column, or the detector
	 *                      was unavailable)
	 */
	public record Candidate(String value, long count, String shape, Verdict verdict, @Nullable String reason,
			@Nullable Double detectorScore) {

		public Candidate withVerdict(Verdict verdict, @Nullable String reason) {
			return new Candidate(value, count, shape, verdict, reason, detectorScore);
		}

		public Candidate withDetectorScore(@Nullable Double detectorScore) {
			return new Candidate(value, count, shape, verdict, reason, detectorScore);
		}
	}

	public enum Verdict {
		/** A placeholder for a missing value. */
		NULL,
		/** A real value. */
		VALUE,
		/** Not judged (LLM unavailable or silent). */
		UNKNOWN
	}

}
