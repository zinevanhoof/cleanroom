package com.zinevanhoof.cleanroom.scan.disguisednulls;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

import com.zinevanhoof.cleanroom.scan.disguisednulls.TextColumnReader.TextColumn;

/**
 * What the scan job keeps of one TEXT column's detector scores, which come a value at a time (a column can have
 * millions): its best values, and the scores of the values it needs anyway (SQL candidates and shape examples).
 */
final class TopScores implements PlaceholderDetector.Scores {

	/** A value by its index in the column (see {@link TextColumn}) and its score. */
	record Scored(int index, double score) {
	}

	/** Highest score first; equal scores in the column's order. */
	static final Comparator<Scored> BEST_FIRST = Comparator.comparingDouble(Scored::score).reversed()
		.thenComparingInt(Scored::index);

	private final TextColumn column;

	private final Best shown;

	private final Best best;

	private final Map<String, Double> watched = new HashMap<>();

	/**
	 * @param shownCount how many values to keep that are short enough to show the LLM
	 * @param bestCount  how many values to keep of all
	 */
	TopScores(TextColumn column, int shownCount, int bestCount) {
		this.column = column;
		this.shown = new Best(shownCount);
		this.best = new Best(bestCount);
	}

	@Override
	public int size() {
		return column.size();
	}

	@Override
	public void accept(int index, double score) {
		if (!column.tooLong().get(index))
			shown.offer(index, score);
		best.offer(index, score);
		String value = column.watched().get(index);
		if (value != null)
			watched.put(value, score);
	}

	/** The best values that are not too long for the LLM, best first. */
	List<Scored> shown() {
		return shown.sorted();
	}

	/** The best values of all, best first. */
	List<Scored> best() {
		return best.sorted();
	}

	/** The scores of the column's watched values that occur in it. */
	Map<String, Double> watched() {
		return watched;
	}

	/** The {@code limit} best scores seen so far. */
	private static final class Best {

		private final int limit;

		/** The worst kept score at the head. */
		private final PriorityQueue<Scored> kept = new PriorityQueue<>(BEST_FIRST.reversed());

		Best(int limit) {
			this.limit = limit;
		}

		void offer(int index, double score) {
			if (limit <= 0)
				return;
			if (kept.size() < limit) {
				kept.add(new Scored(index, score));
				return;
			}
			// Values come in index order, so a later value that only equals the worst kept one is not better.
			if (score > kept.element().score()) {
				kept.poll();
				kept.add(new Scored(index, score));
			}
		}

		List<Scored> sorted() {
			List<Scored> sorted = new ArrayList<>(kept);
			sorted.sort(BEST_FIRST);
			return sorted;
		}
	}

}
