package com.zinevanhoof.cleanroom.worker.profile;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.zinevanhoof.cleanroom.worker.config.WorkerProperties;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfile.ValueCluster;
import com.zinevanhoof.cleanroom.worker.dataset.ColumnProfile.Variant;
import com.zinevanhoof.cleanroom.worker.duckdb.DuckDbSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Finds spellings of the same value in a text column, e.g. Belgium / belgium / " Belgium " / Belgie / België.
 * Values are first normalized (case, accents, whitespace); normalized forms are then linked when their
 * Jaro-Winkler similarity (rapidfuzz) reaches the threshold, and linked forms are merged transitively.
 * This is a hint for the user to review: similar but distinct values (Julie / Jules) can end up together,
 * and codes (BE) are never linked to names.
 */
@Component
@RequiredArgsConstructor
public class ValueClusterer {

	private static final String NORMALIZED = "strip_accents(lower(trim(regexp_replace(%s, '\\s+', ' ', 'g'))))";

	private final WorkerProperties properties;

	List<ValueCluster> clusters(DuckDbSession session, String table, String column) throws SQLException {
		// Each distinct raw value with its count and normalized form.
		Map<String, Long> counts = new LinkedHashMap<>();
		Map<String, String> keyOf = new HashMap<>();
		String values = "SELECT %1$s AS value, count(*) AS n, %2$s AS key FROM %3$s WHERE trim(%1$s) <> '' GROUP BY %1$s"
			.formatted(column, NORMALIZED.formatted(column), table);
		try (PreparedStatement statement = session.connection().prepareStatement(values);
				ResultSet result = statement.executeQuery()) {
			while (result.next()) {
				counts.put(result.getString("value"), result.getLong("n"));
				keyOf.put(result.getString("value"), result.getString("key"));
			}
		}

		UnionFind<String> groups = new UnionFind<>();
		keyOf.values().forEach(groups::add);
		String pairs = """
				WITH keys AS (SELECT DISTINCT %2$s AS key FROM %3$s WHERE trim(%1$s) <> '')
				SELECT a.key, b.key FROM keys a JOIN keys b ON a.key < b.key
				WHERE rapidfuzz_jaro_winkler_normalized_similarity(a.key, b.key) >= ?"""
			.formatted(column, NORMALIZED.formatted(column), table);
		try (PreparedStatement statement = session.connection().prepareStatement(pairs)) {
			statement.setDouble(1, properties.clustering().similarityThreshold());
			try (ResultSet result = statement.executeQuery()) {
				while (result.next())
					groups.union(result.getString(1), result.getString(2));
			}
		}

		Map<String, List<String>> valuesByGroup = new LinkedHashMap<>();
		counts.keySet().forEach(value -> valuesByGroup.computeIfAbsent(groups.find(keyOf.get(value)), g -> new ArrayList<>()).add(value));

		List<ValueCluster> clusters = new ArrayList<>();
		for (List<String> group : valuesByGroup.values()) {
			if (group.size() < 2)
				continue;
			group.sort(Comparator.comparing((String value) -> counts.get(value)).reversed().thenComparing(Comparator.naturalOrder()));
			String canonical = group.getFirst();
			List<Variant> variants = new ArrayList<>();
			for (String value : group)
				variants.add(new Variant(value, counts.get(value), similarity(session, keyOf.get(canonical), keyOf.get(value))));
			clusters.add(new ValueCluster(canonical, group.stream().mapToLong(counts::get).sum(), variants));
		}
		clusters.sort(Comparator.comparingLong(ValueCluster::totalCount).reversed());
		return clusters;
	}

	private static double similarity(DuckDbSession session, String a, String b) throws SQLException {
		if (a.equals(b))
			return 1.0;
		try (PreparedStatement statement = session.connection().prepareStatement(
				"SELECT rapidfuzz_jaro_winkler_normalized_similarity(?, ?)")) {
			statement.setString(1, a);
			statement.setString(2, b);
			try (ResultSet result = statement.executeQuery()) {
				result.next();
				return Math.round(result.getDouble(1) * 1000) / 1000.0;
			}
		}
	}

	/** Disjoint sets over normalized values. */
	static final class UnionFind<T> {

		private final Map<T, T> parent = new HashMap<>();

		void add(T item) {
			parent.putIfAbsent(item, item);
		}

		T find(T item) {
			T root = parent.get(item);
			if (root.equals(item))
				return item;
			T found = find(root);
			parent.put(item, found);
			return found;
		}

		void union(T a, T b) {
			T rootA = find(a);
			T rootB = find(b);
			if (!rootA.equals(rootB))
				parent.put(rootB, rootA);
		}

	}

}
