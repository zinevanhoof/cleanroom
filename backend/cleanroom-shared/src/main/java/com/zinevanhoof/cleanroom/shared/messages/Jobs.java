package com.zinevanhoof.cleanroom.shared.messages;

/** RabbitMQ names for job messages. The API publishes to the exchange; the worker declares and consumes the queues. */
public final class Jobs {

	public static final String EXCHANGE = "cleanroom.jobs";

	public static final String PROFILE = "profile";

	public static final String PROFILE_QUEUE = EXCHANGE + "." + PROFILE;

	public static final String DEAD_LETTER_EXCHANGE = EXCHANGE + ".dlx";

	public static final String PROFILE_DEAD_LETTER_QUEUE = PROFILE_QUEUE + ".dlq";

	private Jobs() {
	}

}
