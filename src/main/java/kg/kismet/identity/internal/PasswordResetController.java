package kg.kismet.identity.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.shared.CurrentUser;

@RestController
class PasswordResetController {

	private final PasswordResetService resets;

	PasswordResetController(PasswordResetService resets) {
		this.resets = resets;
	}

	record IssueRequest(@NotBlank String phone) {
	}

	record ResetRequest(@NotBlank String phone, @NotBlank String code,
			@NotNull @Size(min = 8, max = 100) String newPassword) {
	}

	@PostMapping("/api/admin/v1/password-resets")
	PasswordResetService.Issued issue(@AuthenticationPrincipal CurrentUser manager, @Valid @RequestBody IssueRequest body) {
		return resets.issue(manager, body.phone());
	}

	/** Открыто без входа: человек как раз не может войти. */
	@PostMapping("/api/v1/auth/reset")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void reset(@Valid @RequestBody ResetRequest body) {
		resets.reset(body.phone(), body.code(), body.newPassword());
	}

}
