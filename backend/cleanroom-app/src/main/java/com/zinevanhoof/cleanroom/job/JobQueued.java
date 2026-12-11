package com.zinevanhoof.cleanroom.job;

import java.util.UUID;

/**
 * Published when a job is queued or requeued, inside that transaction. This process's {@link JobPoller} hears it once
 * the transaction commits and looks for work right away instead of at its next poll.
 */
record JobQueued(UUID jobId) {
}
