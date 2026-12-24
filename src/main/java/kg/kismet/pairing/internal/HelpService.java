package kg.kismet.pairing.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.Accounts;
import kg.kismet.matching.MatchCard;
import kg.kismet.matching.Matching;
import kg.kismet.pairing.PairNotice;
import kg.kismet.pairing.PairStage;
import kg.kismet.pairing.internal.PairRepository.Pair;
import kg.kismet.profile.Profiles;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/**
 * Работа менеджера с парой. Знакомятся двое сами; менеджер появляется, только когда человек
 * позвал его на помощь или сообщил, что на него давят. Менеджер звонит человеку своего пола,
 * пару не выбирает и никого не уговаривает. О просьбе второй человек в паре не узнаёт.
 */
@Service
class HelpService {

	/** После стольких звонков без ответа просьба закрывается, а человеку приходит сообщение. */
	static final int MAX_ATTEMPTS = 3;

	enum Outcome {

		/** Поговорили: просьба закрыта. */
		DONE,
		/** Не дозвонились: после третьего раза просьба закрывается. */
		NO_ANSWER,
		/** На человека давят: дело уходит главному менеджеру, телефоны не откроются. */
		PRESSURE

	}

	/**
	 * @param task HELP — человек попросил помочь: позвонить ему; ESCALATED — человек сообщил, что на
	 * него давят: позвонить ему и решить, вернуть пару или закрыть (только главный менеджер)
	 * @param attempts сколько раз уже не дозвонились
	 */
	record Task(long pairId, PairStage stage, String task, Sex side, long profileNumber, long otherProfileNumber,
			int attempts, OffsetDateTime dueAt, boolean overdue) {
	}

	/** Что менеджер видит перед звонком: человек своей стороны и темы, в которых двое расходятся сильнее всего. */
	record Detail(Task task, String name, String phone, boolean relativeStarted, List<MatchCard.Topic> redFlags) {
	}

	private final PairRepository pairs;

	private final PairCloser closer;

	private final Profiles profiles;

	private final Accounts accounts;

	private final Matching matching;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	HelpService(PairRepository pairs, PairCloser closer, Profiles profiles, Accounts accounts, Matching matching,
			AuditLog audit, ApplicationEventPublisher events, Clock clock) {
		this.pairs = pairs;
		this.closer = closer;
		this.profiles = profiles;
		this.accounts = accounts;
		this.matching = matching;
		this.audit = audit;
		this.events = events;
		this.clock = clock;
	}

	/** Дела менеджера по парам: сначала самые срочные. */
	List<Task> tasks(CurrentUser manager) {
		var now = OffsetDateTime.now(clock);
		return pairs.findActive()
			.stream()
			.flatMap(pair -> Stream.of(Sex.FEMALE, Sex.MALE)
				.filter(manager::manages)
				.map(side -> task(pair, side, now, manager.role() == Role.CHIEF_MANAGER)))
			.filter(Objects::nonNull)
			.sorted(Comparator.comparing(Task::dueAt))
			.toList();
	}

	/** Дело по одной стороне пары — или null, если звонить этому человеку незачем. */
	private Task task(Pair pair, Sex side, OffsetDateTime now, boolean chief) {
		var state = pair.state(side);
		if (pair.stage() == PairStage.ESCALATED && state.pressureAt() != null) {
			// Сообщение о давлении разбирает только главный менеджер
			return chief ? task(pair, side, "ESCALATED", state.pressureAt(), now) : null;
		}
		return state.helpAt() == null ? null : task(pair, side, "HELP", state.helpAt(), now);
	}

	private static Task task(Pair pair, Sex side, String kind, OffsetDateTime askedAt, OffsetDateTime now) {
		var due = askedAt.plus(PairRepository.HELP_PERIOD);
		return new Task(pair.id(), pair.stage(), kind, side, pair.profile(side), pair.profile(side.opposite()),
				pair.state(side).attempts(), due, now.isAfter(due));
	}

