package com.zinevanhoof.cleanroom.shared.messages;

import java.util.UUID;

import org.springframework.modulith.events.Externalized;

/** A dataset's file is in the uploads bucket and its PROFILE job is queued. */
@Externalized(Jobs.EXCHANGE + "::" + Jobs.PROFILE)
public record DatasetUploaded(UUID datasetId, UUID jobId) {
}
