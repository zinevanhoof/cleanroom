package com.zinevanhoof.cleanroom.version;

import java.util.List;
import java.util.UUID;

import com.zinevanhoof.cleanroom.api.version.ColumnProfileResponse;
import com.zinevanhoof.cleanroom.api.version.RowsResponse;
import com.zinevanhoof.cleanroom.api.version.VersionResponse;
import com.zinevanhoof.cleanroom.auth.KratosIdentity;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** A dataset's versions: their list, one version's column profile and its rows. Restoring one is an action. */
@RestController
@RequestMapping("/api/datasets/{id}")
@RequiredArgsConstructor
class VersionController {

	private final VersionService service;

	/** One version's column profile; the current version without {@code version}. */
	@GetMapping("/profile")
	List<ColumnProfileResponse> profile(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id,
			@RequestParam(required = false) Integer version) {
		return service.profile(user.id(), id, version);
	}

	/** A page of one version's rows; the current version without {@code version}. */
	@GetMapping("/rows")
	RowsResponse rows(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id,
			@RequestParam(required = false) Integer version, @RequestParam(defaultValue = "0") long offset,
			@RequestParam(defaultValue = "200") int limit) {
		return service.rows(user.id(), id, version, offset, limit);
	}

	@GetMapping("/versions")
	List<VersionResponse> versions(@AuthenticationPrincipal KratosIdentity user, @PathVariable UUID id) {
		return service.versions(user.id(), id);
	}

}
