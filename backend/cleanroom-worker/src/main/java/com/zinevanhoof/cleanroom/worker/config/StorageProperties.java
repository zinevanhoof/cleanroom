package com.zinevanhoof.cleanroom.worker.config;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Object storage (Garage) as DuckDB's httpfs reaches it.
 *
 * @param endpoint      S3 endpoint, e.g. {@code http://localhost:3900}; the scheme decides USE_SSL
 * @param uploadsBucket original uploaded files
 * @param lakeBucket    DuckLake parquet data (all versions)
 */
@ConfigurationProperties("cleanroom.storage")
public record StorageProperties(
		URI endpoint,
		@DefaultValue("garage") String region,
		String accessKey,
		String secretKey,
		@DefaultValue("uploads") String uploadsBucket,
		@DefaultValue("lake") String lakeBucket) {

	public boolean useSsl() {
		return "https".equalsIgnoreCase(endpoint.getScheme());
	}

	/** {@code host:port}, the form DuckDB's S3 secret expects. */
	public String hostAndPort() {
		return endpoint.getPort() < 0 ? endpoint.getHost() : endpoint.getHost() + ":" + endpoint.getPort();
	}

}
