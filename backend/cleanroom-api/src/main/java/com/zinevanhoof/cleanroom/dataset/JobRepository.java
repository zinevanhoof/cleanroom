package com.zinevanhoof.cleanroom.dataset;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface JobRepository extends JpaRepository<Job, UUID> {

	long countByOwnerIdAndStatusIn(UUID ownerId, Collection<JobStatus> statuses);

	/**
	 * RUNNING jobs whose worker has not sent a heartbeat since the cutoff (by database time), locked for this
	 * transaction. SKIP LOCKED leaves rows another API instance is already reaping to that instance.
	 */
	@Query(value = """
			select * from job
			where status = 'RUNNING'
			  and coalesce(heartbeat_at, started_at, created_at) < now() - make_interval(secs => :staleAfterSeconds)
			order by coalesce(heartbeat_at, started_at, created_at)
			limit :batchSize
			for update skip locked""", nativeQuery = true)
	List<Job> lockStaleRunning(long staleAfterSeconds, int batchSize);

	@Query("select j from Job j where j.dataset.id in :datasetIds order by j.createdAt")
	List<Job> findByDatasetIds(Collection<UUID> datasetIds);

}
