package com.zinevanhoof.cleanroom.scan;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.zinevanhoof.cleanroom.scan.nulls.NullScanResult;

/**
 * What a scan found, written by its SCAN job; stored as JSON in {@code scan.result} with the scan type as
 * {@code "type"}. Each {@link ScanKind} has its own record; a new one is added to the list below.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
	@JsonSubTypes.Type(value = NullScanResult.class, name = "DISGUISED_NULLS")
})
public interface ScanResult {
}
