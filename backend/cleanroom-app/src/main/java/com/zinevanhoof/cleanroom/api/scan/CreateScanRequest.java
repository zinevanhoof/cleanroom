package com.zinevanhoof.cleanroom.api.scan;

import java.util.List;

import com.zinevanhoof.cleanroom.scan.ScanType;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;

/**
 * Makes a draft scan ({@code POST /api/datasets/{id}/scans}); it is queued when it is started.
 *
 * @param columns the positions of the columns to look at; every column when left out or empty
 */
public record CreateScanRequest(@NotNull ScanType type, @Nullable List<Integer> columns) {
}
