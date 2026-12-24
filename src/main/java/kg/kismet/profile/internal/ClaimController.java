package kg.kismet.profile.internal;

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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.consent.Purpose;
import kg.kismet.shared.CurrentUser;

@RestController
class ClaimController {

	private final ClaimService claims;

	ClaimController(ClaimService claims) {
		this.claims = claims;
	}

	/** @param language язык письма с кодом: {@code ky} или {@code ru} */
	record CodeRequest(@NotBlank String email, String language) {
	}

	/**
	 * @param email почта, которая станет логином
	 * @param emailCode код из письма, отправленного на эту почту
	 */
	record AcceptRequest(@NotBlank String email, @NotBlank String emailCode,
			@NotNull @Size(min = 8, max = 72) String password, @AssertTrue boolean adult,
			@AssertTrue boolean notMarried, @NotNull Set<Purpose> consents) {
	}

	/** Открыто без входа: право даёт сама ссылка. */
	@GetMapping("/api/v1/claims/{token}")
	ClaimService.Info info(@PathVariable String token) {
		return claims.info(token);
	}

	/** Код на почту, которой человек будет входить. Открыто без входа: право даёт сама ссылка. */
	@PostMapping("/api/v1/claims/{token}/code")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void sendCode(@PathVariable String token, @Valid @RequestBody CodeRequest body) {
		claims.sendCode(token, body.email(), body.language());
	}

	@PostMapping("/api/v1/claims/{token}/accept")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void accept(@PathVariable String token, @Valid @RequestBody AcceptRequest body, HttpServletRequest request,
			HttpServletResponse response) {
		claims.accept(token, body.email(), body.emailCode(), body.password(), body.consents(), request, response);
	}

	@PostMapping("/api/v1/claims/{token}/decline")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void decline(@PathVariable String token) {
		claims.decline(token);
	}

	/** Анкеты от родственников, ждущие согласия человека. */
	@GetMapping("/api/admin/v1/claims")
	java.util.List<ProfileRepository.Queued> awaiting(@AuthenticationPrincipal CurrentUser manager) {
		return claims.awaiting(manager);
	}

	/** Менеджер берёт ссылку и телефон, чтобы отправить её человеку. */
	@PostMapping("/api/admin/v1/profiles/{id}/claim-link")
	ClaimService.Link link(@AuthenticationPrincipal CurrentUser manager, @PathVariable long id) {
		return claims.issueLink(manager, id);
	}

}
