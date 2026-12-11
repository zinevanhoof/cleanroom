package com.zinevanhoof.cleanroom.storage;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Object storage layout (Garage, S3 API).
 *
 * @param publicEndpoint S3 endpoint as browsers reach it, used to sign upload URLs
 * @param uploadsBucket  original uploaded files only
 * @param lakeBucket     DuckLake parquet data (all versions)
 * @param exportsBucket  cleaned data exports
 * @param uploadUrlTtl   how long a presigned upload URL stays valid
 */
@ConfigurationProperties("cleanroom.storage")
public record StorageProperties(
		URI publicEndpoint,
		@DefaultValue("uploads") String uploadsBucket,
		@DefaultValue("lake") String lakeBucket,
		@DefaultValue("exports") String exportsBucket,
		@DefaultValue("15m") Duration uploadUrlTtl) {
}
