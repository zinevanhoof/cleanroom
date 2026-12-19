package com.zinevanhoof.cleanroom.scan.disguisednulls;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.BitSet;
import java.util.List;
import java.util.Map;

import com.zinevanhoof.cleanroom.scan.disguisednulls.TextColumnReader.TextColumn;
import com.zinevanhoof.cleanroom.scan.disguisednulls.TopScores.Scored;
import org.junit.jupiter.api.Test;

class TopScoresTests {

	@Test
	void keepsTheBestScoresTheShortestValuesAndTheWatchedOnes() {
		BitSet tooLong = new BitSet();
		tooLong.set(1);
		TextColumn column = new TextColumn(6, tooLong, Map.of(4, "onbekend"));
		TopScores top = new TopScores(column, 2, 3);
		double[] scores = { 1.0, 9.0, 5.0, 5.0, -2.0, 7.0 };
		for (int i = 0; i < scores.length; i++)
			top.accept(i, scores[i]);

		// equal scores keep the column's order
		assertThat(top.best()).containsExactly(new Scored(1, 9.0), new Scored(5, 7.0), new Scored(2, 5.0));
		// value 1 is too long for the LLM
		assertThat(top.shown()).containsExactly(new Scored(5, 7.0), new Scored(2, 5.0));
		assertThat(top.watched()).containsExactlyEntriesOf(Map.of("onbekend", -2.0));
	}

	@Test
	void aColumnWithFewerValuesThanAskedForKeepsThemAll() {
		TopScores top = new TopScores(new TextColumn(2, new BitSet(), Map.of()), 50, 20);
		top.accept(0, -1.0);
		top.accept(1, 3.0);

		assertThat(top.best()).extracting(Scored::index).isEqualTo(List.of(1, 0));
		assertThat(top.shown()).extracting(Scored::index).isEqualTo(List.of(1, 0));
	}

}
