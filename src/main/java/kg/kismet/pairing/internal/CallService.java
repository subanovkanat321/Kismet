package kg.kismet.pairing.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.Accounts;
import kg.kismet.matching.MatchCard;
import kg.kismet.matching.Matching;
import kg.kismet.pairing.PairChanged;
import kg.kismet.pairing.PairStage;
import kg.kismet.pairing.internal.PairRepository.Pair;
import kg.kismet.profile.Profiles;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Role;
import kg.kismet.shared.Sex;

/**
 * Работа менеджера с парой. Менеджер пару не выбирает и никого не уговаривает: он звонит
 * человеку своего пола, спрашивает согласие и записывает ответ. Телефоны открываются сами,
 * когда записаны два «да».
 */
@Service
class CallService {

	static final int MAX_ATTEMPTS = 3;

	static final Duration PAUSE = Duration.ofDays(7);

	static final Duration CALL_BACK_AFTER_THINKING = Duration.ofDays(2);

	static final Duration FOLLOWUP_1 = Duration.ofDays(7);

	static final Duration FOLLOWUP_2 = Duration.ofDays(30);

	enum Outcome {

		YES, NO, THINKING, NO_ANSWER, PRESSURE

	}

	enum Followup {

		CONTINUING, ENGAGED, ENDED

	}

	/** @param task CALL — позвонить и спросить согласие; FOLLOWUP — узнать, как дела; ESCALATED — решение главного */
	record Task(long pairId, PairStage stage, String task, Sex side, long profileNumber, long otherProfileNumber,
			String consent, int attempts, OffsetDateTime dueAt, boolean overdue, boolean afterPause) {
	}

	/** Что менеджер видит перед звонком: человек своей стороны и темы, которые стоит обсудить заранее. */
	record Detail(Task task, String name, String phone, boolean relativeStarted, List<MatchCard.Topic> redFlags) {
	}

	private final PairRepository pairs;

	private final PairingService pairing;

	private final Profiles profiles;

	private final Accounts accounts;

	private final Matching matching;

	private final DataProtection protection;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	CallService(PairRepository pairs, PairingService pairing, Profiles profiles, Accounts accounts, Matching matching,
			DataProtection protection, AuditLog audit, ApplicationEventPublisher events, Clock clock) {
		this.pairs = pairs;
		this.pairing = pairing;
		this.profiles = profiles;
		this.accounts = accounts;
		this.matching = matching;
		this.protection = protection;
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
			.filter(java.util.Objects::nonNull)
			.sorted(java.util.Comparator.comparing(Task::dueAt))
			.toList();
	}

	private Task task(Pair pair, Sex side, OffsetDateTime now, boolean chief) {
		var state = pair.state(side);
		String kind = null;
		OffsetDateTime due = null;
		switch (pair.stage()) {
			case CALLING -> {
				if (!"YES".equals(state.consent())) {
					kind = "CALL";
					due = state.nextCallAt() != null ? state.nextCallAt() : pair.callDueAt();
				}
			}
			case ESCALATED -> {
				// Одно дело на пару, только у главного
				if (chief && side == Sex.FEMALE) {
					kind = "ESCALATED";
					due = pair.callDueAt();
				}
			}
			case INTRODUCED -> {
				// Через 7 и 30 дней пару ведёт менеджер девушки: один звонок на пару, а не два
				var followup = side == Sex.FEMALE ? dueFollowup(pair, now) : Optional.<DueFollowup>empty();
				if (followup.isPresent()) {
					kind = "FOLLOWUP";
					due = followup.get().dueAt();
				}
			}
			default -> {
			}
		}
		if (kind == null) {
			return null;
		}
		return new Task(pair.id(), pair.stage(), kind, side, pair.profile(side), pair.profile(side.opposite()),
				state.consent(), state.attempts(), due, now.isAfter(due), pair.resumedAfterPause());
	}

