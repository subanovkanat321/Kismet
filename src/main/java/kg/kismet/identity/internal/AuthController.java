package kg.kismet.identity.internal;

import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.consent.Purpose;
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

	private final PasswordChange passwords;

	private final PhoneChange phones;

	AuthController(RegistrationService registration, LoginService logins, Sessions sessions, UserRepository users,
			PasswordChange passwords, PhoneChange phones) {
		this.registration = registration;
		this.logins = logins;
		this.sessions = sessions;
		this.users = users;
		this.passwords = passwords;
		this.phones = phones;
	}

	/**
	 * Форма регистрации. Одна и та же для обоих шагов: сначала с ней просят код на почту, потом
	 * присылают её же вместе с кодом.
	 *
	 * @param emailCode код из письма; на первом шаге его ещё нет
	 * @param language язык письма с кодом: {@code ky} или {@code ru}
	 */
	record RegisterRequest(@NotBlank String inviteCode, @NotBlank String email, @NotBlank String phone,
			@NotNull @Size(min = 8, max = 72) String password, boolean forRelative,
			@AssertTrue boolean adult, @AssertTrue boolean notMarried, @NotNull Set<Purpose> consents,
			String emailCode, String language) {
	}

	record LoginRequest(@NotBlank String email, @NotBlank String password) {
	}

	record PasswordRequest(@NotBlank String currentPassword, @NotNull @Size(min = 8, max = 72) String newPassword) {
	}

	record LanguageRequest(@NotNull @Pattern(regexp = "ru|ky") String language) {
	}

	record PhoneRequest(@NotBlank String phone, @NotBlank String password) {
	}

	/**
	 * Кто я. Без входа — {@code role: null}: фронт спрашивает это при каждой загрузке страницы.
	 *
	 * @param language язык, записанный в аккаунте ({@code ru} или {@code ky}); без входа — пусто.
	 * Если сайт открыт на другом языке, он сообщает об этом ({@code PUT /language})
	 */
	record Me(Long id, Role role, boolean mustChangePassword, String language) {
	}

	/** Шаг первый: проверить форму и отправить на почту письмо с кодом. Аккаунта ещё нет. */
	@PostMapping("/register/code")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void sendRegistrationCode(@Valid @RequestBody RegisterRequest body) {
		registration.sendCode(body.inviteCode(), body.email(), body.phone(), body.password(), body.forRelative(),
				body.consents(), body.language());
	}

	/** Шаг второй: та же форма и код из письма. Аккаунт создаётся, и человек сразу вошёл. */
	@PostMapping("/register")
	@ResponseStatus(HttpStatus.CREATED)
	Me register(@Valid @RequestBody RegisterRequest body, HttpServletRequest request, HttpServletResponse response) {
		var user = registration.register(body.inviteCode(), body.email(), body.phone(), body.password(),
				body.forRelative(), body.consents(), body.emailCode());
		// Язык формы — язык, на котором человек пользуется сайтом: на нём ему придёт письмо о новостях
		var language = "ky".equals(body.language()) ? "ky" : "ru";
		users.setLanguage(user.id(), language);
		sessions.open(user, request, response);
		return new Me(user.id(), user.role(), false, language);
	}

	@PostMapping("/login")
	Me login(@Valid @RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
		var result = logins.login(body.email(), body.password(), false, request);
		sessions.open(result.user(), request, response);
		var language = users.findById(result.user().id()).map(UserRepository.UserRow::language).orElse(null);
		return new Me(result.user().id(), result.user().role(), result.mustChangePassword(), language);
	}

	@GetMapping("/me")
	Me me(@AuthenticationPrincipal CurrentUser user) {
		if (user == null) {
			return new Me(null, null, false, null);
		}
		var row = users.findById(user.id());
		return new Me(user.id(), user.role(), row.map(UserRepository.UserRow::mustChangePassword).orElse(false),
				row.map(UserRepository.UserRow::language).orElse(null));
	}

	/**
	 * Сайт сообщает, на каком языке человек им пользуется: при входе и при смене языка. На этом
	 * языке сервер напишет письмо, которое отправляет сам, — «В кабинете есть новости».
	 */
	@PutMapping("/language")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void language(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody LanguageRequest body) {
		users.setLanguage(user.id(), body.language());
	}

	/** Свой телефон и подтверждён ли он звонком менеджера. */
	@GetMapping("/phone")
	PhoneChange.View phone(@AuthenticationPrincipal CurrentUser user) {
		return phones.view(user.id());
	}

	/** Исправить телефон, пока менеджер его не подтвердил. */
	@PutMapping("/phone")
	PhoneChange.View changePhone(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody PhoneRequest body) {
		return phones.change(user.id(), body.phone(), body.password());
	}

	/** Смена пароля. Остальные входы человека (другие устройства) закрываются. */
	@PostMapping("/password")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void changePassword(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody PasswordRequest body,
			HttpServletRequest request) {
		passwords.change(user.id(), body.currentPassword(), body.newPassword(), request.getSession().getId());
	}

}
