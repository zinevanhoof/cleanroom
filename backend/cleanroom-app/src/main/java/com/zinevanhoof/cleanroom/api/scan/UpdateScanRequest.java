package com.zinevanhoof.cleanroom.api.scan;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * Replaces a draft scan's columns ({@code PUT /api/datasets/{id}/scans/{scanId}}).
 *
 * @param columns the positions of the columns to look at; every column when left out or empty
 */
public record UpdateScanRequest(@Nullable List<Integer> columns) {
}
