package kg.kismet.pairing.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.AccountDeleted;
import kg.kismet.identity.Accounts;
import kg.kismet.matching.CandidateFilter;
import kg.kismet.matching.MatchCard;
import kg.kismet.matching.Matching;
import kg.kismet.media.PhotoAccess;
import kg.kismet.media.Photos;
import kg.kismet.pairing.PairChanged;
import kg.kismet.pairing.PairStage;
import kg.kismet.pairing.internal.PairRepository.Pair;
import kg.kismet.profile.ProfileDeleted;
import kg.kismet.profile.ProfileStatus;
import kg.kismet.profile.Profiles;
import kg.kismet.profile.PublicProfile;
import kg.kismet.profile.ReturnRule;
import kg.kismet.shared.ApiProblem;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.DataProtection;
import kg.kismet.shared.Sex;
import kg.kismet.shared.TransactionLock;

/** Что делает сам участник: отвечает кандидату, видит свои пары, останавливает пару. */
@Service
class PairingService implements CandidateFilter, PhotoAccess, PairCloser, ReturnRule {

	/** Сколько интересов одновременно ждут ответа. */
	static final int MAX_PENDING = 3;

	static final Duration INTEREST_LIFETIME = Duration.ofDays(14);

	/** За сколько менеджеры должны позвонить после взаимного интереса. */
	static final Duration CALL_PERIOD = Duration.ofDays(3);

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

