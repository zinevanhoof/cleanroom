package com.zinevanhoof.cleanroom.worker.profile;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Picks the type that most of a column's non-blank values have, with no minimum: the user corrects a wrong guess in
 * the review. VARCHAR competes too, with the values that cast to no other type, so a text column with a stray number
 * stays VARCHAR. Ties go to the type listed first, so a column that fits several types gets the most specific one
 * (0/1 flags read as BOOLEAN, whole numbers as INTEGER before DECIMAL, dates as DATE before TIMESTAMP), and VARCHAR
 * only wins outright. A column with no values is VARCHAR.
 */
final class TypeDetector {

	/** Candidate types, most specific first. Each one's count is keyed by its lowercase name. */
	static final List<String> TYPES = List.of("BOOLEAN", "INTEGER", "BIGINT", "HUGEINT", "DECIMAL", "DOUBLE", "DATE",
			"TIME", "TIMESTAMP", "TIMESTAMPTZ", "INTERVAL", "UUID", "JSON", "VARCHAR");

	private TypeDetector() {
	}

	static String key(String type) {
		return type.toLowerCase(Locale.ROOT);
	}

	static String detect(Map<String, Long> counts) {
		String best = "VARCHAR";
		long bestCount = 0;
		for (String type : TYPES) {
			long count = counts.getOrDefault(key(type), 0L);
			if (count > bestCount) {
				best = type;
				bestCount = count;
			}
		}
		return best;
	}

}
