package com.zinevanhoof.cleanroom.api.version;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.action.ActionParams;
import com.zinevanhoof.cleanroom.action.ActionType;
import com.zinevanhoof.cleanroom.action.Part;
import com.zinevanhoof.cleanroom.action.restore.RestoreParams;
import com.zinevanhoof.cleanroom.action.setvalue.SetValueInput;
import com.zinevanhoof.cleanroom.action.setvalue.SetValueParams;
import com.zinevanhoof.cleanroom.api.action.ActionNewValue;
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
	 * @param baseVersion    the version it was applied to (what undoing it restores)
	 * @param columnsChanged SET_VALUE: how many columns it changed
	 * @param newValue       SET_VALUE: what the cells got
	 * @param scans          SET_VALUE: the types of the scans its input came from, if any
	 * @param fromGrid       SET_VALUE: whether part of its input was picked in the grid or typed
	 * @param restoredFrom   RESTORE: the version whose data it has
	 */
	public record MadeBy(UUID id, ActionType type, @Nullable Integer baseVersion, long cellsChanged,
			@Nullable Integer columnsChanged, @Nullable ActionNewValue newValue, List<ScanType> scans, boolean fromGrid,
			@Nullable Integer restoredFrom) {

		static MadeBy from(Action action, DatasetVersion made, Map<UUID, ScanType> scanTypes) {
			ActionParams params = action.getParams();
			List<Part> parts = params.parts();
			Integer columns = null;
			ActionNewValue newValue = null;
			if (params instanceof SetValueParams setValue) {
				columns = SetValueInput.positions(made, parts).size();
				newValue = ActionNewValue.from(setValue.newValue());
			}
			List<ScanType> scans = parts.stream()
				.map(part -> part instanceof Part.Matching values && values.from() != null ? values.from().scanId() : null)
				.filter(Objects::nonNull)
				.map(scanTypes::get)
				.filter(Objects::nonNull)
				.distinct()
				.toList();
			boolean fromGrid = parts.stream().anyMatch(part -> !(part instanceof Part.Matching values)
					|| values.from() == null || values.from().kind() != Part.SourceKind.SCAN);
			return new MadeBy(action.getId(), action.getType(), action.getBaseVersion(),
					action.getCellsChanged() == null ? 0 : action.getCellsChanged(), columns, newValue, scans, fromGrid,
					params instanceof RestoreParams restore ? restore.targetVersion() : null);
		}
	}

	/**
	 * @param current   the dataset's current version; null before the upload is profiled
	 * @param scanTypes the types of the scans the actions' inputs name
	 */
	public static VersionResponse from(DatasetVersion version, @Nullable DatasetVersion current,
			Map<UUID, ScanType> scanTypes) {
		return new VersionResponse(version.getNumber(), version.getCreatedAt(),
				current != null && version.getNumber() == current.getNumber(),
				version.getAction() == null ? null : MadeBy.from(version.getAction(), version, scanTypes));
	}

}
