package kg.kismet.pairing.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Set;

import org.springframework.stereotype.Component;

import kg.kismet.matching.CandidateFilter;
import kg.kismet.media.PhotoAccess;
import kg.kismet.pairing.PairStage;
import kg.kismet.profile.Profiles;
import kg.kismet.profile.ReturnRule;
import kg.kismet.shared.CurrentUser;

/**
 * Что из интересов и пар следует для других модулей: кого не предлагать в подборе, кому видны
 * чужие фото, можно ли вернуть анкету в подбор. Только читает.
 * <p>
 * Класс отдельный от {@link PairingService} намеренно. Подбор собирает такие правила списком, а
 * сервис знакомства сам пользуется подбором. Пока это был один класс, получался круг: подбору нужен
 * сервис, сервису нужен подбор, — и разрывать его приходилось отложенным подключением.
 */
@Component
class PairRules implements CandidateFilter, PhotoAccess, ReturnRule {

	private final InterestRepository interests;

	private final PairRepository pairs;

	private final Profiles profiles;

	private final Clock clock;

	PairRules(InterestRepository interests, PairRepository pairs, Profiles profiles, Clock clock) {
		this.interests = interests;
		this.pairs = pairs;
		this.profiles = profiles;
		this.clock = clock;
	}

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

	/**
	 * Чужие фото видны, только пока между двумя анкетами есть живая пара. Пара с вышедшим сроком уже
	 * не живая, даже если задача по расписанию её ещё не закрыла.
	 */
	@Override
	public boolean maySeePhotos(CurrentUser viewer, long profileId) {
		var now = OffsetDateTime.now(clock);
		return profiles.ofOwner(viewer.id())
			.flatMap(mine -> pairs.findBetween(mine.id(), profileId))
			.filter(pair -> pair.stage().open() && !pair.expired(now))
			.isPresent();
	}

	/** Пока пара в стадии «сватовство или никах», вернуть анкету в подбор нельзя. */
	@Override
	public boolean keepsHidden(long profileId) {
		return pairs.findOf(profileId).stream().anyMatch(pair -> pair.stage() == PairStage.ENGAGED);
	}

}
