package com.zinevanhoof.cleanroom.job;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import com.zinevanhoof.cleanroom.job.JobHeartbeats.Heartbeat;
import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Runs one claimed job with its type's {@link JobHandler}, sending heartbeats while the work runs, and handles the
 * outcome. If the reaper takes the job away (heartbeats stopped arriving in time), the work is discarded; the reaper
 * has already requeued or failed it. Any other failure marks the job FAILED (see {@link JobClaims#fail}).
 */
@Slf4j
@Component
public class JobRunner {

	private final JobClaims jobs;

	private final JobHeartbeats heartbeats;

	private final Map<JobType, JobHandler> handlers = new EnumMap<>(JobType.class);

	JobRunner(JobClaims jobs, JobHeartbeats heartbeats, List<JobHandler> handlers) {
		this.jobs = jobs;
		this.heartbeats = heartbeats;
		for (JobHandler handler : handlers)
			if (this.handlers.put(handler.type(), handler) != null)
				throw new IllegalStateException("Two handlers for " + handler.type() + " jobs");
	}

	public void run(Claim claim) {
		try (Heartbeat heartbeat = heartbeats.start(claim)) {
			JobHandler handler = handlers.get(claim.type());
			if (handler == null)
				throw new IllegalStateException("No handler for " + claim.type() + " jobs");
			log.info("Running {} job {} for dataset {}", claim.type(), claim.jobId(), claim.dataset().getId());
			handler.run(claim);
			log.info("Finished {} job {} for dataset {}", claim.type(), claim.jobId(), claim.dataset().getId());
		}
		catch (JobLostException e) {
			log.warn("Discarding the result of job {}: {}", claim.jobId(), e.getMessage());
		}
		catch (Exception e) {
			if (jobs.fail(claim, message(e)))
				log.warn("Job {} failed", claim.jobId(), e);
			else
				log.warn("Job {} failed after it was taken away from this worker; discarding", claim.jobId(), e);
		}
	}

	private static String message(Exception e) {
		String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
		return message.length() > 1000 ? message.substring(0, 1000) : message;
	}

}
