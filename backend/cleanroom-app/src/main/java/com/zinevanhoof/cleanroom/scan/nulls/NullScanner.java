package com.zinevanhoof.cleanroom.scan.nulls;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

import com.zinevanhoof.cleanroom.scan.ScanStore.Context;
import com.zinevanhoof.cleanroom.scan.nulls.NullScanResult.Candidate;
import com.zinevanhoof.cleanroom.scan.nulls.NullScanResult.ColumnResult;
import com.zinevanhoof.cleanroom.scan.nulls.NullScanResult.Verdict;
import com.zinevanhoof.cleanroom.scan.nulls.TextColumnReader.Indexed;
import com.zinevanhoof.cleanroom.scan.nulls.TextColumnReader.TextColumn;
import com.zinevanhoof.cleanroom.scan.nulls.TopScores.Scored;
import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.DuckDbSessions;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.job.JobStore;
import com.zinevanhoof.cleanroom.job.JobStore.Claim;
import com.zinevanhoof.cleanroom.scan.Scan;
import com.zinevanhoof.cleanroom.version.ColumnProfile;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Finds what a DISGUISED_NULLS scan reports on its base version ({@link DisguisedNullsScan#scan}, run by the SCAN
 * job). Per column in the scan's scope (one column or all):
 * <ol>
 * <li>the LLM tells whether it holds words (TEXT) or other values (OTHER); columns that are not VARCHAR are OTHER
 * without asking;</li>
 * <li>TEXT columns go to the placeholder detector with every distinct value (one request for all of them), whose
 * best {@code detectorCandidates} values become candidates;</li>
 * <li>the LLM is shown the column's shapes with examples (and a TEXT column's candidates) and lists the placeholders
 * among them; those become the result, verdict NULL.</li>
 * </ol>
 * Fallback, per column, when the LLM cannot be used: the corpus rule decides TEXT, and the older candidates are
 * reported unjudged (SQL rules, plus the detector's picks for TEXT columns). When the detector cannot be used, TEXT
 * columns are asked about with their shapes only. Either way the job succeeds and the user decides. The lake is only
 * read (a read-only session).
 */
@Slf4j
@Component
@RequiredArgsConstructor
class NullScanner {

	private final JobStore jobs;

	private final DuckDbSessions sessions;

	private final NullCandidateFinder finder;

	private final NullJudge judge;

	private final TextColumnReader textColumns;

	private final PlaceholderDetector detector;

	private final WorkerProperties properties;

	/** One column on its way through the job. */
	private static final class Work {

		final LakeColumn lake;

		final ColumnProfile profile;

		/** TEXT or OTHER; null until decided (by the LLM, else by the corpus rule). */
		NullJudge.@Nullable Kind kind;

		/** The SQL rules' candidates ({@link NullCandidateFinder}). */
		List<Candidate> sql = List.of();

		/** The fallback's candidates (the SQL ones, plus detector picks for TEXT columns), unjudged. */
		List<Candidate> fallback = List.of();

		/** A TEXT column's detector scores, by value: its best values, SQL candidates and shape examples. */
		Map<String, Double> scores = Map.of();

		/** What the LLM is shown besides the shapes: a TEXT column's best values by the detector. */
		List<NullJudge.QuestionCandidate> candidates = List.of();

		/** Count and shape of every value the LLM may list (candidates and shape examples). */
		Map<String, TextColumnReader.Counted> counted = Map.of();

		Work(LakeColumn lake, ColumnProfile profile) {
			this.lake = lake;
			this.profile = profile;
		}

		boolean skipped() {
			return lake.isNested() || lake.type().equals("BOOLEAN");
		}

		boolean isText() {
			return !skipped() && kind == NullJudge.Kind.TEXT;
		}

		List<ColumnProfile.Shape> shapes(WorkerProperties.Nulls config) {
			int limit = kind == NullJudge.Kind.TEXT ? config.textShapes() : config.otherShapes();
			return profile.shapes().stream().limit(limit).toList();
		}
	}

	NullScanResult scan(Claim claim, Context context) throws Exception {
		var base = context.base();
		Scan scan = context.scan();
		List<Work> all = base.getColumns().stream()
			.filter(column -> scan.covers(column.position()))
			.map(column -> new Work(column, base.getProfiles().get(column.position())))
			.toList();
		LakeTable table = LakeTable.of(claim.dataset().getId());
		WorkerProperties.Nulls config = properties.nulls();
		Llm llm = new Llm(claim);

		// 1. TEXT or OTHER, asked once per VARCHAR column.
		for (int i = 0; i < all.size(); i++) {
			Work work = all.get(i);
			if (work.skipped() || !work.lake.isText())
				work.kind = NullJudge.Kind.OTHER;
			else {
				jobs.progress(claim, 2 + 18 * i / all.size(), "Reading column %d of %d".formatted(i + 1, all.size()));
				work.kind = llm.ask(work.lake, () -> judge.kind(work.lake, work.profile.shapes()));
			}
		}

		// 2. From the lake: the fallback's candidates and the counts of every shape example.
		jobs.progress(claim, 20, "Finding candidate values");
		boolean detectorAvailable;
		try (DuckDbSession session = sessions.openReadOnly()) {
			finder.prepare(session);
			String tableAt = table.sqlAt(base.getSnapshot().snapshotId());
			for (Work work : all) {
				if (work.skipped())
					continue;
				if (work.kind == null)
					work.kind = textColumns.isText(session, tableAt, work.lake) ? NullJudge.Kind.TEXT : NullJudge.Kind.OTHER;
				work.sql = finder.find(session, tableAt, work.lake);
				work.fallback = work.sql;
				work.counted = textColumns.count(session, tableAt, work.lake,
						work.shapes(config).stream().flatMap(shape -> shape.examples().stream()).toList());
			}

			// 3. The detector scores every value of the TEXT columns; their best values are shown to the LLM.
			detectorAvailable = score(claim, session, tableAt, all.stream().filter(Work::isText).toList(), config);
		}
		// Every column also shows the LLM its SQL candidates (frequent values, known markers, rare shapes, symbols).
		all.forEach(NullScanner::addSqlCandidates);

		// 4. The LLM lists the placeholders; without it, the fallback's candidates stay unjudged.
		List<Work> asked = all.stream().filter(work -> !work.skipped()).toList();
		List<ColumnResult> columns = new ArrayList<>();
		for (int i = 0; i < asked.size(); i++) {
			Work work = asked.get(i);
			jobs.progress(claim, 35 + 60 * i / asked.size(), "Checking column %d of %d".formatted(i + 1, asked.size()));
			List<String> listed = llm.ask(work.lake,
					() -> judge.placeholders(work.lake, base.getSnapshot().rowCount(), work.shapes(config), work.candidates));
			List<Candidate> candidates = listed == null ? work.fallback : listed.stream()
				.filter(work.counted::containsKey)
				.map(value -> new Candidate(value, work.counted.get(value).count(), work.counted.get(value).shape(),
						Verdict.NULL, null, work.scores.get(value)))
				.sorted(Comparator.comparingLong(Candidate::count).reversed().thenComparing(Candidate::value))
				.toList();
			if (!candidates.isEmpty() || work.profile.blankCount() > 0)
				columns.add(new ColumnResult(work.lake.position(), work.lake.name(), work.lake.type(),
						work.profile.blankCount(), candidates));
		}
		return new NullScanResult(llm.available, llm.message, detectorAvailable, columns);
	}

	/**
	 * Sends every distinct value of the TEXT columns to the detector, one request for all, written to a file in the
	 * session's directory first. Of the answer only each column's best values are kept (and the scores of values the
	 * job needs anyway), so a column with millions of values is never held in memory.
	 *
	 * @return whether the detector answered
	 */
	private boolean score(Claim claim, DuckDbSession session, String table, List<Work> texts,
			WorkerProperties.Nulls config) throws Exception {
		if (texts.isEmpty())
			return true;
		jobs.progress(claim, 30, "Scoring %d text columns".formatted(texts.size()));
		Path file = session.directory().resolve("detector-request.ndjson");
		List<TopScores> scores = new ArrayList<>();
		try (PlaceholderDetector.Request request = new PlaceholderDetector.Request(file, texts.size())) {
			for (int k = 0; k < texts.size(); k++) {
				Work work = texts.get(k);
				Set<String> watch = new HashSet<>(work.counted.keySet());
				work.sql.forEach(candidate -> watch.add(candidate.value()));
				TextColumn text = textColumns.write(session, table, work.lake, request, k, watch, config.maxValueLength());
				scores.add(new TopScores(text, config.detectorCandidates(), properties.detector().maxPerColumn()));
			}
		}
		try {
			detector.score(file, scores);
		}
		catch (RuntimeException e) {
			log.warn("No detector scores for dataset {}: {}", claim.dataset().getId(), e.toString());
			return false;
		}
		for (int k = 0; k < texts.size(); k++)
			useScores(session, table, texts.get(k), scores.get(k));
		return true;
	}

	/**
	 * A TEXT column's scores: its best {@code detectorCandidates} values (not too long) are shown to the LLM, and the
	 * fallback's candidates get the detector's picks and scores.
	 */
	private void useScores(DuckDbSession session, String table, Work work, TopScores scores) throws SQLException {
		List<Scored> shown = scores.shown();
		List<Scored> best = scores.best();
		Map<Integer, Indexed> values = textColumns.at(session, table, work.lake,
				Stream.concat(shown.stream(), best.stream()).map(Scored::index).toList());

		Map<String, Double> byValue = new HashMap<>(scores.watched());
		Stream.concat(shown.stream(), best.stream())
			.forEach(scored -> byValue.put(values.get(scored.index()).value(), scored.score()));
		work.scores = byValue;

		List<NullJudge.QuestionCandidate> candidates = new ArrayList<>();
		Map<String, TextColumnReader.Counted> counted = new HashMap<>(work.counted);
		for (Scored scored : shown) {
			Indexed value = values.get(scored.index());
			candidates.add(new NullJudge.QuestionCandidate(value.value(), value.count(), value.shape()));
			counted.put(value.value(), new TextColumnReader.Counted(value.count(), value.shape()));
		}
		work.candidates = candidates;
		work.counted = counted;
		work.fallback = withDetectorPicks(work.fallback, byValue, best, values);
	}

	/** Adds the SQL candidates to what the LLM is shown (after a TEXT column's detector candidates, without doubles). */
	private static void addSqlCandidates(Work work) {
		Map<String, NullJudge.QuestionCandidate> shown = new LinkedHashMap<>();
		work.candidates.forEach(candidate -> shown.put(candidate.value(), candidate));
		Map<String, TextColumnReader.Counted> counted = new HashMap<>(work.counted);
		for (Candidate candidate : work.sql) {
			shown.putIfAbsent(candidate.value(),
					new NullJudge.QuestionCandidate(candidate.value(), candidate.count(), candidate.shape()));
			counted.putIfAbsent(candidate.value(), new TextColumnReader.Counted(candidate.count(), candidate.shape()));
		}
		work.candidates = List.copyOf(shown.values());
		work.counted = counted;
	}

	/**
	 * Asks the LLM and remembers whether it could: once the server cannot be reached, the other columns are not tried
	 * (each try may wait for a timeout).
	 */
	private final class Llm {

		private final Claim claim;

		boolean available = true;

		boolean reachable = true;

		@Nullable String message;

		Llm(Claim claim) {
			this.claim = claim;
		}

		/** @return the answer, or null when the LLM could not be used for this column */
		<T> @Nullable T ask(LakeColumn column, Supplier<T> question) {
			if (!reachable) {
				available = false;
				return null;
			}
			try {
				return question.get();
			}
			catch (RuntimeException e) {
				log.warn("No LLM answer for column {} of dataset {}: {}", column.name(), claim.dataset().getId(),
						e.toString());
				available = false;
				reachable = !causedByIo(e);
				message = "The AI could not check every column (%s). Choose the values yourself.".formatted(reason(e));
				return null;
			}
		}
	}

	/**
	 * The SQL candidates and the detector's picks together, most frequent first: an SQL candidate the detector scored
	 * gets its score; a pick that is not a candidate yet is added (unjudged).
	 */
	private List<Candidate> withDetectorPicks(List<Candidate> candidates, Map<String, Double> scores, List<Scored> best,
			Map<Integer, Indexed> values) {
		Map<String, Candidate> byValue = new LinkedHashMap<>();
		for (Candidate candidate : candidates) {
			Double score = scores.get(candidate.value());
			byValue.put(candidate.value(), score == null ? candidate : candidate.withDetectorScore(score));
		}
		for (int rank : detector.picks(best.stream().map(Scored::score).toList())) {
			Indexed value = values.get(best.get(rank).index());
			byValue.putIfAbsent(value.value(), new Candidate(value.value(), value.count(), value.shape(), Verdict.UNKNOWN,
					null, best.get(rank).score()));
		}
		return byValue.values().stream()
			.sorted(Comparator.comparingLong(Candidate::count).reversed().thenComparing(Candidate::value))
			.toList();
	}

	private static boolean causedByIo(Throwable e) {
		for (Throwable cause = e; cause != null; cause = cause.getCause() == cause ? null : cause.getCause())
			if (cause instanceof java.io.IOException || cause.getClass().getSimpleName().contains("IoException"))
				return true;
		return false;
	}

	private static String reason(RuntimeException e) {
		Throwable root = e;
		while (root.getCause() != null && root.getCause() != root)
			root = root.getCause();
		String message = root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage();
		return message.length() > 200 ? message.substring(0, 200) + "…" : message;
	}

}
