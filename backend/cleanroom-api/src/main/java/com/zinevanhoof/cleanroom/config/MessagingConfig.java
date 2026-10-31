package com.zinevanhoof.cleanroom.config;

import com.zinevanhoof.cleanroom.shared.messages.Jobs;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Events marked {@code @Externalized} are sent by Spring Modulith's outbox to RabbitMQ as JSON. The API
 * declares the exchange it publishes to; queues are the worker's.
 */
@Configuration(proxyBeanMethods = false)
class MessagingConfig {

	@Bean
	DirectExchange jobsExchange() {
		return new DirectExchange(Jobs.EXCHANGE);
	}

	@Bean
	MessageConverter jsonMessageConverter() {
		return new JacksonJsonMessageConverter();
	}

}
