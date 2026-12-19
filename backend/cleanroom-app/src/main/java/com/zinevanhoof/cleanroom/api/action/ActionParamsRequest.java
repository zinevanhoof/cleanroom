package com.zinevanhoof.cleanroom.api.action;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.zinevanhoof.cleanroom.action.ActionParams;
import com.zinevanhoof.cleanroom.action.setvalue.SetValueParams;
import org.jspecify.annotations.Nullable;

/**
 * What a draft does, by its type ({@code "type"}); sent with {@link CreateDraftRequest} and {@link UpdateDraftRequest}.
 * It may be incomplete while the user builds it; it is checked when the draft is applied.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
	@JsonSubTypes.Type(value = ActionParamsRequest.SetValue.class, name = "SET_VALUE")
})
public sealed interface ActionParamsRequest {

	/** The params as they are stored and as the APPLY job reads them. */
	ActionParams toParams();

	/**
	 * @param parts what the cells are; none yet is fine for a draft
	 * @param newValue what they get; none yet is fine for a draft
	 */
	record SetValue(@Nullable List<ActionPart> parts, @Nullable ActionNewValue newValue) implements ActionParamsRequest {

		@Override
		public SetValueParams toParams() {
			return new SetValueParams(parts == null ? List.of()
					: parts.stream().map(part -> part == null ? null : part.toPart()).toList(),
					newValue == null ? null : newValue.toNewValue());
		}
	}

}
