package com.zinevanhoof.cleanroom.action;

import java.util.List;

import com.zinevanhoof.cleanroom.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits;
import com.zinevanhoof.cleanroom.duckdb.LakeCommits.Committed;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.version.DatasetVersion;

/**
 * What one {@link ActionType} does; one Spring bean per type, found through {@link ActionKinds}. The lifecycle around
 * it is the same for every type: {@link ActionService} checks the params and queues the APPLY job, {@code ApplyJob}
 * runs it (claims, heartbeats, the reaper), finds an earlier commit of a retried job, profiles the new version and
 * records it. Every action makes exactly one version; looking at the data without changing it is a scan's job.
 *
 * @param <P> what the action does, stored as {@code action.params}
 */
public interface ActionKind<P extends ActionParams> {

	ActionType type();

	Class<P> paramsType();

	/**
	 * Checks the params before the APPLY job is queued; throws an {@code ApiException} when they cannot be applied.
	 *
	 * @param base the dataset's current version, which the action is applied to
	 */
	void validate(Action action, DatasetVersion base, P params);

	/** The APPLY job's first progress message, e.g. "Setting values to empty". */
	String applying(P params);

	/**
	 * Writes the change to the lake as one tagged commit ({@link LakeCommits#commit} with the action's id). Only called
	 * when no commit of this action on {@code base} exists yet, so a retried job never applies twice. The table's latest
	 * data may hold leftovers of an apply that failed after its commit: a kind that updates cells undoes them inside its
	 * commit ({@link com.zinevanhoof.cleanroom.duckdb.LakeLeftovers}); one that rewrites every row replaces them anyway.
	 */
	Committed commit(DuckDbSession session, LakeTable table, Action action, DatasetVersion base, P params) throws Exception;

	/** What the committed snapshot's version looks like; also asked for a retried job whose commit already exists. */
	NewVersion newVersion(DatasetVersion base, P params);

	/** The columns and profiles of the version an action makes. */
	sealed interface NewVersion {

		/**
		 * @param columns   the new version's columns
		 * @param positions the columns to profile again; the others' profiles are copied from the base version
		 */
		record Changed(List<LakeColumn> columns, List<Integer> positions) implements NewVersion {
		}

		/** The data equals an existing version's, so its columns and profiles are copied. */
		record SameAs(int version) implements NewVersion {
		}
	}

}
