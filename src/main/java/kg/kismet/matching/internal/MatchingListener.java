package kg.kismet.matching.internal;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.context.event.EventListener;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import kg.kismet.matching.Matching;
import kg.kismet.profile.MatchingEdits;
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

	private final MatchingEdits edits;

	private final AtomicBoolean fullRunning = new AtomicBoolean();

	MatchingListener(Matching matching, ScoreStore scores, MatchingEdits edits) {
		this.edits = edits;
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

	/**
	 * Каждую ночь в 03:30 — полный пересчёт: подбирает то, что могли пропустить точечные пересчёты,
	 * и возвращает кандидатов тем, кто днём менял ответы или требования ({@link MatchingEdits}).
	 */
	@Scheduled(cron = "0 30 3 * * *", zone = "${kismet.time-zone}")
	void nightly() {
		full();
	}

	/**
	 * Раз в час: если ночью сервер не работал и пересчёт пропущен, люди, менявшие ответы, не должны
	 * ждать ещё сутки.
	 */
	@Scheduled(fixedDelay = 3_600_000, initialDelay = 300_000)
	void catchUp() {
		if (edits.waitingLongerThan(Duration.ofHours(24))) {
			full();
		}
	}

	/**
	 * Полный пересчёт — не больше одного за раз. Задачи по расписанию идут в нескольких потоках, и
	 * ежечасная проверка может сработать, пока идёт ночной пересчёт. Без этой отметки она встала бы
	 * в очередь за ним и сразу после него пересчитала бы всё второй раз.
	 */
	private void full() {
		if (!fullRunning.compareAndSet(false, true)) {
			return;
		}
		try {
			matching.recomputeAll();
		}
		finally {
			fullRunning.set(false);
		}
	}

}
