package kg.kismet.profile.internal;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.shared.CurrentUser;

@RestController
@RequestMapping("/api/admin/v1/reviews")
class ReviewController {

	private final ReviewService reviews;

	ReviewController(ReviewService reviews) {
		this.reviews = reviews;
	}

	record ReturnRequest(@NotBlank @Size(max = 500) String reason) {
	}

	/** @param phone номер, который менеджер видел на экране и по которому звонил */
	record CalledPhone(@NotBlank @Size(max = 40) String phone) {
	}

	@GetMapping
	List<ReviewService.Item> queue(@AuthenticationPrincipal CurrentUser manager) {
		return reviews.queue(manager);
	}

	@GetMapping("/{profileId}")
	ReviewService.Detail open(@AuthenticationPrincipal CurrentUser manager, @PathVariable long profileId) {
		return reviews.open(manager, profileId);
	}

	@GetMapping("/{profileId}/health")
	ReviewService.Health health(@AuthenticationPrincipal CurrentUser manager, @PathVariable long profileId) {
		return reviews.health(manager, profileId);
	}

	/** Показать номер для звонка. Запрос читает, но оставляет запись в журнале — как и ответ о здоровье. */
	@GetMapping("/{profileId}/phone")
	ReviewService.Phone phone(@AuthenticationPrincipal CurrentUser manager, @PathVariable long profileId) {
		return reviews.phone(manager, profileId);
	}

	@PostMapping("/{profileId}/phone/confirm")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void confirmPhone(@AuthenticationPrincipal CurrentUser manager, @PathVariable long profileId,
			@Valid @RequestBody CalledPhone body) {
		reviews.confirmPhone(manager, profileId, body.phone());
	}

	@PostMapping("/{profileId}/approve")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void approve(@AuthenticationPrincipal CurrentUser manager, @PathVariable long profileId) {
		reviews.approve(manager, profileId);
	}

	@PostMapping("/{profileId}/return")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void giveBack(@AuthenticationPrincipal CurrentUser manager, @PathVariable long profileId,
			@Valid @RequestBody ReturnRequest body) {
		reviews.giveBack(manager, profileId, body.reason());
	}

}
