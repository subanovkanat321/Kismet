package kg.kismet.moderation.internal;

import java.util.List;

import jakarta.validation.Valid;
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

import kg.kismet.moderation.internal.ModerationRepository.Penalty;
import kg.kismet.shared.CurrentUser;

@RestController
class ModerationController {

	private final ModerationService moderation;

	ModerationController(ModerationService moderation) {
		this.moderation = moderation;
	}

	record ReportRequest(@NotNull Long profileNumber, @NotNull Ladder.Reason reason, @Size(max = 1000) String text) {
	}

	record AppealRequest(@NotBlank @Size(max = 1000) String text) {
	}

	record ResolveRequest(@NotNull Boolean justified, @Size(max = 500) String note) {
	}

	record DecisionRequest(@NotNull Boolean cancel) {
	}

	record Created(long id) {
	}

	// ───────────── Участник ─────────────

	@PostMapping("/api/v1/blocks/{profileId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void block(@AuthenticationPrincipal CurrentUser user, @PathVariable long profileId) {
		moderation.block(user, profileId);
	}

	@PostMapping("/api/v1/reports")
	@ResponseStatus(HttpStatus.CREATED)
	Created report(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody ReportRequest body) {
		return new Created(moderation.report(user, body.profileNumber(), body.reason(), body.text()));
	}

	@GetMapping("/api/v1/penalties")
	List<Penalty> penalties(@AuthenticationPrincipal CurrentUser user) {
		return moderation.myPenalties(user);
	}

	@PostMapping("/api/v1/penalties/{id}/appeal")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void appeal(@AuthenticationPrincipal CurrentUser user, @PathVariable long id, @Valid @RequestBody AppealRequest body) {
		moderation.appeal(user, id, body.text());
	}

	// ───────────── Менеджер ─────────────

	@GetMapping("/api/admin/v1/reports")
	List<ModerationService.ReportView> reports(@AuthenticationPrincipal CurrentUser manager) {
		return moderation.openReports(manager);
	}

	@PostMapping("/api/admin/v1/reports/{id}/resolve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void resolve(@AuthenticationPrincipal CurrentUser manager, @PathVariable long id, @Valid @RequestBody ResolveRequest body) {
		moderation.resolve(manager, id, body.justified(), body.note());
	}

	@GetMapping("/api/admin/v1/appeals")
	List<Penalty> appeals(@AuthenticationPrincipal CurrentUser chief) {
		return moderation.appeals(chief);
	}

	@PostMapping("/api/admin/v1/penalties/{id}/appeal")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void appealByPhone(@AuthenticationPrincipal CurrentUser manager, @PathVariable long id, @Valid @RequestBody AppealRequest body) {
		moderation.appealByPhone(manager, id, body.text());
	}

	@PostMapping("/api/admin/v1/penalties/{id}/decision")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void decide(@AuthenticationPrincipal CurrentUser chief, @PathVariable long id, @Valid @RequestBody DecisionRequest body) {
		moderation.decideAppeal(chief, id, body.cancel());
	}

}
