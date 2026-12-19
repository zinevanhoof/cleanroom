package com.zinevanhoof.cleanroom.action;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.zinevanhoof.cleanroom.action.restore.RestoreParams;
import com.zinevanhoof.cleanroom.action.setvalue.SetValueParams;

/**
 * What an action does, read by its APPLY job; stored as JSON in {@code action.params} with the action type as
 * {@code "type"}. Each {@link ActionKind} has its own record; a new one is added to the list below. A draft's params
 * may be incomplete; they are checked when it is applied.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
	@JsonSubTypes.Type(value = SetValueParams.class, name = "SET_VALUE"),
	@JsonSubTypes.Type(value = RestoreParams.class, name = "RESTORE")
})
public interface ActionParams {

	/** What it works on, for types that work on cells; empty for the others. */
	default List<Part> parts() {
		return List.of();
	}

	/**
	 * Whether it can only be applied to the version its input was made on (a part is {@link Part#boundToVersion});
	 * otherwise a queued action may move on to a version an earlier action made meanwhile.
	 */
	default boolean boundToVersion() {
		return parts().stream().anyMatch(Part::boundToVersion);
	}

}
