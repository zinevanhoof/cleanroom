package com.zinevanhoof.cleanroom.api.dataset;

import java.util.Map;
import java.util.UUID;

/**
 * Where the browser PUTs the file, answering {@link CreateDatasetRequest}.
 *
 * @param uploadUrl the presigned PUT
 * @param headers   signed headers the browser must send with it (Host and Content-Length it sets itself)
 */
public record DatasetUploadResponse(UUID datasetId, String uploadUrl, Map<String, String> headers) {
}
