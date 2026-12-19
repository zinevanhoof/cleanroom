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
import com.zinevanhoof.cleanroom.action.restore.RestoreParams;
import com.zinevanhoof.cleanroom.action.setvalue.SetValueParams;
import org.jspecify.annotations.Nullable;

/**
 * An action as the frontend shows it: a draft, or one that is being or was applied. Its params depend on its type and
 * carry the type as {@code "type"}.
 *
 * @param baseVersion   the version it is applied to; null while it is a draft
 * @param resultVersion the version it made, once APPLIED
 * @param message       why it failed (a draft keeps the reason its last apply failed)
 */
public record ActionResponse(UUID id, ActionType type, ActionStatus status, @Nullable Integer baseVersion,
		Params params, @Nullable Integer resultVersion, @Nullable Long cellsChanged, @Nullable String message,
		Instant createdAt, Instant updatedAt) {

	@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
	@JsonSubTypes({
		@JsonSubTypes.Type(value = SetValue.class, name = "SET_VALUE"),
		@JsonSubTypes.Type(value = Restore.class, name = "RESTORE")
	})
	public sealed interface Params permits SetValue, Restore {

		static Params from(ActionParams params) {
			return switch (params) {
				case SetValueParams setValue -> new SetValue(setValue.parts().stream().map(ActionPart::from).toList(),
						ActionNewValue.from(setValue.newValue()));
				case RestoreParams restore -> new Restore(restore.targetVersion());
				default -> throw new IllegalArgumentException("No response for " + params.getClass().getSimpleName());
			};
		}
	}

	/** SET_VALUE: the cells its parts select get {@code newValue} (none yet in a draft). */
	public record SetValue(List<ActionPart> parts, @Nullable ActionNewValue newValue) implements Params {
	}

	/** RESTORE: the version whose data became the new version. */
	public record Restore(int targetVersion) implements Params {
	}

	public static ActionResponse from(Action action) {
		return new ActionResponse(action.getId(), action.getType(), action.getStatus(), action.getBaseVersion(),
				Params.from(action.getParams()), action.getResultVersion(), action.getCellsChanged(), action.getMessage(),
				action.getCreatedAt(), action.getUpdatedAt());
	}

}
