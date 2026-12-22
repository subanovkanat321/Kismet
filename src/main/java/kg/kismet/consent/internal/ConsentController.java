package kg.kismet.consent.internal;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.consent.Consents;
import kg.kismet.consent.Purpose;
import kg.kismet.shared.CurrentUser;

@RestController
@RequestMapping("/api/v1/consents")
class ConsentController {

	private final Consents consents;

	ConsentController(Consents consents) {
		this.consents = consents;
	}

	/** Тексты согласий. Открыто без входа: их читают до регистрации. */
	@GetMapping("/texts")
	List<Consents.Text> texts() {
		return consents.currentTexts();
	}

	@GetMapping
	List<Consents.Given> mine(@AuthenticationPrincipal CurrentUser user) {
		return consents.of(user.id());
	}

	@PutMapping("/{purpose}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void give(@AuthenticationPrincipal CurrentUser user, @PathVariable Purpose purpose) {
		consents.give(user.id(), List.of(purpose));
	}

	@DeleteMapping("/{purpose}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void withdraw(@AuthenticationPrincipal CurrentUser user, @PathVariable Purpose purpose) {
		consents.withdraw(user.id(), purpose);
	}

}
