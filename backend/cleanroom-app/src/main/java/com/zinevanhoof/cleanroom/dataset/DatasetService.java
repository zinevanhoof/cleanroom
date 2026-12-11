package com.zinevanhoof.cleanroom.dataset;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.api.dataset.DatasetResponse;
import com.zinevanhoof.cleanroom.api.dataset.DatasetUploadResponse;
import com.zinevanhoof.cleanroom.config.LimitsProperties;
import com.zinevanhoof.cleanroom.job.Job;
import com.zinevanhoof.cleanroom.job.JobRepository;
import com.zinevanhoof.cleanroom.job.JobScheduler;
import com.zinevanhoof.cleanroom.scan.Scan;
import com.zinevanhoof.cleanroom.scan.ScanRepository;
import com.zinevanhoof.cleanroom.scan.ScanStatus;
import com.zinevanhoof.cleanroom.storage.StorageProperties;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;

/**
 * Uploading datasets, and reading them: the list and one dataset with its latest job and open scan. Every lookup is
 * scoped to the owner; other users' datasets are "not found". Versions are read through {@code version/VersionService}.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DatasetService {

	private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

	private final DatasetRepository datasets;

	private final JobRepository jobs;

	private final ScanRepository scans;

	private final JobScheduler scheduler;

	private final S3Client s3;

	private final S3Presigner presigner;

	private final StorageProperties storage;

	private final LimitsProperties limits;

	public List<DatasetResponse> list(UUID ownerId) {
		List<Dataset> owned = datasets.findByOwnerIdOrderByCreatedAtDesc(ownerId);
		List<UUID> ids = owned.stream().map(Dataset::getId).toList();
		Map<UUID, Job> latestJobs = latestJobs(ids);
		Map<UUID, Scan> openScans = openScans(ids);
		return owned.stream()
			.map(dataset -> DatasetResponse.from(dataset, latestJobs.get(dataset.getId()), openScans.get(dataset.getId())))
			.toList();
	}

	public DatasetResponse get(UUID ownerId, UUID datasetId) {
		Dataset dataset = owned(ownerId, datasetId);
		return DatasetResponse.from(dataset, latestJobs(List.of(datasetId)).get(datasetId), openScans(List.of(datasetId)).get(datasetId));
	}

	/** Registers a dataset and returns a presigned PUT for its file. The signature covers the exact size. */
	@Transactional
	public DatasetUploadResponse create(UUID ownerId, String name, long sizeBytes, String contentType) {
		String format = fileFormat(name);
		checkSize(sizeBytes);
		scheduler.checkActiveJobs(ownerId);

		String type = contentType == null || contentType.isBlank() ? DEFAULT_CONTENT_TYPE : contentType;
		Dataset dataset = datasets.save(Dataset.awaitingUpload(ownerId, name, format, type, sizeBytes));

		PresignedPutObjectRequest presigned = presigner.presignPutObject(request -> request
			.signatureDuration(storage.uploadUrlTtl())
			.putObjectRequest(put -> put
				.bucket(storage.uploadsBucket())
				.key(dataset.getObjectKey())
				.contentType(type)
				.contentLength(sizeBytes)));

		// The browser sets Host and Content-Length itself (it may not set them by hand) but must send the rest.
		Map<String, String> headers = presigned.signedHeaders().entrySet().stream()
			.filter(header -> !header.getKey().equalsIgnoreCase(HttpHeaders.HOST)
					&& !header.getKey().equalsIgnoreCase(HttpHeaders.CONTENT_LENGTH))
			.collect(Collectors.toMap(Map.Entry::getKey, header -> String.join(",", header.getValue())));
		return new DatasetUploadResponse(dataset.getId(), presigned.url().toString(), headers);
	}

	/**
	 * Checks the uploaded object and queues the dataset for profiling. Job creation is serialized per owner, so
	 * concurrent confirms cannot both pass the active-job limit.
	 */
	@Transactional
	public void confirm(UUID ownerId, UUID datasetId) {
		scheduler.lock(ownerId);
		Dataset dataset = owned(ownerId, datasetId);
		if (dataset.getStatus() != DatasetStatus.AWAITING_UPLOAD)
			throw new ApiException(HttpStatus.CONFLICT, "already_confirmed", "This upload was already confirmed");

		long size = headUpload(dataset).contentLength();
		if (size != dataset.getSizeBytes())
			throw new ApiException(HttpStatus.BAD_REQUEST, "size_mismatch",
					"Uploaded file is %d bytes, expected %d".formatted(size, dataset.getSizeBytes()));
		checkSize(size);

		dataset.markUploaded();
		scheduler.profile(dataset);
	}

	private HeadObjectResponse headUpload(Dataset dataset) {
		try {
			return s3.headObject(head -> head.bucket(storage.uploadsBucket()).key(dataset.getObjectKey()));
		}
		catch (S3Exception e) {
			if (e.statusCode() == HttpStatus.NOT_FOUND.value())
				throw new ApiException(HttpStatus.BAD_REQUEST, "upload_missing", "The file was not uploaded");
			throw e;
		}
	}

	private String fileFormat(String name) {
		int dot = name.lastIndexOf('.');
		String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
		if (!limits.allowedExtensions().contains(extension))
			throw new ApiException(HttpStatus.BAD_REQUEST, "unsupported_type",
					"Unsupported file type. Allowed: " + String.join(", ", limits.allowedExtensions()));
		return extension;
	}

	private void checkSize(long sizeBytes) {
		if (sizeBytes <= 0)
			throw new ApiException(HttpStatus.BAD_REQUEST, "empty_file", "The file is empty");
		if (sizeBytes > limits.maxFileBytes().toBytes())
			throw new ApiException(HttpStatus.BAD_REQUEST, "file_too_large",
					"The file is larger than the limit of %d bytes".formatted(limits.maxFileBytes().toBytes()));
	}

	private Dataset owned(UUID ownerId, UUID datasetId) {
		return datasets.findByIdAndOwnerId(datasetId, ownerId).orElseThrow(ApiException::notFound);
	}

	private Map<UUID, Job> latestJobs(List<UUID> datasetIds) {
		if (datasetIds.isEmpty())
			return Map.of();
		// Ordered by creation, so the last job per dataset wins.
		return jobs.findByDatasetIds(datasetIds).stream()
			.collect(Collectors.toMap(job -> job.getDataset().getId(), Function.identity(), (older, newer) -> newer));
	}

	private Map<UUID, Scan> openScans(List<UUID> datasetIds) {
		if (datasetIds.isEmpty())
			return Map.of();
		// Newest first, so the first one per dataset wins.
		return scans.findByDatasetIdInAndStatusInOrderByCreatedAtDesc(datasetIds, ScanStatus.OPEN).stream()
			.collect(Collectors.toMap(Scan::getDatasetId, Function.identity(), (newer, older) -> newer));
	}

}
