package com.zinevanhoof.cleanroom.dataset;

import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.api.dataset.CreateDatasetRequest;
import com.zinevanhoof.cleanroom.api.dataset.DatasetResponse;
import com.zinevanhoof.cleanroom.api.dataset.DatasetUploadResponse;
import com.zinevanhoof.cleanroom.auth.KratosIdentity;
import jakarta.validation.Valid;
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

/** Uploading datasets and following them. Versions ({@code version/}) and actions ({@code action/}) have their own controllers. */
@RestController
@RequestMapping("/api/datasets")
@RequiredArgsConstructor
class DatasetController {

	private final DatasetService service;

	private final DatasetEvents events;

	@GetMapping
	List<DatasetResponse> list(@AuthenticationPrincipal KratosIdentity user) {
		return service.list(user.id());
	}

	@GetMapping("/{id}")
	DatasetResponse get(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id) {
		return service.get(user.id(), id);
	}

	/** Server-sent {@code status} events with a {@link DatasetResponse} until the dataset is ready (no job running) or failed. */
	@GetMapping("/{id}/events")
	SseEmitter events(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id) {
		return events.subscribe(user.id(), id);
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	DatasetUploadResponse create(@AuthenticationPrincipal KratosIdentity user, @Valid @RequestBody CreateDatasetRequest request) {
		return service.create(user.id(), request.name(), request.sizeBytes(), request.contentType());
	}

	@PostMapping("/{id}/confirm")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void confirm(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id) {
		service.confirm(user.id(), id);
	}

}
