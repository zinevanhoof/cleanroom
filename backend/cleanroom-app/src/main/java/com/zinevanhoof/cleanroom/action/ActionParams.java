package com.zinevanhoof.cleanroom.action;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.zinevanhoof.cleanroom.action.replace.ReplaceParams;
import com.zinevanhoof.cleanroom.action.restore.RestoreParams;
import com.zinevanhoof.cleanroom.action.setnull.SetNullParams;
import org.jspecify.annotations.Nullable;

/**
 * What an action does, read by its APPLY job; stored as JSON in {@code action.params} with the action type as
 * {@code "type"}. Each {@link ActionKind} has its own record; a new one is added to the list below.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
	@JsonSubTypes.Type(value = SetNullParams.class, name = "SET_NULL"),
	@JsonSubTypes.Type(value = ReplaceParams.class, name = "REPLACE"),
	@JsonSubTypes.Type(value = RestoreParams.class, name = "RESTORE")
})
public interface ActionParams {

	/** What it works on, for types that work on a selection (which can come from a scan); null for the others. */
	default @Nullable Selection selection() {
		return null;
	}

}
