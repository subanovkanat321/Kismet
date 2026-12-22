package kg.kismet.profile.internal;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.profile.ProfileDraft;
import kg.kismet.shared.CurrentUser;

/** Анкета глазами того, кто её ведёт: сам человек или родственник. */
@RestController
@RequestMapping("/api/v1/profiles")
class ProfileController {

	private final ProfileService service;

	ProfileController(ProfileService service) {
		this.service = service;
	}

	/** @param ownerPhone телефон человека — только когда анкету начинает родственник */
	record CreateRequest(String ownerPhone) {
	}

	record HiddenRequest(boolean hidden) {
	}

	@GetMapping
	List<ProfileService.View> mine(@AuthenticationPrincipal CurrentUser user) {
		return service.mine(user);
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	ProfileService.View create(@AuthenticationPrincipal CurrentUser user, @RequestBody(required = false) CreateRequest body) {
		return body == null || body.ownerPhone() == null ? service.createOwn(user)
				: service.createForRelative(user, body.ownerPhone());
	}

	@GetMapping("/{id}")
	ProfileService.View get(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
		return service.view(user, id);
	}

	/** Сохранение по ходу заполнения: приходит вся анкета, пустые поля допустимы. */
	@PutMapping("/{id}")
	ProfileService.View save(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
			@RequestBody ProfileDraft draft) {
		return service.save(user, id, draft);
	}

	/** Что ещё нужно заполнить перед отправкой на проверку. */
	@GetMapping("/{id}/missing")
	List<java.util.Map<String, String>> missing(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
		return service.missing(user, id);
	}

	@PostMapping("/{id}/submit")
	ProfileService.View submit(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
		return service.submit(user, id);
	}

	@PutMapping("/{id}/hidden")
	ProfileService.View hide(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
			@RequestBody HiddenRequest body) {
		return service.setHidden(user, id, body.hidden());
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
		service.delete(user, id);
	}

}
