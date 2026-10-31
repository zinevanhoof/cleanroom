package com.zinevanhoof.cleanroom.worker.profile;

import java.util.Optional;
import java.util.UUID;

import com.zinevanhoof.cleanroom.shared.messages.DatasetUploaded;
import com.zinevanhoof.cleanroom.shared.messages.Jobs;
import com.zinevanhoof.cleanroom.worker.dataset.Dataset;
import com.zinevanhoof.cleanroom.worker.duckdb.DuckDbSession;
import com.zinevanhoof.cleanroom.worker.duckdb.DuckDbSessions;
import com.zinevanhoof.cleanroom.worker.profile.DatasetIngestor.LakeTable;
import com.zinevanhoof.cleanroom.worker.profile.JobHeartbeats.Heartbeat;
import com.zinevanhoof.cleanroom.worker.profile.JobStore.Claim;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * Runs a PROFILE job: claim it, load the upload into the lake as the dataset's first version, profile it and
 * store the profile, sending heartbeats meanwhile. A job that is not QUEUED (e.g. a redelivered message) is skipped.
 * If the API's reaper takes the job away (heartbeats stopped arriving in time), the work is discarded and the
 * message acked; the reaper has already re-sent it. A failure marks the job and dataset FAILED and dead-letters
 * the message.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class ProfileJobListener {

	private final JobStore jobs;

	private final JobHeartbeats heartbeats;

	private final DuckDbSessions sessions;

	private final DatasetIngestor ingestor;

	private final DatasetProfiler profiler;

	@RabbitListener(queues = Jobs.PROFILE_QUEUE)
	void onDatasetUploaded(DatasetUploaded event) {
		UUID jobId = event.jobId();
		Optional<Claim> claimed = jobs.claim(jobId);
		if (claimed.isEmpty()) {
			log.info("Skipping job {}: not queued", jobId);
			return;
		}
		Claim claim = claimed.get();
		try (Heartbeat heartbeat = heartbeats.start(claim)) {
			run(claim);
			log.info("Profiled dataset {} (job {})", claim.dataset().getId(), jobId);
		}
		catch (JobLostException e) {
			log.warn("Discarding the result of job {}: {}", jobId, e.getMessage());
		}
		catch (Exception e) {
			if (!jobs.fail(claim, message(e))) {
				log.warn("Job {} failed after it was taken away from this worker; discarding", jobId, e);
				return;
			}
			log.warn("Job {} failed", jobId, e);
			throw new AmqpRejectAndDontRequeueException("Job " + jobId + " failed", e);
		}
	}

	private void run(Claim claim) throws Exception {
		Dataset dataset = claim.dataset();
		jobs.progress(claim, 5, "Loading into the lake");
		try (DuckDbSession session = sessions.open()) {
			LakeTable table = ingestor.ingest(session, dataset.getId(), dataset.getObjectKey(), dataset.getFileFormat());
			jobs.progress(claim, 30, "Profiling columns");
			var profile = profiler.profile(session, dataset.getId(), table, (done, total) ->
				jobs.progress(claim, 30 + 65 * done / total, "Profiled %d of %d columns".formatted(done, total)));
			jobs.complete(claim, table, profile);
		}
	}

	private static String message(Exception e) {
		String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
		return message.length() > 1000 ? message.substring(0, 1000) : message;
	}

}
