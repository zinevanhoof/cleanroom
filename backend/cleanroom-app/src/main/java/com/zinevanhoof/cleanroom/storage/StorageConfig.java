package com.zinevanhoof.cleanroom.storage;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.regions.providers.AwsRegionProvider;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Configuration(proxyBeanMethods = false)
class StorageConfig {

	/**
	 * Signs URLs for the endpoint browsers use, which may differ from the one the API talks to
	 * ({@code spring.cloud.aws.s3.endpoint}). Replaces Spring Cloud AWS' presigner.
	 */
	@Bean
	S3Presigner s3Presigner(StorageProperties storage, AwsCredentialsProvider credentials, AwsRegionProvider region) {
		return S3Presigner.builder()
			.endpointOverride(storage.publicEndpoint())
			.credentialsProvider(credentials)
			.region(region.getRegion())
			.serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
			.build();
	}

}
