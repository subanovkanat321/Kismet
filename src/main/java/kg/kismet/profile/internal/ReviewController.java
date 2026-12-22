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
