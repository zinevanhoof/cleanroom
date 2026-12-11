package com.zinevanhoof.cleanroom.scan;

import java.util.UUID;

import com.zinevanhoof.cleanroom.api.scan.ScanResponse;
import com.zinevanhoof.cleanroom.api.scan.StartScanRequest;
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

/** Starting, reading and discarding a dataset's scans. */
@RestController
@RequestMapping("/api/datasets/{id}")
@RequiredArgsConstructor
class ScanController {

	private final ScanService scans;

	/** Starts a scan of the current version (SCANNING); follow the dataset's events until its job is done. */
	@PostMapping("/scans")
	@ResponseStatus(HttpStatus.CREATED)
	ScanResponse start(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id,
			@Valid @RequestBody StartScanRequest request) {
		return scans.start(user.id(), id, request.type(), request.columns());
	}

	@GetMapping("/scans/{scanId}")
	ScanResponse scan(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID scanId) {
		return scans.get(user.id(), id, scanId);
	}

	@PostMapping("/scans/{scanId}/discard")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void discard(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id, @PathVariable UUID scanId) {
		scans.discard(user.id(), id, scanId);
	}

}
