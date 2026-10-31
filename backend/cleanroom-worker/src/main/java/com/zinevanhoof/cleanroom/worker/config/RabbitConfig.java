package com.zinevanhoof.cleanroom.worker.config;

import com.zinevanhoof.cleanroom.shared.messages.Jobs;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The worker owns the job queues. A message whose processing fails is rejected without requeue
 * ({@code spring.rabbitmq.listener.simple.default-requeue-rejected=false}) and dead-lettered to
 * {@link Jobs#PROFILE_DEAD_LETTER_QUEUE}.
 */
@Configuration(proxyBeanMethods = false)
class RabbitConfig {

	@Bean
	DirectExchange jobsExchange() {
		return new DirectExchange(Jobs.EXCHANGE);
	}

	@Bean
	DirectExchange deadLetterExchange() {
		return new DirectExchange(Jobs.DEAD_LETTER_EXCHANGE);
	}

	@Bean
	Queue profileQueue() {
		return QueueBuilder.durable(Jobs.PROFILE_QUEUE)
			.deadLetterExchange(Jobs.DEAD_LETTER_EXCHANGE)
			.deadLetterRoutingKey(Jobs.PROFILE)
			.build();
	}

	@Bean
	Queue profileDeadLetterQueue() {
		return QueueBuilder.durable(Jobs.PROFILE_DEAD_LETTER_QUEUE).build();
	}

	@Bean
	Binding profileBinding() {
		return BindingBuilder.bind(profileQueue()).to(jobsExchange()).with(Jobs.PROFILE);
	}

	@Bean
	Binding profileDeadLetterBinding() {
		return BindingBuilder.bind(profileDeadLetterQueue()).to(deadLetterExchange()).with(Jobs.PROFILE);
	}

	@Bean
	MessageConverter jsonMessageConverter() {
		return new JacksonJsonMessageConverter();
	}

}
