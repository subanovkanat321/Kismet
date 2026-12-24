package kg.kismet.identity.internal;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Sex;

/**
 * Заявка на приглашение. Подать её может любой посетитель; очередь видят менеджеры — каждый
 * заявки своего пола, главный менеджер — все.
 */
@RestController
class InviteRequestController {

	private final InviteRequestService service;

	InviteRequestController(InviteRequestService service) {
		this.service = service;
	}

	/** @param website поле-ловушка для программ, рассылающих мусор: человек его не видит и не заполняет */
	record Submit(@NotBlank @Size(max = 80) String name, @NotBlank @Size(max = 40) String phone, @NotNull Sex sex,
			boolean consent, @Size(max = 200) String website) {
	}

	@PostMapping("/api/v1/invite-requests")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void submit(@Valid @RequestBody Submit body) {
		service.submit(body.name(), body.phone(), body.sex(), body.consent(), body.website());
	}

	@GetMapping("/api/admin/v1/invite-requests")
	List<InviteRequestService.Item> queue(@AuthenticationPrincipal CurrentUser user) {
		return service.queue(user);
	}

	@PostMapping("/api/admin/v1/invite-requests/{id}/invite")
	@ResponseStatus(HttpStatus.CREATED)
	InviteRepository.Invite invite(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
		return service.invite(user, id);
	}

	@PostMapping("/api/admin/v1/invite-requests/{id}/decline")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void decline(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
		service.decline(user, id);
	}

}
