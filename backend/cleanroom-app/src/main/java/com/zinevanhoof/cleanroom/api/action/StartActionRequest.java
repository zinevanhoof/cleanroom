package com.zinevanhoof.cleanroom.api.action;

import java.util.UUID;

import com.zinevanhoof.cleanroom.action.ActionType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;

/**
 * Starts an action on the current version ({@code POST /api/datasets/{id}/actions}); it is applied right away.
 *
 * @param scanId the scan its selection came from, if any (SET_NULL, REPLACE); the scan may be of an older version as
 *               long as the selected columns did not change since
 * @param params what to do, of the action's own type
 */
public record StartActionRequest(@NotNull ActionType type, @Nullable UUID scanId,
		@NotNull @Valid ActionParamsRequest params) {
}
