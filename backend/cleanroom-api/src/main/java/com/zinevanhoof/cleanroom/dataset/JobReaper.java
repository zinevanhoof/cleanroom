package com.zinevanhoof.cleanroom.dataset;

import java.util.List;

import com.zinevanhoof.cleanroom.shared.messages.DatasetUploaded;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Finds RUNNING jobs whose worker stopped sending heartbeats and either requeues them (publishing the job's event
 * again through the Modulith outbox, so it is re-sent to RabbitMQ) or, once out of attempts, fails them and their
 * dataset. Lives in the API because the API owns the outbox. Safe to run on several API instances at once: stale
 * rows are locked with FOR UPDATE SKIP LOCKED. A worker that was only slow notices on its next conditional write
 * that it lost the job, and discards its results.
 */
@Slf4j
@Component
class JobReaper {

	static final String STALE_MESSAGE = "worker stopped responding";

	private final JobRepository jobs;

	private final ApplicationEventPublisher events;

	private final JobReaperProperties properties;

	private final TransactionTemplate transaction;

	JobReaper(JobRepository jobs, ApplicationEventPublisher events, JobReaperProperties properties,
			PlatformTransactionManager transactionManager) {
		this.jobs = jobs;
		this.events = events;
		this.properties = properties;
		this.transaction = new TransactionTemplate(transactionManager);
	}

	record Result(int requeued, int failed) {
	}

	@Scheduled(fixedDelayString = "${cleanroom.jobs.reaper.interval:60s}", initialDelayString = "${cleanroom.jobs.reaper.interval:60s}")
	void scheduled() {
		Result result = reap();
		if (result.requeued() + result.failed() > 0)
			log.warn("Reaped abandoned jobs: {} requeued, {} failed", result.requeued(), result.failed());
	}

	/** One pass, in one transaction. */
	Result reap() {
		return transaction.execute(status -> {
			List<Job> stale = jobs.lockStaleRunning(properties.staleAfter().toSeconds(), properties.batchSize());
			int requeued = 0;
			int failed = 0;
			for (Job job : stale) {
				if (job.getAttempts() < properties.maxAttempts()) {
					log.info("Requeuing job {} (attempt {} of {}, worker {} stopped responding)", job.getId(),
							job.getAttempts(), properties.maxAttempts(), job.getClaimedBy());
					job.requeue();
					events.publishEvent(event(job));
					requeued++;
				}
				else {
					log.info("Failing job {} after {} attempts: worker {} stopped responding", job.getId(),
							job.getAttempts(), job.getClaimedBy());
					job.failStale();
					failed++;
				}
			}
			return new Result(requeued, failed);
		});
	}

	private static Object event(Job job) {
		return switch (job.getType()) {
			case PROFILE -> new DatasetUploaded(job.getDataset().getId(), job.getId());
		};
	}

}
