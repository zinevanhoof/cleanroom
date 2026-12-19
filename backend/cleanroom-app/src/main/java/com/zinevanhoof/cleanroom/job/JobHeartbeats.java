package com.zinevanhoof.cleanroom.job;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Refreshes {@code heartbeat_at} of running jobs in the background, so the reaper knows the worker is alive. */
@Slf4j
@Component
public class JobHeartbeats {

	/** Stops the heartbeat. */
	public interface Heartbeat extends AutoCloseable {

		@Override
		void close();

	}

	private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
			Thread.ofPlatform().name("job-heartbeat").daemon().factory());

	private final JobClaims jobs;

	private final long intervalMillis;

	public JobHeartbeats(JobClaims jobs, WorkerProperties properties) {
		this.jobs = jobs;
		this.intervalMillis = properties.heartbeatInterval().toMillis();
	}

	/** Beats until closed. Closing waits for a beat in progress, so none is written after close returns. */
	public Heartbeat start(Claim claim) {
		Object lock = new Object();
		boolean[] stopped = { false };
		ScheduledFuture<?> task = scheduler.scheduleAtFixedRate(() -> {
			synchronized (lock) {
				if (!stopped[0])
					beat(claim);
			}
		}, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
		return () -> {
			task.cancel(false);
			synchronized (lock) {
				stopped[0] = true;
			}
		};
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
	public void shutdown() {
		scheduler.shutdownNow();
	}

}
