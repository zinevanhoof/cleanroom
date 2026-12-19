package com.zinevanhoof.cleanroom.job;

import java.util.Optional;

import com.zinevanhoof.cleanroom.config.WorkerProperties;
import com.zinevanhoof.cleanroom.job.JobClaims.Claim;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * The worker: {@code cleanroom.worker.concurrency} threads that each claim the oldest QUEUED job
 * ({@link JobClaims#claimNext}, safe across threads and processes thanks to SKIP LOCKED), run it, and look again. When
 * there is nothing to do a thread waits up to {@code cleanroom.worker.poll-interval}, or until this process queues a job
 * ({@link JobQueued}, after its transaction commits). Jobs queued by another process are found at the next poll.
 * <p>
 * Off with {@code cleanroom.worker.enabled=false}, for an instance that only serves the web app while another one runs
 * the jobs. A job still running when the process stops is not waited for: its heartbeats stop and the reaper requeues
 * it.
 */
@Slf4j
@Component
@ConditionalOnBooleanProperty(name = "cleanroom.worker.enabled", matchIfMissing = true)
class JobPoller implements SmartLifecycle {

	private final JobClaims jobs;

	private final JobRunner runner;

	private final WorkerProperties properties;

	private final Object signal = new Object();

	/** A wake-up that no waiting thread has seen yet; guarded by {@link #signal}. */
	private boolean signalled;

	private volatile boolean running;

	JobPoller(JobClaims jobs, JobRunner runner, WorkerProperties properties) {
		this.jobs = jobs;
		this.runner = runner;
		this.properties = properties;
	}

	@Override
	public void start() {
		running = true;
		for (int i = 1; i <= properties.concurrency(); i++)
			Thread.ofPlatform().name("job-worker-" + i).daemon().start(this::loop);
		log.info("Worker started: {} job thread(s), polling every {}", properties.concurrency(), properties.pollInterval());
	}

	@Override
	public void stop() {
		running = false;
		wake();
	}

	@Override
	public boolean isRunning() {
		return running;
	}

	@TransactionalEventListener
	void onJobQueued(JobQueued event) {
		wake();
	}

	private void loop() {
		while (running) {
			try {
				Optional<Claim> claim = jobs.claimNext();
				if (claim.isPresent())
					runner.run(claim.get());
				else
					awaitWork();
			}
			catch (InterruptedException e) {
				return;
			}
			catch (RuntimeException e) {
				// E.g. the database is unreachable; try again at the next poll.
				log.warn("Looking for a job failed: {}", e.getMessage());
				try {
					awaitWork();
				}
				catch (InterruptedException interrupted) {
					return;
				}
			}
		}
	}

	private void awaitWork() throws InterruptedException {
		synchronized (signal) {
			if (!signalled && running)
				signal.wait(properties.pollInterval().toMillis());
			signalled = false;
		}
	}

	private void wake() {
		synchronized (signal) {
			signalled = true;
			signal.notifyAll();
		}
	}

}
