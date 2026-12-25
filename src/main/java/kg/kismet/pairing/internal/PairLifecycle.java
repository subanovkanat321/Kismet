package kg.kismet.pairing.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Comparator;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.audit.AuditLog;
import kg.kismet.identity.AccountDeleted;
import kg.kismet.pairing.PairChanged;
import kg.kismet.pairing.PairStage;
import kg.kismet.pairing.internal.PairRepository.Pair;
import kg.kismet.profile.ProfileDeleted;
import kg.kismet.profile.Profiles;

/**
 * Чем заканчиваются интерес и пара: закрытие, выход анкеты из знакомств, сроки и стирание вместе
 * с анкетой. Закрытие пары — одно место на всю программу ({@link PairCloser}).
 */
@Component
class PairLifecycle implements PairCloser {

	private final InterestRepository interests;

	private final PairRepository pairs;

	private final Profiles profiles;

	private final AuditLog audit;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	PairLifecycle(InterestRepository interests, PairRepository pairs, Profiles profiles, AuditLog audit,
			ApplicationEventPublisher events, Clock clock) {
		this.interests = interests;
		this.pairs = pairs;
		this.profiles = profiles;
		this.audit = audit;
		this.events = events;
		this.clock = clock;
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
		// Сначала интересы, потом пары — порядок важен. Встречный ответ «интересно» блокирует строку
		// ждущего интереса, пока создаёт пару (InterestRepository.hasPendingFrom). Если такой ответ идёт
		// прямо сейчас, снятие интересов дождётся его конца, и пары ниже читаются уже вместе с новой.
		// В обратном порядке новая пара появилась бы после чтения и осталась открытой у анкеты,
		// которая из знакомств уже вышла
		interests.expirePendingOf(profileId);
		// По возрастанию номера — в том же порядке, в каком пары блокирует задача по сроку: две операции,
		// закрывающие одни и те же пары, не захватят их навстречу друг другу
		pairs.findOf(profileId)
			.stream()
			.filter(pair -> pair.stage().open())
			.sorted(Comparator.comparingLong(Pair::id))
			.forEach(pair -> close(pair, actorId, reason));
	}

	/**
	 * Раз в минуту: закрыть интересы без ответа за 14 дней и пары, где за 14 дней двое так и не
	 * обменялись телефонами. Имя и фото в такой паре снова закрываются, причина людям не называется.
	 * Пара с сообщением о давлении закрывается в тот же срок: для второго человека она должна выглядеть
	 * обычной до самого конца. Дело о давлении при этом остаётся у главного менеджера.
	 */
	@Scheduled(fixedDelay = 60_000, initialDelay = 45_000)
	@Transactional
	void sweep() {
		var now = OffsetDateTime.now(clock);
		interests.expire(now);
		for (var late : pairs.findUndecided(now)) {
			// Перечитываем под блокировкой: за это мгновение второй человек мог дать согласие, и тогда
			// телефоны уже открыты — такую пару по сроку закрывать нельзя
			pairs.findForUpdate(late.id())
				.filter(pair -> pair.expired(now))
				.ifPresent(pair -> close(pair, null, "EXPIRED"));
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
		// По возрастанию номера — как задача по сроку (см. withdraw)
		for (var pair : known.stream().sorted(Comparator.comparingLong(Pair::id)).toList()) {
			// И пару, дошедшую до сватовства: иначе второй человек не смог бы вернуть свою анкету в подбор
			if (pair.stage() != PairStage.CLOSED) {
				close(pair, null, "PROFILE_DELETED");
			}
		}
		interests.deleteAllOf(profileId);
		// Заметки менеджера о звонках — свободный текст о человеке; вместе с анкетой стираются и они,
		// и телефоны сопровождающих во всех её парах. Сообщения о давлении самого человека снимаются:
		// звонить больше некому. Сообщение второго человека в паре остаётся
		pairs.eraseNotesOf(profileId);
		pairs.eraseCompanionsOf(profileId);
		pairs.erasePressureOf(profileId);
	}

	/** Аккаунт удалён: войти в него больше нельзя, запись «не сводить снова» не нужна. */
	@EventListener
	void on(AccountDeleted event) {
		interests.forgetAvoidancesOf(event.userId());
	}

}
