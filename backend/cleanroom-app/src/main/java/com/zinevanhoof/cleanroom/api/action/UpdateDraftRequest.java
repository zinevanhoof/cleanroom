package com.zinevanhoof.cleanroom.api.action;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** Replaces a draft's params ({@code PUT /api/datasets/{id}/actions/{actionId}}); the frontend saves as the user edits. */
public record UpdateDraftRequest(@NotNull @Valid ActionParamsRequest params) {
}
