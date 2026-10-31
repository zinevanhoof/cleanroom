package com.zinevanhoof.cleanroom.worker.profile;

import static com.zinevanhoof.cleanroom.worker.duckdb.Sql.identifier;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.zinevanhoof.cleanroom.worker.config.WorkerProperties;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfile;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfile.ValueCluster;
import com.zinevanhoof.cleanroom.worker.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.worker.profile.DatasetIngestor.LakeTable;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Profiles every column of a lake table (all text): counts, samples, how many values cast to each type, the
 * detected type, and spelling-variant clusters for categorical text columns.
 */
@Component
@RequiredArgsConstructor
public class DatasetProfiler {

	/**
	 * One pass per column. {@code v} is the trimmed value, NULL when blank. The middle query flags, per value, the
	 * {@link TypeDetector#TYPES} it casts to; the outer one counts them as {@code <type>_count}, with
	 * {@code varchar_count} for the values that cast to no other type. Plain TRY_CASTs are too loose for some types,
	 * hence the extra checks:
	 * <ul>
	 * <li>integers need plain digits, since DuckDB's integer casts round "1.5" and accept "1e3" and "0x1F";</li>
	 * <li>DECIMAL needs plain notation that fits DECIMAL(38); exponents, "inf" and "nan" only pass DOUBLE;</li>
	 * <li>DATE needs no time part, since its cast drops one; TIME needs no date, since its cast takes a date as
	 * midnight;</li>
	 * <li>the temporal types need a digit, since "inf" casts to an infinite date;</li>
	 * <li>TIMESTAMP needs no zone (its cast ignores an offset) and TIMESTAMPTZ needs one (its cast takes a value
	 * without one as local time);</li>
	 * <li>JSON needs an object or array, since every number and true/false is valid JSON too.</li>
	 * </ul>
	 */
	private static final String STATS = """
			SELECT count(*) AS row_count,
			       count(*) FILTER (WHERE c IS NULL) AS null_count,
			       count(*) FILTER (WHERE c IS NOT NULL AND v IS NULL) AS empty_count,
			       count(DISTINCT c) AS distinct_count,
			       count(v) AS value_count,
			       count_if(is_boolean) AS boolean_count,
			       count_if(is_integer) AS integer_count,
			       count_if(is_bigint) AS bigint_count,
			       count_if(is_hugeint) AS hugeint_count,
			       count_if(is_decimal) AS decimal_count,
			       count_if(is_double) AS double_count,
			       count_if(is_date) AS date_count,
			       count_if(is_time) AS time_count,
			       count_if(is_timestamp) AS timestamp_count,
			       count_if(is_timestamptz) AS timestamptz_count,
			       count_if(is_interval) AS interval_count,
			       count_if(is_uuid) AS uuid_count,
			       count_if(is_json) AS json_count,
			       count_if(v IS NOT NULL AND NOT (is_boolean OR is_integer OR is_bigint OR is_hugeint OR is_decimal
			                OR is_double OR is_date OR is_time OR is_timestamp OR is_timestamptz OR is_interval OR is_uuid
			                OR is_json)) AS varchar_count
			FROM (SELECT c, v,
			             TRY_CAST(v AS BOOLEAN) IS NOT NULL AS is_boolean,
			             whole AND TRY_CAST(v AS INTEGER) IS NOT NULL AS is_integer,
			             whole AND TRY_CAST(v AS BIGINT) IS NOT NULL AS is_bigint,
			             whole AND TRY_CAST(v AS HUGEINT) IS NOT NULL AS is_hugeint,
			             regexp_full_match(v, '[+-]?([0-9]+\\.?[0-9]*|\\.[0-9]+)')
			                 AND length(regexp_replace(v, '[^0-9]', '', 'g')) <= 38 AS is_decimal,
			             TRY_CAST(v AS DOUBLE) IS NOT NULL AS is_double,
			             digit AND coalesce(TRY_CAST(v AS TIMESTAMP) = TRY_CAST(v AS DATE), false) AS is_date,
			             digit AND TRY_CAST(v AS TIME) IS NOT NULL AND TRY_CAST(v AS DATE) IS NULL AS is_time,
			             digit AND NOT zoned AND TRY_CAST(v AS TIMESTAMP) IS NOT NULL AS is_timestamp,
			             digit AND zoned AND TRY_CAST(v AS TIMESTAMPTZ) IS NOT NULL AS is_timestamptz,
			             TRY_CAST(v AS INTERVAL) IS NOT NULL AS is_interval,
			             TRY_CAST(v AS UUID) IS NOT NULL AS is_uuid,
			             left(v, 1) IN ('{', '[') AND json_valid(v) AS is_json
			      FROM (SELECT c, v,
			                   regexp_full_match(v, '[+-]?[0-9]+') AS whole,
			                   regexp_matches(v, '[0-9]') AS digit,
			                   regexp_matches(v, ':[0-9]{2}(\\.[0-9]+)?\\s*(Z|UTC|GMT|[+-][0-9]{2}(:?[0-9]{2})?)$|\\s[A-Za-z_]+/[A-Za-z_]+$', 'i') AS zoned
			            FROM (SELECT %1$s AS c, NULLIF(trim(%1$s), '') AS v FROM %2$s)))""";

