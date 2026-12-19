package com.zinevanhoof.cleanroom.version;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.api.version.ColumnProfileResponse;
import com.zinevanhoof.cleanroom.api.version.RowsResponse;
import com.zinevanhoof.cleanroom.api.version.ShapesResponse;
import com.zinevanhoof.cleanroom.api.version.VersionResponse;
import com.zinevanhoof.cleanroom.dataset.Dataset;
import com.zinevanhoof.cleanroom.dataset.DatasetRepository;
import com.zinevanhoof.cleanroom.duckdb.LakeColumn;
import com.zinevanhoof.cleanroom.duckdb.LakeTable;
import com.zinevanhoof.cleanroom.scan.Scan;
import com.zinevanhoof.cleanroom.scan.ScanRepository;
import com.zinevanhoof.cleanroom.scan.ScanType;
import com.zinevanhoof.cleanroom.storage.LakeReader;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reading a dataset's versions. Every lookup is scoped to the owner; other users' datasets are "not found". */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class VersionService {

	/** Most rows one page may have. */
	static final int MAX_PAGE = 500;

	/** Most shapes one page may have. */
	static final int MAX_SHAPES_PAGE = 200;

	private final DatasetRepository datasets;

	private final DatasetVersionRepository versions;

	private final LakeReader lake;

	private final ScanRepository scans;

	private final ColumnShapeRepository shapes;

	/** @param version the current version when null */
	public List<ColumnProfileResponse> profile(UUID ownerId, UUID datasetId, @Nullable Integer version) {
		DatasetVersion found = version(owned(ownerId, datasetId), version);
		return found.getColumns().stream().map(column -> ColumnProfileResponse.from(found, column)).toList();
	}

	/**
	 * @param version  the current version when null
	 * @param position the column's position
	 * @param limit    at most {@value #MAX_SHAPES_PAGE}
	 */
	public ShapesResponse shapes(UUID ownerId, UUID datasetId, @Nullable Integer version, int position, int offset,
			int limit) {
		if (offset < 0 || limit < 1)
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", "offset must be at least 0 and limit at least 1");
		DatasetVersion found = version(owned(ownerId, datasetId), version);
		if (position < 0 || position >= found.getColumns().size())
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request",
					"Version %d has no column at position %d".formatted(found.getNumber(), position));
		ColumnProfile profile = found.getProfiles().get(position);
		return ShapesResponse.from(found.getNumber(), position, offset, shapes.countByIdProfileId(profile.getId()),
				profile.getShapeCount(), shapes.page(profile.getId(), offset, Math.min(limit, MAX_SHAPES_PAGE)));
	}

	/** Newest first, each with the action that made it and the types of the scans its input came from. */
	public List<VersionResponse> versions(UUID ownerId, UUID datasetId) {
		Dataset dataset = owned(ownerId, datasetId);
		DatasetVersion current = dataset.getCurrentVersion();
		Map<UUID, ScanType> scanTypes = scans.findByDatasetId(datasetId).stream()
			.collect(Collectors.toMap(Scan::getId, Scan::getType));
		return versions.findByDatasetIdOrderByNumberDesc(datasetId).stream()
			.map(version -> VersionResponse.from(version, current, scanTypes))
			.toList();
	}

	/**
	 * @param version the current version when null
	 * @param limit   at most {@value #MAX_PAGE}
	 */
	public RowsResponse rows(UUID ownerId, UUID datasetId, @Nullable Integer version, long offset, int limit) {
		if (offset < 0 || limit < 1)
			throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request", "offset must be at least 0 and limit at least 1");
		DatasetVersion found = version(owned(ownerId, datasetId), version);
		List<LakeColumn> columns = found.getColumns();
		long totalRows = found.getSnapshot().rowCount();
		List<List<String>> rows;
		try {
			rows = columns.isEmpty() || offset >= totalRows ? List.of()
					: lake.page(LakeTable.of(datasetId), found.getSnapshot(), columns, offset, Math.min(limit, MAX_PAGE));
		}
		catch (SQLException e) {
			throw new IllegalStateException("Could not read version " + found.getNumber() + " of dataset " + datasetId, e);
		}
		return RowsResponse.from(found, offset, rows);
	}

	private DatasetVersion version(Dataset dataset, @Nullable Integer version) {
		DatasetVersion current = dataset.getCurrentVersion();
		Optional<DatasetVersion> found = version == null || current != null && current.getNumber() == version
				? Optional.ofNullable(current) : versions.findByDatasetIdAndNumber(dataset.getId(), version);
		return found.orElseThrow(ApiException::notFound);
	}

	private Dataset owned(UUID ownerId, UUID datasetId) {
		return datasets.findByIdAndOwnerId(datasetId, ownerId).orElseThrow(ApiException::notFound);
	}

}
