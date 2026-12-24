package kg.kismet.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Забытый пароль. Оба адреса открыты без входа: человек как раз не может войти. */
@RestController
@RequestMapping("/api/v1/auth/reset")
class PasswordResetController {

	private final PasswordResetService resets;

	private final Devices devices;

	PasswordResetController(PasswordResetService resets, Devices devices) {
		this.resets = resets;
		this.devices = devices;
	}

	/** @param language язык письма: {@code ky} или {@code ru} */
	record CodeRequest(@NotBlank String email, String language) {
	}

	record ResetRequest(@NotBlank String email, @NotBlank String code,
			@NotNull @Size(min = 8, max = 72) String newPassword) {
	}

	@PostMapping("/code")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void sendCode(@Valid @RequestBody CodeRequest body) {
		resets.sendCode(body.email(), body.language());
	}

	@PostMapping
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void reset(@Valid @RequestBody ResetRequest body, HttpServletRequest request, HttpServletResponse response) {
		long userId = resets.reset(body.email(), body.code(), body.newPassword());
		// Код из письма доказал, что это хозяин: его браузер запоминаем, и чужие ошибки пароля ему не мешают
		devices.remember(userId, request, response);
	}

}