	/** Менеджер открывает дело: видит имя и телефон человека своей стороны. Запись в журнале. */
	@Transactional
	Detail open(CurrentUser manager, long pairId, Sex sideParam) {
		var pair = pairs.find(pairId).orElseThrow(HelpService::notFound);
		var side = side(manager, sideParam);
		var task = task(pair, side, OffsetDateTime.now(clock), manager.role() == Role.CHIEF_MANAGER);
		if (task == null) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.nothing_to_do");
		}
		long profileId = pair.profile(side);
		var summary = profiles.summary(profileId).orElseThrow(HelpService::notFound);
		var name = profiles.draft(profileId).map(draft -> draft.name()).orElse(null);
		var phone = accounts.phoneOf(summary.ownerUserId()).map(PhoneNumber::value).orElse(null);
		audit.record(manager.id(), "phone.viewed_by_manager", "profile", profileId);
		var flags = matching.card(pair.maleProfileId(), pair.femaleProfileId()).map(MatchCard::redFlags).orElse(List.of());
		// Если анкету начинал родственник, менеджер всё равно говорит с самим человеком: телефон здесь — его
		return new Detail(task, name, phone, summary.representativeUserId() != null, flags);
	}

	/** Итог звонка человеку, который попросил помочь. */
	@Transactional
	void record(CurrentUser manager, long pairId, Sex sideParam, Outcome outcome, String note) {
		var pair = pairs.findForUpdate(pairId).orElseThrow(HelpService::notFound);
		var side = side(manager, sideParam);
		var now = OffsetDateTime.now(clock);
		var task = task(pair, side, now, manager.role() == Role.CHIEF_MANAGER);
		// Дело о давлении закрывает решение главного менеджера (resolve), а не итог звонка
		if (task == null || !task.task().equals("HELP")) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.nothing_to_do");
		}
		// Заметить давление имеет смысл, пока телефоны не открыты: дальше пару закрывает сам человек
		if (outcome == Outcome.PRESSURE && pair.stage() == PairStage.INTRODUCED) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.not_deciding");
		}
		pairs.addEvent(pairId, manager.id(), "HELP_" + side + "_" + outcome, clean(note), now);
		audit.record(manager.id(), "pair.help_recorded", "pair", pairId);
		switch (outcome) {
			case DONE -> pairs.setHelp(pairId, side, null);
			case NO_ANSWER -> {
				if (pairs.addAttempt(pairId, side) >= MAX_ATTEMPTS) {
					// Просьба не висит вечно: человеку приходит сообщение, и он может позвать менеджера снова
					pairs.setHelp(pairId, side, null);
					events.publishEvent(new PairNotice(pairId, pair.profile(side), "HELP_UNREACHED"));
				}
			}
			case PRESSURE -> {
				pairs.escalate(pairId, side, now);
				audit.record(manager.id(), "pair.escalated", "pair", pairId);
			}
		}
	}

	/** Главный менеджер решает дело о давлении: вернуть пару двоим или закрыть её. */
	@Transactional
	void resolve(CurrentUser chief, long pairId, boolean resume) {
		if (chief.role() != Role.CHIEF_MANAGER) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		var pair = pairs.findForUpdate(pairId).filter(found -> found.stage() == PairStage.ESCALATED).orElseThrow(HelpService::notFound);
		var now = OffsetDateTime.now(clock);
		pairs.addEvent(pairId, chief.id(), resume ? "ESCALATION_RESUMED" : "ESCALATION_CLOSED", null, now);
		if (resume) {
			pairs.resumeEscalated(pairId, now.plus(PairingService.DECISION_PERIOD));
			audit.record(chief.id(), "pair.escalation_resumed", "pair", pairId);
		}
		else {
			// Запись в журнал («пара закрыта, кем и когда») делает само закрытие
			closer.close(pair, chief.id(), "PRESSURE");
		}
	}

	/** Менеджер ведёт свою сторону; главный менеджер называет сторону сам. */
	private static Sex side(CurrentUser manager, Sex sideParam) {
		if (manager.role() != Role.CHIEF_MANAGER) {
			return manager.managesSex();
		}
		if (sideParam == null) {
			throw ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "pair.side_required");
		}
		return sideParam;
	}

	private static String clean(String note) {
		return note == null || note.isBlank() ? null : note.strip();
	}

	private static RuntimeException notFound() {
		return ApiProblem.exception(HttpStatus.NOT_FOUND, "pair.not_found");
	}

}
