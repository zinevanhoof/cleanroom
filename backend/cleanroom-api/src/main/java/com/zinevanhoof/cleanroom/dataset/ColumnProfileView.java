package com.zinevanhoof.cleanroom.dataset;

import java.util.List;
import java.util.Map;

import com.zinevanhoof.cleanroom.dataset.ColumnProfile.ValueCluster;

/**
 * One column of a dataset's profile.
 *
 * @param emptyCount  values that are blank after trimming (empty fields count as nulls)
 * @param castCounts  non-blank values that cast to each type, keyed by the lowercase type name (boolean, integer, …); varchar counts the values that cast to no other type
 * @param valueClusters spelling variants of the same value, most common first
 */
public record ColumnProfileView(int position, String name, long rowCount, long nullCount, long emptyCount,
		long distinctCount, List<String> sampleValues, Map<String, Long> castCounts, String detectedType,
		List<ValueCluster> valueClusters) {

	static ColumnProfileView of(ColumnProfile profile) {
		return new ColumnProfileView(profile.getPosition(), profile.getName(), profile.getRowCount(),
				profile.getNullCount(), profile.getEmptyCount(), profile.getDistinctCount(), profile.getSampleValues(),
				profile.getCastCounts(), profile.getDetectedType(), profile.getValueClusters());
	}

}
