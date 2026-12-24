package kg.kismet.identity.internal;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.audit.AuditLog;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/**
 * Вход менеджера: пароль и код из приложения. Пока код не настроен, пароль даёт доступ только
 * к настройке кода ({@code /totp}); после настройки нужно войти заново уже с кодом.
 */
@RestController
@RequestMapping("/api/admin/v1/auth")
class AdminAuthController {

	private final LoginService logins;

	private final Sessions sessions;

	private final UserRepository users;

	private final DataProtection protection;

	private final Clock clock;

	private final AuditLog audit;

	private final PasswordChange passwords;

	private final TransactionTemplate transactions;

	AdminAuthController(LoginService logins, Sessions sessions, UserRepository users, DataProtection protection,
			Clock clock, AuditLog audit, PasswordChange passwords, TransactionTemplate transactions) {
		this.transactions = transactions;
		this.logins = logins;
		this.sessions = sessions;
		this.users = users;
		this.protection = protection;
		this.clock = clock;
		this.audit = audit;
		this.passwords = passwords;
	}

	record LoginRequest(@NotBlank String phone, @NotBlank String password, String code) {
	}

	record CodeRequest(@NotBlank String code) {
	}

	record PasswordRequest(@NotBlank String currentPassword,
			@NotNull @Size(min = PasswordPolicy.STAFF_MIN_LENGTH, max = 72) String newPassword) {
	}

	/** @param totpSetupRequired вход неполный: сначала нужно настроить приложение с кодами */
	record Me(Long id, Role role, Sex managesSex, boolean totpSetupRequired) {
	}

	record TotpSecret(String secret, String uri) {
	}

	@PostMapping("/login")
	Me login(@Valid @RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
		var result = logins.login(body.phone(), body.password(), body.code(), true, request);
		var user = result.user();
		if (result.totpSetupRequired()) {
			sessions.openForTotpSetup(user, request, response);
		}
		else {
			sessions.open(user, request, response);
		}
		return new Me(user.id(), user.role(), user.managesSex(), result.totpSetupRequired());
	}

	@GetMapping("/me")
	Me me(@AuthenticationPrincipal CurrentUser user) {
		if (user == null || !user.role().isStaff()) {
			return new Me(null, null, null, false);
		}
		var confirmed = users.findById(user.id()).map(UserRepository.UserRow::totpConfirmed).orElse(false);
		return new Me(user.id(), user.role(), user.managesSex(), !confirmed);
	}

	/**
	 * Новый секрет для приложения с кодами. Показывается один раз, пока не подтверждён кодом — не действует.
	 * Вместе с секретом отдаём готовую ссылку для приложения: страница рисует из неё QR-код и сама
	 * ссылку не собирает. Подпись в приложении — «Kismet (manager-12)»: номер, а не телефон.
	 */
	@PostMapping("/totp")
	TotpSecret startTotp(@AuthenticationPrincipal CurrentUser user) {
		var secret = Totp.newSecret();
		users.setTotp(user.id(), protection.seal(secret, UserRepository.totpContext(user.id())), false);
		var uri = "otpauth://totp/" + URLEncoder.encode("Kismet:manager-" + user.id(), StandardCharsets.UTF_8)
				+ "?secret=" + secret + "&issuer=Kismet";
		return new TotpSecret(secret, uri);
	}

	@PostMapping("/totp/confirm")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void confirmTotp(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody CodeRequest body) {
		var row = users.findById(user.id()).orElseThrow();
		if (row.totpSealed() == null || !Totp.matches(
				protection.open(row.totpSealed(), UserRepository.totpContext(user.id())), body.code(), clock.instant())) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "auth.totp_wrong");
		}
		// Одной транзакцией: второй шаг включён, это записано в журнал, неполный вход закрыт
		// (дальше — обычный вход с паролем и кодом). По отдельности могло бы сохраниться только что-то одно
		transactions.executeWithoutResult(status -> {
			users.setTotp(user.id(), row.totpSealed(), true);
			audit.record(user.id(), "staff.totp_enabled", "user", user.id());
			sessions.closeAll(user.id());
		});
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
