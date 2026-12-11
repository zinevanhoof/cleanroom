package com.zinevanhoof.cleanroom.api.action;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.action.ActionParams;
import com.zinevanhoof.cleanroom.action.ActionStatus;
import com.zinevanhoof.cleanroom.action.ActionType;
import com.zinevanhoof.cleanroom.action.Selection;
import com.zinevanhoof.cleanroom.action.replace.ReplaceParams;
import com.zinevanhoof.cleanroom.action.setnull.SetNullParams;
import org.jspecify.annotations.Nullable;

/**
 * An action as the frontend shows it: the answer to starting, reading and restoring. Its params depend on its type
 * and carry the type as {@code "type"}.
 *
 * @param baseVersion   the version it is applied to
 * @param scanId        the scan its selection came from, if any
 * @param resultVersion the version it made, once APPLIED
 * @param message       why it failed
 */
public record ActionResponse(UUID id, ActionType type, ActionStatus status, int baseVersion, @Nullable UUID scanId,
		Params params, @Nullable Integer resultVersion, @Nullable Long cellsChanged, @Nullable String message,
		Instant createdAt) {

	@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
	@JsonSubTypes({
		@JsonSubTypes.Type(value = SetNull.class, name = "SET_NULL"),
		@JsonSubTypes.Type(value = Replace.class, name = "REPLACE"),
		@JsonSubTypes.Type(value = Restore.class, name = "RESTORE")
	})
	public sealed interface Params permits SetNull, Replace, Restore {

		static Params from(ActionParams params) {
			return switch (params) {
				case SetNullParams setNull -> new SetNull(ValuesSelection.from(setNull.selection()));
				case ReplaceParams replace -> new Replace(ValuesSelection.from(replace.selection()), replace.replacement());
				case com.zinevanhoof.cleanroom.action.restore.RestoreParams restore -> new Restore(restore.targetVersion());
				default -> throw new IllegalArgumentException("No response for " + params.getClass().getSimpleName());
			};
		}
	}

	/** SET_NULL: the cells set to NULL. */
	public record SetNull(ValuesSelection selection) implements Params {
	}

	/** REPLACE: the cells that got {@code replacement}. */
	public record Replace(ValuesSelection selection, String replacement) implements Params {
	}

	/** RESTORE: the version whose data became the new version. */
	public record Restore(int targetVersion) implements Params {
	}

	/** Cells by value, per column. */
	public record ValuesSelection(List<Column> columns) {

		/** @param blanks also VARCHAR cells that were empty after trimming */
		public record Column(int position, List<String> values, boolean blanks) {
		}

		static ValuesSelection from(Selection.Values values) {
			return new ValuesSelection(values.columns().stream()
				.map(column -> new Column(column.position(), column.values(), column.blanks()))
				.toList());
		}
	}

	public static ActionResponse from(Action action) {
		return new ActionResponse(action.getId(), action.getType(), action.getStatus(), action.getBaseVersion(),
				action.getScan() == null ? null : action.getScan().getId(), Params.from(action.getParams()),
				action.getResultVersion(), action.getCellsChanged(), action.getMessage(), action.getCreatedAt());
	}

}
