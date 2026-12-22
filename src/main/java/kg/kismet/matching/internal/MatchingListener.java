package kg.kismet.matching.internal;

import org.springframework.context.event.EventListener;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import kg.kismet.matching.Matching;
import kg.kismet.profile.ProfileApproved;
import kg.kismet.profile.ProfileChanged;
import kg.kismet.profile.ProfileDeleted;
import kg.kismet.questionnaire.AnswersChanged;

/**
 * Когда пересчитывать подбор. Пересчёт идёт в фоне, после того как изменение сохранено:
 * менеджер и участник не ждут. Событие хранится в базе, поэтому при сбое пересчёт не теряется,
 * а повторный пересчёт ничего не портит.
 */
@Component
class MatchingListener {

	private final Matching matching;

	private final ScoreStore scores;

	MatchingListener(Matching matching, ScoreStore scores) {
		this.matching = matching;
		this.scores = scores;
	}

	@ApplicationModuleListener
	void on(ProfileApproved event) {
		matching.recompute(event.profileId());
	}

	@ApplicationModuleListener
	void on(ProfileChanged event) {
		matching.recompute(event.profileId());
	}

	@ApplicationModuleListener
	void on(AnswersChanged event) {
		matching.recompute(event.profileId());
	}

	/** Удалённая анкета исчезает из чужих списков сразу, в той же транзакции. */
	@EventListener
	void on(ProfileDeleted event) {
		scores.deleteAllOf(event.profileId());
	}

	/** Каждую ночь в 03:30 — полный пересчёт: подбирает то, что могли пропустить точечные пересчёты. */
	@Scheduled(cron = "0 30 3 * * *", zone = "${kismet.time-zone}")
	void nightly() {
		matching.recomputeAll();
	}

}
