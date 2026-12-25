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
 * <p>
 * Срок решения в паре от просьбы и от сообщения о давлении не зависит, а дело о давлении живёт
 * дольше пары: человеку обещан звонок главного менеджера, даже если пару тем временем закрыл
 * второй человек или срок.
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
	 * @param stage стадия пары, какой её видит этот человек. В деле о помощи здесь нет ESCALATED: о том,
	 * что о давлении сообщил второй человек, знает только главный менеджер. В деле о давлении —
	 * ESCALATED или CLOSED: пару мог закрыть второй человек или срок, а позвонить всё равно нужно
	 * @param task HELP — человек попросил помочь: позвонить ему; ESCALATED — человек сообщил, что на
	 * него давят: позвонить ему и решить, вернуть пару или закрыть (только главный менеджер)
	 * @param attempts сколько раз уже не дозвонились
	 * @param decideBy в открытом деле о давлении — когда пара закроется по сроку: вернуть её имеет
	 * смысл, только пока срок впереди
	 */
	record Task(long pairId, PairStage stage, String task, Sex side, long profileNumber, long otherProfileNumber,
			int attempts, OffsetDateTime dueAt, boolean overdue, OffsetDateTime decideBy) {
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
		if (state.pressureAt() != null) {
			// Сообщение о давлении разбирает только главный менеджер — и в паре, которая уже закрылась.
			// Пара с вышедшим сроком для него тоже закрыта: вернуть её двоим уже нельзя
			var stage = pair.expired(now) ? PairStage.CLOSED : pair.stage();
			return chief ? task(pair, side, "ESCALATED", stage, state.pressureAt(), now) : null;
		}
		// Просьба о помощи живёт, пока жива пара. Когда срок вышел, звонить по ней уже незачем: она
		// сотрётся вместе с парой, как только до той дойдёт задача по расписанию
		if (state.helpAt() == null || pair.expired(now)) {
			return null;
		}
		// Менеджеру этой стороны пара видна так же, как самому человеку: без чужого сообщения о давлении
		return task(pair, side, "HELP", PairingService.shownStage(pair, side), state.helpAt(), now);
	}

	private static Task task(Pair pair, Sex side, String kind, PairStage stage, OffsetDateTime askedAt, OffsetDateTime now) {
		var due = askedAt.plus(PairRepository.HELP_PERIOD);
		return new Task(pair.id(), stage, kind, side, pair.profile(side), pair.profile(side.opposite()),
				pair.state(side).attempts(), due, now.isAfter(due), stage == PairStage.ESCALATED ? pair.decideBy() : null);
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

	/**
	 * Главный менеджер поговорил с человеком, который сообщил о давлении, и решает его дело: вернуть
	 * пару двоим или нет. Решение — по одному человеку: если о давлении сообщили оба, второе дело
	 * остаётся, пока главный менеджер не поговорит и со вторым.
	 * <p>
	 * «Вернуть» снимает отметку; пара снова у двоих, если она ещё открыта и второй о давлении не
	 * сообщал. Срок решения прежний. «Не возвращать» закрывает пару, если она ещё открыта, — для
	 * второго человека это выглядит как обычное «Остановить». Если пару уже закрыл кто-то другой,
	 * остаётся только отметить, что разговор состоялся.
	 */
	@Transactional
	void resolve(CurrentUser chief, long pairId, Sex side, boolean resume) {
		if (chief.role() != Role.CHIEF_MANAGER) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		var pair = pairs.findForUpdate(pairId).orElseThrow(HelpService::notFound);
		if (pair.state(side).pressureAt() == null) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.nothing_to_do");
		}
		var now = OffsetDateTime.now(clock);
		if (resume && (pair.stage() != PairStage.ESCALATED || pair.expired(now))) {
			// Пару уже закрыл второй человек или срок (пусть задача по расписанию до неё ещё не дошла):
			// возвращать нечего
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.closed");
		}
		pairs.addEvent(pairId, chief.id(), (resume ? "ESCALATION_RESUMED_" : "ESCALATION_CLOSED_") + side, null, now);
		audit.record(chief.id(), resume ? "pair.escalation_resumed" : "pair.escalation_closed", "pair", pairId);
		pairs.clearPressure(pairId, side);
		// Закрытую пару это не трогает; запись «пара закрыта, кем и когда» делает само закрытие. Пару с
		// вышедшим сроком закроет задача по расписанию — с настоящей причиной «вышел срок»
		if (!resume && !pair.expired(now)) {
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
