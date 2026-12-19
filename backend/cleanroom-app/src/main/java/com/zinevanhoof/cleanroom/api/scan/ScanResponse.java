package com.zinevanhoof.cleanroom.api.scan;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.zinevanhoof.cleanroom.scan.Scan;
import com.zinevanhoof.cleanroom.scan.ScanResult;
import com.zinevanhoof.cleanroom.scan.ScanStatus;
import com.zinevanhoof.cleanroom.scan.ScanType;
import com.zinevanhoof.cleanroom.scan.disguisednulls.DisguisedNullsScanResult;
import org.jspecify.annotations.Nullable;

/**
 * A scan as the frontend shows it: the answer to starting and reading one. Its result depends on its type and carries
 * the type as {@code "type"}.
 *
 * @param baseVersion the version it looks at; null while its job is queued
 * @param scope       the positions of the columns it looks at; null for every column
 * @param result      what it found, once SCANNED
 * @param message     why it failed
 */
public record ScanResponse(UUID id, ScanType type, ScanStatus status, @Nullable Integer baseVersion, @Nullable List<Integer> scope,
		@Nullable Result result, @Nullable String message, Instant createdAt) {

	@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
	@JsonSubTypes({
		@JsonSubTypes.Type(value = DisguisedNullsResult.class, name = "DISGUISED_NULLS")
	})
	public sealed interface Result permits DisguisedNullsResult {

		static Result from(ScanResult result) {
			if (result instanceof DisguisedNullsScanResult nulls)
				return DisguisedNullsResult.from(nulls);
			throw new IllegalArgumentException("No response for " + result.getClass().getSimpleName());
		}
	}

	/**
	 * DISGUISED_NULLS: per column, values that may stand for "no value", with the LLM's verdict.
	 *
	 * @param aiAvailable       false when the LLM could not be asked (or gave no usable answer) for at least one column
	 * @param aiMessage         why, when it was not available
	 * @param detectorAvailable false when the placeholder detector could not score the text columns (their candidates
	 *                          then come from the SQL rules only); true when it scored them or no column needed it
	 */
	public record DisguisedNullsResult(boolean aiAvailable, @Nullable String aiMessage, boolean detectorAvailable,
			List<ColumnResult> columns) implements Result {

		static DisguisedNullsResult from(DisguisedNullsScanResult result) {
			return new DisguisedNullsResult(result.aiAvailable(), result.aiMessage(), result.detectorAvailable(),
					result.columns().stream().map(ColumnResult::from).toList());
		}
	}

	/** @param blankCount VARCHAR only: values that are empty after trimming (always offered, no verdict needed) */
	public record ColumnResult(int position, String name, String dataType, long blankCount, List<Candidate> candidates) {

		static ColumnResult from(DisguisedNullsScanResult.ColumnResult column) {
			return new ColumnResult(column.position(), column.name(), column.dataType(), column.blankCount(),
					column.candidates().stream().map(Candidate::from).toList());
		}
	}

	/**
	 * @param value         trimmed (VARCHAR) or the string form of the value
	 * @param count         cells with this value
	 * @param reason        the LLM's short explanation, when it gave one
	 * @param detectorScore the placeholder detector's score (relative to the column; higher = more likely a
	 *                      placeholder), or null when the value was not scored
	 */
	public record Candidate(String value, long count, String shape, Verdict verdict, @Nullable String reason,
			@Nullable Double detectorScore) {

		static Candidate from(DisguisedNullsScanResult.Candidate candidate) {
			return new Candidate(candidate.value(), candidate.count(), candidate.shape(), Verdict.from(candidate.verdict()),
					candidate.reason(), candidate.detectorScore());
		}
	}

	public enum Verdict {
		/** A placeholder for a missing value. */
		NULL,
		/** A real value. */
		VALUE,
		/** Not judged (LLM unavailable or silent). */
		UNKNOWN;

		static Verdict from(DisguisedNullsScanResult.Verdict verdict) {
			return switch (verdict) {
				case NULL -> NULL;
				case VALUE -> VALUE;
				case UNKNOWN -> UNKNOWN;
			};
		}
	}

	public static ScanResponse from(Scan scan) {
		return new ScanResponse(scan.getId(), scan.getType(), scan.getStatus(), scan.getBaseVersion(), scan.getScope(),
				scan.getResult() == null ? null : Result.from(scan.getResult()), scan.getMessage(), scan.getCreatedAt());
	}

}
