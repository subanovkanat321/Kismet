package kg.kismet.moderation.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import kg.kismet.matching.CandidateFilter;
import kg.kismet.profile.Profiles;

/**
 * Что из блокировок и мер следует для подбора: кого кому не предлагать. Только читает.
 * <p>
 * Класс отдельный от {@link ModerationService} намеренно: подбор собирает такие правила списком,
 * а сервис жалоб сам спрашивает у подбора, кого человек сейчас видит. В одном классе это был круг.
 */
@Component
class ModerationRules implements CandidateFilter {

	private final ModerationRepository repository;

	private final Profiles profiles;

	private final Clock clock;

	ModerationRules(ModerationRepository repository, Profiles profiles, Clock clock) {
		this.repository = repository;
		this.profiles = profiles;
		this.clock = clock;
	}

	/** Не предлагать тех, с кем есть блокировка в любую сторону. */
	@Override
	public Set<Long> excludedFor(long profileId) {
		return profiles.ofOwners(blockedWith(profileId));
	}

	/** Тех, у кого действует ограничение или закрыт аккаунт, не предлагают никому. */
	@Override
	public Set<Long> withheldAmong(Collection<Long> profileIds) {
		var summaries = profiles.summaries(profileIds).values();
		var owners = summaries.stream().map(Profiles.Summary::ownerUserId).filter(Objects::nonNull).collect(Collectors.toSet());
		var suspended = repository.suspendedAmong(owners, OffsetDateTime.now(clock));
		return summaries.stream()
			.filter(summary -> suspended.contains(summary.ownerUserId()))
			.map(Profiles.Summary::id)
			.collect(Collectors.toSet());
	}

	/** Блокировка действует в обе стороны: заблокированным эту анкету тоже не предлагают. */
	@Override
	public Set<Long> hiddenFrom(long profileId) {
		return profiles.ofOwners(blockedWith(profileId));
	}

	private Set<Long> blockedWith(long profileId) {
		var owner = profiles.summary(profileId).map(Profiles.Summary::ownerUserId).orElse(null);
		return owner == null ? Set.of() : repository.blockedEitherWay(owner);
	}

	/** Пока действует ограничение, человеку никого не предлагают — и ответить кандидату он не может. */
	@Override
	public boolean suspended(long profileId) {
		var owner = profiles.summary(profileId).map(Profiles.Summary::ownerUserId).orElse(null);
		return owner != null && repository.suspended(owner, OffsetDateTime.now(clock));
	}

}
