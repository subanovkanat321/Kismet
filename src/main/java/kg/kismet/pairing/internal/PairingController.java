package kg.kismet.pairing.internal;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Sex;

@RestController
class PairingController {

	private final PairingService pairing;

	private final HelpService help;

	PairingController(PairingService pairing, HelpService help) {
		this.pairing = pairing;
		this.help = help;
	}

	record MetRequest(@NotNull @Pattern(regexp = "YES|NO|NOT_YET") String answer) {
	}

	/** @param companionPhone телефон родственника, который участвует в знакомстве; можно не давать */
	record PhonesRequest(@Size(max = 30) String companionPhone) {
	}

	/** @param pressure «на меня давят»: дело сразу уходит главному менеджеру */
	record HelpRequest(boolean pressure) {
	}

	record HelpOutcome(Sex side, @NotNull HelpService.Outcome outcome, @Size(max = 500) String note) {
	}

	/**
	 * @param side чьё сообщение о давлении разобрано
	 * @param resume вернуть пару двоим (true) или нет (false: пара закрывается, если ещё открыта). Без
	 * значения запрос не принимается: закрытие необратимо
	 */
	record ResolveRequest(@NotNull Sex side, @NotNull Boolean resume) {
	}

	// ───────────── Участник ─────────────

	@PostMapping("/api/v1/candidates/{profileId}/interest")
	PairingService.Answer interested(@AuthenticationPrincipal CurrentUser user, @PathVariable long profileId) {
		return pairing.answer(user, profileId, true);
	}

	@PostMapping("/api/v1/candidates/{profileId}/decline")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void decline(@AuthenticationPrincipal CurrentUser user, @PathVariable long profileId) {
		pairing.answer(user, profileId, false);
	}

	@GetMapping("/api/v1/interests")
	PairingService.Interests interests(@AuthenticationPrincipal CurrentUser user) {
		return pairing.pending(user);
	}

	@GetMapping("/api/v1/pairs")
	List<PairingService.PairView> pairs(@AuthenticationPrincipal CurrentUser user) {
		return pairing.pairs(user);
	}

	@PostMapping("/api/v1/pairs/{pairId}/stop")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void stop(@AuthenticationPrincipal CurrentUser user, @PathVariable long pairId) {
		pairing.stop(user, pairId);
	}

	@PostMapping("/api/v1/pairs/{pairId}/met")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void met(@AuthenticationPrincipal CurrentUser user, @PathVariable long pairId, @Valid @RequestBody MetRequest body) {
		pairing.met(user, pairId, body.answer());
	}

	/** «Обменяться телефонами»: моё согласие. Телефоны открываются, когда согласие дали оба. */
	@PostMapping("/api/v1/pairs/{pairId}/phones")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void agree(@AuthenticationPrincipal CurrentUser user, @PathVariable long pairId,
			@Valid @RequestBody(required = false) PhonesRequest body) {
		pairing.agree(user, pairId, body == null ? null : body.companionPhone());
	}

	@DeleteMapping("/api/v1/pairs/{pairId}/phones")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void disagree(@AuthenticationPrincipal CurrentUser user, @PathVariable long pairId) {
		pairing.disagree(user, pairId);
	}

	@PostMapping("/api/v1/pairs/{pairId}/help")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void askHelp(@AuthenticationPrincipal CurrentUser user, @PathVariable long pairId,
			@RequestBody(required = false) HelpRequest body) {
		pairing.askHelp(user, pairId, body != null && body.pressure());
	}

	@DeleteMapping("/api/v1/pairs/{pairId}/help")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void cancelHelp(@AuthenticationPrincipal CurrentUser user, @PathVariable long pairId) {
		pairing.cancelHelp(user, pairId);
	}

	/** «Мы договорились о сватовстве или никахе»: моя отметка. Пара меняется, когда отметили оба. */
	@PostMapping("/api/v1/pairs/{pairId}/engaged")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void engaged(@AuthenticationPrincipal CurrentUser user, @PathVariable long pairId) {
		pairing.engaged(user, pairId);
	}

	@DeleteMapping("/api/v1/pairs/{pairId}/engaged")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void notEngaged(@AuthenticationPrincipal CurrentUser user, @PathVariable long pairId) {
		pairing.notEngaged(user, pairId);
	}

	// ───────────── Менеджер ─────────────

	@GetMapping("/api/admin/v1/pairs")
	List<HelpService.Task> tasks(@AuthenticationPrincipal CurrentUser manager) {
		return help.tasks(manager);
	}

	@GetMapping("/api/admin/v1/pairs/{pairId}")
	HelpService.Detail open(@AuthenticationPrincipal CurrentUser manager, @PathVariable long pairId,
			@RequestParam(required = false) Sex side) {
		return help.open(manager, pairId, side);
	}

	/** Итог звонка человеку, который попросил помочь. */
	@PostMapping("/api/admin/v1/pairs/{pairId}/help")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void helped(@AuthenticationPrincipal CurrentUser manager, @PathVariable long pairId, @Valid @RequestBody HelpOutcome body) {
		help.record(manager, pairId, body.side(), body.outcome(), body.note());
	}

	@PostMapping("/api/admin/v1/pairs/{pairId}/resolve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void resolve(@AuthenticationPrincipal CurrentUser chief, @PathVariable long pairId, @Valid @RequestBody ResolveRequest body) {
		help.resolve(chief, pairId, body.side(), body.resume());
	}

}
