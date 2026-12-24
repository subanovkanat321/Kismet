package kg.kismet.profile;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import kg.kismet.profile.internal.ProfileRepository;
import kg.kismet.shared.CurrentUser;
import kg.kismet.shared.Sex;

/** То, что другим модулям можно знать об анкетах. */
@Service
public class Profiles {

	/** Что человек может делать с анкетой. */
	public enum Access {

		/** Своя анкета: всё. */
		OWNER,
		/** Родственник, человек ещё не принял анкету: общие поля и часть теста. */
		REPRESENTATIVE_EDIT,
		/** Родственник, человек анкету принял: только смотреть. */
		REPRESENTATIVE_VIEW;

		public boolean canEdit() {
			return this != REPRESENTATIVE_VIEW;
		}

	}

	/** Короткие сведения об анкете для других модулей. */
	public record Summary(long id, Long ownerUserId, Long representativeUserId, ProfileStatus status, Sex sex,
			boolean hidden) {
	}

	private final ProfileRepository profiles;

	private final ApplicationEventPublisher events;

	Profiles(ProfileRepository profiles, ApplicationEventPublisher events) {
		this.events = events;
		this.profiles = profiles;
	}

	/** Пусто — анкеты нет или она чужая. Вызывающий отвечает 404 в обоих случаях: чужие номера не подтверждаем. */
	public Optional<Access> access(CurrentUser user, long profileId) {
		return profiles.findSummary(profileId).flatMap(profile -> {
			if (profile.ownerUserId() != null && profile.ownerUserId() == user.id()) {
				return Optional.of(Access.OWNER);
			}
			if (profile.representativeUserId() != null && profile.representativeUserId() == user.id()) {
				return Optional.of(profile.ownerUserId() == null ? Access.REPRESENTATIVE_EDIT : Access.REPRESENTATIVE_VIEW);
			}
			return Optional.empty();
		});
	}

	/**
	 * Анкета, если этот менеджер вправе с ней работать: менеджер ведёт анкеты своего пола,
	 * главный менеджер — любые. Иначе пусто (вызывающий отвечает 404).
	 */
	public Optional<Summary> forManager(CurrentUser manager, long profileId) {
		return profiles.findSummary(profileId).filter(profile -> manager.manages(profile.sex()));
	}

	/** Одобренные и не скрытые анкеты этого пола — те, кого можно предлагать. */
	public List<Long> approvedVisible(Sex sex) {
		return profiles.findApprovedVisible(sex);
	}

	/** Числа для показателей: сколько анкет создано, отправлено, одобрено, ждёт проверки дольше срока. */
	public Map<String, Integer> stats(OffsetDateTime now) {
		return profiles.stats(now);
	}

	/** Сколько одобренных анкет каждого пола. */
	public Map<Sex, Integer> approvedCounts() {
		return profiles.countApproved();
	}

	/** Анкета глазами кандидата. */
	public Optional<PublicProfile.Candidate> candidateView(long profileId, LocalDate today) {
		return profiles.findDraft(profileId).filter(draft -> draft.birthDate() != null).map(d -> candidate(profileId, d, today));
	}

	/** Анкета глазами человека, с которым взаимный интерес. Вызывающий сам проверяет, что пара есть. */
	public Optional<PublicProfile.Paired> pairedView(long profileId, LocalDate today) {
		return profiles.findDraft(profileId)
			.filter(draft -> draft.birthDate() != null)
			.map(d -> new PublicProfile.Paired(candidate(profileId, d, today), d.name(), d.weightKg(), d.district(),
					d.school(), d.occupation(), d.about()));
	}

	private static PublicProfile.Candidate candidate(long profileId, ProfileDraft d, LocalDate today) {
		return new PublicProfile.Candidate(profileId, d.sex(), Period.between(d.birthDate(), today).getYears(),
				d.heightCm(), d.region(), d.birthRegion(), d.education(), d.workField(), d.maritalStatus(), d.children(),
				d.languages(), d.preferredLanguage(), d.readyToMarry(), d.futureLiving(), d.topValues());
	}

	/** Скрыть или вернуть анкету в подбор по решению системы (пара дошла до сватовства, блокировка). */
	public void setHidden(long profileId, boolean hidden) {
		profiles.setHiddenBySystem(profileId, hidden);
		events.publishEvent(new ProfileChanged(profileId));
	}

	public Optional<Summary> summary(long profileId) {
		return profiles.findSummary(profileId);
	}

	/** Сводки нескольких анкет сразу, по номеру анкеты (удалённых в ответе нет). Один запрос на весь список. */
	public Map<Long, Summary> summaries(Collection<Long> profileIds) {
		return profileIds.isEmpty() ? Map.of() : profiles.findSummaries(profileIds);
	}

	public Optional<Summary> ofOwner(long userId) {
		return profiles.findByOwner(userId);
	}

	/** Нынешние анкеты этих людей (у кого анкеты нет, того в ответе нет). */
	public Set<Long> ofOwners(Collection<Long> userIds) {
		return Set.copyOf(numbersByOwner(userIds).values());
	}

	/** То же, но видно, чья анкета: номер анкеты по номеру её владельца. Один запрос на весь список. */
	public Map<Long, Long> numbersByOwner(Collection<Long> userIds) {
		return userIds.isEmpty() ? Map.of() : profiles.findIdsByOwners(userIds);
	}

	/**
	 * Статус анкеты под блокировкой её строки до конца транзакции. Пока блокировка держится, статус не
	 * изменится (отправка на проверку и решение менеджера подождут), а вторая такая же операция встанет
	 * в очередь. Нужна модулю, который сначала проверяет статус, а потом меняет то, что от него зависит
	 * (фото): иначе анкета успела бы уйти на проверку между проверкой и записью. Без транзакции вызов
	 * запрещён — блокировка снялась бы сразу.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<ProfileStatus> lockedStatus(long profileId) {
		return profiles.lockStatus(profileId);
	}

	public Optional<ProfileDraft> draft(long profileId) {
		return profiles.findDraft(profileId);
	}

}
