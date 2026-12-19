package com.zinevanhoof.cleanroom.job;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/**
 * Jobs. The worker's writes ({@link #claim} onwards) are conditional updates: apart from the claim, each one only
 * applies while the job is RUNNING and claimed by the given worker, and returns the number of updated rows. 0 means the
 * reaper gave the job away (to the queue, and maybe to another worker) and this worker must stop.
 */
public interface JobRepository extends JpaRepository<Job, UUID> {

	long countByOwnerIdAndStatusIn(UUID ownerId, Collection<JobStatus> statuses);

	@Query("select j from Job j where j.dataset.id in :datasetIds order by j.createdAt")
	List<Job> findByDatasetIds(Collection<UUID> datasetIds);

	/** The job with its dataset loaded, so the dataset can be used after the transaction. */
	@Query("select j from Job j join fetch j.dataset where j.id = :id")
	Optional<Job> findWithDataset(UUID id);

	/**
	 * RUNNING jobs whose worker has not sent a heartbeat since the cutoff (by database time), locked for this
	 * transaction. SKIP LOCKED leaves rows another instance is already reaping to that instance.
	 */
	@Query(value = """
			select * from job
			where status = 'RUNNING' and heartbeat_at < now() - make_interval(secs => :staleAfterSeconds)
			order by heartbeat_at
			limit :batchSize
			for update skip locked""", nativeQuery = true)
	List<Job> lockStaleRunning(long staleAfterSeconds, int batchSize);

	/**
	 * The oldest QUEUED job that may run now, locked for this transaction: its dataset has no RUNNING job (a dataset's
	 * jobs run one at a time, in order) and its owner has fewer than {@code maxRunningPerUser} RUNNING jobs. Call it
	 * under {@link #lockClaims}, so two workers cannot both see room for the same dataset or owner. SKIP LOCKED leaves a
	 * job another worker is claiming to that worker.
	 */
	@Query(value = """
			select j.id from job j
			where j.status = 'QUEUED'
			  and not exists (select 1 from job r where r.dataset_id = j.dataset_id and r.status = 'RUNNING')
			  and (select count(*) from job r where r.owner_id = j.owner_id and r.status = 'RUNNING') < :maxRunningPerUser
			  and not exists (select 1 from job e where e.dataset_id = j.dataset_id and e.status = 'QUEUED'
			                  and e.created_at < j.created_at)
			order by j.created_at
			limit 1
			for update of j skip locked""", nativeQuery = true)
	Optional<UUID> lockNextQueued(int maxRunningPerUser);

	/** Serializes claims over all worker threads and instances, until the transaction ends. */
	@Query(value = "select pg_advisory_xact_lock(hashtext('cleanroom.job.claim'))::text", nativeQuery = true)
	String lockClaims();

	/**
	 * Removes a scan's QUEUED or RUNNING job. A worker running it finds its claim gone at its next write and discards
	 * its work (scans only read, so nothing is left behind).
	 */
	@Modifying
	@Query(value = "delete from job where scan_id = :scanId and status in ('QUEUED', 'RUNNING')", nativeQuery = true)
	int deleteActiveScanJob(UUID scanId);

	/** Removes an action's job while it is still QUEUED; returns 0 when it already started (or is gone). */
	@Modifying
	@Query(value = "delete from job where action_id = :actionId and status = 'QUEUED'", nativeQuery = true)
	int deleteQueuedApplyJob(UUID actionId);

	/** A dataset's QUEUED and RUNNING jobs, in queue order. */
	@Query("select j from Job j where j.dataset.id in :datasetIds and j.status in :statuses order by j.createdAt")
	List<Job> findByDatasetIdsAndStatusIn(Collection<UUID> datasetIds, Collection<JobStatus> statuses);

	/** Moves a QUEUED job to RUNNING for this worker. Returns 0 when it is not QUEUED (already claimed, done or failed). */
	@Modifying
	@Query(value = """
			update job set status = 'RUNNING', claimed_by = :worker, heartbeat_at = now(), attempts = attempts + 1,
			               started_at = now()
			where id = :id and status = 'QUEUED'""", nativeQuery = true)
	int claim(UUID id, String worker);

	@Modifying
	@Query(value = """
			update job set heartbeat_at = now()
			where id = :id and status = 'RUNNING' and claimed_by = :worker""", nativeQuery = true)
	int heartbeat(UUID id, String worker);

	@Modifying
	@Query(value = """
			update job set progress = :progress, message = :message
			where id = :id and status = 'RUNNING' and claimed_by = :worker""", nativeQuery = true)
	int progress(UUID id, String worker, int progress, String message);

	@Modifying
	@Query(value = """
			update job set status = 'DONE', progress = 100, message = null, finished_at = now()
			where id = :id and status = 'RUNNING' and claimed_by = :worker""", nativeQuery = true)
	int done(UUID id, String worker);

	@Modifying
	@Query(value = """
			update job set status = 'FAILED', message = :message, finished_at = now()
			where id = :id and status = 'RUNNING' and claimed_by = :worker""", nativeQuery = true)
	int failed(UUID id, String worker, String message);

}