	/** Менеджер открывает дело: видит имя и телефон человека своей стороны. Запись в журнале. */
	@Transactional
	Detail open(CurrentUser manager, long pairId, Sex sideParam) {
		var pair = pairs.find(pairId).orElseThrow(CallService::notFound);
		var side = side(manager, sideParam);
		var task = task(pair, side, OffsetDateTime.now(clock), manager.role() == Role.CHIEF_MANAGER);
		if (task == null) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.nothing_to_do");
		}
		long profileId = pair.profile(side);
		var summary = profiles.summary(profileId).orElseThrow(CallService::notFound);
		var name = profiles.draft(profileId).map(draft -> draft.name()).orElse(null);
		var phone = accounts.phoneOf(summary.ownerUserId()).map(PhoneNumber::value).orElse(null);
		audit.record(manager.id(), "phone.viewed_by_manager", "profile", profileId);
		var flags = matching.card(pair.maleProfileId(), pair.femaleProfileId()).map(MatchCard::redFlags).orElse(List.of());
		// Если анкету начинал родственник, менеджер всё равно говорит с самим человеком: телефон здесь — его
		return new Detail(task, name, phone, summary.representativeUserId() != null, flags);
	}

	/** Итог звонка одной стороне. */
	@Transactional
	void record(CurrentUser manager, long pairId, Sex sideParam, Outcome outcome, String companionPhone, String note) {
		var pair = pairs.findForUpdate(pairId).orElseThrow(CallService::notFound);
		var side = side(manager, sideParam);
		if (pair.stage() != PairStage.CALLING) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.not_calling");
		}
		if ("YES".equals(pair.state(side).consent())) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.already_answered");
		}
		var now = OffsetDateTime.now(clock);
		pairs.addEvent(pairId, manager.id(), "CALL_" + side + "_" + outcome, clean(note), now);
		audit.record(manager.id(), "pair.call_recorded", "pair", pairId);
		switch (outcome) {
			case YES -> {
				String sealed = null;
				if (companionPhone != null && !companionPhone.isBlank()) {
					var phone = PhoneNumber.parse(companionPhone)
						.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
					sealed = protection.seal(phone.value(), PairingService.companionContext(pairId, side));
				}
				pairs.setConsent(pairId, side, "YES", null, sealed);
				if ("YES".equals(pair.state(side.opposite()).consent())) {
					// Два «да» записаны — телефоны открываются обоим одновременно
					pairs.introduce(pairId, now);
					pairs.addEvent(pairId, null, "INTRODUCED", null, now);
					events.publishEvent(new PairChanged(pairId, pair.maleProfileId(), pair.femaleProfileId(), "INTRODUCED"));
				}
			}
			case THINKING -> pairs.setConsent(pairId, side, "THINKING", now.plus(CALL_BACK_AFTER_THINKING), null);
			case NO -> pairing.close(pair, manager.id(), "DECLINED");
			case NO_ANSWER -> {
				if (pairs.addAttempt(pairId, side) >= MAX_ATTEMPTS) {
					if (pair.resumedAfterPause()) {
						pairing.close(pair, manager.id(), "NO_ANSWER");
					}
					else {
						pairs.pause(pairId, now.plus(PAUSE));
						pairs.addEvent(pairId, null, "PAUSED", null, now);
						events.publishEvent(new PairChanged(pairId, pair.maleProfileId(), pair.femaleProfileId(), "PAUSED"));
					}
				}
			}
			case PRESSURE -> {
				// Давление или страх: телефон не передаётся, дальше решает главный менеджер
				pairs.setStage(pairId, PairStage.ESCALATED);
				audit.record(manager.id(), "pair.escalated", "pair", pairId);
			}
		}
	}

	/** Главный менеджер решает переданное ему дело: вернуть к звонкам или закрыть пару. */
	@Transactional
	void resolve(CurrentUser chief, long pairId, boolean resume) {
		if (chief.role() != Role.CHIEF_MANAGER) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		var pair = pairs.findForUpdate(pairId).filter(found -> found.stage() == PairStage.ESCALATED).orElseThrow(CallService::notFound);
		var now = OffsetDateTime.now(clock);
		pairs.addEvent(pairId, chief.id(), resume ? "ESCALATION_RESUMED" : "ESCALATION_CLOSED", null, now);
		if (resume) {
			pairs.resumeEscalated(pairId, now.plus(PairingService.CALL_PERIOD));
			audit.record(chief.id(), "pair.escalation_resumed", "pair", pairId);
		}
		else {
			// Запись в журнал («пара закрыта, кем и когда») делает само закрытие
			pairing.close(pair, chief.id(), "PRESSURE");
		}
	}

	/** Звонок «как дела», которому сейчас срок: первый (через 7 дней) или второй (через 30). */
	private record DueFollowup(boolean day30, OffsetDateTime dueAt) {
	}

	/**
	 * Какой звонок «как дела» пора сделать: сначала через 7 дней после знакомства, потом через 30.
	 * Пусто — срок ещё не подошёл или оба звонка уже сделаны. Одно правило и для списка дел,
	 * и для записи итога: менеджер не может записать то, чего список ему не предлагал.
	 */
	private static Optional<DueFollowup> dueFollowup(Pair pair, OffsetDateTime now) {
		if (pair.followup7At() != null && pair.followup30At() != null) {
			return Optional.empty();
		}
		boolean day30 = pair.followup7At() != null;
		var dueAt = pair.introducedAt().plus(day30 ? FOLLOWUP_2 : FOLLOWUP_1);
		return now.isBefore(dueAt) ? Optional.empty() : Optional.of(new DueFollowup(day30, dueAt));
	}

	/** Через 7 и 30 дней после знакомства менеджер узнаёт, как дела. */
	@Transactional
	void followup(CurrentUser manager, long pairId, Followup outcome, String note) {
		var pair = pairs.findForUpdate(pairId).filter(found -> found.stage() == PairStage.INTRODUCED).orElseThrow(CallService::notFound);
		// Эти звонки делает тот, кто ведёт девушку. Менеджер парня про пару знает, поэтому ответ — «нельзя», а не «нет такой»
		if (!manager.manages(Sex.FEMALE)) {
			throw ApiProblem.exception(HttpStatus.FORBIDDEN, "access.denied");
		}
		var now = OffsetDateTime.now(clock);
		// «Продолжают общаться» закрывает один звонок — тот, которому сейчас срок. Без этой проверки
		// повторный запрос (двойное нажатие, повтор при плохой связи) на 7-й день отметил бы сделанным
		// и звонок 30-го дня, и он уже никогда бы не появился. Сватовство и расставание люди
		// сообщают, когда они случились, поэтому их можно записать в любой день
		var due = dueFollowup(pair, now);
		if (outcome == Followup.CONTINUING && due.isEmpty()) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.nothing_to_do");
		}
		pairs.addEvent(pairId, manager.id(), "FOLLOWUP_" + outcome, clean(note), now);
		audit.record(manager.id(), "pair.followup_recorded", "pair", pairId);
		switch (outcome) {
			case CONTINUING -> pairs.markFollowup(pairId, due.orElseThrow().day30(), now);
			case ENGAGED -> {
				pairs.engage(pairId);
				// Сватовство или никах: обоих больше никому не предлагают, другие их пары и интересы снимаются
				for (long profileId : List.of(pair.maleProfileId(), pair.femaleProfileId())) {
					profiles.setHidden(profileId, true);
					pairing.withdraw(profileId, manager.id(), "ENGAGED_ELSEWHERE");
				}
			}
			case ENDED -> pairing.close(pair, manager.id(), "ENDED");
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
