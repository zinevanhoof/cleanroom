package com.zinevanhoof.cleanroom.api.action;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * Creates a draft action ({@code POST /api/datasets/{id}/actions}), which the user builds in its own tab and applies
 * later.
 *
 * @param params what it does so far; it may be incomplete
 */
public record CreateDraftRequest(@NotNull @Valid ActionParamsRequest params) {
}