	PairingService(InterestRepository interests, PairRepository pairs, Profiles profiles,
			@org.springframework.context.annotation.Lazy Matching matching, Photos photos, Accounts accounts,
			DataProtection protection, AuditLog audit, ApplicationEventPublisher events, Clock clock,
			TransactionLock locks) {
		this.locks = locks;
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
	 */
	record PairView(long id, PairStage stage, long otherNumber, PublicProfile.Paired other, List<Long> photoIds,
			MatchCard match, String phone, String companionPhone, boolean askMet, String myMetAnswer) {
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
		long pairId = pairs.insert(male, female, now, now.plus(CALL_PERIOD));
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
		if (!pair.stage().open() && pair.stage() != PairStage.ENGAGED) {
			return new PairView(pair.id(), pair.stage(), other, null, List.of(), null, null, null, false, null);
		}
		var today = LocalDate.now(clock);
		var now = OffsetDateTime.now(clock);
		var mySide = pair.sideOf(mine);
		String phone = null;
		String companion = null;
		if (pair.stage().phonesShared()) {
			var otherOwner = profiles.summary(other).orElseThrow().ownerUserId();
			phone = accounts.phoneOf(otherOwner).map(number -> number.value()).orElse(null);
			var sealed = pair.state(mySide.opposite()).companionSealed();
			companion = sealed == null ? null : protection.open(sealed, companionContext(pair.id(), mySide.opposite()));
		}
		boolean askMet = pair.stage() == PairStage.INTRODUCED && pair.state(mySide).met() == null
				&& !now.isBefore(pair.introducedAt().plus(ASK_MET_AFTER));
		boolean open = pair.stage().open();
		return new PairView(pair.id(), pair.stage(), other, open ? profiles.pairedView(other, today).orElse(null) : null,
				open ? photos.photoIds(other) : List.of(), open ? card : null, phone, companion, askMet,
				pair.state(mySide).met());
	}

	/**
	 * «Стоп»: пара закрывается сразу, причина второй стороне не сообщается. Так же человек закрывает
	 * пару, дошедшую до сватовства, если оно не состоялось, — после этого анкету можно вернуть в подбор.
	 */
	@Transactional
	void stop(CurrentUser user, long pairId) {
		long mine = myProfile(user);
		var pair = pairs.findForUpdate(pairId)
			.filter(found -> found.maleProfileId() == mine || found.femaleProfileId() == mine)
			.orElseThrow(() -> ApiProblem.exception(HttpStatus.NOT_FOUND, "pair.not_found"));
		if (!pair.stage().open() && pair.stage() != PairStage.ENGAGED) {
			throw ApiProblem.exception(HttpStatus.CONFLICT, "pair.closed");
		}
		close(pair, user.id(), pair.stage() == PairStage.ENGAGED ? "ENGAGEMENT_ENDED" : "STOPPED");
	}

	/** Пока пара в стадии «сватовство или никах», вернуть анкету в подбор нельзя. */
	@Override
	public boolean keepsHidden(long profileId) {
		return pairs.findOf(profileId).stream().anyMatch(pair -> pair.stage() == PairStage.ENGAGED);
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

	@Override
	public void close(Pair pair, Long actorId, String reason) {
		var now = OffsetDateTime.now(clock);
		if (!pairs.close(pair.id(), reason, now)) {
			// Пару только что закрыл кто-то другой: первая причина и первое время остаются,
			// второй записи в истории и второго сообщения людям не будет
			return;
		}
		pairs.addEvent(pair.id(), actorId, "CLOSED", reason, now);
		audit.record(actorId, "pair.closed", "pair", pair.id());
		events.publishEvent(new PairChanged(pair.id(), pair.maleProfileId(), pair.femaleProfileId(), "CLOSED"));
	}

	@Override
	public void withdraw(long profileId, Long actorId, String reason) {
		pairs.findOf(profileId).stream().filter(pair -> pair.stage().open()).forEach(pair -> close(pair, actorId, reason));
		interests.expirePendingOf(profileId);
	}

	static String companionContext(long pairId, Sex side) {
		return "pairs.companion:" + pairId + ":" + side;
	}

	// ───────────── Правила для других модулей ─────────────

	/** Не предлагать тех, кому человек уже ответил, кто ответил ему «не подходит» и с кем была пара. */
	@Override
	public Set<Long> excludedFor(long profileId) {
		var excluded = new HashSet<>(interests.decidedAbout(profileId));
		pairs.findOf(profileId).forEach(pair -> excluded.add(pair.other(profileId)));
		excluded.addAll(avoided(profileId));
		return excluded;
	}

	/** Кому эту анкету больше не предлагать: кто ей уже ответил, кому она отказала, с кем была пара. */
	@Override
	public Set<Long> hiddenFrom(long profileId) {
		var hidden = new HashSet<>(interests.decidedBy(profileId));
		pairs.findOf(profileId).forEach(pair -> hidden.add(pair.other(profileId)));
		hidden.addAll(avoided(profileId));
		return hidden;
	}

	/** Нынешние анкеты людей, с которыми владельца этой анкеты нельзя сводить снова (по прошлым анкетам). */
	private Set<Long> avoided(long profileId) {
		var owner = profiles.summary(profileId).map(Profiles.Summary::ownerUserId).orElse(null);
		if (owner == null) {
			return Set.of();
		}
		// Нынешние анкеты этих людей — одним запросом, а не по запросу на человека
		return profiles.ofOwners(interests.avoidedBy(owner));
	}

	@Override
	public Set<Long> prioritizedFor(long profileId) {
		return interests.interestedIn(profileId);
	}

	/** Чужие фото видны, только пока между двумя анкетами есть живая пара. */
	@Override
	public boolean maySeePhotos(CurrentUser viewer, long profileId) {
		return profiles.ofOwner(viewer.id())
			.flatMap(mine -> pairs.findBetween(mine.id(), profileId))
			.filter(pair -> pair.stage().open())
			.isPresent();
	}

	// ───────────── Сроки и стирание ─────────────

	/** Раз в минуту: закрыть интересы без ответа за 14 дней и вернуть из паузы пары, чей срок вышел. */
	@Scheduled(fixedDelay = 60_000, initialDelay = 45_000)
	@Transactional
	void sweep() {
		var now = OffsetDateTime.now(clock);
		interests.expire(now);
		for (long pairId : pairs.resumePaused(now, now.plus(CALL_PERIOD))) {
			pairs.addEvent(pairId, null, "RESUMED", null, now);
		}
	}

	/**
	 * Анкета удалена: её пары закрываются, ответы кандидатам стираются. Остаётся только запись
	 * «этих двоих не сводить снова» — по аккаунтам, без единого слова из анкеты: иначе человек,
	 * которому отказали, заводил бы новую анкету и снова попадал к тем же людям.
	 */
	@EventListener
	void on(ProfileDeleted event) {
		long profileId = event.profileId();
		var known = pairs.findOf(profileId);
		if (event.ownerUserId() != null) {
			var others = interests.declinedEitherWay(profileId);
			known.forEach(pair -> others.add(pair.other(profileId)));
			var now = OffsetDateTime.now(clock);
			for (long other : others) {
				profiles.summary(other)
					.map(Profiles.Summary::ownerUserId)
					.ifPresent(otherOwner -> interests.avoid(event.ownerUserId(), otherOwner, now));
			}
		}
		for (var pair : known) {
			// И пару, дошедшую до сватовства: иначе второй человек не смог бы вернуть свою анкету в подбор
			if (pair.stage() != PairStage.CLOSED) {
				close(pair, null, "PROFILE_DELETED");
			}
		}
		interests.deleteAllOf(profileId);
		// Заметки менеджера о звонках — свободный текст о человеке; вместе с анкетой стираются и они,
		// и телефоны сопровождающих во всех её парах
		pairs.eraseNotesOf(profileId);
		pairs.eraseCompanionsOf(profileId);
	}

	/** Аккаунт удалён: войти в него больше нельзя, запись «не сводить снова» не нужна. */
	@EventListener
	void on(AccountDeleted event) {
		interests.forgetAvoidancesOf(event.userId());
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
