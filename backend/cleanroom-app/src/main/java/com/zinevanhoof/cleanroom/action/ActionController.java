package com.zinevanhoof.cleanroom.action;

import java.util.UUID;

import com.zinevanhoof.cleanroom.api.action.ActionResponse;
import com.zinevanhoof.cleanroom.api.action.StartActionRequest;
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

/** Starting and reading a dataset's actions, and restoring a version (also an action). */
@RestController
@RequestMapping("/api/datasets/{id}")
@RequiredArgsConstructor
class ActionController {

	private final ActionService actions;

	/** Starts an action of any type (APPLYING); follow the dataset's events until its job is done. */
	@PostMapping("/actions")
	@ResponseStatus(HttpStatus.CREATED)
	ActionResponse start(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id,
			@Valid @RequestBody StartActionRequest request) {
		return actions.start(user.id(), id, request.type(), request.scanId(), request.params().toParams());
	}

	/** A RESTORE action for this version. */
	@PostMapping("/versions/{version}/restore")
	@ResponseStatus(HttpStatus.ACCEPTED)
	ActionResponse restore(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable int version) {
		return actions.restore(user.id(), id, version);
	}

	@GetMapping("/actions/{actionId}")
	ActionResponse action(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID actionId) {
		return actions.get(user.id(), id, actionId);
	}

}
