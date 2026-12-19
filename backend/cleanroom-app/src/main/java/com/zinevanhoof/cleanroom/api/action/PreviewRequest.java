package com.zinevanhoof.cleanroom.api.action;

import java.util.List;

import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;

/**
 * Which cells an input selects, and what setting a value would change ({@code POST /api/datasets/{id}/preview}).
 *
 * @param version the version to look at; the current one when null
 * @param newValue the value to set; without one only the selected cells are counted
 */
public record PreviewRequest(@Nullable Integer version, @NotNull List<ActionPart> parts, @Nullable ActionNewValue newValue) {
}
