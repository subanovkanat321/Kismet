package kg.kismet.identity.internal;

import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.consent.Purpose;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Role;

/** Регистрация и вход участника и родственника. */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

	private final RegistrationService registration;

	private final LoginService logins;

	private final Sessions sessions;

	private final UserRepository users;

	private final PasswordEncoder encoder;

	AuthController(RegistrationService registration, LoginService logins, Sessions sessions, UserRepository users,
			PasswordEncoder encoder) {
		this.registration = registration;
		this.logins = logins;
		this.sessions = sessions;
		this.users = users;
		this.encoder = encoder;
	}

	record RegisterRequest(@NotBlank String inviteCode, @NotBlank String phone,
			@NotNull @Size(min = 8, max = 72) String password, boolean forRelative,
			@AssertTrue boolean adult, @AssertTrue boolean notMarried, @NotNull Set<Purpose> consents) {
	}

	record LoginRequest(@NotBlank String phone, @NotBlank String password) {
	}

	record PasswordRequest(@NotBlank String currentPassword, @NotNull @Size(min = 8, max = 72) String newPassword) {
	}

	/** Кто я. Без входа — {@code role: null}: фронт спрашивает это при каждой загрузке страницы. */
	record Me(Long id, Role role, boolean mustChangePassword) {
	}

	@PostMapping("/register")
	@ResponseStatus(HttpStatus.CREATED)
	Me register(@Valid @RequestBody RegisterRequest body, HttpServletRequest request, HttpServletResponse response) {
		var user = registration.register(body.inviteCode(), body.phone(), body.password(), body.forRelative(),
				body.consents());
		sessions.open(user, request, response);
		return new Me(user.id(), user.role(), false);
	}

	@PostMapping("/login")
	Me login(@Valid @RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
		var result = logins.login(body.phone(), body.password(), null, false, request);
		sessions.open(result.user(), request, response);
		return new Me(result.user().id(), result.user().role(), result.mustChangePassword());
	}

	@GetMapping("/me")
	Me me(@AuthenticationPrincipal CurrentUser user) {
		if (user == null) {
			return new Me(null, null, false);
		}
		var mustChange = users.findById(user.id()).map(UserRepository.UserRow::mustChangePassword).orElse(false);
		return new Me(user.id(), user.role(), mustChange);
	}

	/** Смена пароля. Остальные входы человека (другие устройства) закрываются. */
	@PostMapping("/password")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void changePassword(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody PasswordRequest body,
			HttpServletRequest request) {
		var row = users.findById(user.id()).orElseThrow();
		if (!PasswordPolicy.matches(encoder, body.currentPassword(), row.passwordHash())) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "password.wrong");
		}
		PasswordPolicy.requireFits(body.newPassword());
		users.setPassword(user.id(), encoder.encode(body.newPassword()), false);
		sessions.closeOthers(user.id(), request.getSession().getId());
	}

}
