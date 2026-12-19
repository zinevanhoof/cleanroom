package com.zinevanhoof.cleanroom.scan;

import java.util.UUID;

import com.zinevanhoof.cleanroom.api.scan.ScanResponse;
import com.zinevanhoof.cleanroom.api.scan.CreateScanRequest;
import com.zinevanhoof.cleanroom.api.scan.UpdateScanRequest;
import com.zinevanhoof.cleanroom.auth.KratosIdentity;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Drafting, starting, reading and discarding a dataset's scans. */
@RestController
@RequestMapping("/api/datasets/{id}")
@RequiredArgsConstructor
class ScanController {

	private final ScanService scans;

	/** Makes a draft scan (DRAFT); nothing is queued until it is started. */
	@PostMapping("/scans")
	@ResponseStatus(HttpStatus.CREATED)
	ScanResponse draft(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id,
			@Valid @RequestBody CreateScanRequest request) {
		return scans.draft(user.id(), id, request.type(), request.columns());
	}

	/** Replaces a draft's columns. */
	@PutMapping("/scans/{scanId}")
	ScanResponse update(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID scanId,
			@RequestBody UpdateScanRequest request) {
		return scans.update(user.id(), id, scanId, request.columns());
	}

	/** Starts a draft (SCANNING); follow the dataset's events until its job is done. */
	@PostMapping("/scans/{scanId}/start")
	@ResponseStatus(HttpStatus.ACCEPTED)
	ScanResponse start(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID scanId) {
		return scans.start(user.id(), id, scanId);
	}

	@GetMapping("/scans/{scanId}")
	ScanResponse scan(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID scanId) {
		return scans.get(user.id(), id, scanId);
	}

	/** Undoes closing a scan; one closed before it finished is queued again. */
	@PostMapping("/scans/{scanId}/reopen")
	ScanResponse reopen(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID scanId) {
		return scans.reopen(user.id(), id, scanId);
	}

	@PostMapping("/scans/{scanId}/discard")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void discard(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID scanId) {
		scans.discard(user.id(), id, scanId);
	}

}
