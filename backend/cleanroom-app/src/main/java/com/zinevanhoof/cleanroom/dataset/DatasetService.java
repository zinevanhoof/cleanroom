package com.zinevanhoof.cleanroom.dataset;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.action.Action;
import com.zinevanhoof.cleanroom.action.ActionRepository;
import com.zinevanhoof.cleanroom.action.ActionStatus;
import com.zinevanhoof.cleanroom.action.ActionType;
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
 * Uploading datasets, and reading them: the list and one dataset with its jobs, open scans and drafts. Every lookup is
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

	private final ActionRepository actions;

	private final JobScheduler scheduler;

	private final S3Client s3;

	private final S3Presigner presigner;

	private final StorageProperties storage;

	private final LimitsProperties limits;

	public List<DatasetResponse> list(UUID ownerId) {
		List<Dataset> owned = datasets.findByOwnerIdOrderByCreatedAtDesc(ownerId);
		List<UUID> ids = owned.stream().map(Dataset::getId).toList();
		return responses(owned);
	}

	public DatasetResponse get(UUID ownerId, UUID datasetId) {
		return responses(List.of(owned(ownerId, datasetId))).getFirst();
	}

	/** The datasets with their jobs, open scans and drafts, each read for all of them at once. */
	private List<DatasetResponse> responses(List<Dataset> owned) {
		List<UUID> ids = owned.stream().map(Dataset::getId).toList();
		if (ids.isEmpty())
			return List.of();
		Map<UUID, List<Job>> jobsById = jobs.findByDatasetIds(ids).stream()
			.collect(Collectors.groupingBy(job -> job.getDataset().getId()));
		Map<UUID, List<Scan>> scansById = scans.findByDatasetIdInAndStatusInOrderByCreatedAt(ids, ScanStatus.OPEN).stream()
			.collect(Collectors.groupingBy(Scan::getDatasetId));
		Map<UUID, List<Action>> draftsById = actions.findByDatasetIdInAndStatusInOrderByCreatedAt(ids,
				List.of(ActionStatus.DRAFT, ActionStatus.APPLYING)).stream()
			.filter(action -> action.getType() == ActionType.SET_VALUE)
			.collect(Collectors.groupingBy(Action::getDatasetId));
		return owned.stream()
			.map(dataset -> DatasetResponse.from(dataset, jobsById.getOrDefault(dataset.getId(), List.of()),
					scansById.getOrDefault(dataset.getId(), List.of()), draftsById.getOrDefault(dataset.getId(), List.of())))
			.toList();
	}

	/** Registers a dataset and returns a presigned PUT for its file. The signature covers the exact size. */
	@Transactional
	public DatasetUploadResponse create(UUID ownerId, String name, long sizeBytes, String contentType) {
		String format = fileFormat(name);
		checkSize(sizeBytes);
		scheduler.checkQueuedJobs(ownerId);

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

}
