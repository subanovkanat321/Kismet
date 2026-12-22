package kg.kismet.pairing.internal;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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

	private final CallService calls;

	PairingController(PairingService pairing, CallService calls) {
		this.pairing = pairing;
		this.calls = calls;
	}

	record MetRequest(@NotNull @Pattern(regexp = "YES|NO|NOT_YET") String answer) {
	}

	record CallRequest(Sex side, @NotNull CallService.Outcome outcome, String companionPhone, @Size(max = 500) String note) {
	}

	record FollowupRequest(@NotNull CallService.Followup outcome, @Size(max = 500) String note) {
	}

	record ResolveRequest(boolean resume) {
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

	// ───────────── Менеджер ─────────────

	@GetMapping("/api/admin/v1/pairs")
	List<CallService.Task> tasks(@AuthenticationPrincipal CurrentUser manager) {
		return calls.tasks(manager);
	}

	@GetMapping("/api/admin/v1/pairs/{pairId}")
	CallService.Detail open(@AuthenticationPrincipal CurrentUser manager, @PathVariable long pairId,
			@RequestParam(required = false) Sex side) {
		return calls.open(manager, pairId, side);
	}

	@PostMapping("/api/admin/v1/pairs/{pairId}/calls")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void call(@AuthenticationPrincipal CurrentUser manager, @PathVariable long pairId, @Valid @RequestBody CallRequest body) {
		calls.record(manager, pairId, body.side(), body.outcome(), body.companionPhone(), body.note());
	}

	@PostMapping("/api/admin/v1/pairs/{pairId}/followup")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void followup(@AuthenticationPrincipal CurrentUser manager, @PathVariable long pairId,
			@Valid @RequestBody FollowupRequest body) {
		calls.followup(manager, pairId, body.outcome(), body.note());
	}

	@PostMapping("/api/admin/v1/pairs/{pairId}/resolve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void resolve(@AuthenticationPrincipal CurrentUser chief, @PathVariable long pairId, @RequestBody ResolveRequest body) {
		calls.resolve(chief, pairId, body.resume());
	}

}
