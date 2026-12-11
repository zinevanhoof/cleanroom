package com.zinevanhoof.cleanroom.api.scan;

import java.util.List;

import com.zinevanhoof.cleanroom.scan.ScanType;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;

/**
 * Starts a scan of the current version ({@code POST /api/datasets/{id}/scans}).
 *
 * @param columns the positions of the columns to look at; every column when left out or empty
 */
public record StartScanRequest(@NotNull ScanType type, @Nullable List<Integer> columns) {
}
