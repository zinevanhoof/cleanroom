package com.zinevanhoof.cleanroom.dataset;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.zinevanhoof.cleanroom.config.LimitsProperties;
import com.zinevanhoof.cleanroom.shared.messages.DatasetUploaded;
import com.zinevanhoof.cleanroom.storage.StorageProperties;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;

@Service
@RequiredArgsConstructor
public class DatasetService {

	private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

	private final DatasetRepository datasets;

	private final JobRepository jobs;

	private final S3Client s3;

	private final S3Presigner presigner;

	private final StorageProperties storage;

	private final LimitsProperties limits;

	private final ApplicationEventPublisher events;

	private final JdbcClient jdbc;

	public record Upload(UUID datasetId, String uploadUrl, Map<String, String> headers) {
	}

	/** Registers a dataset and returns a presigned PUT for its file. The signature covers the exact size. */
	@Transactional
	public Upload create(UUID ownerId, String name, long sizeBytes, String contentType) {
		String format = fileFormat(name);
		checkSize(sizeBytes);
		checkActiveJobs(ownerId);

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
		return new Upload(dataset.getId(), presigned.url().toString(), headers);
	}

	/**
	 * Checks the uploaded object and queues the dataset for profiling. Job creation is serialized per owner, so
	 * concurrent confirms cannot both pass the active-job limit.
	 */
	@Transactional
	public void confirm(UUID ownerId, UUID datasetId) {
		lockJobsOf(ownerId);
		Dataset dataset = datasets.findByIdAndOwnerId(datasetId, ownerId).orElseThrow(ApiException::notFound);
		if (dataset.getStatus() != DatasetStatus.AWAITING_UPLOAD)
			throw new ApiException(HttpStatus.CONFLICT, "already_confirmed", "This upload was already confirmed");

		long size = headUpload(dataset).contentLength();
		if (size != dataset.getSizeBytes())
			throw new ApiException(HttpStatus.BAD_REQUEST, "size_mismatch",
					"Uploaded file is %d bytes, expected %d".formatted(size, dataset.getSizeBytes()));
		checkSize(size);
		checkActiveJobs(ownerId);

		dataset.markUploaded();
		Job job;
		try {
			// Flush now so the one-active-job-per-dataset index is checked here, not at commit.
			job = jobs.saveAndFlush(Job.queued(dataset, JobType.PROFILE));
		}
		catch (DataIntegrityViolationException e) {
			throw activeJobConflict();
		}
		events.publishEvent(new DatasetUploaded(dataset.getId(), job.getId()));
	}

	/**
	 * Takes a transaction-scoped advisory lock on the owner, released at commit or rollback. Everything that creates
	 * a job for this owner takes it before counting their active jobs, so count-then-insert cannot interleave.
	 */
	private void lockJobsOf(UUID ownerId) {
		jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(?))").param(ownerId.toString()).query((row, i) -> 1).list();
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

	private void checkActiveJobs(UUID ownerId) {
		if (jobs.countByOwnerIdAndStatusIn(ownerId, JobStatus.ACTIVE) >= limits.maxActiveJobs())
			throw activeJobConflict();
	}

	private ApiException activeJobConflict() {
		String message = limits.maxActiveJobs() == 1 ? "You already have a job running"
				: "You already have %d jobs running".formatted(limits.maxActiveJobs());
		return new ApiException(HttpStatus.CONFLICT, "too_many_active_jobs", message);
	}

}
