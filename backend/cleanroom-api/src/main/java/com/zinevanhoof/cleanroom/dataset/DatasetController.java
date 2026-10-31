package com.zinevanhoof.cleanroom.dataset;

import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.auth.KratosIdentity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/datasets")
@RequiredArgsConstructor
class DatasetController {

	private final DatasetService service;

	private final DatasetQueries queries;

	private final DatasetEvents events;

	@GetMapping
	List<DatasetView> list(@AuthenticationPrincipal KratosIdentity user) {
		return queries.list(user.id());
	}

	@GetMapping("/{id}")
	DatasetView get(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id) {
		return queries.get(user.id(), id);
	}

	@GetMapping("/{id}/profile")
	List<ColumnProfileView> profile(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id) {
		return queries.profile(user.id(), id);
	}

	/** Server-sent {@code status} events with a {@link DatasetView} until the dataset is ready or failed. */
	@GetMapping("/{id}/events")
	SseEmitter events(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id) {
		return events.subscribe(user.id(), id);
	}

	record CreateRequest(@NotBlank String name, long sizeBytes, String contentType) {
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	DatasetService.Upload create(@AuthenticationPrincipal KratosIdentity user, @Valid @RequestBody CreateRequest request) {
		return service.create(user.id(), request.name(), request.sizeBytes(), request.contentType());
	}

	@PostMapping("/{id}/confirm")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void confirm(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id) {
		service.confirm(user.id(), id);
	}

}
