package com.zinevanhoof.cleanroom.worker.profile;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.zinevanhoof.cleanroom.worker.config.WorkerProperties;
import com.zinevanhoof.cleanroom.worker.profile.JobStore.Claim;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Refreshes {@code heartbeat_at} of running jobs in the background, so the API's reaper knows the worker is alive. */
@Slf4j
@Component
class JobHeartbeats {

	/** Stops the heartbeat. */
	interface Heartbeat extends AutoCloseable {

		@Override
		void close();

	}

	private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
			Thread.ofPlatform().name("job-heartbeat").daemon().factory());

	private final JobStore jobs;

	private final long intervalMillis;

	JobHeartbeats(JobStore jobs, WorkerProperties properties) {
		this.jobs = jobs;
		this.intervalMillis = properties.heartbeatInterval().toMillis();
	}

	Heartbeat start(Claim claim) {
		ScheduledFuture<?> task = scheduler.scheduleAtFixedRate(() -> beat(claim), intervalMillis, intervalMillis,
				TimeUnit.MILLISECONDS);
		return () -> task.cancel(false);
	}

	private void beat(Claim claim) {
		try {
			if (!jobs.heartbeat(claim))
				log.warn("Job {} was taken away from this worker; its result will be discarded", claim.jobId());
		}
		catch (RuntimeException e) {
			// A missed beat is not fatal; the reaper only acts after several.
			log.warn("Heartbeat for job {} failed: {}", claim.jobId(), e.getMessage());
		}
	}

	@PreDestroy
	void shutdown() {
		scheduler.shutdownNow();
	}

}
