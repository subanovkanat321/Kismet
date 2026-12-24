package kg.kismet.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/** Вход менеджера в панель: почта и пароль, как у участника, но пароль длиннее. */
@RestController
@RequestMapping("/api/admin/v1/auth")
class AdminAuthController {

	private final LoginService logins;

	private final Sessions sessions;

	private final PasswordChange passwords;

	AdminAuthController(LoginService logins, Sessions sessions, PasswordChange passwords) {
		this.logins = logins;
		this.sessions = sessions;
		this.passwords = passwords;
	}

	record LoginRequest(@NotBlank String email, @NotBlank String password) {
	}

	record PasswordRequest(@NotBlank String currentPassword,
			@NotNull @Size(min = PasswordPolicy.STAFF_MIN_LENGTH, max = 72) String newPassword) {
	}

	/** Кто я в панели. Без входа или с входом участника — {@code role: null}. */
	record Me(Long id, Role role, Sex managesSex) {
	}

	@PostMapping("/login")
	Me login(@Valid @RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
		var user = logins.login(body.email(), body.password(), true, request).user();
		sessions.open(user, request, response);
		return new Me(user.id(), user.role(), user.managesSex());
	}

	@GetMapping("/me")
	Me me(@AuthenticationPrincipal CurrentUser user) {
		if (user == null || !user.role().isStaff()) {
			return new Me(null, null, null);
		}
		return new Me(user.id(), user.role(), user.managesSex());
	}

	/**
	 * Менеджер меняет свой пароль. Первый пароль ему задаёт главный менеджер (а главному — настройка
	 * сервера), поэтому после первого входа его нужно заменить своим.
	 */
	@PostMapping("/password")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void changePassword(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody PasswordRequest body,
			HttpServletRequest request) {
		passwords.change(user.id(), body.currentPassword(), body.newPassword(), request.getSession().getId());
	}

}
