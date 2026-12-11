package com.zinevanhoof.cleanroom.api.version;

import java.time.Instant;
import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.action.ActionParams;
import com.zinevanhoof.cleanroom.action.ActionType;
import com.zinevanhoof.cleanroom.action.Selection;
import com.zinevanhoof.cleanroom.action.replace.ReplaceParams;
import com.zinevanhoof.cleanroom.action.restore.RestoreParams;
import com.zinevanhoof.cleanroom.scan.ScanType;
import com.zinevanhoof.cleanroom.version.DatasetVersion;
import org.jspecify.annotations.Nullable;

/**
 * One version in the dataset's history ({@code GET /api/datasets/{id}/versions} answers them newest first).
 *
 * @param action the action that made it; null for version 1 (the upload)
 */
public record VersionResponse(int version, Instant createdAt, boolean current, @Nullable MadeBy action) {

	/**
	 * @param scan           the type of the scan its selection came from, if any
	 * @param columnsChanged SET_NULL, REPLACE: how many columns it changed
	 * @param replacement    REPLACE: the value the cells got
	 * @param restoredFrom   RESTORE: the version whose data it has
	 */
	public record MadeBy(UUID id, ActionType type, long cellsChanged, @Nullable ScanType scan,
			@Nullable Integer columnsChanged, @Nullable String replacement, @Nullable Integer restoredFrom) {

		static MadeBy from(Action action) {
			ActionParams params = action.getParams();
			Selection selection = params.selection();
			return new MadeBy(action.getId(), action.getType(), action.getCellsChanged() == null ? 0 : action.getCellsChanged(),
					action.getScan() == null ? null : action.getScan().getType(),
					selection == null ? null : selection.positions().size(),
					params instanceof ReplaceParams replace ? replace.replacement() : null,
					params instanceof RestoreParams restore ? restore.targetVersion() : null);
		}
	}

	/** @param current the dataset's current version; null before the upload is profiled */
	public static VersionResponse from(DatasetVersion version, @Nullable DatasetVersion current) {
		return new VersionResponse(version.getNumber(), version.getCreatedAt(),
				current != null && version.getNumber() == current.getNumber(),
				version.getAction() == null ? null : MadeBy.from(version.getAction()));
	}

}
