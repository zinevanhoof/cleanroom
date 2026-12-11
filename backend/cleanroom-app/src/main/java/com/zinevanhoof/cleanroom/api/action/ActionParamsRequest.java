package com.zinevanhoof.cleanroom.api.action;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.zinevanhoof.cleanroom.action.ActionParams;
import com.zinevanhoof.cleanroom.action.Selection;
import com.zinevanhoof.cleanroom.action.replace.ReplaceParams;
import com.zinevanhoof.cleanroom.action.restore.RestoreParams;
import com.zinevanhoof.cleanroom.action.setnull.SetNullParams;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** What an action does, by its type ({@code "type"}); sent with {@link StartActionRequest}. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
	@JsonSubTypes.Type(value = ActionParamsRequest.SetNull.class, name = "SET_NULL"),
	@JsonSubTypes.Type(value = ActionParamsRequest.Replace.class, name = "REPLACE"),
	@JsonSubTypes.Type(value = ActionParamsRequest.Restore.class, name = "RESTORE")
})
public sealed interface ActionParamsRequest {

	/** The params as the APPLY job reads them. */
	ActionParams toParams();

	/** @param columns per column, the values (and whether blanks) it selects */
	record ValuesSelection(@NotNull List<@NotNull Column> columns) {

		/**
		 * @param values cells whose trimmed (VARCHAR) or string value is one of these
		 * @param blanks also VARCHAR cells that are empty after trimming
		 */
		public record Column(int position, List<String> values, boolean blanks) {
		}

		Selection.Values toSelection() {
			return new Selection.Values(columns.stream()
				.map(column -> new Selection.Values.ColumnValues(column.position(), column.values(), column.blanks()))
				.toList());
		}
	}

	/** @param selection the cells that become NULL */
	record SetNull(@NotNull @Valid ValuesSelection selection) implements ActionParamsRequest {

		@Override
		public SetNullParams toParams() {
			return new SetNullParams(selection.toSelection());
		}
	}

	/**
	 * @param selection   the cells that get the new value
	 * @param replacement the new value; cast to the column's type for columns that are not VARCHAR
	 */
	record Replace(@NotNull @Valid ValuesSelection selection, @NotNull String replacement) implements ActionParamsRequest {

		@Override
		public ReplaceParams toParams() {
			return new ReplaceParams(selection.toSelection(), replacement);
		}
	}

	/** @param targetVersion the version whose data becomes the new version */
	record Restore(int targetVersion) implements ActionParamsRequest {

		@Override
		public RestoreParams toParams() {
			return new RestoreParams(targetVersion);
		}
	}

}
