package kg.kismet.pairing.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.Accounts;
import kg.kismet.matching.MatchCard;
import kg.kismet.matching.Matching;
import kg.kismet.media.Photos;
import kg.kismet.pairing.PairNotice;
import kg.kismet.pairing.PairChanged;
import kg.kismet.pairing.PairStage;
import kg.kismet.pairing.internal.PairRepository.Pair;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.Profiles;
import kg.kismet.profile.PublicProfile;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.PhoneNumber;
import kg.kismet.shared.Sex;
import kg.kismet.shared.TransactionLock;

/**
 * Что делает сам участник: отвечает кандидату, видит свои пары, соглашается обменяться телефонами,
 * зовёт менеджера на помощь, останавливает пару. Знакомятся двое сами: телефоны открываются, когда
 * согласие дали оба, — менеджер в этом не участвует.
 * Правила для других модулей — в {@link PairRules}, закрытие пар и сроки — в {@link PairLifecycle},
 * работа менеджера по просьбе о помощи — в {@link HelpService}.
 */
@Service
class PairingService {

	/** Сколько интересов одновременно ждут ответа. */
	static final int MAX_PENDING = 3;

	static final Duration INTEREST_LIFETIME = Duration.ofDays(14);

	/** Сколько у двоих времени обменяться телефонами после взаимного интереса: потом пара закрывается сама. */
	static final Duration DECISION_PERIOD = Duration.ofDays(14);

	/** Через сколько после передачи телефонов сайт спрашивает «Вы встретились?». */
	static final Duration ASK_MET_AFTER = Duration.ofDays(3);

	private final InterestRepository interests;

	private final PairRepository pairs;

	private final Profiles profiles;

	private final Matching matching;

	private final Photos photos;

	private final Accounts accounts;

	private final DataProtection protection;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	private final TransactionLock locks;

	private final PairCloser closer;

	PairingService(InterestRepository interests, PairRepository pairs, Profiles profiles, Matching matching,
			Photos photos, Accounts accounts, DataProtection protection, AuditLog audit,
			ApplicationEventPublisher events, Clock clock, TransactionLock locks, PairCloser closer) {
		this.locks = locks;
		this.closer = closer;
		this.interests = interests;
		this.pairs = pairs;
		this.profiles = profiles;
		this.matching = matching;
		this.photos = photos;
		this.accounts = accounts;
		this.protection = protection;
		this.audit = audit;
		this.events = events;
		this.clock = clock;
	}

	record PendingInterest(long profileNumber, OffsetDateTime expiresAt) {
	}

	record Interests(List<PendingInterest> pending, int limit) {
	}

	/** @param mutual стал ли интерес взаимным прямо сейчас */
	record Answer(boolean mutual, Long pairId) {
	}

	/**
	 * Пара глазами участника. Поля заполняются по стадии: в закрытой паре нет ничего, кроме
	 * номера; телефон появляется только после двух согласий.
	 * <p>
	 * О втором человеке здесь нет ни согласия, ни просьбы о помощи: согласился ли он, человек узнаёт
	 * только по открывшемуся телефону. Единственное исключение — отметка о сватовстве: это общее
	 * событие двоих, и второго о нём спрашивают.
	 *
	 * @param decideBy до какого времени нужно обменяться телефонами (пока двое решают)
	 * @param agreed я согласился обменяться телефонами
	 * @param helpAsked я попросил менеджера помочь
	 * @param engagedByMe я отметил, что мы договорились о сватовстве или никахе
	 * @param engagedByOther это отметил второй человек
	 */
	record PairView(long id, PairStage stage, long otherNumber, PublicProfile.Paired other, List<Long> photoIds,
			MatchCard match, String phone, String companionPhone, boolean askMet, String myMetAnswer,
			OffsetDateTime decideBy, boolean agreed, boolean helpAsked, boolean engagedByMe, boolean engagedByOther) {
	}

	// ───────────── Ответ кандидату ─────────────

