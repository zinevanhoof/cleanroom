package com.zinevanhoof.cleanroom.api.dataset;

import jakarta.validation.constraints.NotBlank;

/**
 * Registers an upload ({@code POST /api/datasets}).
 *
 * @param name        the file name; its extension decides the format
 * @param sizeBytes   the exact size, which the presigned PUT signs
 * @param contentType the file's media type; {@code application/octet-stream} when blank
 */
public record CreateDatasetRequest(@NotBlank String name, long sizeBytes, String contentType) {
}
