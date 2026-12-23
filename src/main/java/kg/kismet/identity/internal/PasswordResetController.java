package kg.kismet.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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

	private final Devices devices;

	PasswordResetController(PasswordResetService resets, Devices devices) {
		this.resets = resets;
		this.devices = devices;
	}

	record IssueRequest(@NotBlank String phone) {
	}

	record ResetRequest(@NotBlank String phone, @NotBlank String code,
			@NotNull @Size(min = 8, max = 72) String newPassword) {
	}

	@PostMapping("/api/admin/v1/password-resets")
	PasswordResetService.Issued issue(@AuthenticationPrincipal CurrentUser manager, @Valid @RequestBody IssueRequest body) {
		return resets.issue(manager, body.phone());
	}

	/** Открыто без входа: человек как раз не может войти. */
	@PostMapping("/api/v1/auth/reset")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void reset(@Valid @RequestBody ResetRequest body, HttpServletRequest request, HttpServletResponse response) {
		long userId = resets.reset(body.phone(), body.code(), body.newPassword());
		// Код от менеджера доказал, что это хозяин: его браузер запоминаем, и чужие ошибки пароля ему не мешают
		devices.remember(userId, request, response);
	}

}
