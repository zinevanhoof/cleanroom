package com.zinevanhoof.cleanroom.action;

import java.util.UUID;

import com.zinevanhoof.cleanroom.action.setvalue.SetValueParams;
import com.zinevanhoof.cleanroom.api.action.ActionParamsRequest;
import com.zinevanhoof.cleanroom.api.action.ActionResponse;
import com.zinevanhoof.cleanroom.api.action.CreateDraftRequest;
import com.zinevanhoof.cleanroom.api.action.PreviewRequest;
import com.zinevanhoof.cleanroom.api.action.PreviewResponse;
import com.zinevanhoof.cleanroom.api.action.UpdateDraftRequest;
import com.zinevanhoof.cleanroom.auth.KratosIdentity;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** A dataset's actions: drafts, applying them, restoring a version (also an action), and previewing an input. */
@RestController
@RequestMapping("/api/datasets/{id}")
@RequiredArgsConstructor
class ActionController {

	private final ActionService actions;

	/** Creates a draft (DRAFT), which the user builds and applies later. */
	@PostMapping("/actions")
	@ResponseStatus(HttpStatus.CREATED)
	ActionResponse draft(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id,
			@Valid @RequestBody CreateDraftRequest request) {
		return actions.draft(user.id(), id, request.params().toParams());
	}

	/** Replaces a draft's params. */
	@PutMapping("/actions/{actionId}")
	ActionResponse update(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID actionId,
			@Valid @RequestBody UpdateDraftRequest request) {
		return actions.update(user.id(), id, actionId, request.params().toParams());
	}

	/** Deletes a draft, or an action whose apply is still queued; 409 {@code already_applying} once it runs. */
	@DeleteMapping("/actions/{actionId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID actionId) {
		actions.delete(user.id(), id, actionId);
	}

	/** Applies a draft (APPLYING); follow the dataset's events until its job is done. */
	@PostMapping("/actions/{actionId}/apply")
	@ResponseStatus(HttpStatus.ACCEPTED)
	ActionResponse apply(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID actionId) {
		return actions.apply(user.id(), id, actionId);
	}

	/** A RESTORE action for this version, applied right away. */
	@PostMapping("/versions/{version}/restore")
	@ResponseStatus(HttpStatus.ACCEPTED)
	ActionResponse restore(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable int version) {
		return actions.restore(user.id(), id, version);
	}

	@GetMapping("/actions/{actionId}")
	ActionResponse action(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID actionId) {
		return actions.get(user.id(), id, actionId);
	}

	/** What a Set value(s) input selects and would change; problems are part of the answer, not errors. */
	@PostMapping("/preview")
	PreviewResponse preview(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id,
			@Valid @RequestBody PreviewRequest request) {
		SetValueParams params = new ActionParamsRequest.SetValue(request.parts(), request.newValue()).toParams();
		return actions.preview(user.id(), id, request.version(), params);
	}

}
