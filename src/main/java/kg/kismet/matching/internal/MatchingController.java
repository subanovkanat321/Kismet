package kg.kismet.matching.internal;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import kg.kismet.matching.MatchCard;
import kg.kismet.matching.Matching;
import kg.kismet.profile.MatchingEdits;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.Profiles;
import kg.kismet.profile.PublicProfile;
import kg.kismet.shared.CurrentUser;

@RestController
class MatchingController {

	private final Matching matching;

	private final Profiles profiles;

	private final Clock clock;

	private final MatchingEdits edits;

	MatchingController(Matching matching, Profiles profiles, Clock clock, MatchingEdits edits) {
		this.edits = edits;
		this.matching = matching;
		this.profiles = profiles;
		this.clock = clock;
	}

	record Item(PublicProfile.Candidate profile, MatchCard match) {
	}

	/**
	 * @param state READY — список открыт; WAITING — ещё мало анкет; NO_PROFILE — анкеты у человека ещё
	 * нет; NOT_APPROVED — своя анкета не одобрена; HIDDEN — своя анкета скрыта; UPDATING — человек менял
	 * ответы или требования, список появится после ночного пересчёта
	 */
	record Candidates(String state, Matching.Gate gate, List<Item> candidates) {
	}

	/** Пять кандидатов. Списка всех анкет и поиска нет — только эти пять. */
	@GetMapping("/api/v1/candidates")
	Candidates candidates(@AuthenticationPrincipal CurrentUser user) {
		var gate = matching.gate();
		var own = profiles.ofOwner(user.id());
		// «Кандидаты» есть в меню и у того, кто только что зарегистрировался. Для него это не ошибка
		// «не найдено», а ещё одна причина, по которой список пуст
		if (own.isEmpty()) {
			return new Candidates("NO_PROFILE", gate, List.of());
		}
		var mine = own.get();
		if (mine.status() != ProfileStatus.APPROVED) {
			return new Candidates("NOT_APPROVED", gate, List.of());
		}
		if (mine.hidden()) {
			return new Candidates("HIDDEN", gate, List.of());
		}
		if (!gate.open()) {
			return new Candidates("WAITING", gate, List.of());
		}
		if (edits.pending(mine.id())) {
			return new Candidates("UPDATING", gate, List.of());
		}
		var today = LocalDate.now(clock);
		var shown = matching.current(mine.id()).stream().map(Matching.Candidate::profileId).toList();
		var cards = matching.visibleCards(mine.id(), shown);
		var items = shown.stream()
			.filter(cards::containsKey)
			.map(id -> profiles.candidateView(id, today).map(view -> new Item(view, cards.get(id))))
			.flatMap(Optional::stream)
			.toList();
		return new Candidates("READY", gate, items);
	}

}
