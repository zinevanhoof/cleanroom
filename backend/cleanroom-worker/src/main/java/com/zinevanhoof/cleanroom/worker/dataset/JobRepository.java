package com.zinevanhoof.cleanroom.worker.dataset;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/**
 * Job writes. Apart from the claim, each one only applies while the job is RUNNING and claimed by the given worker,
 * and returns the number of updated rows: 0 means the API's reaper gave the job away (to the queue or to another
 * worker) and this worker must stop.
 */
public interface JobRepository extends JpaRepository<Job, UUID> {

	/** Moves a QUEUED job to RUNNING for this worker. Returns 0 when it is not QUEUED (already claimed, done or failed). */
	@Modifying
	@Query("""
			update Job j set j.status = 'RUNNING', j.claimedBy = :worker, j.heartbeatAt = current_timestamp,
			                 j.attempts = j.attempts + 1, j.startedAt = current_timestamp
			where j.id = :id and j.status = 'QUEUED'""")
	int claim(UUID id, String worker);

	@Modifying
	@Query("""
			update Job j set j.heartbeatAt = current_timestamp
			where j.id = :id and j.status = 'RUNNING' and j.claimedBy = :worker""")
	int heartbeat(UUID id, String worker);

	@Modifying
	@Query("""
			update Job j set j.progress = :progress, j.message = :message
			where j.id = :id and j.status = 'RUNNING' and j.claimedBy = :worker""")
	int progress(UUID id, String worker, int progress, String message);

	@Modifying
	@Query("""
			update Job j set j.status = 'DONE', j.progress = 100, j.message = null, j.finishedAt = current_timestamp
			where j.id = :id and j.status = 'RUNNING' and j.claimedBy = :worker""")
	int done(UUID id, String worker);

	@Modifying
	@Query("""
			update Job j set j.status = 'FAILED', j.message = :message, j.finishedAt = current_timestamp
			where j.id = :id and j.status = 'RUNNING' and j.claimedBy = :worker""")
	int failed(UUID id, String worker, String message);

}