	@Transactional
	Answer answer(CurrentUser user, long candidateId, boolean interested) {
		long mine = myActiveProfile(user);
		// Ответы одного человека и встречные ответы двоих — по очереди. Иначе два «интересно» в одну секунду
		// не увидели бы друг друга (пары бы не было), а два нажатия подряд обошли бы предел в три интереса
		locks.acquire("interests:" + mine);
		locks.acquire("pair:" + Math.min(mine, candidateId) + ":" + Math.max(mine, candidateId));
		// Отвечать можно только тому, кто сейчас среди пяти предложенных: перебрать номера не получится
		if (matching.current(mine).stream().noneMatch(candidate -> candidate.profileId() == candidateId)) {
			throw ApiProblem.exception(HttpStatus.NOT_FOUND, "candidate.not_found");
		}
		var now = OffsetDateTime.now(clock);
		if (interested && interests.countPending(mine) >= MAX_PENDING) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "interest.limit");
		}
		if (!interests.insert(mine, candidateId, interested, now, now.plus(INTEREST_LIFETIME))) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "interest.exists");
		}
		audit.record(user.id(), interested ? "interest.sent" : "candidate.declined", "profile", candidateId);
		if (!interested || !interests.hasPendingFrom(candidateId, mine)) {
			return new Answer(false, null);
		}
		interests.markMutual(mine, candidateId);
		var mySex = profiles.summary(mine).orElseThrow().sex();
		long male = mySex == Sex.MALE ? mine : candidateId;
		long female = mySex == Sex.MALE ? candidateId : mine;
		long pairId = pairs.insert(male, female, now, now.plus(DECISION_PERIOD));
		pairs.addEvent(pairId, null, "CREATED", null, now);
		events.publishEvent(new PairChanged(pairId, male, female, "CREATED"));
		return new Answer(true, pairId);
	}

	Interests pending(CurrentUser user) {
		long mine = myProfile(user);
		return new Interests(interests.findPending(mine)
			.stream()
			.map(row -> new PendingInterest(row.toProfileId(), row.expiresAt()))
			.toList(), MAX_PENDING);
	}

	// ───────────── Пары ─────────────

	List<PairView> pairs(CurrentUser user) {
		long mine = myProfile(user);
		var all = pairs.findOf(mine);
		// Карточки совпадения нужны только открытым парам. Считаем их одним вызовом: свои ответы и список
		// вопросов читаются один раз, а не заново для каждой пары
		var cards = matching.visibleCards(mine,
				all.stream().filter(pair -> pair.stage().open()).map(pair -> pair.other(mine)).toList());
		return all.stream().map(pair -> view(mine, pair, cards.get(pair.other(mine)))).toList();
	}

	private PairView view(long mine, Pair pair, MatchCard card) {
		long other = pair.other(mine);
		var mySide = pair.sideOf(mine);
		var stage = shownStage(pair, mySide);
		if (!stage.open() && stage != PairStage.ENGAGED) {
			return new PairView(pair.id(), stage, other, null, List.of(), null, null, null, false, null, null, false, false,
					false, false);
		}
		var today = LocalDate.now(clock);
		var now = OffsetDateTime.now(clock);
		var me = pair.state(mySide);
		String phone = null;
		String companion = null;
		if (stage.phonesShared()) {
			var otherOwner = profiles.summary(other).orElseThrow().ownerUserId();
			phone = accounts.phoneOf(otherOwner).map(number -> number.value()).orElse(null);
			var sealed = pair.state(mySide.opposite()).companionSealed();
			companion = sealed == null ? null : protection.open(sealed, companionContext(pair.id(), mySide.opposite()));
		}
		boolean introduced = stage == PairStage.INTRODUCED;
		boolean askMet = introduced && me.met() == null && !now.isBefore(pair.introducedAt().plus(ASK_MET_AFTER));
		boolean open = stage.open();
		// Срок показываем, только пока он впереди. Пока главный менеджер разбирает сообщение о давлении,
		// пара по сроку не закрывается, и второму человеку прошедшую дату видеть незачем
		var decideBy = stage == PairStage.MUTUAL && pair.decideBy().isAfter(now) ? pair.decideBy() : null;
		return new PairView(pair.id(), stage, other, open ? profiles.pairedView(other, today).orElse(null) : null,
				open ? photos.photoIds(other) : List.of(), open ? card : null, phone, companion, askMet, me.met(), decideBy,
				open && me.agreed(), open && me.helpAt() != null, introduced && me.engagedAt() != null,
				introduced && pair.state(mySide.opposite()).engagedAt() != null);
	}

	/**
	 * Стадия, которую видит эта сторона. О давлении знает только тот, кто о нём сообщил: для второго
	 * человека пара выглядит так, будто двое по-прежнему решают. Иначе «на меня давят» выдавало бы
	 * человека тому, кого он боится.
	 */
	static PairStage shownStage(Pair pair, Sex side) {
		return pair.stage() == PairStage.ESCALATED && pair.state(side).pressureAt() == null ? PairStage.MUTUAL : pair.stage();
	}

	// ───────────── Телефоны ─────────────

	/**
	 * «Обменяться телефонами». Согласие одного ничего не открывает и второму не показывается; телефоны
	 * открываются обоим в ту секунду, когда согласие дал и второй. С согласием человек может оставить
	 * телефон сопровождающего — родственника, который участвует в знакомстве.
	 */
	@Transactional
	void agree(CurrentUser user, long pairId, String companionPhone) {
		long mine = myProfile(user);
		var pair = deciding(pairId, mine);
		var side = pair.sideOf(mine);
		String sealed = null;
		if (companionPhone != null && !companionPhone.isBlank()) {
			var phone = PhoneNumber.parse(companionPhone)
				.orElseThrow(() -> ApiProblem.exception(HttpStatus.UNPROCESSABLE_CONTENT, "phone.invalid"));
			sealed = protection.seal(phone.value(), companionContext(pairId, side));
		}
		var now = OffsetDateTime.now(clock);
		pairs.setConsent(pairId, side, true, sealed);
		if (!pair.state(side).agreed()) {
			pairs.addEvent(pairId, user.id(), "AGREED_" + side, null, now);
			audit.record(user.id(), "pair.phone_agreed", "pair", pairId);
		}
		// Пока дело о давлении у главного менеджера, телефоны не открываются, сколько бы согласий ни было
		if (pair.stage() == PairStage.MUTUAL && pair.state(side.opposite()).agreed()) {
			pairs.introduce(pairId, now);
			pairs.addEvent(pairId, null, "INTRODUCED", null, now);
			events.publishEvent(new PairChanged(pairId, pair.maleProfileId(), pair.femaleProfileId(), "INTRODUCED"));
		}
	}

	/** «Передумал»: согласие снимается, пока телефоны ещё не открыты. Телефон сопровождающего стирается. */
	@Transactional
	void disagree(CurrentUser user, long pairId) {
		long mine = myProfile(user);
		var pair = deciding(pairId, mine);
		var side = pair.sideOf(mine);
		if (!pair.state(side).agreed()) {
			return;
		}
		pairs.setConsent(pairId, side, false, null);
		pairs.addEvent(pairId, user.id(), "AGREEMENT_WITHDRAWN_" + side, null, OffsetDateTime.now(clock));
		audit.record(user.id(), "pair.phone_agreement_withdrawn", "pair", pairId);
	}

	/**
	 * Пара, в которой человек сейчас может решать о телефонах. Тому, кто сам сообщил о давлении,
	 * решение закрыто, пока дело у главного менеджера. Для второго человека пара выглядит обычной, и
	 * согласие от него принимается — отказ выдал бы, что что-то произошло.
	 */
	private Pair deciding(long pairId, long mine) {
		var pair = mine(pairId, mine);
		if (shownStage(pair, pair.sideOf(mine)) != PairStage.MUTUAL) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.not_deciding");
		}
		return pair;
	}

	// ───────────── Помощь менеджера ─────────────

	/**
	 * «Позвать менеджера». Обычная просьба — дело менеджеру своего пола: он позвонит человеку. С
	 * отметкой «на меня давят» пара сразу уходит главному менеджеру, а телефоны не откроются, даже
	 * если согласие уже дано. Второй человек ни о просьбе, ни о давлении не узнаёт.
	 */
	@Transactional
	void askHelp(CurrentUser user, long pairId, boolean pressure) {
		long mine = myProfile(user);
		var pair = mine(pairId, mine);
		var side = pair.sideOf(mine);
		var stage = shownStage(pair, side);
		var now = OffsetDateTime.now(clock);
		if (stage == PairStage.ESCALATED) {
			// Человек уже сообщил о давлении: ему позвонит главный менеджер, второе дело не нужно
			return;
		}
		if (pressure) {
			// Сообщить о давлении можно, пока телефоны не открыты: дальше помогают «Стоп», блокировка и жалоба
			if (stage != PairStage.MUTUAL) {
				throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.not_deciding");
			}
			pairs.escalate(pairId, side, now);
			pairs.addEvent(pairId, user.id(), "PRESSURE_" + side, null, now);
			audit.record(user.id(), "pair.pressure_reported", "pair", pairId);
			return;
		}
		if (stage != PairStage.MUTUAL && stage != PairStage.INTRODUCED) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.closed");
		}
		if (pair.state(side).helpAt() != null) {
			return;
		}
		pairs.setHelp(pairId, side, now);
		pairs.addEvent(pairId, user.id(), "HELP_ASKED_" + side, null, now);
		audit.record(user.id(), "pair.help_asked", "pair", pairId);
	}

	/** Просьбу о помощи человек снимает сам. Сообщение о давлении так не отменить: его разбирает главный менеджер. */
	@Transactional
	void cancelHelp(CurrentUser user, long pairId) {
		long mine = myProfile(user);
		var pair = mine(pairId, mine);
		var side = pair.sideOf(mine);
		if (pair.state(side).helpAt() == null) {
			return;
		}
		pairs.setHelp(pairId, side, null);
		pairs.addEvent(pairId, user.id(), "HELP_CANCELLED_" + side, null, OffsetDateTime.now(clock));
	}

	// ───────────── Сватовство ─────────────

	/**
	 * «Мы договорились о сватовстве или никахе». Отметка одного ничего не меняет — второго об этом
	 * спрашивают. Когда отметили оба, анкеты обоих скрываются из подбора, а их другие пары и
	 * интересы закрываются. В одиночку убрать из подбора чужую анкету так нельзя.
	 */
	@Transactional
	void engaged(CurrentUser user, long pairId) {
		long mine = myProfile(user);
		var pair = introduced(pairId, mine);
		var side = pair.sideOf(mine);
		if (pair.state(side).engagedAt() != null) {
			return;
		}
		var now = OffsetDateTime.now(clock);
		pairs.setEngaged(pairId, side, now);
		pairs.addEvent(pairId, user.id(), "ENGAGED_MARK_" + side, null, now);
		audit.record(user.id(), "pair.engaged_marked", "pair", pairId);
		if (pair.state(side.opposite()).engagedAt() == null) {
			events.publishEvent(new PairNotice(pairId, pair.other(mine), "ENGAGED_ASKED"));
			return;
		}
		pairs.engage(pairId);
		pairs.addEvent(pairId, null, "ENGAGED", null, now);
		// Обоих больше никому не предлагают, другие их пары и интересы снимаются
		for (long profileId : List.of(pair.maleProfileId(), pair.femaleProfileId())) {
			profiles.setHidden(profileId, true);
			closer.withdraw(profileId, user.id(), "ENGAGED_ELSEWHERE");
		}
		events.publishEvent(new PairChanged(pairId, pair.maleProfileId(), pair.femaleProfileId(), "ENGAGED"));
	}

	/** Отметка о сватовстве снимается, пока её не подтвердил второй человек. */
	@Transactional
	void notEngaged(CurrentUser user, long pairId) {
		long mine = myProfile(user);
		var pair = introduced(pairId, mine);
		var side = pair.sideOf(mine);
		if (pair.state(side).engagedAt() == null) {
			return;
		}
		pairs.setEngaged(pairId, side, null);
		pairs.addEvent(pairId, user.id(), "ENGAGED_UNMARK_" + side, null, OffsetDateTime.now(clock));
	}

	private Pair introduced(long pairId, long mine) {
		var pair = mine(pairId, mine);
		if (pair.stage() != PairStage.INTRODUCED) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.not_introduced");
		}
		return pair;
	}

	/** Пара человека — с блокировкой строки: два действия в одну секунду выполняются по очереди. */
	private Pair mine(long pairId, long mine) {
		return pairs.findForUpdate(pairId)
			.filter(found -> found.maleProfileId() == mine || found.femaleProfileId() == mine)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "pair.not_found"));
	}

	/**
	 * «Стоп»: пара закрывается сразу, причина второй стороне не сообщается. Так же человек закрывает
	 * пару, дошедшую до сватовства, если оно не состоялось, — после этого анкету можно вернуть в подбор.
	 */
	@Transactional
	void stop(CurrentUser user, long pairId) {
		long mine = myProfile(user);
		var pair = mine(pairId, mine);
		if (!pair.stage().open() && pair.stage() != PairStage.ENGAGED) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.closed");
		}
		closer.close(pair, user.id(), pair.stage() == PairStage.ENGAGED ? "ENGAGEMENT_ENDED" : "STOPPED");
	}

	/** Ответ на «Вы встретились?». Второй стороне он не показывается. */
	@Transactional
	void met(CurrentUser user, long pairId, String answer) {
		long mine = myProfile(user);
		var pair = pairs.findForUpdate(pairId)
			.filter(found -> found.maleProfileId() == mine || found.femaleProfileId() == mine)
			.filter(found -> found.stage() == PairStage.INTRODUCED)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "pair.not_found"));
		pairs.setMet(pairId, pair.sideOf(mine), answer);
		pairs.addEvent(pairId, user.id(), "MET_" + answer, null, OffsetDateTime.now(clock));
	}

	static String companionContext(long pairId, Sex side) {
		return "pairs.companion:" + pairId + ":" + side;
	}

	private long myProfile(CurrentUser user) {
		return profiles.ofOwner(user.id())
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found"))
			.id();
	}

	private long myActiveProfile(CurrentUser user) {
		var mine = profiles.ofOwner(user.id())
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "profile.not_found"));
		if (mine.status() != ProfileStatus.APPROVED || mine.hidden()) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "profile.not_active");
		}
		return mine.id();
	}

}
