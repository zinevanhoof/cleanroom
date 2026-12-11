package com.zinevanhoof.cleanroom.duckdb;

import jakarta.persistence.Embeddable;

/**
 * A dataset's rows as they were at one lake snapshot. Their rowids are consecutive, so row n is rowid
 * {@code firstRowId + n} (see {@link LakeTable#snapshot}).
 *
 * @param firstRowId the lowest rowid; 0 without rows
 */
@Embeddable
public record LakeSnapshot(long snapshotId, long firstRowId, long rowCount) {
}
