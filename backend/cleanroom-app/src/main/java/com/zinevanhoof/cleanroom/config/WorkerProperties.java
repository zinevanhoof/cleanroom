package com.zinevanhoof.cleanroom.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The worker: the part of the app that runs queued jobs (see {@code job/JobPoller}).
 *
 * @param enabled    whether this process runs jobs; false for an instance that only serves the web app
 * @param concurrency how many jobs this process runs at once (each on its own thread, with its own DuckDB session)
 * @param pollInterval how long an idle job thread waits before looking for a QUEUED job again (jobs queued by this
 *                   process wake it at once)
 * @param duckdb     resources for the per-job DuckDB database
 * @param clustering when and how values of a column are grouped into spelling variants
 * @param shapes     how many value shapes the profile keeps per column
 * @param nulls      how candidate disguised nulls are found and judged
 * @param detector   where the placeholder detector service runs
 * @param instanceId identifies this worker process in {@code job.claimed_by}; generated (host, pid, random) when unset
 * @param heartbeatInterval how often a running job's {@code heartbeat_at} is refreshed; must stay well below
 *                   {@code cleanroom.jobs.reaper.stale-after}
 */
@ConfigurationProperties("cleanroom.worker")
public record WorkerProperties(
		@DefaultValue("true") boolean enabled,
		@DefaultValue("1") int concurrency,
		@DefaultValue("1s") Duration pollInterval,
		@DefaultValue DuckDb duckdb,
		@DefaultValue Clustering clustering,
		@DefaultValue Shapes shapes,
		@DefaultValue Nulls nulls,
		@DefaultValue Detector detector,
		@Nullable String instanceId,
		@DefaultValue("15s") Duration heartbeatInterval) {

	/**
	 * @param memoryLimit        DuckDB {@code memory_limit}
	 * @param threads            DuckDB {@code threads}
	 * @param tempRoot           where per-job database directories are created (deleted after the job); the JVM temp dir when unset
	 * @param extensionDirectory where DuckDB keeps downloaded extensions; DuckDB's default ({@code ~/.duckdb}) when unset
	 */
	public record DuckDb(
			@DefaultValue("2GB") String memoryLimit,
			@DefaultValue("2") int threads,
			@Nullable Path tempRoot,
			@Nullable Path extensionDirectory) {

		public Path tempRootOrDefault() {
			return tempRoot != null ? tempRoot : Path.of(System.getProperty("java.io.tmpdir"));
		}
	}

	/**
	 * @param maxDistinct         only columns with at most this many distinct values are clustered
	 * @param maxDistinctRatio    ...and whose distinct values are at most this share of their values (skips ids, emails)
	 * @param similarityThreshold minimum Jaro-Winkler similarity (0..1) between normalized values to group them
	 */
	public record Clustering(
			@DefaultValue("500") int maxDistinct,
			@DefaultValue("0.5") double maxDistinctRatio,
			@DefaultValue("0.9") double similarityThreshold) {
	}

	/**
	 * @param maxShapes        shapes kept per column, most common first
	 * @param examplesPerShape most common values kept per shape
	 */
	public record Shapes(
			@DefaultValue("20") int maxShapes,
			@DefaultValue("3") int examplesPerShape) {
	}

	/**
	 * Finding disguised nulls. Every column gets SQL candidates: values that have no letter or digit, have a rare
	 * shape, are among the column's most frequent repeated values, or are known markers (placeholder-markers.txt plus
	 * {@code markers}, compared on a normalised key), {@code maxCandidates} at most. With the LLM: it first tells per
	 * column whether it holds words (TEXT) or other values (OTHER); a TEXT column's {@code detectorCandidates} best
	 * values by the placeholder detector and its {@code textShapes} most common shapes (with examples), or an OTHER
	 * column's {@code otherShapes} shapes, go to the LLM together with the SQL candidates, and the LLM lists the
	 * placeholders among the values it was shown.
	 * <p>
	 * Without the LLM (the fallback) the SQL candidates are reported unjudged; text columns (the word rule of
	 * {@link Detector}) also get the detector's picks.
	 *
	 * @param detectorCandidates TEXT columns: values with the best detector scores shown to the LLM
	 * @param textShapes         TEXT columns: most common shapes shown to the LLM
	 * @param otherShapes        OTHER columns: shapes shown to the LLM (the profile keeps {@link Shapes#maxShapes})
	 * @param maxValueLength     longer values are never shown to the LLM as candidates or examples
	 * @param rareShapeShare     a shape is rare below this share of the column's values...
	 * @param maxRareShapeValues ...when it has at most this many distinct values (free text has many rare shapes)...
	 * @param dominantShapeShare ...and the column's most common shape has at least this share (so it has a usual form)
	 * @param topValues          the column's most frequent values (occurring more than once) are candidates too
	 * @param maxCandidates      candidates per column, the strongest evidence first (see NullCandidateFinder)
	 * @param maxCandidateLength longer values are never candidates
	 * @param markers            known placeholder spellings besides placeholder-markers.txt (the research corpus's),
	 *                           compared on the same key (see NullCandidateFinder)
	 * @param fuzzyMarkerDistance  a value whose key is at most this many edits (Damerau-Levenshtein) from a marker key
	 *                             is a candidate too (0: exact keys only)...
	 * @param fuzzyMarkerMinLength ...when both keys have at least this many characters
	 * @param disableThinking    asks the model's chat template to skip its thinking phase (Qwen-style models)
	 */
	public record Nulls(
			@DefaultValue("50") int detectorCandidates,
			@DefaultValue("10") int textShapes,
			@DefaultValue("20") int otherShapes,
			@DefaultValue("200") int maxValueLength,
			@DefaultValue("0.05") double rareShapeShare,
			@DefaultValue("5") int maxRareShapeValues,
			@DefaultValue("0.3") double dominantShapeShare,
			@DefaultValue("5") int topValues,
			@DefaultValue("30") int maxCandidates,
			@DefaultValue("40") int maxCandidateLength,
			@DefaultValue({ "n/a", "na", "n.a.", "null", "none", "nil", "nan", "unknown", "missing", "onbekend",
					"inconnu", "nvt", "n.v.t.", "#n/a", "tbd", "0000-00-00", "1900-01-01", "9999-12-31" }) List<String> markers,
			@DefaultValue("1") int fuzzyMarkerDistance,
			@DefaultValue("6") int fuzzyMarkerMinLength,
			@DefaultValue("true") boolean disableThinking) {
	}

	/**
	 * The placeholder detector service (detector/rust-detector; service {@code detector} in infra/compose.yaml). It scores the
	 * values of text columns, the kind of column it was trained on. Which columns hold text the LLM decides (see
	 * {@link Nulls}); without the LLM the research corpus's rule does (detector/textcheck.py): VARCHAR with at least
	 * {@code minFilled} non-blank cells, of which at least {@code minWordShare} of the distinct values are words (at
	 * least 2 letters, letters at least 80% of the non-space characters, not a {@code snake_case}/{@code camelCase}
	 * identifier). Scores are relative to the column, so the fallback's picks are a ranking: the top {@code topValues}
	 * above {@code minScore}, plus every value above {@code sureScore}, at most {@code maxPerColumn}.
	 *
	 * @param url            its base URL, without a path
	 * @param connectTimeout how long to wait for a connection
	 * @param readTimeout    how long one {@code /score} request may take (all columns of a dataset go in one request,
	 *                       every distinct value of each)
	 * @param minFilled      a text column has at least this many non-blank cells...
	 * @param minWordShare   ...and at least this share of its distinct values are words
	 * @param topValues      a column's best-scoring values that become candidates...
	 * @param minScore       ...when they score above this
	 * @param sureScore      values above this score become candidates whatever their rank
	 * @param maxPerColumn   candidates from the detector per column at most
	 */
	public record Detector(
			@DefaultValue("http://localhost:8095") String url,
			@DefaultValue("5s") Duration connectTimeout,
			@DefaultValue("10m") Duration readTimeout,
			@DefaultValue("20") int minFilled,
			@DefaultValue("0.7") double minWordShare,
			@DefaultValue("5") int topValues,
			@DefaultValue("0") double minScore,
			@DefaultValue("4") double sureScore,
			@DefaultValue("20") int maxPerColumn) {
	}

}