	private static final String SAMPLES = """
			SELECT %1$s FROM %2$s WHERE trim(%1$s) <> ''
			GROUP BY %1$s ORDER BY count(*) DESC, %1$s LIMIT 5""";

	private final WorkerProperties properties;

	private final ValueClusterer clusterer;

	/** Reports progress as (columns done, total columns). */
	public interface Progress {

		void columnsProfiled(int done, int total);

	}

	public List<ColumnProfile> profile(DuckDbSession session, UUID datasetId, LakeTable table, Progress progress)
			throws SQLException {
		List<String> columns = columns(session, table);
		List<ColumnProfile> profiles = new ArrayList<>();
		for (int position = 0; position < columns.size(); position++) {
			profiles.add(profileColumn(session, datasetId, table, position, columns.get(position)));
			progress.columnsProfiled(position + 1, columns.size());
		}
		return profiles;
	}

	private ColumnProfile profileColumn(DuckDbSession session, UUID datasetId, LakeTable table, int position, String name)
			throws SQLException {
		String column = identifier(name);
		try (PreparedStatement statement = session.connection().prepareStatement(STATS.formatted(column, table.sql()));
				ResultSet stats = statement.executeQuery()) {
			stats.next();
			long valueCount = stats.getLong("value_count");
			long distinctCount = stats.getLong("distinct_count");
			Map<String, Long> castCounts = new LinkedHashMap<>();
			for (String type : TypeDetector.TYPES)
				castCounts.put(TypeDetector.key(type), stats.getLong(TypeDetector.key(type) + "_count"));
			String detectedType = TypeDetector.detect(castCounts);

			WorkerProperties.Clustering clustering = properties.clustering();
			List<ValueCluster> clusters = detectedType.equals("VARCHAR") && distinctCount <= clustering.maxDistinct()
					&& distinctCount <= clustering.maxDistinctRatio() * valueCount
							? clusterer.clusters(session, table.sql(), column) : List.of();

			return new ColumnProfile(datasetId, position, name, stats.getLong("row_count"), stats.getLong("null_count"),
					stats.getLong("empty_count"), distinctCount, samples(session, table, column), castCounts, detectedType,
					clusters);
		}
	}

	private static List<String> samples(DuckDbSession session, LakeTable table, String column) throws SQLException {
		List<String> samples = new ArrayList<>();
		try (PreparedStatement statement = session.connection().prepareStatement(SAMPLES.formatted(column, table.sql()));
				ResultSet result = statement.executeQuery()) {
			while (result.next())
				samples.add(result.getString(1));
		}
		return samples;
	}

	private static List<String> columns(DuckDbSession session, LakeTable table) throws SQLException {
		List<String> columns = new ArrayList<>();
		try (PreparedStatement statement = session.connection().prepareStatement("DESCRIBE " + table.sql());
				ResultSet result = statement.executeQuery()) {
			while (result.next())
				columns.add(result.getString("column_name"));
		}
		return columns;
	}

}
