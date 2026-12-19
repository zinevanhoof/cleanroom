package com.zinevanhoof.cleanroom.dataset;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.zinevanhoof.cleanroom.api.dataset.DatasetResponse;
import com.zinevanhoof.cleanroom.web.ApiException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Server-sent status updates for one dataset. Jobs report progress only in the database (and may run in another
 * process), so open streams are refreshed by polling it every {@code cleanroom.events.poll-interval}; a {@code status} event is sent whenever the view changes, and the stream completes
 * once the dataset is ready or failed.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DatasetEvents {

	private static final Duration TIMEOUT = Duration.ofMinutes(10);

	private final DatasetService service;

	private final Map<SseEmitter, Subscription> subscriptions = new ConcurrentHashMap<>();

	private static final class Subscription {

		final UUID ownerId;

		final UUID datasetId;

		DatasetResponse last;

		Subscription(UUID ownerId, UUID datasetId) {
			this.ownerId = ownerId;
			this.datasetId = datasetId;
		}
	}

	/** Opens a stream; throws not-found before streaming when the dataset is not the owner's. */
	SseEmitter subscribe(UUID ownerId, UUID datasetId) {
		DatasetResponse current = service.get(ownerId, datasetId);
		SseEmitter emitter = new SseEmitter(TIMEOUT.toMillis());
		Subscription subscription = new Subscription(ownerId, datasetId);
		emitter.onCompletion(() -> subscriptions.remove(emitter));
		emitter.onTimeout(() -> subscriptions.remove(emitter));
		emitter.onError(e -> subscriptions.remove(emitter));
		subscriptions.put(emitter, subscription);
		send(emitter, subscription, current);
		return emitter;
	}

	@Scheduled(fixedDelayString = "${cleanroom.events.poll-interval:1s}")
	void refresh() {
		subscriptions.forEach((emitter, subscription) -> {
			try {
				send(emitter, subscription, service.get(subscription.ownerId, subscription.datasetId));
			}
			catch (ApiException e) {
				emitter.complete();
			}
		});
	}

	private void send(SseEmitter emitter, Subscription subscription, DatasetResponse view) {
		if (Objects.equals(subscription.last, view))
			return;
		subscription.last = view;
		try {
			emitter.send(SseEmitter.event().name("status").data(view, MediaType.APPLICATION_JSON));
			if (view.phase().finished())
				emitter.complete();
		}
		catch (IOException | IllegalStateException e) {
			// The client went away.
			subscriptions.remove(emitter);
		}
	}

}
